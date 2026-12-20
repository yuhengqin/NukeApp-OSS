package io.github.nuke.oss.ui.hostsettings

import io.github.nuke.oss.ui.LocalUiWorker
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.Bug
import com.adamglin.phosphoricons.regular.Code
import com.adamglin.phosphoricons.regular.Folder
import com.adamglin.phosphoricons.regular.Info
import com.adamglin.phosphoricons.regular.Palette
import com.adamglin.phosphoricons.regular.ShareNetwork
import com.adamglin.phosphoricons.regular.ShieldCheck
import io.github.nuke.oss.R
import io.github.nuke.oss.BuildConfig
import io.github.nuke.oss.app.shared.init.ManualRescan
import io.github.nuke.oss.app.shared.settings.ActivityRecord
import io.github.nuke.oss.app.shared.settings.ActivationTiming
import io.github.nuke.oss.app.shared.process.MirrorStatus
import io.github.nuke.oss.app.shared.settings.FeatureDisplay
import io.github.nuke.oss.app.shared.settings.editable
import io.github.nuke.oss.app.shared.settings.display
import io.github.nuke.oss.app.shared.integrity.DeviceTrust
import io.github.nuke.oss.app.shared.settings.HostAccount
import io.github.nuke.oss.app.shared.settings.PetConsole
import io.github.nuke.oss.app.shared.settings.McpConsole
import io.github.nuke.oss.app.shared.settings.MediaDirectories
import io.github.nuke.oss.app.shared.settings.ProtocolConsole
import io.github.nuke.oss.app.shared.settings.HostContactList
import io.github.nuke.oss.app.shared.settings.HostFeature
import io.github.nuke.oss.app.shared.settings.PromptKeywords
import io.github.nuke.oss.app.shared.settings.UiConfig
import io.github.nuke.oss.designsystem.NukeDivider
import io.github.nuke.oss.designsystem.NukeEmptyState
import io.github.nuke.oss.designsystem.NukeIconBadge
import io.github.nuke.oss.designsystem.NukeDialog
import io.github.nuke.oss.designsystem.NukeCardTheme
import io.github.nuke.oss.designsystem.NukeHomeHero
import io.github.nuke.oss.designsystem.NukeNavChevron
import io.github.nuke.oss.designsystem.NukeRadioRow
import io.github.nuke.oss.designsystem.NukeSettingGroup
import io.github.nuke.oss.designsystem.NukeSettingRow
import io.github.nuke.oss.designsystem.NukeSwitch
import io.github.nuke.oss.designsystem.NukeTheme
import io.github.nuke.oss.designsystem.NukeUserProfileCard
import io.github.nuke.oss.designsystem.NukeVersionText
import io.github.nuke.oss.designsystem.StatusDot
import io.github.nuke.oss.ui.home.AboutDestination
import io.github.nuke.oss.ui.hostsettings.script.ScriptsDestination
import io.github.nuke.oss.ui.hostsettings.script.ScriptsModel
import io.github.nuke.oss.ui.home.AppearanceDestination
import io.github.nuke.oss.ui.home.HomePage
import io.github.nuke.oss.ui.home.HomeShell
import io.github.nuke.oss.ui.home.HomeTile
import io.github.nuke.oss.ui.home.HomeTileGroup
import io.github.nuke.oss.ui.home.NukeThemed
import io.github.nuke.oss.ui.home.SearchBackHandler
import io.github.nuke.oss.ui.home.inGroups
import kotlinx.coroutines.withContext
import io.github.nuke.oss.designsystem.NukeDialogAccentButton
import io.github.nuke.oss.designsystem.NukeDialogBodyText
import io.github.nuke.oss.designsystem.NukeDialogTextButton
import androidx.activity.compose.BackHandler

private const val DEBUG = "debug"
private const val APPEARANCE = "appearance"
private const val DIRECTORIES = "directories"
private const val ABOUT = "about"
private const val SCRIPTS = "scripts"
// Not a page: this tile opens the import and export dialog.
private const val CONFIG = "config"
// Features without options whose row still opens a dialog of their own.
private val DIALOG_FEATURES = setOf(PROTOCOL_SENDER, MCP_SERVER)

// The feature switch screen that runs inside the host process. The query is local: it only filters this list.
@Composable
internal fun HostSettingsScreen(
    state: HostSettingsUiState,
    query: String,
    onQueryChange: (String) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onOptions: (String, Map<String, Any>) -> Boolean,
    onKeywords: (List<String>) -> Unit,
    loadContacts: suspend () -> HostContactList,
    loadActivity: suspend (String) -> List<ActivityRecord>,
    protocol: ProtocolConsole?,
    pets: PetConsole?,
    mcp: McpConsole?,
    rescan: ManualRescan?,
    directories: MediaDirectories?,
    onRefresh: () -> Unit,
    featureFiles: java.io.File?,
    onUiChange: (UiConfig) -> Unit,
    onBugReports: (Boolean) -> Unit,
    onPickBackground: suspend (Uri) -> Boolean,
    onRemoveBackground: () -> Unit,
    onUnlock: (String) -> Unit,
    onCleanConfig: () -> Unit,
    onExportConfig: () -> Unit,
    onImportConfig: () -> Unit,
    onExportFailures: () -> Unit,
    onDismissConfigNotice: () -> Unit,
    onSafeMode: (Boolean) -> Unit,
    onRestartHost: () -> Unit,
    onClose: () -> Unit,
    scripts: ScriptsModel,
) {
    NukeThemed(state.ui) {
        SearchBackHandler(query) { onQueryChange("") }
        val live = state.session == HostSession.LIVE
        // Leaving with changes that only a restart applies asks first, as the old module's home screen did. A page that is
        // open takes the back gesture before this does.
        var confirmRestart by rememberSaveable { mutableStateOf(false) }
        val changes = state.restartChanges
        val restartNeeded = live && changes.isNotEmpty()
        val close: () -> Unit = { if (restartNeeded) confirmRestart = true else onClose() }
        BackHandler(enabled = restartNeeded) { confirmRestart = true }
        var optionsFor by rememberSaveable { mutableStateOf<String?>(null) }
        val openOptions: (String) -> Unit = { optionsFor = it }
        HomeShell(
            ui = state.ui,
            backgroundFile = state.backgroundFile,
            home = { open ->
                Home(state, directories != null, query, onQueryChange, onToggle, openOptions, onKeywords, onSafeMode, onExportConfig, onImportConfig, onRestartHost, close, open)
            },
            destination = { key, back ->
                val category = FeatureCategory.entries.firstOrNull { it.key == key }
                when {
                    key == APPEARANCE && live -> AppearanceDestination(state.ui, onUiChange, onPickBackground, onRemoveBackground, back)
                    key == DIRECTORIES && live && directories != null -> MediaDirectoryPage(directories, back)
                    key == ABOUT -> AboutDestination(BuildConfig.VERSION_NAME, back)
                    key == SCRIPTS && live -> ScriptsDestination(scripts, back)
                    key == DEBUG && live -> ModuleDebugPage(state, rescan, onRefresh, onBugReports, onUnlock, onCleanConfig, onExportFailures, onRestartHost, back)
                    category != null -> HomePage(stringResource(category.title), back) {
                        item(key = category.key) {
                            if (category == FeatureCategory.ENTRIES) {
                                ShortcutGroup(state, onToggle)
                                return@item
                            }
                            NukeSettingGroup(title = stringResource(category.title)) {
                                if (category == FeatureCategory.SYSTEM && live) {
                                    KeywordRow(state.keywords, onKeywords)
                                    NukeDivider()
                                }
                                val features = state.features.filter { categoryOf(it.id) == category }
                                features.forEachIndexed { index, feature ->
                                    if (index > 0) NukeDivider()
                                    FeatureRow(feature, enabled = live, locked = state.isLocked(feature), onToggle = { onToggle(feature.id, it) }) {
                                        openOptions(feature.id)
                                    }
                                }
                            }
                        }
                        if (category == FeatureCategory.ENTRIES) item(key = "recovery") {
                            NukeSettingGroup {
                                NukeSettingRow(
                                    title = stringResource(R.string.host_entry_recovery_title),
                                    subtitle = stringResource(R.string.host_entry_recovery),
                                    leadingIcon = { NukeIconBadge(PhosphorIcons.Regular.ShieldCheck) },
                                )
                            }
                        }
                    }
                }
            },
        )
        if (confirmRestart && restartNeeded) {
            val leave = { confirmRestart = false; onClose() }
            val shared = changes.any { it.timing.crossProcess }
            NukeDialog(
                visible = true,
                onDismissRequest = leave,
                title = stringResource(if (shared) R.string.host_restart_prompt_processes else R.string.host_restart_prompt_title),
                actions = {
                    NukeDialogTextButton(stringResource(R.string.host_restart_prompt_leave), leave, Modifier.weight(1f))
                    NukeDialogAccentButton(stringResource(if (shared) R.string.host_restart_prompt_main else R.string.host_restart_prompt_confirm), {
                        confirmRestart = false
                        onRestartHost()
                    }, Modifier.weight(1f))
                },
            ) {
                val names = changes.map { feature -> featureLabels[feature.id]?.let { stringResource(it.title) } ?: feature.id }
                val message = stringResource(R.string.host_restart_prompt_message) + "\n" + names.joinToString("\n")
                val forceStop = if (changes.any { it.timing == ActivationTiming.FORCE_STOP }) stringResource(R.string.host_feature_force_stop) else null
                val miniApp = if (changes.any { it.timing == ActivationTiming.NEW_PROCESS }) stringResource(R.string.host_feature_new_process) else null
                val sync = if (changes.any { it.mirror == MirrorStatus.FAILED }) stringResource(R.string.host_feature_mirror_failed) else null
                val plugins = if (changes.any { it.display() == FeatureDisplay.PARTIAL_RESTART }) stringResource(R.string.host_restart_prompt_plugins) else null
                OptionsBodyText(
                    listOfNotNull(message, sync, forceStop, miniApp, plugins).joinToString("\n\n"),
                    Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                )
            }
        }
        val editing = optionsFor?.let { id -> state.features.firstOrNull { it.id == id } }
        if (editing != null && live) {
            val title = featureLabels[editing.id]?.let { stringResource(it.title) } ?: editing.id
            // Auto streak, auto pet feeding, custom streak days, share groups, the protocol sender and the MCP server keep dialogs of their own; every
            // other feature uses the shared options dialog.
            if (editing.id == SHARE_GROUPS) {
                ShareGroupsDialog(
                    feature = editing,
                    title = title,
                    directory = featureFiles?.let { java.io.File(it, SHARE_GROUPS) },
                    onSave = { onOptions(editing.id, it) },
                    onDismiss = { optionsFor = null },
                    loadContacts = loadContacts,
                )
            } else if (editing.id == AUTO_PET_FEED) {
                AutoPetFeedDialog(
                    feature = editing,
                    title = title,
                    pets = pets,
                    onSave = { onOptions(editing.id, it) },
                    onDismiss = { optionsFor = null },
                    loadContacts = loadContacts,
                )
            } else if (editing.id == PROTOCOL_SENDER) {
                if (protocol != null) androidx.compose.runtime.key(protocol) {
                    ProtocolSenderDialog(protocol) { optionsFor = null }
                }
            } else if (editing.id == MCP_SERVER) {
                if (mcp != null) McpServerDialog(mcp, editing.display(), loadContacts) { optionsFor = null }
            } else if (editing.id == STREAK_DAYS) {
                StreakDaysDialog(
                    feature = editing,
                    title = title,
                    onSave = { onOptions(editing.id, it) },
                    onDismiss = { optionsFor = null },
                    loadContacts = loadContacts,
                )
            } else if (editing.id == AUTO_STREAK) {
                AutoStreakDialog(
                    feature = editing,
                    title = title,
                    account = state.account,
                    onSave = { onOptions(editing.id, it) },
                    onDismiss = { optionsFor = null },
                    loadContacts = loadContacts,
                    loadHistory = { loadActivity(editing.id) },
                )
            } else {
                FeatureOptionsDialog(
                    feature = editing,
                    title = title,
                    onSave = { onOptions(editing.id, it) },
                    onDismiss = { optionsFor = null },
                    loadContacts = loadContacts,
                )
            }
        }
        // A failed save must leave the draft open underneath this notice.
        state.configNotice?.let { notice -> ConfigNoticeDialog(notice, onDismissConfigNotice, onRestartHost) }
    }
}

@Composable
private fun Home(
    state: HostSettingsUiState,
    hasDirectories: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onOpenOptions: (String) -> Unit,
    onKeywords: (List<String>) -> Unit,
    onSafeMode: (Boolean) -> Unit,
    onExportConfig: () -> Unit,
    onImportConfig: () -> Unit,
    onRestartHost: () -> Unit,
    onClose: () -> Unit,
    open: (String, Offset) -> Unit,
) {
    var confirmSafeMode by rememberSaveable { mutableStateOf(false) }
    var configDialog by rememberSaveable { mutableStateOf(false) }
    val live = state.session == HostSession.LIVE
    val needle = query.trim()
    val searching = needle.isNotEmpty()
    // The list builder below is not composable, so every string it needs is resolved here.
    val results = if (!searching) emptyList() else state.features.filter { feature ->
        val label = featureLabels[feature.id]
        val texts = listOf(feature.id) + label?.let { listOf(stringResource(it.title), stringResource(it.description)) }.orEmpty()
        texts.any { it.contains(needle, ignoreCase = true) }
    }
    val (shortcutMatches, matches) = results.partition { categoryOf(it.id) == FeatureCategory.ENTRIES }
    // Keep the full choice visible even when only one shortcut matches the search.
    val showShortcuts = live && searching && (
        shortcutMatches.isNotEmpty() ||
            stringResource(R.string.host_category_entries).contains(needle, ignoreCase = true) ||
            stringResource(R.string.host_entry_choices).contains(needle, ignoreCase = true)
        )
    val keywordMatch = live && searching && stringResource(R.string.host_prompt_keywords).contains(needle, ignoreCase = true)
    val sections = CategorySection.entries.mapNotNull { section ->
        val tiles = FeatureCategory.entries.filter { it.section == section }.mapNotNull { category ->
            val count = state.features.count { categoryOf(it.id) == category }
            val total = if (category == FeatureCategory.SYSTEM && live) count + 1 else count
            if (total == 0) null else HomeTile(stringResource(category.title), category.icon, category.key, total.toString())
        }
        if (tiles.isEmpty()) null else Triple(section.name, stringResource(section.title), tiles)
    }
    // Like NukeApp's module debug entry: the number of locked features as a warning, otherwise how many there are.
    val locked = state.features.count(state::isLocked)
    val debugTile = HomeTile(stringResource(R.string.host_debug_title), PhosphorIcons.Regular.Bug, DEBUG,
        if (locked > 0) "!$locked" else state.features.size.toString(), warning = locked > 0)
    val appearanceTile = HomeTile(stringResource(R.string.home_appearance), PhosphorIcons.Regular.Palette, APPEARANCE)
    val aboutTile = HomeTile(stringResource(R.string.manager_about_title), PhosphorIcons.Regular.Info, ABOUT)
    val configTile = HomeTile(stringResource(R.string.host_config_entry), PhosphorIcons.Regular.ShareNetwork, CONFIG)
    val scriptsTile = HomeTile(stringResource(R.string.script_home_entry), PhosphorIcons.Regular.Code, SCRIPTS)
    val directoryTile = HomeTile(stringResource(R.string.host_media_directories), PhosphorIcons.Regular.Folder, DIRECTORIES)
    val general = if (live) listOfNotNull(debugTile, scriptsTile, appearanceTile, directoryTile.takeIf { hasDirectories }, configTile, aboutTile)
        else listOf(aboutTile)
    val appName = stringResource(R.string.manager_app_name)
    HomePage(
        title = appName,
        onBack = null,
        onBackPlain = onClose,
        backDescription = stringResource(R.string.manager_close),
    ) {
        item(key = "hero") {
            NukeHomeHero(
                query = query,
                onQueryChange = onQueryChange,
                placeholder = stringResource(R.string.manager_search_placeholder),
                profile = if (searching) null else ({ ProfileCard(state) }),
            )
        }
        if (searching) {
            if (showShortcuts) item(key = "shortcuts") { ShortcutGroup(state, onToggle) }
            item(key = "results") {
                if (matches.isEmpty() && !keywordMatch) {
                    if (showShortcuts) return@item
                    NukeEmptyState(stringResource(R.string.home_search_empty_title), stringResource(R.string.manager_search_empty, needle))
                } else {
                    NukeSettingGroup(title = stringResource(R.string.home_search_results)) {
                        if (keywordMatch) KeywordRow(state.keywords, onKeywords)
                        matches.forEachIndexed { index, feature ->
                            if (index > 0 || keywordMatch) NukeDivider()
                            FeatureRow(feature, enabled = live, locked = state.isLocked(feature), onToggle = { onToggle(feature.id, it) }) {
                                onOpenOptions(feature.id)
                            }
                        }
                    }
                }
            }
        } else {
            if (!live) item(key = "session") { UnavailableGroup() }
            if (live) item(key = "safety") {
                // Turning safe mode on restarts the host after a confirmation; turning it off applies at the next start.
                NukeSettingGroup(title = stringResource(R.string.host_safety_section)) {
                    NukeSettingRow(
                        title = stringResource(R.string.host_safe_mode),
                        subtitle = stringResource(R.string.host_safe_mode_description),
                        leadingIcon = { NukeIconBadge(PhosphorIcons.Regular.ShieldCheck) },
                        onClick = { if (state.safeMode) onSafeMode(false) else confirmSafeMode = true },
                        trailingContent = {
                            NukeSwitch(checked = state.safeMode, onCheckChanged = { on -> if (on) confirmSafeMode = true else onSafeMode(false) })
                        },
                    )
                }
            }
            sections.forEach { (key, title, tiles) ->
                tiles.inGroups().forEachIndexed { index, group ->
                    item(key = "tiles:$key:$index") { HomeTileGroup(if (index == 0) title else null, group, open) }
                }
            }
            item(key = "general") {
                HomeTileGroup(stringResource(R.string.home_section_general), general) { key, origin ->
                    if (key == CONFIG) configDialog = true else open(key, origin)
                }
            }
        }
        item(key = "version") { NukeVersionText(stringResource(R.string.home_version, BuildConfig.VERSION_NAME)) }
    }
    if (configDialog && live) {
        NukeDialog(
            visible = true,
            onDismissRequest = { configDialog = false },
            title = stringResource(R.string.host_config_title),
            actions = {
                NukeDialogTextButton(stringResource(R.string.host_config_import), {
                    configDialog = false
                    onImportConfig()
                }, Modifier.weight(1f))
                NukeDialogAccentButton(stringResource(R.string.host_config_export), {
                    configDialog = false
                    onExportConfig()
                }, Modifier.weight(1f))
            },
        ) {
            NukeDialogBodyText(stringResource(R.string.host_config_message))
        }
    }
    if (confirmSafeMode) {
        NukeDialog(
            onDismissRequest = { confirmSafeMode = false },
            title = stringResource(R.string.host_safe_mode_enable_title),
            contentText = stringResource(R.string.host_safe_mode_enable_message),
            confirmButtonText = stringResource(R.string.host_safe_mode_enable),
            dismissButtonText = stringResource(R.string.home_cancel),
            onConfirm = {
                confirmSafeMode = false
                onSafeMode(true)
                onRestartHost()
            },
        )
    }
}

private fun HostSettingsUiState.isLocked(feature: HostFeature): Boolean =
    feature.id in failures || !feature.editable

// The host account, as the host's own account service reports it. Without a session, or before the host answers,
// the card names the module or the host instead of guessing an account. The avatar opens the device trust checks.
@Composable
private fun ProfileCard(state: HostSettingsUiState) {
    val worker = LocalUiWorker.current
    val context = LocalContext.current
    val hostLabel = remember(context) { context.applicationInfo.loadLabel(context.packageManager).toString() }
    var showTrust by remember { mutableStateOf(false) }
    val openTrust = { showTrust = true }
    val trustDescription = stringResource(R.string.device_trust_avatar_description)
    when (val account = state.account) {
        is HostAccount.SignedIn -> NukeUserProfileCard(
            name = account.nickname.ifBlank { hostLabel },
            identifier = account.userId,
            onIdentifierClick = { copyUserId(context, account.userId) },
            onAvatarClick = openTrust,
            avatarDescription = trustDescription,
            avatar = { AccountAvatar(account.avatarUrls) },
        )
        HostAccount.SignedOut -> NukeUserProfileCard(
            hostLabel, stringResource(R.string.host_profile_signed_out),
            onAvatarClick = openTrust, avatarDescription = trustDescription,
        )
        HostAccount.Unavailable -> if (state.host != null) {
            NukeUserProfileCard(hostLabel, state.host, onAvatarClick = openTrust, avatarDescription = trustDescription)
        } else {
            NukeUserProfileCard(
                stringResource(R.string.manager_app_name), stringResource(R.string.manager_app_package),
                onAvatarClick = openTrust, avatarDescription = trustDescription,
            )
        }
    }
    if (showTrust) {
        DeviceTrustDialog(load = { withContext(worker) { DeviceTrust.check() } }, onDismiss = { showTrust = false })
    }
}

@Composable
private fun AccountAvatar(urls: List<String>) {
    val worker = LocalUiWorker.current
    val image by produceState<ImageBitmap?>(null, urls) {
        value = withContext(worker) { fetchAvatar(urls) }
    }
    image?.let { Image(it, null, Modifier.fillMaxSize().clip(CircleShape), contentScale = ContentScale.Crop) }
}

private fun copyUserId(context: Context, userId: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("user ID", userId))
    Toast.makeText(context, context.getString(R.string.host_author_copied), Toast.LENGTH_SHORT).show()
}

// Shown only when the launch carried no session; a live screen needs no banner.
@Composable
private fun UnavailableGroup() {
    NukeSettingGroup(modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        NukeSettingRow(
            title = stringResource(R.string.host_settings_invalid),
            subtitle = stringResource(R.string.host_settings_invalid_description),
            trailingContent = { StatusDot(NukeTheme.colors.danger, true) },
        )
    }
}

@Composable
private fun KeywordRow(keywords: List<String>, onSave: (List<String>) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    NukeSettingRow(
        title = stringResource(R.string.host_prompt_keywords),
        subtitle = stringResource(R.string.host_prompt_pending),
        trailingContent = { NukeNavChevron(true) },
        onClick = { editing = true },
    )
    if (editing) {
        LinesEditor(PromptKeywords.ID, PromptKeywords.option, keywords, { editing = false }) {
            onSave(it)
            editing = false
        }
    }
}

private val entryOrder = featureLabels.filterValues { it.category == FeatureCategory.ENTRIES }.keys.toList()

@Composable
private fun ShortcutGroup(state: HostSettingsUiState, onToggle: (String, Boolean) -> Unit) {
    NukeSettingGroup(modifier = Modifier.selectableGroup(), title = stringResource(R.string.host_entry_choices)) {
        val rows = state.features.filter { it.id in entryOrder }.sortedBy { entryOrder.indexOf(it.id) }
        rows.forEachIndexed { index, feature ->
            if (index > 0) NukeDivider()
            val label = featureLabels.getValue(feature.id)
            val locked = state.isLocked(feature)
            val status = debugStatus(feature, state.failures[feature.id])
            NukeRadioRow(
                title = stringResource(label.title),
                subtitle = stringResource(label.description),
                selected = feature.configured,
                onSelect = { onToggle(feature.id, true) },
                enabled = state.session == HostSession.LIVE && !locked,
                leadingIcon = if (locked) ({ DebugStatusMark(status) }) else null,
                supportingContent = { FeatureStatusText(feature) },
            )
        }
    }
}

@Composable
private fun FeatureStatusText(feature: HostFeature) {
    if (feature.display() != FeatureDisplay.OFF || feature.timing == ActivationTiming.REBIND || feature.mirror != null) {
        val warning = feature.mirror == MirrorStatus.FAILED || debugStatus(feature, null) == DebugStatus.LOCKED
        OptionsBodyText(activationText(feature), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, warning = warning)
    }
}

// The switch shows intent. A separate status also covers changes to an already active feature.
@Composable
private fun FeatureRow(feature: HostFeature, enabled: Boolean, locked: Boolean, onToggle: (Boolean) -> Unit, onOpenOptions: () -> Unit) {
    val label = featureLabels[feature.id]
    val title = label?.let { stringResource(it.title) } ?: feature.id
    val subtitle = label?.let { stringResource(it.description) }
    val leading: (@Composable () -> Unit)? = if (locked) ({ DebugStatusMark(debugStatus(feature, null)) }) else null
    val supporting: @Composable () -> Unit = { FeatureStatusText(feature) }
    @Suppress("NAME_SHADOWING") val enabled = enabled && !locked
    if (feature.options.isEmpty() && feature.id !in DIALOG_FEATURES) {
        NukeSettingRow(
            title = title,
            subtitle = subtitle,
            leadingIcon = leading,
            supportingContent = supporting,
            enabled = enabled,
            onClick = { onToggle(!feature.configured) },
            role = Role.Switch,
            modifier = Modifier.semantics { toggleableState = ToggleableState(feature.configured) },
            // The row carries the toggle semantics; the switch only mirrors the stored value.
            trailingContent = { NukeSwitch(checked = feature.configured, onCheckChanged = null, enabled = enabled) },
        )
    } else {
        NukeSettingRow(
            title = title,
            subtitle = subtitle,
            leadingIcon = leading,
            supportingContent = supporting,
            enabled = enabled,
            onClick = onOpenOptions,
            trailingContent = { NukeNavChevron(enabled) },
            independentTrailingContent = {
                Row(Modifier.padding(end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    VerticalDivider(
                        Modifier.height(28.dp),
                        thickness = 1.dp,
                        color = NukeTheme.colors.textSecondary.copy(alpha = (if (enabled) 0.18f else 0.10f) * NukeCardTheme.controlAlpha),
                    )
                    Spacer(Modifier.width(12.dp))
                    NukeSwitch(checked = feature.configured, onCheckChanged = onToggle, enabled = enabled)
                }
            },
        )
    }
}
