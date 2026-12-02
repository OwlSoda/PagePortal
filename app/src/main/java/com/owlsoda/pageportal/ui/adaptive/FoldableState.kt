package com.owlsoda.pageportal.ui.adaptive

import android.app.Activity
import android.graphics.Rect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.owlsoda.pageportal.ui.components.WindowSizeClass
import kotlinx.coroutines.flow.map

/**
 * Physical device posture derived from Jetpack WindowManager's [FoldingFeature].
 */
sealed interface FoldPosture {
    /** Standard phone/tablet or folded cover screen without an active separating fold. */
    data object Normal : FoldPosture

    /** Unfolded flat large inner display (e.g. Pixel Fold / Galaxy Z Fold unfolded). */
    data class FlatUnfolded(
        val hingeBoundsPx: Rect,
        val hingeWidthDp: Dp
    ) : FoldPosture

    /** Half-opened vertical hinge — ideal for two-page book spreads with crease-aware gutter. */
    data class BookPosture(
        val hingeBoundsPx: Rect,
        val hingeWidthDp: Dp
    ) : FoldPosture

    /** Half-opened horizontal hinge — ideal for hands-free ReadAloud (text top, controls bottom). */
    data class TabletopPosture(
        val hingeBoundsPx: Rect,
        val hingeHeightDp: Dp
    ) : FoldPosture
}

@Immutable
data class FoldableLayoutState(
    val widthSizeClass: WindowSizeClass = WindowSizeClass.COMPACT,
    val posture: FoldPosture = FoldPosture.Normal,
    val screenWidthDp: Int = 360,
    val screenHeightDp: Int = 800
) {
    /** Use a persistent side NavigationRail instead of a bottom bar on unfolded foldables & tablets. */
    val useNavigationRail: Boolean
        get() = widthSizeClass != WindowSizeClass.COMPACT

    /** Use side-by-side dual panes (e.g. library + detail or two-page reader spread). */
    val useTwoPaneLayout: Boolean
        get() = widthSizeClass == WindowSizeClass.EXPANDED ||
            posture is FoldPosture.BookPosture ||
            (posture is FoldPosture.FlatUnfolded && screenWidthDp >= 600)

    val isTabletop: Boolean
        get() = posture is FoldPosture.TabletopPosture

    val hingeGutterDp: Dp
        get() = when (posture) {
            is FoldPosture.BookPosture -> posture.hingeWidthDp
            is FoldPosture.FlatUnfolded -> posture.hingeWidthDp
            else -> 0.dp
        }
}

val LocalFoldableState = staticCompositionLocalOf { FoldableLayoutState() }

/**
 * Observes Jetpack WindowManager's [WindowInfoTracker] for real-time foldable hinge & posture updates.
 */
@Composable
fun rememberFoldableLayoutState(activity: Activity): FoldableLayoutState {
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current

    val foldingFeatureFlow = remember(activity) {
        WindowInfoTracker.getOrCreate(activity)
            .windowLayoutInfo(activity)
            .map { layoutInfo ->
                layoutInfo.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
            }
    }

    val foldingFeature by foldingFeatureFlow.collectAsState(initial = null)

    val widthClass = when {
        configuration.screenWidthDp < 600 -> WindowSizeClass.COMPACT
        configuration.screenWidthDp < 840 -> WindowSizeClass.MEDIUM
        else -> WindowSizeClass.EXPANDED
    }

    val posture = remember(foldingFeature, density) {
        deriveFoldPosture(foldingFeature, density.density)
    }

    return remember(widthClass, posture, configuration.screenWidthDp, configuration.screenHeightDp) {
        FoldableLayoutState(
            widthSizeClass = widthClass,
            posture = posture,
            screenWidthDp = configuration.screenWidthDp,
            screenHeightDp = configuration.screenHeightDp
        )
    }
}

internal fun deriveFoldPosture(feature: FoldingFeature?, density: Float): FoldPosture {
    if (feature == null) return FoldPosture.Normal
    val bounds = feature.bounds
    val safeDensity = density.coerceAtLeast(1f)
    val widthDp = (bounds.width() / safeDensity).dp
    val heightDp = (bounds.height() / safeDensity).dp

    return when {
        feature.state == FoldingFeature.State.HALF_OPENED &&
            feature.orientation == FoldingFeature.Orientation.VERTICAL -> {
            FoldPosture.BookPosture(bounds, widthDp)
        }
        feature.state == FoldingFeature.State.HALF_OPENED &&
            feature.orientation == FoldingFeature.Orientation.HORIZONTAL -> {
            FoldPosture.TabletopPosture(bounds, heightDp)
        }
        feature.state == FoldingFeature.State.FLAT -> {
            FoldPosture.FlatUnfolded(bounds, widthDp)
        }
        else -> FoldPosture.Normal
    }
}
