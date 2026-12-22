package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.app.shared.registry.HostProcess
import io.github.nuke.oss.app.shared.settings.ActivationPolicy
import io.github.nuke.oss.app.shared.settings.ActivationTarget
import io.github.nuke.oss.app.shared.settings.ActivationTiming
import io.github.nuke.oss.app.shared.settings.ActivationTiming.NEXT_EVENT
import io.github.nuke.oss.app.shared.settings.ActivationTiming.REFRESH
import io.github.nuke.oss.app.shared.settings.ActivationTiming.RESTART
import io.github.nuke.oss.app.shared.settings.FeatureChange
import io.github.nuke.oss.app.shared.settings.OptionValues
import io.github.nuke.oss.app.tiktok.feature.FixedResultIds
import io.github.nuke.oss.app.tiktok.feature.chat.CustomChatBubble
import io.github.nuke.oss.app.tiktok.feature.chat.CustomStreakDays
import io.github.nuke.oss.app.tiktok.feature.chat.MessageSendTime
import io.github.nuke.oss.app.tiktok.feature.chat.claims.AutoSparkClaim
import io.github.nuke.oss.app.tiktok.feature.chat.parseStreakDays
import io.github.nuke.oss.app.tiktok.feature.chat.pet.AutoPetFeed
import io.github.nuke.oss.app.tiktok.feature.chat.pet.PetFeedPlan
import io.github.nuke.oss.app.tiktok.feature.chat.pet.PetFeedPolicy
import io.github.nuke.oss.app.tiktok.feature.chat.streak.AutoStreak
import io.github.nuke.oss.app.tiktok.feature.chat.streak.HitokotoClient
import io.github.nuke.oss.app.tiktok.feature.chat.streak.StreakMode
import io.github.nuke.oss.app.tiktok.feature.chat.streak.StreakPlan
import io.github.nuke.oss.app.tiktok.feature.comment.BlockEmptyCommentInput
import io.github.nuke.oss.app.tiktok.feature.comment.CommentPanelLook
import io.github.nuke.oss.app.tiktok.feature.comment.CommentPreciseTime
import io.github.nuke.oss.app.tiktok.feature.feed.DisableDoubleTapDigg
import io.github.nuke.oss.app.tiktok.feature.feed.FeedFilter
import io.github.nuke.oss.app.tiktok.feature.feed.FilterFeedVideos
import io.github.nuke.oss.app.tiktok.feature.feed.HideFeedComponents
import io.github.nuke.oss.app.tiktok.feature.feed.VideoBottomInfo
import io.github.nuke.oss.app.tiktok.feature.general.BlockPluginUpdates
import io.github.nuke.oss.app.tiktok.feature.navigation.HideHomeTabs
import io.github.nuke.oss.app.tiktok.feature.playback.KeepAutoPlayOn
import io.github.nuke.oss.app.tiktok.feature.playback.PauseOnPlaybackCompleted
import io.github.nuke.oss.app.tiktok.feature.screen.CustomDpi
import io.github.nuke.oss.app.tiktok.feature.sharing.ShareFriendGroups
import io.github.nuke.oss.app.tiktok.feature.sharing.parseShareAvatars
import io.github.nuke.oss.app.tiktok.feature.sharing.parseShareGroups
import io.github.nuke.oss.runtime.RuntimeFeature
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// Only features with a safe live path opt in. A key can wait for a different event than the switch.
internal fun activationPolicy(feature: RuntimeFeature, processes: Set<HostProcess>): ActivationPolicy = when (processes) {
    HostProcess.ALL -> ActivationPolicy(ActivationTiming.FORCE_STOP)
    HostProcess.MAIN_AND_MINI_APP -> ActivationPolicy(ActivationTiming.NEW_PROCESS)
    HostProcess.MAIN_ONLY -> when (val id = feature.id) {
        BlockPluginUpdates.ID -> ActivationPolicy(NEXT_EVENT, earlierEventsPending = (feature as BlockPluginUpdates)::restartNeeded)
        CustomDpi.ID -> ActivationPolicy(ActivationTiming.HOST_START)
        "TimedClose" -> ActivationPolicy(REFRESH, mapOf("scheme" to RESTART)) { enabled, running, saved ->
            when {
                running?.choice("scheme") == "host" -> null
                !enabled -> ActivationTarget(false, running)
                saved.choice("scheme") == "host" -> null
                else -> ActivationTarget(true, saved)
            }
        }
        KeepAutoPlayOn.ID -> ActivationPolicy(
            NEXT_EVENT, mapOf("scheme" to RESTART, "button" to REFRESH, "button-style" to REFRESH),
        ) { enabled, running, saved ->
            when {
                running == null -> ActivationTarget(true, saved).takeIf { saved.choice("scheme") == KeepAutoPlayOn.MODULE }
                !enabled -> ActivationTarget(false, running).takeIf { running.choice("scheme") == KeepAutoPlayOn.MODULE }
                running.choice("scheme") != saved.choice("scheme") ->
                    ActivationTarget(true, saved.retaining(running, setOf("scheme", "live-seconds", "images-seconds")))
                else -> ActivationTarget(true, saved)
            }
        }
        HideFeedComponents.ID -> ActivationPolicy(
            REFRESH, componentKeys.associateWith { RESTART },
        ) { enabled, running, saved ->
            val defaults = OptionValues.defaults(HideFeedComponents.OPTIONS)
            val baseline = running ?: defaults
            when {
                !enabled -> {
                    // Release the two reversible View overrides even if the component tree must survive.
                    val tree = defaults.retaining(baseline, componentKeys)
                    ActivationTarget(tree != defaults, tree)
                }
                running == null && !saved.toggle("comment") && !saved.toggle("share") &&
                    saved.retaining(defaults, componentKeys) != saved -> null
                else -> ActivationTarget(true, saved.retaining(baseline, componentKeys))
            }
        }
        "PreventMessageRecall" -> ActivationPolicy(ActivationTiming.REBIND, mapOf("own" to NEXT_EVENT))
        "AddDislikeButton" -> ActivationPolicy(REFRESH, mapOf("confirm" to NEXT_EVENT))
        "HideVideoControls" -> ActivationPolicy(ActivationTiming.REBIND, mapOf("hidden" to REFRESH))
        "VideoBottomInfo" -> ActivationPolicy(ActivationTiming.REBIND, mapOf("template" to REFRESH, "time-pattern" to REFRESH))
        "HideAvatarRings" -> ActivationPolicy(ActivationTiming.REBIND, mapOf("daily" to ActivationTiming.NEXT_EVENT))
        "ShowPreciseCounts" -> ActivationPolicy(ActivationTiming.NEXT_EVENT, mapOf("live" to ActivationTiming.REBIND))
        else -> ActivationPolicy(mainTiming(id))
    }
    else -> error("Missing activation policy for ${feature.id}")
}

private val componentKeys = setOf("components", "like", "favorite", "music")

// Saving an inactive sub-option must not tear down a gesture, timer or existing View.
internal fun FeatureChange.onlyPresets(): Boolean {
    val values = saved ?: return false
    if (!enabled || running == null || changedKeys.isEmpty()) return false
    return changedKeys.all { key ->
        when (id) {
            KeepAutoPlayOn.ID -> when (key) {
                "button-style", "remember" -> !values.toggle("button")
                "live-seconds", "images-seconds" -> values.choice("scheme") != KeepAutoPlayOn.MODULE
                else -> false
            }
            VideoBottomInfo.ID -> when (key) {
                "host-label" -> values.toggle("line")
                "template", "time-pattern" -> !values.toggle("line")
                else -> false
            }
            "CheckSentComments" -> key == "delay-seconds" && !values.toggle("auto-check")
            "ControlOpacity" -> key == "caption" && !values.toggle("separate-caption")
            else -> false
        }
    }
}

private fun mainTiming(id: String): ActivationTiming = when (id) {
    "CustomProtocolSender", "McpServer", AutoStreak.ID, "OpenRedPackets", "CheckSentComments",
    "ReplaceCommentVoice", "CustomDiceResult", "DownloadOriginalImages", "VoiceForward",
    AutoPetFeed.ID, AutoSparkClaim.ID -> ActivationTiming.HANDOFF
    ShareFriendGroups.ID -> ActivationTiming.REBIND
    "SettingsVideoEntry", "SettingsSidebarEntry", "SettingsProfileEntry", "HideStatusBar", "ProgressTime",
    "TransparentNavigationBar", "CleanMode", "ControlOpacity", "MessageTabMenu", "CommentPanelLook" -> REFRESH
    "SkipChapterAds", "LongPressSpeed", "PauseOnCommentOpen" -> NEXT_EVENT
    "DisableChatEffects", "DownloadPost", "CopyMediaLinks", "CoverInfo", "MessageSendTime", "ReplyBySwipe",
    "AddAuthorInfoRow", "HideCommentButtons", "CommentDetails", "DanmakuMoreInfo", "RepeatMessage",
    "SaveCommentAudio", "SaveStickerDetail", "SaveFavoriteSticker", "SaveCommentEmoji", "LongPressCopy",
    "RandomLocationGradient", "SaveOtherAvatar", "PreventMessageRecall2", "ShowVideoFields" -> ActivationTiming.REBIND
    "ForceHighVideoQuality", "BlockReadStatusUpload", "CustomPlaybackSpeed", "OfflineCacheCount",
    "LongVideoNotice", "ConfirmBeforeActions", "CommentPreciseTime", "CustomCommentStyle" -> ActivationTiming.NEXT_EVENT
    "RemoveShortDramaAds", "HideChatQuickEmoji", "ShowHiddenEmoji", "DanmakuBlockWords",
    FilterFeedVideos.ID, "TrimProfileTabs", "TrimLongPressPanel", "PortraitVideoSize", "TrimSharePanel",
    "SetVideoQuality", CustomChatBubble.ID, CustomStreakDays.ID, "KeepProfileTab", "FilterComments",
    "ShowCommentGender", "TrimCommentPanel", "HideCommentTabs", "ColorfulDanmaku", "AllowFeedDownloads" -> ActivationTiming.REBIND
    DisableDoubleTapDigg.ID, "DoubleTapOpenComment", PauseOnPlaybackCompleted.ID,
    "BlockForegroundPlaybackResume", "DisableUpdateChecks", "SkipSplashAd",
    FixedResultIds.KEEP_FEED_ON_RETURN, FixedResultIds.KEEP_UNAVAILABLE_VIDEO,
    FixedResultIds.ALLOW_BACKGROUND_PLAY, FixedResultIds.HIDE_PROFILE_VISITS,
    FixedResultIds.LIFT_FORWARD_LIMIT, FixedResultIds.BLOCK_TYPING_STATUS_UPLOAD,
    FixedResultIds.ALLOW_CAPTION_COPY, "KeepViewOnceMessages", "CleanCommentCopy",
    "AllowAlbumQrScan", "OpenExternalLinks", "AlwaysShowProgress", "CleanShareLink",
    BlockEmptyCommentInput.ID, "BlockNotificationPrompts", "DownloadOriginalVideo",
    "CommentOriginalImage", "BypassListenFilter", "HideTeenModeDialog", "HideRelatedRecommendations" -> ActivationTiming.NEXT_EVENT
    "HideFeedAvatarFollow", "HideMessageTopFriends",
    "AllowAnyForward", "HideCommentSearch", "AutoOriginalMedia" -> ActivationTiming.REBIND
    HideHomeTabs.TOP_ID, HideHomeTabs.BOTTOM_ID, "TransparentBottomBar" -> RESTART
    else -> error("Missing activation policy for $id")
}

// Check the entire proposed configuration at the settings boundary. Existing imported strings
// still go through the historical decoder and the runtime's own installation checks.
internal fun validateSettings(id: String, values: OptionValues) {
    fun color(key: String) {
        val text = values.text(key)
        require(text.isBlank() || MessageSendTime.parseColor(text) != null)
    }
    fun range(low: String, high: String) {
        val upper = values.number(high)
        require(upper == 0L || values.number(low) <= upper)
    }
    when (id) {
        CustomDpi.ID -> require(values.number(CustomDpi.DPI) !in 1L until CustomDpi.MIN_DPI.toLong())
        HideHomeTabs.TOP_ID -> require(values.multi(HideHomeTabs.HIDDEN).size < HideHomeTabs.TOP_TABS.size)
        HideHomeTabs.BOTTOM_ID -> require(values.multi(HideHomeTabs.HIDDEN).size < HideHomeTabs.BOTTOM_TABS.size)
        FilterFeedVideos.ID -> {
            for (metric in FeedFilter.METRICS) range("min-$metric", "max-$metric")
            range(FeedFilter.NEWER_THAN_DAYS, FeedFilter.OLDER_THAN_DAYS)
        }
        "HideCommentTabs" -> require(values.lines("page-types").all { it.toIntOrNull() != null })
        CommentPanelLook.ID -> color(CommentPanelLook.TEXT_COLOR)
        CommentPreciseTime.ID -> DateTimeFormatter.ofPattern(values.text(CommentPreciseTime.PATTERN))
        MessageSendTime.ID -> {
            color(MessageSendTime.COLOR)
            DateTimeFormatter.ofPattern(values.text(MessageSendTime.PATTERN))
        }
        VideoBottomInfo.ID -> SimpleDateFormat(values.text(VideoBottomInfo.TIME_PATTERN), Locale.getDefault())
        CustomChatBubble.ID -> require(values.text(CustomChatBubble.BUBBLE_ID).all { it in '0'..'9' })
        CustomStreakDays.ID -> try {
            parseStreakDays(values.lines(CustomStreakDays.DAYS))
        } catch (invalid: IllegalStateException) {
            throw IllegalArgumentException("Invalid streak days", invalid)
        }
        ShareFriendGroups.ID -> {
            val groups = parseShareGroups(values.lines(ShareFriendGroups.GROUPS))
            parseShareAvatars(values.lines(ShareFriendGroups.AVATARS), groups)
        }
        AutoStreak.ID -> with(AutoStreak) {
            val url = values.text(HITOKOTO_URL)
            require(url.isEmpty() || HitokotoClient.isValidUrl(url))
            StreakPlan(
                values.friends(FRIENDS).map { requireNotNull(StreakPlan.canonical(it)) }.toSet(),
                StreakMode.valueOf(values.choice(MODE).uppercase()), values.text(TEXT), url,
                values.number(HOUR).toInt(), values.number(MINUTE).toInt(), ZoneId.systemDefault().id,
            ).validate()
        }
        AutoPetFeed.ID -> with(AutoPetFeed) {
            PetFeedPlan(
                values.friends(FRIENDS).distinct(),
                PetFeedPolicy(values.text(FOOD_ID).ifBlank { null }, values.toggle(ALLOW_PAID), values.number(MAX_PRICE)),
            ).validate()
        }
        AutoSparkClaim.ID -> AutoSparkClaim.validatedFriends(values)
    }
}
