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
                val zipIndex = buildZipEntryIndex(zip)
                val opfPath = findOpfPath(zip, zipIndex)
                    ?: run {
                        log("No OPF path found in ${epubFile.name}")
                        return SmilTimelineIndex(epubFile.absolutePath, emptyList(), emptyList(), 0L)
                    }
                val opfEntry = findZipEntry(zip, zipIndex, opfPath)
                    ?: run {
                        log("OPF entry missing ($opfPath) in ${epubFile.name}")
                        return SmilTimelineIndex(epubFile.absolutePath, emptyList(), emptyList(), 0L)
                    }
                val opfBaseDir = parentDir(opfEntry.name)

                val opfDoc = zip.getInputStream(opfEntry).use { parseXml(it) }
                    ?: run {
                        log("Failed to parse OPF XML ($opfPath) in ${epubFile.name}")
                        return SmilTimelineIndex(epubFile.absolutePath, emptyList(), emptyList(), 0L)
                    }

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

                // Collect SMIL files in spine order first; fallback to any SMIL manifest items or .smil ZIP entries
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
                    zipIndex.allEntries
                        .filter { it.name.endsWith(".smil", ignoreCase = true) }
                        .sortedBy { it.name }
                        .forEach { orderedSmilEntries.add(it.name to it.name.substringAfterLast('/')) }
                }

                if (orderedSmilEntries.isEmpty()) {
                    log("No SMIL overlays in ${epubFile.name} (opf=$opfPath, manifest=${manifestById.size})")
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
                val trackOrder = LinkedHashMap<String, String>() // canonical zip entry name -> label
                val trackMaxEndMs = mutableMapOf<String, Long>()
                var missingAudioCount = 0
                var firstMissingAudio: String? = null

                for ((smilPath, label) in orderedSmilEntries) {
                    val smilEntry = findZipEntry(zip, zipIndex, smilPath) ?: continue
                    val smilBaseDir = parentDir(smilEntry.name)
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
                                    val beginRaw = child.getAttribute("clipBegin").ifBlank { child.getAttribute("clip-begin") }
                                    val endRaw = child.getAttribute("clipEnd").ifBlank { child.getAttribute("clip-end") }
                                    clipBeginMs = parseSmilClockMs(beginRaw)
                                    clipEndMs = parseSmilClockMs(endRaw)
                                }
                            }
                        }

                        if (textSrc.isNullOrBlank() || audioSrc.isNullOrBlank()) continue
                        val rawHref = textSrc.substringBefore('#')
                        val fragment = textSrc.substringAfter('#', "")

                        val resolvedTextHref = resolveRelativePath(smilBaseDir, rawHref)
                        val rawAudioPart = audioSrc.substringBefore('#')
                        val resolvedAudioPath = resolveRelativePath(smilBaseDir, rawAudioPart)
                        val rawUnencodedAudioPath = resolveRelativePath(smilBaseDir, rawAudioPart, decodePercent = false)
                        val audioZipEntry = findZipEntry(zip, zipIndex, resolvedAudioPath)
                            ?: findZipEntry(zip, zipIndex, rawUnencodedAudioPath)
                            ?: findZipEntryByBasename(zipIndex, resolvedAudioPath.substringAfterLast('/'))
                        if (audioZipEntry == null) {
                            missingAudioCount++
                            if (firstMissingAudio == null) firstMissingAudio = resolvedAudioPath
                            continue
                        }
                        val canonicalAudioPath = audioZipEntry.name

                        trackOrder.putIfAbsent(canonicalAudioPath, label)
                        val effectiveEnd = maxOf(clipEndMs, clipBeginMs)
                        val prevMax = trackMaxEndMs[canonicalAudioPath] ?: 0L
                        if (effectiveEnd > prevMax) {
                            trackMaxEndMs[canonicalAudioPath] = effectiveEnd
                        }

                        rawPars.add(
                            RawPar(
                                textHref = resolvedTextHref,
                                fragmentId = fragment,
                                audioEntryPath = canonicalAudioPath,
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

                log(
                    "Parsed ${epubFile.name}: smilFiles=${orderedSmilEntries.size}, " +
                        "tracks=${tracks.size}, spans=${spans.size}, totalMs=$cumulativeMs" +
                        if (missingAudioCount > 0) ", missingAudio=$missingAudioCount (e.g. $firstMissingAudio)" else ""
                )

                return SmilTimelineIndex(
                    archivePath = epubFile.absolutePath,
                    tracks = tracks,
                    allSpans = spans,
                    totalDurationMs = cumulativeMs
                )
            }
        }

        private class ZipEntryIndex(
            val allEntries: List<java.util.zip.ZipEntry>,
            val byNormalizedLower: Map<String, java.util.zip.ZipEntry>,
            val byDecodedLower: Map<String, java.util.zip.ZipEntry>,
            val byBasenameLower: Map<String, List<java.util.zip.ZipEntry>>
        )

        private fun buildZipEntryIndex(zip: ZipFile): ZipEntryIndex {
            val all = mutableListOf<java.util.zip.ZipEntry>()
            val byNorm = HashMap<String, java.util.zip.ZipEntry>()
            val byDec = HashMap<String, java.util.zip.ZipEntry>()
            val byBase = HashMap<String, MutableList<java.util.zip.ZipEntry>>()
            val enum = zip.entries()
            while (enum.hasMoreElements()) {
                val e = enum.nextElement()
                if (e.isDirectory) continue
                all.add(e)
                val norm = e.name.replace('\\', '/').removePrefix("./").trimStart('/')
                byNorm[norm.lowercase()] = e
                val dec = decodeUriPath(norm)
                byDec[dec.lowercase()] = e
                val base = dec.substringAfterLast('/').lowercase()
                byBase.getOrPut(base) { mutableListOf() }.add(e)
            }
            return ZipEntryIndex(all, byNorm, byDec, byBase)
        }

        private fun findZipEntry(
            zip: ZipFile,
            index: ZipEntryIndex,
            candidatePath: String
        ): java.util.zip.ZipEntry? {
            if (candidatePath.isBlank()) return null
            val clean = candidatePath.replace('\\', '/').removePrefix("./").trimStart('/')
            zip.getEntry(clean)?.let { return it }
            zip.getEntry(candidatePath)?.let { return it }
            index.byNormalizedLower[clean.lowercase()]?.let { return it }
            val decoded = decodeUriPath(clean)
            zip.getEntry(decoded)?.let { return it }
            index.byDecodedLower[decoded.lowercase()]?.let { return it }
            return null
        }

        private fun findZipEntryByBasename(
            index: ZipEntryIndex,
            basename: String
        ): java.util.zip.ZipEntry? {
            if (basename.isBlank()) return null
            val matches = index.byBasenameLower[decodeUriPath(basename).lowercase()] ?: return null
            return if (matches.size == 1) matches.first() else null
        }

        private fun log(message: String) {
            runCatching { com.owlsoda.pageportal.util.LogManager.log("SmilIndex", message) }
        }

        private fun findOpfPath(zip: ZipFile, index: ZipEntryIndex): String? {
            val container = findZipEntry(zip, index, "META-INF/container.xml") ?: return null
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

        /**
         * Decodes `%XX` URI percent-escapes WITHOUT turning literal `+` characters into spaces
         * (unlike `URLDecoder.decode`, which breaks filenames containing `+`).
         */
        internal fun decodeUriPath(path: String): String {
            if (!path.contains('%')) return path
            return runCatching {
                URLDecoder.decode(path.replace("+", "%2B"), "UTF-8")
            }.getOrDefault(path)
        }

        internal fun resolveRelativePath(
            baseDir: String,
            src: String,
            decodePercent: Boolean = true
        ): String {
            val decoded = if (decodePercent) decodeUriPath(src) else src
            val cleanBase = baseDir.replace('\\', '/')
            val cleanSrc = decoded.replace('\\', '/')
            val combined = if (cleanBase.isBlank() || cleanSrc.startsWith("/")) {
                cleanSrc.trimStart('/')
            } else {
                "$cleanBase/$cleanSrc"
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
            decodeUriPath(path)
                .replace('\\', '/')
                .removePrefix("./")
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
