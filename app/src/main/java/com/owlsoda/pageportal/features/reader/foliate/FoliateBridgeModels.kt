package com.owlsoda.pageportal.features.reader.foliate

import com.owlsoda.pageportal.features.reader.ReaderTheme
import com.owlsoda.pageportal.ui.adaptive.FoldPosture
import com.owlsoda.pageportal.ui.adaptive.FoldableLayoutState
import com.owlsoda.pageportal.ui.components.WindowSizeClass
import kotlinx.serialization.Serializable

/**
 * Visual style applied to the active SMIL spoken sentence/word span inside `foliate-js`.
 */
enum class ReadAloudHighlightStyle(val label: String) {
    HIGHLIGHT("Highlight"),
    UNDERLINE("Underline"),
    PILL("Pill"),
    DIM("Focus Dim");

    companion object {
        fun fromName(name: String?): ReadAloudHighlightStyle =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: HIGHLIGHT
    }
}

/**
 * Typography, theme, and foldable spread configuration serialized to `window.PagePortalReader.applyStyle(...)`.
 */
@Serializable
data class FoliateStyleConfig(
    val backgroundColor: String = "#F4ECD8",
    val textColor: String = "#5B4636",
    val fontFamily: String = "serif",
    val fontSizePercent: Int = 100,
    val lineHeight: Float = 1.5f,
    val marginPercent: Int = 6,
    val textAlign: String = "left",
    val flow: String = "paginated",
    val maxColumnCount: Int = 1,
    val hingeGapPx: Int = 0,
    val highlightStyle: String = ReadAloudHighlightStyle.HIGHLIGHT.name,
    val highlightColor: String = "#FFF176",
    val underlineColor: String = "#FF6D00"
) {
    companion object {
        fun fromPreferences(
            theme: ReaderTheme,
            fontFamily: String,
            fontSizeScale: Float,
            lineHeight: Float,
            marginLevel: Int,
            textAlign: String,
            isVerticalScroll: Boolean,
            highlightStyle: ReadAloudHighlightStyle,
            highlightColor: String,
            underlineColor: String,
            layoutMetrics: FoliateLayoutMetrics
        ): FoliateStyleConfig {
            val cssFont = when (fontFamily.lowercase()) {
                "sans", "sans-serif" -> "sans-serif"
                "mono", "monospace" -> "monospace"
                "georgia" -> "Georgia, serif"
                "opendyslexic" -> "OpenDyslexic, sans-serif"
                else -> "serif"
            }
            val marginPct = when (marginLevel.coerceIn(0, 3)) {
                0 -> 3
                1 -> 6
                2 -> 10
                else -> 14
            }
            val alignCss = when (textAlign.uppercase()) {
                "JUSTIFY" -> "justify"
                "CENTER" -> "center"
                else -> "left"
            }
            return FoliateStyleConfig(
                backgroundColor = theme.backgroundColor,
                textColor = theme.textColor,
                fontFamily = cssFont,
                fontSizePercent = (fontSizeScale * 100f).toInt().coerceIn(70, 240),
                lineHeight = lineHeight.coerceIn(1.1f, 2.4f),
                marginPercent = marginPct,
                textAlign = alignCss,
                flow = if (isVerticalScroll) "scrolled" else "paginated",
                maxColumnCount = layoutMetrics.maxColumnCount,
                hingeGapPx = layoutMetrics.hingeGapPx,
                highlightStyle = highlightStyle.name,
                highlightColor = highlightColor,
                underlineColor = underlineColor
            )
        }
    }
}

/**
 * Computed foldable column count and center hinge gutter (in physical pixels) for `foliate-js`.
 */
data class FoliateLayoutMetrics(
    val maxColumnCount: Int,
    val hingeGapPx: Int
)

/**
 * Derives `foliate-js` column spread and hinge gutter from Jetpack WindowManager's [FoldableLayoutState].
 *
 * - **BookPosture** (vertical half-open hinge) -> 2-page spread with explicit hinge gutter so text never crosses the crease.
 * - **FlatUnfolded** (>= 600dp wide) or **EXPANDED** tablet -> 2-page spread with hinge gutter if present.
 * - **TabletopPosture** (horizontal half-open hinge) -> 1-column viewport in the top half while controls sit below the hinge.
 * - **COMPACT** phone / folded cover display -> 1-column reading view.
 */
fun deriveFoliateLayout(
    foldableState: FoldableLayoutState,
    density: Float = 1f,
    forceSingleColumn: Boolean = false
): FoliateLayoutMetrics {
    if (forceSingleColumn || foldableState.isTabletop) {
        return FoliateLayoutMetrics(maxColumnCount = 1, hingeGapPx = 0)
    }
    val safeDensity = density.coerceAtLeast(1f)
    return when (val posture = foldableState.posture) {
        is FoldPosture.BookPosture -> {
            val rawHingePx = posture.hingeBoundsPx.width()
            val minGutterPx = (24f * safeDensity).toInt()
            FoliateLayoutMetrics(
                maxColumnCount = 2,
                hingeGapPx = maxOf(rawHingePx, minGutterPx)
            )
        }
        is FoldPosture.FlatUnfolded -> {
            if (foldableState.screenWidthDp >= 600) {
                val rawHingePx = posture.hingeBoundsPx.width()
                FoliateLayoutMetrics(
                    maxColumnCount = 2,
                    hingeGapPx = rawHingePx
                )
            } else {
                FoliateLayoutMetrics(maxColumnCount = 1, hingeGapPx = 0)
            }
        }
        is FoldPosture.TabletopPosture -> FoliateLayoutMetrics(maxColumnCount = 1, hingeGapPx = 0)
        FoldPosture.Normal -> {
            if (foldableState.widthSizeClass == WindowSizeClass.EXPANDED) {
                FoliateLayoutMetrics(maxColumnCount = 2, hingeGapPx = 0)
            } else {
                FoliateLayoutMetrics(maxColumnCount = 1, hingeGapPx = 0)
            }
        }
    }
}

@Serializable
data class FoliateTocItem(
    val label: String = "",
    val href: String = "",
    val depth: Int = 0
)

@Serializable
data class FoliateBookReadyEvent(
    val title: String = "",
    val sectionCount: Int = 0,
    val toc: List<FoliateTocItem> = emptyList()
)

@Serializable
data class FoliateRelocationEvent(
    val href: String = "",
    val cfi: String = "",
    val fraction: Double = 0.0,
    val sectionIndex: Int = 0,
    val totalSections: Int = 1,
    val chapterTitle: String = "",
    val isUserInitiated: Boolean = true
)

@Serializable
data class FoliateSpanTapEvent(
    val href: String = "",
    val fragmentId: String = "",
    val sectionIndex: Int = 0
)

@Serializable
data class FoliateSearchMatch(
    val cfi: String = "",
    val chapterTitle: String = "",
    val excerpt: String = ""
)

@Serializable
data class FoliateSelectionEvent(
    val text: String = "",
    val sectionIndex: Int = 0,
    val href: String = ""
)
