package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.R
import com.example.data.CaptureSource
import com.example.data.PaperCapture
import com.example.data.PaperStatus
import com.example.data.SolvedQuestion
import com.example.data.UiState
import com.example.presentation.AdaptivePresentationEngine
import com.example.presentation.PresentationContext
import com.example.presentation.PresentationElementKind
import com.example.presentation.PresentationPlan
import com.example.presentation.PresentationSectionRole
import com.example.presentation.PresentationVerificationSummary
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.pipeline.PipelineMetadataSerializer
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.BlockDirection
import com.example.ui.solution.ParsedSolution
import com.example.ui.solution.SolutionBlock
import com.example.ui.solution.SolutionBlockRegistry
import com.example.ui.solution.renderers.SafeMathText
import com.example.ui.solution.renderers.rememberDefaultSolutionBlockRegistry
import com.example.ui.theme.ArabicFontFamily
import com.example.ui.theme.BodyFontFamily
import com.example.ui.theme.containsArabic
import com.example.viewmodel.SmartPaperViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

private val DEFAULT_QUESTION_PARSER: (SolvedQuestion) -> ParsedSolution = { question ->
    AdaptiveSolutionParser.parse(
        blocksJson = question.blocksJson,
        steps = question.steps,
        finalAnswer = question.finalAnswer,
        questionText = question.questionText,
        questionType = question.questionType,
    )
}

@Composable
fun ResultsScreen(
    viewModel: SmartPaperViewModel,
    modifier: Modifier = Modifier,
) {
    val papersState by viewModel.papersState.collectAsStateWithLifecycle()
    val selectedPaperId by viewModel.selectedPaperId.collectAsStateWithLifecycle()
    val localFallbacks by viewModel.localSolvedFallbacks.collectAsStateWithLifecycle()
    val pendingCloudCount by viewModel.pendingCloudUploadCount.collectAsStateWithLifecycle()
    val isAutoSyncing by viewModel.isAutoSyncingCloud.collectAsStateWithLifecycle()

    val papers = (papersState as? UiState.Success)?.data.orEmpty()
    val remoteSelected = papers.firstOrNull { it.id == selectedPaperId } ?: papers.firstOrNull()
    val selectedPaper = remoteSelected?.let { localFallbacks[it.id] ?: it }
        ?: selectedPaperId?.let { localFallbacks[it] }
        ?: localFallbacks.values.firstOrNull()

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Solution Results",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Start,
                modifier = Modifier.fillMaxWidth()
            )
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
            )
        }

        if (isAutoSyncing || pendingCloudCount > 0) {
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("auto_cloud_sync_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isAutoSyncing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                    Text(
                        text = if (isAutoSyncing) {
                            "Auto-uploading $pendingCloudCount solved paper(s) to cloud…"
                        } else {
                            "$pendingCloudCount solved paper(s) queued — will auto-upload when online."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }
        }

        when (papersState) {
            is UiState.Loading -> {
                if (selectedPaper != null) {
                    PaperSolutionDetailContent(
                        paper = selectedPaper,
                        onRetry = { viewModel.retryPaper(selectedPaper) },
                        onCopied = { viewModel.emitMessage("Solution copied to clipboard.") },
                        presentationContextProvider = { index, question, parsed ->
                            viewModel.getPresentationContext(selectedPaper.id, index, question, parsed)
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
            }
            is UiState.Error -> {
                if (selectedPaper != null) {
                    ErrorCard(message = (papersState as UiState.Error).message)
                    PaperSolutionDetailContent(
                        paper = selectedPaper,
                        onRetry = { viewModel.retryPaper(selectedPaper) },
                        onCopied = { viewModel.emitMessage("Solution copied to clipboard.") },
                        presentationContextProvider = { index, question, parsed ->
                            viewModel.getPresentationContext(selectedPaper.id, index, question, parsed)
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    ErrorCard(message = (papersState as UiState.Error).message)
                }
            }
            is UiState.Success -> {
                if (selectedPaper == null) {
                    EmptyResultsPlaceholder()
                } else {
                    PaperSolutionDetailContent(
                        paper = selectedPaper,
                        onRetry = { viewModel.retryPaper(selectedPaper) },
                        onCopied = { viewModel.emitMessage("Solution copied to clipboard.") },
                        presentationContextProvider = { index, question, parsed ->
                            viewModel.getPresentationContext(selectedPaper.id, index, question, parsed)
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PaperSolutionDetailContent(
    paper: PaperCapture,
    onRetry: () -> Unit,
    onCopied: () -> Unit,
    modifier: Modifier = Modifier,
    parseDispatcher: CoroutineDispatcher = Dispatchers.Default,
    questionParser: (SolvedQuestion) -> ParsedSolution = DEFAULT_QUESTION_PARSER,
    onParsedSolutionsReady: ((Map<Int, ParsedSolution>) -> Unit)? = null,
    presentationEngine: AdaptivePresentationEngine = remember { AdaptivePresentationEngine() },
    presentationContextProvider: ((Int, SolvedQuestion, ParsedSolution) -> PresentationContext)? = null,
) {
    val clipboardManager = LocalClipboardManager.current
    val status = PaperStatus.fromRaw(paper.status)
    val localFileExists = remember(paper.localImagePath) {
        !paper.localImagePath.isNullOrBlank() && File(paper.localImagePath).exists()
    }
    val dateFormatter = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }

    // Classic UI is always the default primary view; Intelligent UI is opt-in only.
    var useIntelligentUi by rememberSaveable(paper.id) { mutableStateOf(false) }

    // Parse all questions once off the main thread and reuse the exact same ParsedSolution instances across views.
    val parsedSolutions by produceState<Map<Int, ParsedSolution>>(
        initialValue = emptyMap(),
        key1 = paper.id,
        key2 = paper.questions,
    ) {
        val computed = if (paper.questions.isEmpty()) {
            emptyMap()
        } else {
            withContext(parseDispatcher) {
                paper.questions.mapIndexed { index, question ->
                    index to questionParser(question)
                }.toMap()
            }
        }
        value = computed
        onParsedSolutionsReady?.invoke(computed)
    }

    // Build optional Phase 8 adaptive presentation plans off the main thread from the SAME ParsedSolution objects.
    // Zero Gemini calls, zero regeneration, zero mutation of original solution content.
    val presentationPlans by produceState<Map<Int, PresentationPlan>>(
        initialValue = emptyMap(),
        key1 = parsedSolutions,
        key2 = presentationContextProvider,
    ) {
        value = if (parsedSolutions.isEmpty()) {
            emptyMap()
        } else {
            withContext(parseDispatcher) {
                paper.questions.mapIndexedNotNull { index, question ->
                    val parsed = parsedSolutions[index] ?: return@mapIndexedNotNull null
                    val ctx = presentationContextProvider?.invoke(index, question, parsed)
                        ?: PresentationContext(question = question, parsedSolution = parsed, questionIndex = index)
                    index to presentationEngine.present(ctx)
                }.toMap()
            }
        }
    }

    val blockRegistry = rememberDefaultSolutionBlockRegistry { _, text ->
        clipboardManager.setText(AnnotatedString(text))
        onCopied()
    }

    LazyColumn(
        modifier = modifier.testTag("results_lazy_column"),
        contentPadding = PaddingValues(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "header_${paper.id}") {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(20.dp),
                tonalElevation = 1.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val titleIsArabic = containsArabic(paper.title)
                            CompositionLocalProvider(
                                LocalLayoutDirection provides if (titleIsArabic) LayoutDirection.Rtl else LayoutDirection.Ltr
                            ) {
                                Text(
                                    text = paper.title,
                                    style = MaterialTheme.typography.titleLarge.copy(
                                        fontFamily = if (titleIsArabic) ArabicFontFamily else MaterialTheme.typography.titleLarge.fontFamily
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                StatusChip(status = status)
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(50)
                                ) {
                                    Text(
                                        text = paper.subject,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                        if (status == PaperStatus.SOLVED && paper.questions.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    clipboardManager.setText(
                                        AnnotatedString(formatPaperAsText(paper, parsedSolutions))
                                    )
                                    onCopied()
                                },
                                modifier = Modifier.testTag("copy_solution_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentCopy,
                                    contentDescription = stringResource(R.string.results_copy)
                                )
                            }
                        }
                    }

                    if (localFileExists) {
                        AsyncImage(
                            model = File(paper.localImagePath!!),
                            contentDescription = "Captured paper image",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(160.dp)
                                .clip(RoundedCornerShape(14.dp))
                        )
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Devices,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = paper.deviceLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Fingerprint,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = paper.imageHash.take(8),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = CaptureSource.fromRaw(paper.source).label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        paper.createdAt?.toDate()?.let { date ->
                            Text(
                                text = dateFormatter.format(date),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (paper.questions.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (useIntelligentUi) "Adaptive Intelligent UI" else "Classic View",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (useIntelligentUi) {
                                OutlinedButton(
                                    onClick = { useIntelligentUi = false },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("view_mode_toggle_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DocumentScanner,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("Classic View")
                                }
                            } else {
                                FilledTonalButton(
                                    onClick = { useIntelligentUi = true },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("view_mode_toggle_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.AutoAwesome,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("View in Intelligent UI")
                                }
                            }
                        }
                    }
                }
            }
        }

        if (status == PaperStatus.SOLVING) {
            item(key = "solving_banner") {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(26.dp),
                            strokeWidth = 2.5.dp
                        )
                        Column {
                            Text(
                                text = "Solving questions with Gemini…",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = "Solutions will appear here automatically and sync across your session.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                            )
                        }
                    }
                }
            }
        } else if (status == PaperStatus.FAILED) {
            item(key = "error_banner") {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = "AI Solving Error",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        Text(
                            text = paper.errorMessage ?: "Network or AI error interrupted solving.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        if (localFileExists) {
                            Button(
                                onClick = onRetry,
                                modifier = Modifier.testTag("retry_solve_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.results_retry))
                            }
                        } else {
                            Text(
                                text = "Retry is available on ${paper.deviceLabel} where the original image is stored.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.8f)
                            )
                        }
                    }
                }
            }
        }

        itemsIndexed(
            items = paper.questions,
            key = { idx, q -> "${paper.id}_q_${idx}_${q.number}" }
        ) { index, question ->
            val parsedSolution = parsedSolutions[index]
            val defaultExpanded = QuestionPresentationRules.defaultExpanded(index, question, parsedSolution)
            if (useIntelligentUi) {
                IntelligentQuestionSolutionCard(
                    index = index,
                    question = question,
                    parsedSolution = parsedSolution,
                    presentationPlan = presentationPlans[index],
                    registry = blockRegistry,
                    initiallyExpanded = defaultExpanded,
                    onCopyAnswer = { answerText ->
                        clipboardManager.setText(AnnotatedString(answerText))
                        onCopied()
                    },
                )
            } else {
                QuestionSolutionCard(
                    index = index,
                    question = question,
                    parsedSolution = parsedSolution,
                    presentationPlan = presentationPlans[index],
                    registry = blockRegistry,
                    initiallyExpanded = defaultExpanded,
                )
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun rememberVerificationSummary(
    question: SolvedQuestion,
    presentationPlan: PresentationPlan?,
): PresentationVerificationSummary? {
    val persistedSummary = remember(
        question.verificationStatus,
        question.verificationSummaryJson,
        question.correctionSummaryJson,
        question.visualUncertaintyLevel,
    ) {
        PipelineMetadataSerializer.decodePersistedVerificationSummary(question)
    }
    return presentationPlan?.verificationSummary ?: persistedSummary
}

@Composable
private fun QuestionVerificationBanner(
    summary: PresentationVerificationSummary,
    testTag: String,
) {
    val badgeColor = when (summary.overallStatus) {
        ConsolidatedVerificationStatus.VERIFIED -> MaterialTheme.colorScheme.secondaryContainer
        ConsolidatedVerificationStatus.INVALID -> MaterialTheme.colorScheme.errorContainer
        ConsolidatedVerificationStatus.INSUFFICIENT_DATA -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val badgeTextColor = when (summary.overallStatus) {
        ConsolidatedVerificationStatus.VERIFIED -> MaterialTheme.colorScheme.onSecondaryContainer
        ConsolidatedVerificationStatus.INVALID -> MaterialTheme.colorScheme.onErrorContainer
        ConsolidatedVerificationStatus.INSUFFICIENT_DATA -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val statusIcon = when (summary.overallStatus) {
        ConsolidatedVerificationStatus.VERIFIED -> Icons.Rounded.CheckCircle
        ConsolidatedVerificationStatus.INVALID -> Icons.Rounded.ErrorOutline
        ConsolidatedVerificationStatus.INSUFFICIENT_DATA -> Icons.Rounded.WarningAmber
        else -> Icons.Rounded.Info
    }
    val findingsToShow = remember(summary.invalidFindings) {
        summary.invalidFindings.take(3)
    }
    Surface(
        color = badgeColor,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = statusIcon,
                    contentDescription = null,
                    tint = badgeTextColor,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Verification: ${summary.statusLabel}",
                    style = MaterialTheme.typography.labelMedium,
                    color = badgeTextColor,
                )
            }
            if (summary.hasSevereVisualUncertainty) {
                Text(
                    text = "Visual uncertainty detected — image accuracy is not independently verified.",
                    style = MaterialTheme.typography.bodySmall,
                    color = badgeTextColor,
                )
            }
            if (summary.missingDataFindings.isNotEmpty()) {
                Text(
                    text = summary.missingDataFindings.first(),
                    style = MaterialTheme.typography.bodySmall,
                    color = badgeTextColor,
                )
            }
            findingsToShow.forEach { finding ->
                Text(
                    text = finding,
                    style = MaterialTheme.typography.bodySmall,
                    color = badgeTextColor,
                )
            }
            val showExplanation = summary.statusExplanation.isNotBlank() &&
                !summary.statusExplanation.equals("Restored from saved verification metadata.", ignoreCase = true) &&
                findingsToShow.none { it.equals(summary.statusExplanation, ignoreCase = true) } &&
                (
                    summary.overallStatus == ConsolidatedVerificationStatus.PARTIALLY_VERIFIED ||
                        summary.overallStatus == ConsolidatedVerificationStatus.UNVERIFIED ||
                        (summary.invalidFindings.isEmpty() && summary.missingDataFindings.isEmpty())
                    )
            if (showExplanation) {
                Text(
                    text = summary.statusExplanation,
                    style = MaterialTheme.typography.bodySmall,
                    color = badgeTextColor.copy(alpha = 0.88f),
                )
            }
            if (summary.compactSchemaFallbackUsed) {
                Text(
                    text = "Compact schema fallback used — structured blocks and visual extraction metadata were omitted.",
                    style = MaterialTheme.typography.bodySmall,
                    color = badgeTextColor,
                )
            }
        }
    }
}

@Composable
private fun QuestionSolutionCard(
    index: Int,
    question: SolvedQuestion,
    parsedSolution: ParsedSolution?,
    presentationPlan: PresentationPlan? = null,
    registry: SolutionBlockRegistry = rememberDefaultSolutionBlockRegistry(),
    initiallyExpanded: Boolean,
) {
    val verificationSummary = rememberVerificationSummary(question, presentationPlan)
    val category = remember(question, parsedSolution) {
        QuestionPresentationRules.classify(question, parsedSolution)
    }
    var expanded by remember(question.number, category) { mutableStateOf(initiallyExpanded) }
    val displayFinalAnswer = remember(question, parsedSolution) {
        QuestionPresentationRules.formatFinalAnswer(question, parsedSolution)
    }
    val visualBlocks = remember(parsedSolution) {
        parsedSolution?.blocks?.filter {
            it is SolutionBlock.Table ||
                it is SolutionBlock.Gantt ||
                it is SolutionBlock.Chart ||
                it is SolutionBlock.Mcq
        }.orEmpty()
    }
    val isRtl = remember(question.questionText, displayFinalAnswer) {
        containsArabic(question.questionText) || containsArabic(displayFinalAnswer)
    }
    val textFamily = if (isRtl) ArabicFontFamily else BodyFontFamily
    val displaySteps = remember(question.steps, parsedSolution) {
        val cleanSteps = question.steps.filter {
            it.isNotBlank() && !AdaptiveSolutionParser.isLikelyRawJson(it)
        }
        if (cleanSteps.isNotEmpty()) {
            cleanSteps
        } else {
            parsedSolution?.let { AdaptiveSolutionParser.toReadableSteps(it.blocks) }.orEmpty()
        }
    }

    CompositionLocalProvider(
        LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(18.dp),
            tonalElevation = 1.dp,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("classic_question_card_$index")
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = question.number,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { expanded = !expanded }
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                            .testTag("classic_expand_toggle_$index")
                    ) {
                        Text(
                            text = QuestionPresentationRules.toggleLabel(
                                expanded = expanded,
                                category = category,
                                stepCount = displaySteps.size,
                                isRtl = isRtl,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Icon(
                            imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                SafeMathText(
                    text = question.questionText,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontFamily = textFamily,
                        fontWeight = FontWeight.Medium
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    direction = if (isRtl) BlockDirection.RTL else BlockDirection.LTR,
                )

                // Highlighted Final Answer block with crisp full-height start bar
                val classicAccentColor = MaterialTheme.colorScheme.secondary
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f))
                        .padding(12.dp)
                        .drawBehind {
                            val barWidthPx = 4.dp.toPx()
                            val radiusPx = 2.dp.toPx()
                            val x = if (layoutDirection == LayoutDirection.Rtl) size.width - barWidthPx else 0f
                            drawRoundRect(
                                color = classicAccentColor,
                                topLeft = Offset(x, 0f),
                                size = Size(barWidthPx, size.height),
                                cornerRadius = CornerRadius(radiusPx, radiusPx),
                            )
                        }
                        .padding(start = 14.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = if (isRtl) "الإجابة النهائية" else "FINAL ANSWER",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                        )
                        SafeMathText(
                            text = displayFinalAnswer,
                            style = MaterialTheme.typography.titleMedium.copy(fontFamily = textFamily),
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            direction = if (containsArabic(displayFinalAnswer)) BlockDirection.RTL else BlockDirection.LTR,
                            codeColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }

                verificationSummary?.let { ver ->
                    QuestionVerificationBanner(
                        summary = ver,
                        testTag = "classic_verification_banner_$index",
                    )
                }

                AnimatedVisibility(visible = expanded && (displaySteps.isNotEmpty() || visualBlocks.isNotEmpty())) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(top = 4.dp)
                    ) {
                        if (displaySteps.isNotEmpty()) {
                            Text(
                                text = if (isRtl) "الخطوات" else "STEP-BY-STEP DERIVATION",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            displaySteps.forEachIndexed { idx, step ->
                                val stepIsRtl = containsArabic(step)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Text(
                                            text = "${idx + 1}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                        )
                                    }
                                    SafeMathText(
                                        text = step,
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontFamily = if (stepIsRtl) ArabicFontFamily else BodyFontFamily
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        direction = if (stepIsRtl) BlockDirection.RTL else BlockDirection.LTR,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                        if (visualBlocks.isNotEmpty()) {
                            visualBlocks.forEach { block ->
                                registry.RenderBlock(block)
                            }
                        }
                    }
                }

                if (question.confidenceNote.isNotBlank()) {
                    SafeMathText(
                        text = question.confidenceNote,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = textFamily),
                        color = MaterialTheme.colorScheme.tertiary,
                        direction = if (containsArabic(question.confidenceNote)) BlockDirection.RTL else BlockDirection.LTR,
                    )
                }
            }
        }
    }
}

@Composable
private fun IntelligentQuestionSolutionCard(
    index: Int,
    question: SolvedQuestion,
    parsedSolution: ParsedSolution?,
    presentationPlan: PresentationPlan? = null,
    registry: SolutionBlockRegistry,
    initiallyExpanded: Boolean,
    onCopyAnswer: (String) -> Unit,
) {
    val category = remember(question, parsedSolution) {
        QuestionPresentationRules.classify(question, parsedSolution)
    }
    var expanded by remember(question.number, category) { mutableStateOf(initiallyExpanded) }
    val displayFinalAnswer = remember(question, parsedSolution) {
        QuestionPresentationRules.formatFinalAnswer(question, parsedSolution)
    }
    val verificationSummary = rememberVerificationSummary(question, presentationPlan)
    val isRtl = remember(question.questionText, displayFinalAnswer) {
        containsArabic(question.questionText) || containsArabic(displayFinalAnswer)
    }
    val textFamily = if (isRtl) ArabicFontFamily else BodyFontFamily

    CompositionLocalProvider(
        LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(18.dp),
            tonalElevation = 2.dp,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("intelligent_question_card_$index")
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
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = question.number,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                        if (parsedSolution != null) {
                            Surface(
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                shape = RoundedCornerShape(50),
                                modifier = Modifier.testTag("intelligent_domain_badge_$index")
                            ) {
                                Text(
                                    text = if (isRtl) {
                                        parsedSolution.domain.arabicLabel
                                    } else {
                                        parsedSolution.domain.displayLabel
                                    },
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = textFamily),
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { expanded = !expanded }
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                            .testTag("intelligent_expand_toggle_$index")
                    ) {
                        Text(
                            text = QuestionPresentationRules.toggleLabel(
                                expanded = expanded,
                                category = category,
                                stepCount = question.steps.size,
                                isRtl = isRtl,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Icon(
                            imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                SafeMathText(
                    text = question.questionText,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontFamily = textFamily,
                        fontWeight = FontWeight.Medium
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    direction = if (isRtl) BlockDirection.RTL else BlockDirection.LTR,
                    selectable = true,
                )

                if (displayFinalAnswer.isNotBlank()) {
                    val intelligentAccentColor = MaterialTheme.colorScheme.secondary
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.78f))
                            .padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp)
                            .drawBehind {
                                val barWidthPx = 4.dp.toPx()
                                val radiusPx = 2.dp.toPx()
                                val x = if (layoutDirection == LayoutDirection.Rtl) size.width - barWidthPx else 0f
                                drawRoundRect(
                                    color = intelligentAccentColor,
                                    topLeft = Offset(x, 0f),
                                    size = Size(barWidthPx, size.height),
                                    cornerRadius = CornerRadius(radiusPx, radiusPx),
                                )
                            }
                            .padding(start = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = if (isRtl) "الإجابة النهائية" else "FINAL ANSWER",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                            )
                            SafeMathText(
                                text = displayFinalAnswer,
                                style = MaterialTheme.typography.titleMedium.copy(fontFamily = textFamily),
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                direction = if (containsArabic(displayFinalAnswer)) BlockDirection.RTL else BlockDirection.LTR,
                                codeColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                selectable = true,
                            )
                        }
                        IconButton(
                            onClick = { onCopyAnswer(displayFinalAnswer) },
                            modifier = Modifier.testTag("intelligent_copy_answer_$index")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = stringResource(R.string.results_copy),
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                verificationSummary?.let { ver ->
                    QuestionVerificationBanner(
                        summary = ver,
                        testTag = "presentation_verification_banner_$index",
                    )
                }

                AnimatedVisibility(visible = expanded) {
                    when {
                        parsedSolution == null -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp)
                                    .testTag("intelligent_parsing_indicator_$index"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                                Text(
                                    text = "Preparing structured solution…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        presentationPlan != null &&
                            !presentationPlan.usedFallbackToClassic &&
                            presentationPlan.integrityReport.isValid &&
                            parsedSolution.blocks.isNotEmpty() -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 2.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                // Organized domain-profile sections rendering exact original SolutionBlock references
                                presentationPlan.sections.forEach { section ->
                                    val sectionBlocks = section.elements.mapNotNull { it.sourceBlock }
                                    if (!section.isMetadataSection && sectionBlocks.isNotEmpty()) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("presentation_section_${index}_${section.role.key}"),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Text(
                                                text = if (isRtl && section.arabicTitle.isNotBlank()) section.arabicTitle else section.title,
                                                style = MaterialTheme.typography.labelMedium.copy(
                                                    fontFamily = textFamily,
                                                    fontWeight = FontWeight.SemiBold,
                                                ),
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                            sectionBlocks.forEach { block ->
                                                registry.RenderBlock(block)
                                            }
                                        }
                                    } else if (section.role == PresentationSectionRole.CORRECTION_HISTORY) {
                                        Surface(
                                            color = MaterialTheme.colorScheme.surfaceVariant,
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("presentation_correction_history_$index")
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(10.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Text(
                                                    text = section.title,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                                section.elements
                                                    .filter { it.kind == PresentationElementKind.CORRECTION_RECORD }
                                                    .forEach { rec ->
                                                        Text(
                                                            text = rec.exactText,
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                    }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        parsedSolution.blocks.isNotEmpty() -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 2.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (presentationPlan?.usedFallbackToClassic == true) {
                                    Text(
                                        text = "Reverted to original structured representation due to presentation integrity check.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.tertiary,
                                        modifier = Modifier.testTag("presentation_classic_fallback_notice_$index"),
                                    )
                                }
                                parsedSolution.blocks.forEach { block ->
                                    registry.RenderBlock(block)
                                }
                            }
                        }
                        question.steps.isNotEmpty() -> {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(top = 2.dp)
                            ) {
                                question.steps.forEachIndexed { idx, step ->
                                    if (!AdaptiveSolutionParser.isLikelyRawJson(step)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            verticalAlignment = Alignment.Top
                                        ) {
                                            Surface(
                                                color = MaterialTheme.colorScheme.surfaceVariant,
                                                shape = RoundedCornerShape(6.dp)
                                            ) {
                                                Text(
                                                    text = "${idx + 1}",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                                )
                                            }
                                            val stepIsRtl = containsArabic(step)
                                            SafeMathText(
                                                text = step,
                                                style = MaterialTheme.typography.bodyMedium.copy(
                                                    fontFamily = if (stepIsRtl) ArabicFontFamily else BodyFontFamily
                                                ),
                                                color = MaterialTheme.colorScheme.onSurface,
                                                direction = if (stepIsRtl) BlockDirection.RTL else BlockDirection.LTR,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (question.confidenceNote.isNotBlank()) {
                    SafeMathText(
                        text = question.confidenceNote,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = textFamily),
                        color = MaterialTheme.colorScheme.tertiary,
                        direction = if (containsArabic(question.confidenceNote)) BlockDirection.RTL else BlockDirection.LTR,
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyResultsPlaceholder() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_empty_history),
            contentDescription = "No solved paper illustration",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth(0.75f)
                .height(190.dp)
                .clip(RoundedCornerShape(20.dp))
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.results_empty_title),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.results_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
fun ErrorCard(message: String) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
        }
    }
}

private fun formatPaperAsText(
    paper: PaperCapture,
    parsedSolutions: Map<Int, ParsedSolution> = emptyMap(),
): String = buildString {
    appendLine(paper.title)
    appendLine("Subject: ${paper.subject}")
    appendLine()
    paper.questions.forEachIndexed { index, q ->
        val parsed = parsedSolutions[index]
        appendLine(
            AdaptiveSolutionParser.formatQuestionAsText(
                number = q.number,
                questionText = q.questionText,
                finalAnswer = q.finalAnswer,
                steps = q.steps,
                blocks = parsed?.blocks.orEmpty(),
                confidenceNote = q.confidenceNote,
            )
        )
        appendLine()
    }
}.trimEnd()
