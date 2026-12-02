package com.owlsoda.pageportal.ui.adaptive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Hinge-aware dual-pane layout driven by Jetpack WindowManager's [LocalFoldableState].
 *
 * - On unfolded foldables (`BookPosture`, `FlatUnfolded` >= 600dp) and expanded tablets:
 *   renders [listPane] and [detailPane] side-by-side separated by the physical hinge gutter
 *   (`foldableState.hingeGutterDp`) so neither pane is split across the display crease.
 * - On compact/folded screens: renders only [listPane] full-width.
 */
@Composable
fun FoldableTwoPaneContainer(
    modifier: Modifier = Modifier,
    listWeight: Float = 0.48f,
    detailWeight: Float = 0.52f,
    listPane: @Composable () -> Unit,
    detailPane: @Composable () -> Unit
) {
    val foldableState = LocalFoldableState.current
    if (!foldableState.useTwoPaneLayout) {
        Box(modifier = modifier.fillMaxSize()) {
            listPane()
        }
        return
    }

    val gutterDp = foldableState.hingeGutterDp.coerceAtLeast(1.dp)

    Row(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .weight(listWeight)
                .fillMaxHeight()
        ) {
            listPane()
        }

        if (gutterDp > 1.dp) {
            Spacer(
                modifier = Modifier
                    .width(gutterDp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            )
        } else {
            Spacer(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            )
        }

        Box(
            modifier = Modifier
                .weight(detailWeight)
                .fillMaxHeight()
        ) {
            detailPane()
        }
    }
}
