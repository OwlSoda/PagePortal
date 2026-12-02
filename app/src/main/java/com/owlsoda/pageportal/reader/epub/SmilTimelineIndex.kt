package com.owlsoda.pageportal.reader.epub

import com.owlsoda.pageportal.player.EpubZipDataSource
import org.w3c.dom.Element
import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Represents a single audio file entry inside a ReadAloud EPUB archive.
 */
data class SmilAudioTrack(
    val trackIndex: Int,
    val audioEntryPath: String,
    val title: String,
    val estimatedDurationMs: Long,
    val globalOffsetMs: Long
) {
    fun buildEpubZipUri(archivePath: String): String =
        EpubZipDataSource.buildUri(archivePath, audioEntryPath).toString()
}

/**
 * Represents one synchronized `<par>` text-to-audio alignment span.
 */
data class SmilSpan(
    val textHref: String,
    val fragmentId: String,
    val audioEntryPath: String,
    val trackIndex: Int,
    val clipBeginMs: Long,
    val clipEndMs: Long,
    val globalStartMs: Long,
    val globalEndMs: Long
)

/**
 * Book-wide SMIL Media Overlays timeline built directly from a local ReadAloud EPUB ZIP
 * without extracting any audio files to disk.
 *
 * Supports:
 * - O(log N) binary search from `(trackIndex, positionMs)` -> active [SmilSpan]
 * - O(1) lookup from `(href, fragmentId)` -> [SmilSpan] for instant tap-to-seek
 * - Chapter-start lookup from `href` -> first [SmilSpan]
 * - Multi-track global timeline conversion for unified progress & Storyteller V3 sync.
 */
class SmilTimelineIndex(
    val archivePath: String,
    val tracks: List<SmilAudioTrack>,
    val allSpans: List<SmilSpan>,
    val totalDurationMs: Long
) {
    private val spansByTrack: Map<Int, List<SmilSpan>> = allSpans
        .groupBy { it.trackIndex }
        .mapValues { (_, list) -> list.sortedBy { it.clipBeginMs } }

    private val spanByHrefAndFragment: Map<String, SmilSpan> = buildMap {
        for (span in allSpans) {
            put("${normalizeLookupPath(span.textHref)}#${span.fragmentId}", span)
            val basename = span.textHref.substringAfterLast('/')
            putIfAbsent("$basename#${span.fragmentId}", span)
        }
    }

    private val spanByFragmentOnly: Map<String, SmilSpan> = buildMap {
        for (span in allSpans) {
            putIfAbsent(span.fragmentId, span)
        }
    }

    private val firstSpanByHref: Map<String, SmilSpan> = buildMap {
        for (span in allSpans) {
            val norm = normalizeLookupPath(span.textHref)
            putIfAbsent(norm, span)
            putIfAbsent(norm.substringAfterLast('/'), span)
        }
    }

    val isEmpty: Boolean get() = tracks.isEmpty() || allSpans.isEmpty()

    /**
     * Binary-searches the active [SmilSpan] for the given Media3 [trackIndex] and [positionMs].
     */
    fun findSpanAt(trackIndex: Int, positionMs: Long): SmilSpan? {
        val list = spansByTrack[trackIndex] ?: return null
        if (list.isEmpty()) return null

        var low = 0
        var high = list.lastIndex
        var candidateIdx = -1

        while (low <= high) {
            val mid = (low + high) ushr 1
            val span = list[mid]
            when {
                positionMs < span.clipBeginMs -> high = mid - 1
                positionMs >= span.clipEndMs && span.clipEndMs > span.clipBeginMs -> {
                    candidateIdx = mid
                    low = mid + 1
                }
                else -> return span
            }
        }

        // Handle tiny inter-sentence gaps gracefully by returning the nearest preceding or next span within 250ms
        val next = list.getOrNull(candidateIdx + 1)
        if (next != null && next.clipBeginMs - positionMs in 0..250L) {
            return next
        }
        return list.getOrNull(candidateIdx)
    }

    /**
     * Resolves a user tap on a text element `(href, fragmentId)` to its exact audio track & timestamp.
     */
    fun findSpanByFragment(textHref: String?, fragmentId: String): SmilSpan? {
        if (fragmentId.isBlank()) return null
        if (!textHref.isNullOrBlank()) {
            val norm = normalizeLookupPath(textHref)
            spanByHrefAndFragment["$norm#$fragmentId"]?.let { return it }
            spanByHrefAndFragment["${norm.substringAfterLast('/')}#$fragmentId"]?.let { return it }
        }
        return spanByFragmentOnly[fragmentId]
    }

    /**
     * Finds the first spoken span inside the given chapter [textHref].
     */
    fun findFirstSpanForHref(textHref: String): SmilSpan? {
        if (textHref.isBlank()) return null
        val norm = normalizeLookupPath(textHref)
        return firstSpanByHref[norm] ?: firstSpanByHref[norm.substringAfterLast('/')]
    }

    /**
     * Converts `(trackIndex, positionMs)` to a book-wide global millisecond offset.
     */
    fun toGlobalPositionMs(trackIndex: Int, positionMs: Long): Long {
        val track = tracks.getOrNull(trackIndex) ?: return positionMs.coerceAtLeast(0L)
        return (track.globalOffsetMs + positionMs.coerceAtLeast(0L)).coerceAtMost(totalDurationMs.coerceAtLeast(1L))
    }

    /**
     * Converts a book-wide global millisecond offset back into `(trackIndex, trackLocalMs)`.
     */
    fun fromGlobalPositionMs(globalMs: Long): Pair<Int, Long> {
        if (tracks.isEmpty()) return 0 to globalMs.coerceAtLeast(0L)
        val clamped = globalMs.coerceIn(0L, totalDurationMs.coerceAtLeast(0L))
        for (i in tracks.indices.reversed()) {
            val track = tracks[i]
            if (clamped >= track.globalOffsetMs) {
                return i to (clamped - track.globalOffsetMs).coerceAtLeast(0L)
            }
        }
        return 0 to clamped
    }

    companion object {
        /**
         * Parses all SMIL Media Overlays referenced by the EPUB's OPF spine.
         * Returns an empty [SmilTimelineIndex] for plain text-only EPUBs.
         */
        fun parseFromEpub(epubFile: File): SmilTimelineIndex {
            if (!epubFile.exists()) {
                return SmilTimelineIndex(epubFile.absolutePath, emptyList(), emptyList(), 0L)
            }
            ZipFile(epubFile).use { zip ->
                val opfPath = findOpfPath(zip)
                    ?: return SmilTimelineIndex(epubFile.absolutePath, emptyList(), emptyList(), 0L)
                val opfEntry = zip.getEntry(opfPath)
                    ?: return SmilTimelineIndex(epubFile.absolutePath, emptyList(), emptyList(), 0L)
                val opfBaseDir = parentDir(opfPath)

                val opfDoc = zip.getInputStream(opfEntry).use { parseXml(it) }
                    ?: return SmilTimelineIndex(epubFile.absolutePath, emptyList(), emptyList(), 0L)

                data class ManifestItem(
                    val id: String,
                    val href: String,
                    val mediaType: String,
                    val mediaOverlayId: String?
                )

                val manifestById = mutableMapOf<String, ManifestItem>()
                val itemNodes = opfDoc.getElementsByTagName("*")
                for (i in 0 until itemNodes.length) {
                    val el = itemNodes.item(i) as? Element ?: continue
                    if (localTagName(el) != "item") continue
                    val id = el.getAttribute("id").takeIf { it.isNotBlank() } ?: continue
                    val href = el.getAttribute("href").takeIf { it.isNotBlank() } ?: continue
                    val mediaType = el.getAttribute("media-type")
                    val overlay = el.getAttribute("media-overlay").takeIf { it.isNotBlank() }
                    manifestById[id] = ManifestItem(
                        id = id,
                        href = resolveRelativePath(opfBaseDir, href),
                        mediaType = mediaType,
                        mediaOverlayId = overlay
                    )
                }

                // Collect SMIL files in spine order first; fallback to any SMIL manifest items
                val orderedSmilEntries = LinkedHashSet<Pair<String, String>>() // (smilPath, label)
                for (i in 0 until itemNodes.length) {
                    val el = itemNodes.item(i) as? Element ?: continue
                    if (localTagName(el) != "itemref") continue
                    val idref = el.getAttribute("idref")
                    val spineItem = manifestById[idref] ?: continue
                    val overlayId = spineItem.mediaOverlayId ?: continue
                    val smilItem = manifestById[overlayId] ?: continue
                    orderedSmilEntries.add(smilItem.href to spineItem.href.substringAfterLast('/'))
                }
                if (orderedSmilEntries.isEmpty()) {
                    manifestById.values
                        .filter { it.mediaType.contains("smil", ignoreCase = true) || it.href.endsWith(".smil", ignoreCase = true) }
                        .forEach { orderedSmilEntries.add(it.href to it.id) }
                }

                if (orderedSmilEntries.isEmpty()) {
                    return SmilTimelineIndex(epubFile.absolutePath, emptyList(), emptyList(), 0L)
                }

                data class RawPar(
                    val textHref: String,
                    val fragmentId: String,
                    val audioEntryPath: String,
                    val clipBeginMs: Long,
                    val clipEndMs: Long
                )

                val rawPars = mutableListOf<RawPar>()
                val trackOrder = LinkedHashMap<String, String>() // audioEntryPath -> label
                val trackMaxEndMs = mutableMapOf<String, Long>()

                for ((smilPath, label) in orderedSmilEntries) {
                    val smilEntry = zip.getEntry(smilPath) ?: zip.getEntry(smilPath.trimStart('/')) ?: continue
                    val smilBaseDir = parentDir(smilPath)
                    val smilDoc = zip.getInputStream(smilEntry).use { parseXml(it) } ?: continue
                    val allElements = smilDoc.getElementsByTagName("*")
                    for (i in 0 until allElements.length) {
                        val el = allElements.item(i) as? Element ?: continue
                        if (localTagName(el) != "par") continue

                        var textSrc: String? = null
                        var audioSrc: String? = null
                        var clipBeginMs = 0L
                        var clipEndMs = 0L

                        val children = el.childNodes
                        for (c in 0 until children.length) {
                            val child = children.item(c) as? Element ?: continue
                            when (localTagName(child)) {
                                "text" -> textSrc = child.getAttribute("src")
                                "audio" -> {
                                    audioSrc = child.getAttribute("src")
                                    clipBeginMs = parseSmilClockMs(child.getAttribute("clipBegin"))
                                    clipEndMs = parseSmilClockMs(child.getAttribute("clipEnd"))
                                }
                            }
                        }

                        if (textSrc.isNullOrBlank() || audioSrc.isNullOrBlank()) continue
                        val rawHref = textSrc.substringBefore('#')
                        val fragment = textSrc.substringAfter('#', "")
                        if (fragment.isBlank()) continue

                        val resolvedTextHref = resolveRelativePath(smilBaseDir, rawHref)
                        val resolvedAudioPath = resolveRelativePath(smilBaseDir, audioSrc.substringBefore('#'))
                        if (zip.getEntry(resolvedAudioPath) == null) continue

                        trackOrder.putIfAbsent(resolvedAudioPath, label)
                        val effectiveEnd = maxOf(clipEndMs, clipBeginMs)
                        val prevMax = trackMaxEndMs[resolvedAudioPath] ?: 0L
                        if (effectiveEnd > prevMax) {
                            trackMaxEndMs[resolvedAudioPath] = effectiveEnd
                        }

                        rawPars.add(
                            RawPar(
                                textHref = resolvedTextHref,
                                fragmentId = fragment,
                                audioEntryPath = resolvedAudioPath,
                                clipBeginMs = clipBeginMs,
                                clipEndMs = effectiveEnd
                            )
                        )
                    }
                }

                // Build ordered tracks with cumulative global offsets
                val tracks = mutableListOf<SmilAudioTrack>()
                val trackIndexMap = mutableMapOf<String, Int>()
                var cumulativeMs = 0L
                trackOrder.entries.forEachIndexed { idx, (audioPath, label) ->
                    val dur = trackMaxEndMs[audioPath] ?: 0L
                    tracks.add(
                        SmilAudioTrack(
                            trackIndex = idx,
                            audioEntryPath = audioPath,
                            title = label.substringBeforeLast('.').ifBlank { "Track ${idx + 1}" },
                            estimatedDurationMs = dur,
                            globalOffsetMs = cumulativeMs
                        )
                    )
                    trackIndexMap[audioPath] = idx
                    cumulativeMs += dur
                }

                val spans = rawPars.mapNotNull { par ->
                    val tIdx = trackIndexMap[par.audioEntryPath] ?: return@mapNotNull null
                    val track = tracks[tIdx]
                    SmilSpan(
                        textHref = par.textHref,
                        fragmentId = par.fragmentId,
                        audioEntryPath = par.audioEntryPath,
                        trackIndex = tIdx,
                        clipBeginMs = par.clipBeginMs,
                        clipEndMs = par.clipEndMs,
                        globalStartMs = track.globalOffsetMs + par.clipBeginMs,
                        globalEndMs = track.globalOffsetMs + par.clipEndMs
                    )
                }

                return SmilTimelineIndex(
                    archivePath = epubFile.absolutePath,
                    tracks = tracks,
                    allSpans = spans,
                    totalDurationMs = cumulativeMs
                )
            }
        }

        private fun findOpfPath(zip: ZipFile): String? {
            val container = zip.getEntry("META-INF/container.xml") ?: return null
            val doc = zip.getInputStream(container).use { parseXml(it) } ?: return null
            val nodes = doc.getElementsByTagName("*")
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as? Element ?: continue
                if (localTagName(el) == "rootfile") {
                    val fullPath = el.getAttribute("full-path")
                    if (fullPath.isNotBlank()) return fullPath
                }
            }
            return null
        }

        private fun parseXml(stream: InputStream): org.w3c.dom.Document? = runCatching {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                try {
                    setFeature("http://apache.org/xml/features/disallow-doctype-decl", false)
                    setFeature("http://xml.org/sax/features/external-general-entities", false)
                    setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                } catch (_: Exception) {
                    // Ignore unsupported parser features on Android
                }
            }
            factory.newDocumentBuilder().parse(stream)
        }.getOrNull()

        private fun localTagName(el: Element): String =
            el.tagName.substringAfter(':').lowercase()

        private fun parentDir(path: String): String {
            val idx = path.lastIndexOf('/')
            return if (idx >= 0) path.substring(0, idx) else ""
        }

        internal fun resolveRelativePath(baseDir: String, src: String): String {
            val decoded = runCatching { URLDecoder.decode(src, "UTF-8") }.getOrDefault(src)
            val combined = if (baseDir.isBlank() || decoded.startsWith("/")) {
                decoded.trimStart('/')
            } else {
                "$baseDir/$decoded"
            }
            val segments = mutableListOf<String>()
            for (seg in combined.split('/')) {
                when (seg) {
                    "", "." -> Unit
                    ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
                    else -> segments.add(seg)
                }
            }
            return segments.joinToString("/")
        }

        internal fun normalizeLookupPath(path: String): String =
            runCatching { URLDecoder.decode(path, "UTF-8") }
                .getOrDefault(path)
                .trimStart('/')
                .substringBefore('#')

        /**
         * Parses SMIL 3.0 clock values (`12.345s`, `450ms`, `2.5min`, `1h`, `HH:MM:SS.mmm`, `MM:SS.mmm`).
         */
        internal fun parseSmilClockMs(raw: String?): Long {
            val s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return 0L
            return when {
                s.endsWith("ms", ignoreCase = true) -> {
                    (s.dropLast(2).trim().toDoubleOrNull() ?: 0.0).toLong().coerceAtLeast(0L)
                }
                s.endsWith("s", ignoreCase = true) -> {
                    ((s.dropLast(1).trim().toDoubleOrNull() ?: 0.0) * 1_000.0).toLong().coerceAtLeast(0L)
                }
                s.endsWith("min", ignoreCase = true) -> {
                    ((s.dropLast(3).trim().toDoubleOrNull() ?: 0.0) * 60_000.0).toLong().coerceAtLeast(0L)
                }
                s.endsWith("h", ignoreCase = true) -> {
                    ((s.dropLast(1).trim().toDoubleOrNull() ?: 0.0) * 3_600_000.0).toLong().coerceAtLeast(0L)
                }
                s.contains(':') -> {
                    val parts = s.split(':').map { it.trim().toDoubleOrNull() ?: 0.0 }
                    val seconds = when (parts.size) {
                        3 -> parts[0] * 3600.0 + parts[1] * 60.0 + parts[2]
                        2 -> parts[0] * 60.0 + parts[1]
                        else -> parts.firstOrNull() ?: 0.0
                    }
                    (seconds * 1_000.0).toLong().coerceAtLeast(0L)
                }
                else -> {
                    ((s.toDoubleOrNull() ?: 0.0) * 1_000.0).toLong().coerceAtLeast(0L)
                }
            }
        }
    }
}
