package io.github.nuke.oss.ui.hostsettings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.MagnifyingGlass
import io.github.nuke.oss.R
import io.github.nuke.oss.app.shared.diagnostics.FailureRecord
import io.github.nuke.oss.app.shared.init.ManualRescan
import io.github.nuke.oss.app.shared.init.RescanState
import io.github.nuke.oss.designsystem.NukeDialog
import io.github.nuke.oss.designsystem.NukeDialogAccentButton
import io.github.nuke.oss.designsystem.NukeDialogBodyText
import io.github.nuke.oss.designsystem.NukeDialogTextButton
import io.github.nuke.oss.designsystem.NukeIconBadge
import io.github.nuke.oss.designsystem.NukeSettingRow
import io.github.nuke.oss.ui.init.analysisMessage

@Composable
internal fun RescanRow(scan: ManualRescan, refresh: () -> Unit, restart: () -> Unit) {
    val state by scan.state.collectAsState()
    var open by rememberSaveable { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.rescan_title)
    val description = stringResource(R.string.rescan_desc)
    val result = state
    val status = when (result) {
        RescanState.Idle -> description
        is RescanState.Running -> if (result.cancelling) stringResource(R.string.rescan_cancelling)
            else analysisMessage(result.progress)
        is RescanState.Failed -> if (result.mirror) stringResource(R.string.rescan_mirror)
            else stringResource(R.string.rescan_failed, result.reason)
        is RescanState.Done -> stringResource(when {
            result.mirrorFailed -> R.string.rescan_unlock_sync
            result.analysis.failures.isEmpty() -> R.string.rescan_ok
            result.analysis.searched == result.analysis.failures.size -> R.string.rescan_none
            else -> R.string.rescan_partial
        })
    }
    NukeSettingRow(title, subtitle = status, leadingIcon = { NukeIconBadge(PhosphorIcons.Regular.MagnifyingGlass) },
        onClick = { if (state == RescanState.Idle) confirm = true else open = true })
    if (result == RescanState.Idle && !confirm) return
    if (!open && !confirm) return
    val done = result as? RescanState.Done
    var selected by remember(done) { mutableStateOf<FailureRecord?>(null) }
    fun close() {
        if (result is RescanState.Running) return
        if (confirm) confirm = false else open = false
    }
    // Keep one modal window through confirmation, work and results. A second tap must not
    // reach the settings row underneath, cancel the scan or trigger a restart.
    NukeDialog(
        visible = true, onDismissRequest = ::close,
        title = if (done != null && !confirm && !done.mirrorFailed) status else title,
        actions = {
            when {
                confirm || result is RescanState.Failed -> {
                    NukeDialogTextButton(stringResource(R.string.home_cancel), ::close, Modifier.weight(1f))
                    NukeDialogAccentButton(stringResource(if (confirm) R.string.rescan_start else R.string.init_retry), {
                        open = true
                        confirm = false
                        scan.start()
                    }, Modifier.weight(1f))
                }
                result is RescanState.Running -> {
                    NukeDialogTextButton(stringResource(R.string.home_cancel), scan::cancel, Modifier.weight(1f), !result.cancelling)
                    Spacer(Modifier.weight(1f))
                }
                done != null -> {
                    NukeDialogTextButton(stringResource(R.string.manager_close), ::close, Modifier.weight(1f))
                    NukeDialogAccentButton(stringResource(R.string.host_debug_restart), restart, Modifier.weight(1f))
                }
            }
        },
    ) {
        when {
            confirm -> NukeDialogBodyText(description)
            done != null -> Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                val failures = done.analysis.failures
                if (done.mirrorFailed) OptionsBodyText(status, warning = true)
                NukeDialogBodyText(stringResource(R.string.rescan_counts, done.analysis.searched - failures.size, failures.size))
                if (done.unlocked.isNotEmpty()) NukeDialogBodyText(stringResource(R.string.rescan_unlocked, done.unlocked.size))
                if (done.archiveFailed) OptionsBodyText(stringResource(R.string.rescan_archive_failed), warning = true)
                NukeSettingRow(title, onClick = { confirm = true })
                if (done.recoverable.isNotEmpty()) {
                    NukeDialogBodyText(stringResource(R.string.rescan_recover))
                    for (record in done.recoverable) {
                        NukeSettingRow(featureTitle(record), subtitle = record.featureId, onClick = { selected = record })
                    }
                }
                for ((name, reason) in failures) OptionsBodyText("$name\n$reason\n")
            }
            else -> NukeDialogBodyText(status)
        }
    }
    selected?.let { record ->
        NukeDialog(
            onDismissRequest = { selected = null }, title = stringResource(R.string.host_debug_unlock),
            contentText = stringResource(R.string.rescan_confirm, featureTitle(record)),
            confirmButtonText = stringResource(R.string.host_debug_unlock), dismissButtonText = stringResource(R.string.home_cancel),
            onConfirm = { selected = null; scan.unlock(record); refresh() },
        )
    }
}

@Composable
private fun featureTitle(record: FailureRecord) = featureLabels[record.featureId]?.let { stringResource(it.title) } ?: record.featureId
