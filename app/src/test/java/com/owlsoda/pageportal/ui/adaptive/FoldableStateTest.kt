package com.owlsoda.pageportal.ui.adaptive

import android.graphics.Rect
import androidx.window.layout.FoldingFeature
import com.owlsoda.pageportal.ui.components.WindowSizeClass
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FoldableStateTest {

    @Test
    fun `compact folded phone uses bottom bar and single pane`() {
        val state = FoldableLayoutState(
            widthSizeClass = WindowSizeClass.COMPACT,
            posture = FoldPosture.Normal,
            screenWidthDp = 390,
            screenHeightDp = 844
        )
        assertFalse(state.useNavigationRail)
        assertFalse(state.useTwoPaneLayout)
        assertFalse(state.isTabletop)
    }

    @Test
    fun `vertical half-opened fold maps to BookPosture with two-pane spread and hinge gutter`() {
        val feature = mockk<FoldingFeature>()
        every { feature.state } returns FoldingFeature.State.HALF_OPENED
        every { feature.orientation } returns FoldingFeature.Orientation.VERTICAL
        every { feature.bounds } returns Rect(1080, 0, 1110, 2200)

        val posture = deriveFoldPosture(feature, density = 3.0f)
        assertTrue(posture is FoldPosture.BookPosture)
        assertEquals(10f, (posture as FoldPosture.BookPosture).hingeWidthDp.value, 0.1f)

        val layout = FoldableLayoutState(
            widthSizeClass = WindowSizeClass.MEDIUM,
            posture = posture,
            screenWidthDp = 730,
            screenHeightDp = 730
        )
        assertTrue(layout.useNavigationRail)
        assertTrue(layout.useTwoPaneLayout)
        assertEquals(10f, layout.hingeGutterDp.value, 0.1f)
    }

    @Test
    fun `horizontal half-opened fold maps to TabletopPosture`() {
        val feature = mockk<FoldingFeature>()
        every { feature.state } returns FoldingFeature.State.HALF_OPENED
        every { feature.orientation } returns FoldingFeature.Orientation.HORIZONTAL
        every { feature.bounds } returns Rect(0, 900, 1800, 924)

        val posture = deriveFoldPosture(feature, density = 2.0f)
        assertTrue(posture is FoldPosture.TabletopPosture)
        assertEquals(12f, (posture as FoldPosture.TabletopPosture).hingeHeightDp.value, 0.1f)

        val layout = FoldableLayoutState(
            widthSizeClass = WindowSizeClass.EXPANDED,
            posture = posture,
            screenWidthDp = 900,
            screenHeightDp = 700
        )
        assertTrue(layout.isTabletop)
        assertTrue(layout.useNavigationRail)
    }

    @Test
    fun `unfolded flat inner display enables navigation rail and two-pane layout`() {
        val feature = mockk<FoldingFeature>()
        every { feature.state } returns FoldingFeature.State.FLAT
        every { feature.orientation } returns FoldingFeature.Orientation.VERTICAL
        every { feature.bounds } returns Rect(900, 0, 900, 2200)

        val posture = deriveFoldPosture(feature, density = 2.5f)
        assertTrue(posture is FoldPosture.FlatUnfolded)

        val layout = FoldableLayoutState(
            widthSizeClass = WindowSizeClass.MEDIUM,
            posture = posture,
            screenWidthDp = 720,
            screenHeightDp = 880
        )
        assertTrue(layout.useNavigationRail)
        assertTrue(layout.useTwoPaneLayout)
    }
}
