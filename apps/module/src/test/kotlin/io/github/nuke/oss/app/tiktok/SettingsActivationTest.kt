package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.app.shared.registry.HostProcess
import io.github.nuke.oss.app.shared.settings.ActivationTiming
import io.github.nuke.oss.app.shared.settings.FeatureDefault
import io.github.nuke.oss.app.shared.settings.FeatureDisplay
import io.github.nuke.oss.app.shared.settings.FeatureSwitches
import io.github.nuke.oss.app.shared.settings.HostSettingsController
import io.github.nuke.oss.app.shared.settings.MemoryOptionStore
import io.github.nuke.oss.app.shared.settings.OptionRegistry
import io.github.nuke.oss.app.shared.settings.display
import io.github.nuke.oss.app.tiktok.feature.navigation.HideHomeTabs
import io.github.nuke.oss.core.FeatureState
import io.github.nuke.oss.core.FeatureStatus
import io.github.nuke.oss.ui.hostsettings.featureLabels
import io.github.nuke.oss.ui.hostsettings.optionLabel
import org.junit.Assert.*
import org.junit.Test

class SettingsActivationTest : HookHarness() {
    private val store = MemoryOptionStore()
    private val registry = OptionRegistry(store)
    private val services = testServices(resolver(), loader, registry = registry)
    private val defaults = generatedHookEntries.filter { HostProcess.MAIN in it.processes }.flatMap { entry ->
        entry.create(services).map { FeatureDefault(it.id, entry.enabledByDefault, activationPolicy(it.id, entry.processes)) }
    }
    private val controller = HostSettingsController(
        defaults, object : FeatureSwitches {
            override fun read(featureId: String, default: Boolean) = default
            override fun write(featureId: String, enabled: Boolean) = error("Unexpected switch")
        }, registry.features(), store, validate = ::validateSettings,
    ) { defaults.map { FeatureStatus(it.id, if (it.default) FeatureState.ACTIVE else FeatureState.DISABLED) } }

    @Test fun `generated policies cover the independent switches and keep the remaining boundaries`() {
        val rows = controller.entries()
        assertEquals(featureLabels.keys, rows.map { it.id }.toSet())
        val nextEvent = setOf(
            "DisableDoubleTapDigg", "DoubleTapOpenComment", "PauseOnPlaybackCompleted",
            "BlockForegroundPlaybackResume", "DisableUpdateChecks", "KeepFeedOnReturn",
            "KeepUnavailableVideo", "AllowUncopyrightedBackgroundPlay", "SkipSplashAd",
            "HideProfileVisits", "LiftForwardLimit", "BlockTypingStatusUpload",
            "KeepViewOnceMessages", "CleanCommentCopy", "AllowAlbumQrScan",
            "OpenExternalLinks", "AlwaysShowProgress", "CleanShareLink",
            "BlockEmptyCommentInput", "BlockNotificationPrompts", "AllowCaptionCopy",
            "DownloadOriginalVideo", "CommentOriginalImage", "BypassListenFilter",
            "HideTeenModeDialog", "ForceHighVideoQuality", "BlockReadStatusUpload", "CustomPlaybackSpeed",
            "OfflineCacheCount", "ShowPreciseCounts", "LongVideoNotice", "ConfirmBeforeActions", "CommentPreciseTime",
            "CustomCommentStyle",
        )
        val rebind = setOf(
            "HideFeedAvatarFollow", "HideMessageTopFriends", "HideRelatedRecommendations",
            "AllowAnyForward", "HideCommentSearch", "AutoOriginalMedia",
            "RemoveShortDramaAds", "HideChatQuickEmoji", "ShowHiddenEmoji", "DanmakuBlockWords", "FilterFeedVideos",
            "TrimProfileTabs", "HideAvatarRings", "TrimLongPressPanel", "PortraitVideoSize", "TrimSharePanel",
            "SetVideoQuality", "CustomChatBubble", "CustomStreakDays", "KeepProfileTab", "FilterComments",
            "ShowCommentGender", "TrimCommentPanel", "HideCommentTabs", "ColorfulDanmaku", "AllowFeedDownloads",
        )
        assertEquals(emptySet<String>(), (nextEvent + rebind) - rows.map { it.id }.toSet())
        for (feature in rows) {
            val expected = when (feature.id) {
                in nextEvent -> ActivationTiming.NEXT_EVENT
                in rebind -> ActivationTiming.REBIND
                "DisableHotUpdates" -> ActivationTiming.FORCE_STOP
                "SkipMinorCheck", "SkipMiniAppRealName", "SkipMiniAppRewardAds", "SkipMiniAppInterstitialAds" -> ActivationTiming.NEW_PROCESS
                else -> ActivationTiming.RESTART
            }
            val policy = defaults.single { it.id == feature.id }.policy
            assertEquals(feature.id, expected, policy.timing)
            for (entry in feature.options) {
                val timing = when ("${feature.id}/${entry.option.key}") {
                    "HideAvatarRings/daily" -> ActivationTiming.NEXT_EVENT
                    "ShowPreciseCounts/live" -> ActivationTiming.REBIND
                    else -> expected
                }
                assertEquals(feature.id, timing, policy.resolve(false, setOf(entry.option.key)))
            }
            if (!expected.needsRestart && feature.options.isNotEmpty()) {
                val all = feature.options.map { it.option.key }.toSet()
                assertFalse(feature.id, policy.resolve(false, all).needsRestart)
            }
            assertEquals(feature.id, if (expected.needsRestart) expected else ActivationTiming.IMMEDIATE, feature.timing)
            for (entry in feature.options) assertNotNull(optionLabel(feature.id, entry.option.key))
        }
        val live = rows.filter { it.id in nextEvent || it.id in rebind }
        println("Live coverage: ${live.size} features, ${live.sumOf { it.options.size }} keys")
        println("Settings coverage: ${rows.size} features, ${registry.features().size} configurable, ${rows.sumOf { it.options.size }} keys")
    }

    @Test fun `range checks use existing and proposed values together and zero removes a bound`() {
        val id = "FilterFeedVideos"
        fun change(vararg edits: Pair<String, Any>) = controller.setOptions(id, mapOf(*edits)).single { it.id == id }
        assertEquals(FeatureDisplay.PRESET, change("min-likes" to 100, "max-likes" to 150).display())
        assertThrows(IllegalArgumentException::class.java) { change("min-likes" to 200, "images" to true) }
        assertNull(store.read(id, "images"))
        assertEquals("100", store.read(id, "min-likes"))
        change("min-likes" to 200, "max-likes" to 0)
        assertEquals("200", store.read(id, "min-likes"))
    }

    @Test fun `invalid drafts never reach storage or start host work`() {
        fun reject(id: String, vararg edits: Pair<String, Any>) {
            assertThrows(id, IllegalArgumentException::class.java) { controller.setOptions(id, mapOf(*edits)) }
            assertTrue(store.stored.isEmpty())
        }
        reject("CustomDpi", "dpi" to 169)
        reject("HideHomeBottomTabs", "hidden" to HideHomeTabs.BOTTOM_TABS)
        reject("HideHomeTopTabs", "hidden" to HideHomeTabs.TOP_TABS)
        reject("FilterFeedVideos", "newer-than-days" to 5, "older-than-days" to 3)
        reject("MessageSendTime", "pattern" to "yyyy", "color" to "#abc")
        reject("CommentPanelLook", "text-color" to "not-hex")
        reject("CommentPreciseTime", "pattern" to "'")
        reject("VideoBottomInfo", "time-pattern" to "'")
        reject("CustomStreakDays", "days" to listOf("*=3", "bad"))
        reject("CustomChatBubble", "bubble-id" to "abc")
        reject("ShareFriendGroups", "groups" to listOf("first=10"), "avatars" to listOf("missing=bad"))
        reject("AutoPetFeed", "allow-paid" to true, "max-price" to 2)
        reject("AutoSparkClaim", "friends" to listOf("invalid"))
        reject("AutoStreak", "friends" to listOf("123"), "mode" to "hitokoto", "hitokoto-url" to "invalid")
        reject("HideCommentTabs", "page-types" to listOf("3", "x"))
        reject("FilterComments", "words" to listOf("bad\u0000word"))
        controller.setOptions("CustomDpi", mapOf("dpi" to 170))
        assertEquals("170", store.read("CustomDpi", "dpi"))
    }
}
