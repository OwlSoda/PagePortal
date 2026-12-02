package com.owlsoda.pageportal.features.alignment

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.owlsoda.pageportal.services.storyteller.v3.V3AlignmentChapterDto
import com.owlsoda.pageportal.services.storyteller.v3.V3AlignmentDecisionDto
import com.owlsoda.pageportal.services.storyteller.v3.V3AlignmentReportDto

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlignmentReportScreen(
    bookId: Long,
    onBack: () -> Unit,
    viewModel: AlignmentReportViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsState()

    LaunchedEffect(bookId) {
        viewModel.loadReport(bookId)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("CTC Alignment Report", style = MaterialTheme.typography.titleMedium)
                        if (state.bookTitle.isNotBlank()) {
                            Text(
                                text = state.bookTitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.loadReport(bookId) }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when {
                state.isLoading -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }
                state.error != null -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = state.error ?: "Unavailable",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(onClick = viewModel::restartAlignment) {
                            Text("Trigger Alignment on Server")
                        }
                    }
                }
                state.report != null -> {
                    val report = state.report!!
                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        state.statusMessage?.let { msg ->
                            item {
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = msg,
                                        modifier = Modifier.padding(12.dp),
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                            }
                        }

                        item {
                            AlignmentSummaryCard(
                                report = report,
                                isSubmitting = state.isSubmitting,
                                onRestartAlignment = viewModel::restartAlignment
                            )
                        }

                        if (report.warnings.isNotEmpty()) {
                            item {
                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                Icons.Default.Warning,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Alignment Warnings", style = MaterialTheme.typography.titleSmall)
                                        }
                                        report.warnings.forEach { w ->
                                            Text("• $w", style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }

                        item {
                            Text(
                                text = "Chapter Diagnostics (${report.chapters.size})",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }

                        items(report.chapters, key = { it.href.ifBlank { it.title ?: it.hashCode().toString() } }) { chapter ->
                            ChapterAlignmentCard(
                                chapter = chapter,
                                decision = state.decisionsByHref[chapter.href],
                                enabled = !state.isSubmitting,
                                onDecision = { dec ->
                                    viewModel.submitDecision(chapterHref = chapter.href, decision = dec)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlignmentSummaryCard(
    report: V3AlignmentReportDto,
    isSubmitting: Boolean,
    onRestartAlignment: () -> Unit
) {
    val grade = report.grade?.uppercase() ?: "—"
    val gradeColor = when (grade) {
        "A", "A+" -> Color(0xFF2E7D32)
        "B", "B+" -> Color(0xFF558B2F)
        "C" -> Color(0xFFF9A825)
        else -> MaterialTheme.colorScheme.error
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Surface(
                        shape = CircleShape,
                        color = gradeColor.copy(alpha = 0.16f),
                        modifier = Modifier.size(56.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = grade,
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                color = gradeColor
                            )
                        }
                    }
                    Column {
                        Text(
                            text = "Engine: ${report.engine ?: "Storyteller CTC"}",
                            style = MaterialTheme.typography.titleMedium
                        )
                        val coveragePct = ((report.coverage ?: report.overallScore ?: 0.0) * 100.0).toInt()
                        Text(
                            text = "$coveragePct% coverage • ${report.alignedChapters}/${report.totalChapters} chapters aligned",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            val progress = (report.coverage ?: report.overallScore ?: 0.0).toFloat().coerceIn(0f, 1f)
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())

            FilledTonalButton(
                onClick = onRestartAlignment,
                enabled = !isSubmitting,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Re-Run Alignment on Server")
            }
        }
    }
}

@Composable
private fun ChapterAlignmentCard(
    chapter: V3AlignmentChapterDto,
    decision: V3AlignmentDecisionDto?,
    enabled: Boolean,
    onDecision: (String) -> Unit
) {
    val coverage = (chapter.coverage ?: chapter.confidence ?: 0.0).toFloat().coerceIn(0f, 1f)
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = chapter.title?.ifBlank { null } ?: chapter.href.substringAfterLast('/'),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "${chapter.grade ?: "${(coverage * 100).toInt()}%"}",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            LinearProgressIndicator(progress = { coverage }, modifier = Modifier.fillMaxWidth())

            val wordsDetail = if (chapter.alignedWords != null && chapter.totalWords != null) {
                "${chapter.alignedWords}/${chapter.totalWords} words matched"
            } else {
                chapter.status ?: "Aligned"
            }
            Text(
                text = wordsDetail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            decision?.let { dec ->
                AssistChip(
                    onClick = {},
                    label = { Text("Override: ${dec.decision}") },
                    leadingIcon = { Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp)) }
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onDecision("ACCEPT") },
                    enabled = enabled,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Accept")
                }
                OutlinedButton(
                    onClick = { onDecision("SKIP") },
                    enabled = enabled,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Skip")
                }
                OutlinedButton(
                    onClick = { onDecision("REALIGN") },
                    enabled = enabled,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Re-align")
                }
            }
        }
    }
}
