package io.github.nuke.oss.ui.hostsettings

import io.github.nuke.oss.ui.LocalUiWorker
import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.nuke.oss.R
import io.github.nuke.oss.app.shared.settings.DirectoryUnavailable
import io.github.nuke.oss.app.shared.settings.MediaCategory
import io.github.nuke.oss.app.shared.settings.MediaDirectories
import io.github.nuke.oss.app.shared.settings.MediaDirectory
import io.github.nuke.oss.app.shared.settings.MediaTrees
import io.github.nuke.oss.designsystem.NukeDialogTextButton
import io.github.nuke.oss.designsystem.NukeDivider
import io.github.nuke.oss.designsystem.NukeSettingGroup
import io.github.nuke.oss.designsystem.NukeSettingRow
import io.github.nuke.oss.ui.home.HomePage
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun MediaDirectoryPage(directories: MediaDirectories, back: (Offset) -> Unit) {
    val worker = LocalUiWorker.current
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var picking by rememberSaveable { mutableStateOf<MediaCategory?>(null) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var revision by remember { mutableStateOf(0) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val category = picking
        picking = null
        if (category != null && uri != null) scope.launch {
            saving = true
            try {
                withContext(worker) { MediaTrees.persist(resolver, uri) }
                directories.select(category, uri.toString())
                revision++
            } catch (_: DirectoryUnavailable) {
                failed = true
            } finally {
                saving = false
            }
        }
    }
    val enabled = !saving && picking == null
    HomePage(stringResource(R.string.host_media_directories), back) {
        item {
            NukeSettingGroup(title = stringResource(R.string.host_media_directories)) {
                MediaCategory.entries.forEachIndexed { index, category ->
                    if (index > 0) NukeDivider()
                    val directory = remember(revision) { directories.read(category) }
                    val title = when (category) {
                        MediaCategory.VIDEO -> R.string.host_media_video
                        MediaCategory.IMAGE -> R.string.host_media_image
                        MediaCategory.AUDIO -> R.string.host_media_audio
                        MediaCategory.STICKER -> R.string.host_media_sticker
                    }
                    val subtitle = when (directory) {
                        MediaDirectory.Default -> when (category) {
                            MediaCategory.IMAGE -> stringResource(R.string.host_media_image_path, category.path)
                            MediaCategory.AUDIO -> stringResource(R.string.host_media_audio_path, category.path)
                            else -> category.path
                        }
                        is MediaDirectory.Custom -> {
                            val missing = stringResource(R.string.host_media_reselect)
                            val name by produceState(stringResource(R.string.host_media_checking), directory, revision) {
                                value = withContext(worker) {
                                    try { MediaTrees.open(resolver, directory.tree).name } catch (_: DirectoryUnavailable) { missing }
                                }
                            }
                            name
                        }
                    }
                    NukeSettingRow(
                        title = stringResource(title), subtitle = subtitle, enabled = enabled,
                        onClick = {
                            failed = false
                            picking = category
                            try { picker.launch(null) } catch (_: ActivityNotFoundException) {
                                picking = null
                                failed = true
                            }
                        },
                        independentTrailingContent = if (directory is MediaDirectory.Custom) ({
                            NukeDialogTextButton(stringResource(R.string.host_media_reset), {
                                directories.reset(category)
                                failed = false
                                revision++
                            }, enabled = enabled)
                        }) else null,
                    )
                }
            }
        }
        item {
            NukeSettingGroup(title = stringResource(R.string.host_media_scope)) {
                NukeSettingRow(title = stringResource(if (failed) R.string.host_media_pick_failed else R.string.host_media_hint))
            }
        }
    }
}
