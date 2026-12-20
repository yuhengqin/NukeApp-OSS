package io.github.nuke.oss.ui.init

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import io.github.nuke.oss.R
import io.github.nuke.oss.app.shared.dex.AnalysisStep
import io.github.nuke.oss.app.shared.init.FeatureTemplate
import io.github.nuke.oss.app.shared.init.InitStage
import io.github.nuke.oss.app.shared.init.InitState
import io.github.nuke.oss.app.shared.init.progress
import io.github.nuke.oss.app.shared.settings.LanguageChoice
import io.github.nuke.oss.designsystem.NukeDialog
import io.github.nuke.oss.designsystem.NukeDialogAccentButton
import io.github.nuke.oss.designsystem.NukeDialogBodyText
import io.github.nuke.oss.designsystem.NukeDialogTextButton
import io.github.nuke.oss.designsystem.NukeLinearProgressIndicator
import io.github.nuke.oss.designsystem.NukeSegmentedControl
import io.github.nuke.oss.designsystem.NukeSettingRow
import io.github.nuke.oss.designsystem.NukeSwitch
import io.github.nuke.oss.designsystem.NukeTheme
import io.github.nuke.oss.ui.home.NukeThemed
import kotlinx.coroutines.delay

// NukeCore waits this long on the finished bar before restarting the host, so the result can be read.
private const val RESTART_DELAY_MILLIS = 2_500L

// The setup, compatibility check and result follow the host in one dialog. Users can leave after a failure,
// or wait for the restart that activates the available features.
@Composable
internal fun InitDialog(
    state: InitState,
    onLanguage: (LanguageChoice) -> Unit,
    onBugReports: (Boolean) -> Unit,
    onTemplate: (String?) -> Unit,
    onContinue: () -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    onRestart: () -> Unit,
) {
    val stage = state.stage
    val title = when (stage) {
        is InitStage.Choices -> R.string.init_title
        is InitStage.Analyzing -> R.string.init_analysis_title
        is InitStage.Restarting -> if (stage.failed == 0) R.string.init_complete_title else R.string.init_partial_title
        is InitStage.Failed -> R.string.init_failed_title
        InitStage.Closed -> return
    }
    if (stage is InitStage.Restarting) {
        LaunchedEffect(stage) {
            delay(RESTART_DELAY_MILLIS)
            onRestart()
        }
    }
    NukeThemed(state.ui) {
        NukeDialog(
            visible = true,
            onDismissRequest = {},
            title = stringResource(title),
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            actions = when (stage) {
                is InitStage.Choices -> {
                    { NukeDialogAccentButton(stringResource(R.string.init_continue), onContinue, Modifier.weight(1f)) }
                }
                is InitStage.Failed -> {
                    {
                        NukeDialogTextButton(stringResource(R.string.init_close), onClose, Modifier.weight(1f))
                        NukeDialogAccentButton(stringResource(R.string.init_retry), onRetry, Modifier.weight(1f))
                    }
                }
                else -> null
            },
        ) {
            // Keep actions available if the setup or error details outgrow a small window.
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                when (stage) {
                    is InitStage.Choices -> Choices(state.ui.language, stage, state.templates, onLanguage, onBugReports, onTemplate)
                    is InitStage.Analyzing -> AnalysisProgress(stage)
                    is InitStage.Restarting -> {
                        NukeDialogBodyText(
                            stringResource(R.string.init_restarting),
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        Spacer(Modifier.height(12.dp))
                        AdaptationProgressBar(stage.progress(), animated = false)
                    }
                    is InitStage.Failed -> AnalysisFailure(stage.reason)
                    InitStage.Closed -> Unit
                }
            }
        }
    }
}

@Composable
private fun AnalysisProgress(stage: InitStage.Analyzing) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        NukeDialogBodyText(stringResource(R.string.init_analysis_intro))
        AdaptationProgressBar(stage.progress())
    }
}

@Composable
private fun AdaptationProgressBar(progress: Float?, animated: Boolean = true) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NukeLinearProgressIndicator(
            progress = progress?.let { value -> { value } },
            modifier = Modifier.weight(1f),
            animated = animated,
        )
        if (progress != null) {
            Text(
                text = stringResource(R.string.init_progress_percent, (progress * 100).toInt()),
                modifier = Modifier.widthIn(min = 42.dp),
                color = NukeTheme.colors.textSecondary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.End,
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun AnalysisFailure(reason: String) {
    var showDetails by remember(reason) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        NukeDialogBodyText(stringResource(R.string.init_failed), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        NukeDialogTextButton(
            stringResource(if (showDetails) R.string.init_hide_details else R.string.init_show_details),
            { showDetails = !showDetails },
            Modifier.align(Alignment.CenterHorizontally),
        )
        if (showDetails) {
            SelectionContainer {
                Text(reason, color = NukeTheme.colors.textSecondary, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
internal fun analysisMessage(stage: InitStage.Analyzing): String = when (stage.step) {
    AnalysisStep.LOADING_NATIVE -> stringResource(R.string.init_step_native)
    AnalysisStep.OPENING_DEX -> stringResource(R.string.init_step_environment)
    AnalysisStep.SEARCHING -> stringResource(R.string.init_analyzing, stage.done, stage.total)
}

@Composable
private fun ColumnScope.Choices(
    language: LanguageChoice,
    stage: InitStage.Choices,
    templates: List<FeatureTemplate>,
    onLanguage: (LanguageChoice) -> Unit,
    onBugReports: (Boolean) -> Unit,
    onTemplate: (String?) -> Unit,
) {
    NukeDialogBodyText(stringResource(R.string.init_intro))
    Spacer(Modifier.height(20.dp))
    Text(
        stringResource(R.string.home_language),
        style = MaterialTheme.typography.labelMedium,
        color = NukeTheme.colors.textSecondary,
    )
    Spacer(Modifier.height(8.dp))
    val languages = LanguageChoice.entries
    NukeSegmentedControl(
        selectedIndex = languages.indexOf(language),
        options = languages.map { stringResource(it.label) },
        onOptionSelected = { onLanguage(languages[it]) },
        modifier = Modifier.fillMaxWidth(),
    )
    if (templates.isNotEmpty()) {
        Spacer(Modifier.height(16.dp))
        TemplateChoice(templates, stage.template, onTemplate)
    }
    Spacer(Modifier.height(12.dp))
    BugReportsRow(stage.bugReports, onBugReports)
}

// "None" first and selected until the user picks a template: switching features on is opt-in. The line below says
// what the selected one does, since its name alone does not.
@Composable
private fun TemplateChoice(templates: List<FeatureTemplate>, selected: String?, onTemplate: (String?) -> Unit) {
    Text(
        stringResource(R.string.init_template),
        style = MaterialTheme.typography.labelMedium,
        color = NukeTheme.colors.textSecondary,
    )
    Spacer(Modifier.height(8.dp))
    val chosen = templates.firstOrNull { it.id == selected }
    NukeSegmentedControl(
        selectedIndex = if (chosen == null) 0 else templates.indexOf(chosen) + 1,
        options = listOf(stringResource(R.string.init_template_none)) + templates.map { template ->
            templateLabels[template.id]?.let { stringResource(it.title) } ?: template.id
        },
        onOptionSelected = { index -> onTemplate(templates.getOrNull(index - 1)?.id) },
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = when {
            chosen == null -> stringResource(R.string.init_template_none_description)
            else -> stringResource(templateLabels[chosen.id]?.description ?: R.string.init_template_other_description, chosen.features.size)
        },
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = NukeTheme.colors.textSecondary,
        fontSize = 13.sp,
        lineHeight = 19.sp,
        letterSpacing = 0.sp,
    )
}

private class TemplateLabel(val title: Int, val description: Int)

// Template IDs as the host adapter names them. A template this build has no label for shows its raw ID and the
// number of features it switches on, instead of being hidden. Every description takes that number.
private val templateLabels = mapOf(
    "essentials" to TemplateLabel(R.string.init_template_essentials, R.string.init_template_essentials_description),
    "recommended" to TemplateLabel(R.string.init_template_recommended, R.string.init_template_recommended_description),
)

// The opt-in shared by the init and the host settings. What it promises has to match what the build does.
@Composable
internal fun BugReportsRow(checked: Boolean, onChange: (Boolean) -> Unit) {
    NukeSettingRow(
        title = stringResource(R.string.init_bug_reports),
        subtitle = stringResource(R.string.init_bug_reports_description),
        onClick = { onChange(!checked) },
        role = Role.Switch,
        modifier = Modifier.semantics { toggleableState = ToggleableState(checked) },
        // The row carries the toggle semantics; the switch only mirrors the value.
        trailingContent = { NukeSwitch(checked = checked, onCheckChanged = null) },
    )
}

private val LanguageChoice.label: Int
    get() = when (this) {
        LanguageChoice.SYSTEM -> R.string.home_language_system
        LanguageChoice.ENGLISH -> R.string.home_language_english
        LanguageChoice.CHINESE -> R.string.home_language_chinese
    }
