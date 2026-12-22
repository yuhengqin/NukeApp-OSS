package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.app.shared.registry.HostProcess
import io.github.nuke.oss.app.shared.settings.ActivationResult
import io.github.nuke.oss.app.shared.settings.ActivationTiming
import io.github.nuke.oss.app.shared.settings.FeatureActivationCoordinator
import io.github.nuke.oss.app.shared.settings.FeatureDefault
import io.github.nuke.oss.app.shared.settings.FeatureDisplay
import io.github.nuke.oss.app.shared.settings.FeatureOptions
import io.github.nuke.oss.app.shared.settings.FeatureSwitches
import io.github.nuke.oss.app.shared.settings.HostSettingsController
import io.github.nuke.oss.app.shared.settings.MemoryOptionStore
import io.github.nuke.oss.app.shared.settings.OptionRegistry
import io.github.nuke.oss.app.shared.settings.display
import io.github.nuke.oss.app.shared.settings.encode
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
        entry.create(services).map { FeatureDefault(it.id, entry.enabledByDefault, activationPolicy(it, entry.processes)) }
    }
    private val controller = HostSettingsController(
        defaults, object : FeatureSwitches {
            override fun read(featureId: String, default: Boolean) = default
            override fun write(featureId: String, enabled: Boolean) = error("Unexpected switch")
        }, registry.features(), store, validate = ::validateSettings,
    ) { defaults.map { FeatureStatus(it.id, if (it.default) FeatureState.ACTIVE else FeatureState.DISABLED) } }

    private fun runtime(id: String, active: Boolean, initial: Map<String, Any> = emptyMap()): HostSettingsController {
        val original = registry.features().single { it.featureId == id }
        val values = original.edited(original.initial, initial)
        original.options.filter { it.key in initial }.forEach { store.write(id, it.key, it.encode(values[it])) }
        var selected = active
        var running = active
        return HostSettingsController(
            listOf(defaults.single { it.id == id }), object : FeatureSwitches {
                override fun read(featureId: String, default: Boolean) = selected
                override fun write(featureId: String, enabled: Boolean) { selected = enabled }
            }, listOf(FeatureOptions(id, original.options, values)), store,
            FeatureActivationCoordinator {
                running = it.enabled
                if (it.onlyPresets()) ActivationResult.PRESET else ActivationResult.APPLIED
            },
        ) { listOf(FeatureStatus(id, if (running) FeatureState.ACTIVE else FeatureState.DISABLED)) }
    }

    @Test fun `resetting density and changing either navigation list wait for a new host`() {
        val dpi = runtime("CustomDpi", true, mapOf("dpi" to 320))
        val reset = dpi.setOptions("CustomDpi", mapOf("dpi" to 0)).single()
        assertEquals(ActivationTiming.HOST_START, reset.timing)
        assertEquals(FeatureDisplay.OPTIONS_AFTER_RESTART, reset.display())
        assertEquals(320L, reset.options.single().running)
        assertEquals(FeatureDisplay.ACTIVE, dpi.setOptions("CustomDpi", mapOf("dpi" to 320)).single().display())
        assertEquals(FeatureDisplay.OFF_AFTER_RESTART, dpi.set("CustomDpi", false).single().display())

        val bottom = runtime(HideHomeTabs.BOTTOM_ID, true)
        val top = runtime(HideHomeTabs.TOP_ID, true)
        for ((entry, id, tab) in listOf(
            Triple(bottom, HideHomeTabs.BOTTOM_ID, "homepage_profile"),
            Triple(top, HideHomeTabs.TOP_ID, "homepage_tablive"),
        )) {
            val pending = entry.setOptions(id, mapOf("hidden" to setOf(tab))).single()
            assertEquals(FeatureDisplay.OPTIONS_AFTER_RESTART, pending.display())
            assertEquals(emptySet<String>(), pending.options.single().running)
            assertEquals(setOf(tab), pending.options.single().saved)
        }
        bottom.setOptions(HideHomeTabs.BOTTOM_ID, mapOf("hidden" to emptySet<String>()))
        assertEquals(FeatureDisplay.ACTIVE, bottom.entries().single().display())
        assertEquals(FeatureDisplay.OPTIONS_AFTER_RESTART, top.entries().single().display())
    }

    @Test fun `the automatic comment delay is a preset until automatic checks resume`() {
        val id = "CheckSentComments"
        val checks = runtime(id, true, mapOf("auto-check" to false))
        assertEquals(FeatureDisplay.OPTION_PRESET, checks.setOptions(id, mapOf("delay-seconds" to 23)).single().display())
        val active = checks.setOptions(id, mapOf("auto-check" to true)).single()
        assertEquals(ActivationTiming.HANDOFF, active.timing)
        assertEquals(23L, active.options.single { it.option.key == "delay-seconds" }.running)
    }

    @Test fun `idle timer changes live but a host timer cannot be taken back`() {
        val id = "TimedClose"
        val timer = runtime(id, true)
        assertFalse(timer.setOptions(id, mapOf("minutes" to 3)).single().options.any { it.pending })
        assertEquals(FeatureDisplay.OPTIONS_AFTER_RESTART, timer.setOptions(id, mapOf("scheme" to "host")).single().display())
        assertEquals(FeatureState.DISABLED, timer.set(id, false).single().state)
        assertEquals(FeatureDisplay.ON_AFTER_RESTART, timer.set(id, true).single().display())
        val host = runtime(id, true, mapOf("scheme" to "host"))
        assertEquals(FeatureDisplay.OPTIONS_AFTER_RESTART, host.setOptions(id, mapOf("minutes" to 5)).single().display())
        assertEquals(FeatureDisplay.OFF_AFTER_RESTART, host.set(id, false).single().display())
    }

    @Test fun `stopping a constructed component tree releases only its reversible buttons`() {
        val id = "HideFeedComponents"
        val controller = runtime(id, true, mapOf("like" to true, "comment" to true))
        val pending = controller.set(id, false).single()
        assertEquals(FeatureDisplay.OFF_AFTER_RESTART, pending.display())
        assertEquals(true, pending.options.single { it.option.key == "like" }.running)
        assertEquals(false, pending.options.single { it.option.key == "comment" }.running)
        val back = controller.set(id, true).single()
        assertEquals(FeatureDisplay.REFRESH, back.display())
        assertFalse(back.options.any { it.pending })
    }

    @Test fun `dependent options remain presets until the relevant control is active`() {
        val opacity = runtime("ControlOpacity", true)
        assertEquals(FeatureDisplay.OPTION_PRESET, opacity.setOptions("ControlOpacity", mapOf("caption" to 40)).single().display())
        val enabled = opacity.setOptions("ControlOpacity", mapOf("separate-caption" to true)).single()
        assertEquals(FeatureDisplay.REFRESH, enabled.display())
        assertFalse(enabled.options.any { it.pending })
        val autoplay = runtime("KeepAutoplayOn", true)
        assertEquals(FeatureDisplay.OPTION_PRESET, autoplay.setOptions("KeepAutoplayOn", mapOf("images-seconds" to 3)).single().display())
    }

    @Test fun `scheme changes keep dependent dwell settings together but allow button edits`() {
        val id = "KeepAutoplayOn"
        val controller = runtime(id, true)
        fun edit(vararg values: Pair<String, Any>) = controller.setOptions(id, mapOf(*values)).single()
        val mixed = edit("scheme" to "module", "live-seconds" to 2, "button" to true)
        assertEquals(FeatureDisplay.OPTIONS_AFTER_RESTART, mixed.display())
        assertEquals(setOf("scheme", "live-seconds"), mixed.options.filter { it.pending }.map { it.option.key }.toSet())
        val style = edit("button-style" to "embedded", "remember" to true)
        assertEquals(true, style.options.single { it.option.key == "remember" }.running)
        assertEquals("embedded", style.options.single { it.option.key == "button-style" }.running)
        assertEquals("host", style.options.single { it.option.key == "scheme" }.running)
        assertFalse(edit("scheme" to "host").options.any { it.pending })
        assertEquals(FeatureDisplay.OFF_AFTER_RESTART, controller.set(id, false).single().display())
    }

    @Test fun `module autoplay can stop while a switch to the host scheme is pending`() {
        val id = "KeepAutoplayOn"
        val controller = runtime(id, false)
        assertEquals(FeatureDisplay.PRESET, controller.setOptions(id, mapOf("scheme" to "module")).single().display())
        assertEquals(FeatureDisplay.NEXT_EVENT, controller.set(id, true).single().display())
        val pending = controller.setOptions(id, mapOf("scheme" to "host", "images-seconds" to 1)).single()
        assertEquals(FeatureDisplay.OPTIONS_AFTER_RESTART, pending.display())
        assertEquals(FeatureDisplay.PRESET, controller.set(id, false).single().display())
        assertEquals(FeatureDisplay.ON_AFTER_RESTART, controller.set(id, true).single().display())
    }

    @Test fun `comment and share can change independently of the component tree`() {
        val id = "HideFeedComponents"
        val controller = runtime(id, true)
        val mixed = controller.setOptions(id, mapOf("music" to true, "comment" to true, "components" to listOf("extra"))).single()
        assertEquals(setOf("components", "music"), mixed.options.filter { it.pending }.map { it.option.key }.toSet())
        val second = controller.setOptions(id, mapOf("comment" to false, "share" to true)).single()
        assertTrue(second.options.single { it.option.key == "share" }.running == true)
        assertEquals(false, second.options.single { it.option.key == "music" }.running)
        val back = controller.setOptions(id, mapOf("music" to false, "components" to emptyList<String>())).single()
        assertFalse(back.options.any { it.pending })
        assertEquals(FeatureDisplay.PRESET, controller.set(id, false).single().display())
    }

    @Test fun `generated policies cover the independent switches and keep the remaining boundaries`() {
        val rows = controller.entries()
        assertEquals(featureLabels.keys, rows.map { it.id }.toSet())
        val nextEvent = setOf(
            "BlockPluginUpdates", "DisableDoubleTapDigg", "DoubleTapOpenComment", "PauseOnPlaybackCompleted",
            "BlockForegroundPlaybackResume", "DisableUpdateChecks", "KeepFeedOnReturn",
            "KeepUnavailableVideo", "AllowUncopyrightedBackgroundPlay", "SkipSplashAd",
            "HideProfileVisits", "LiftForwardLimit", "BlockTypingStatusUpload",
            "KeepViewOnceMessages", "CleanCommentCopy", "AllowAlbumQrScan",
            "OpenExternalLinks", "AlwaysShowProgress", "CleanShareLink",
            "BlockEmptyCommentInput", "BlockNotificationPrompts", "AllowCaptionCopy",
            "DownloadOriginalVideo", "CommentOriginalImage", "BypassListenFilter",
            "HideTeenModeDialog", "HideRelatedRecommendations", "ForceHighVideoQuality", "BlockReadStatusUpload", "CustomPlaybackSpeed",
            "OfflineCacheCount", "ShowPreciseCounts", "LongVideoNotice", "ConfirmBeforeActions", "CommentPreciseTime",
            "CustomCommentStyle", "LongPressSpeed", "SkipChapterAds", "PauseOnCommentOpen", "KeepAutoplayOn",
        )
        val tasks = setOf(
            "CustomProtocolSender", "McpServer", "AutoStreak", "OpenRedPackets", "CheckSentComments",
            "ReplaceCommentVoice", "CustomDiceResult", "DownloadOriginalImages", "VoiceForward", "AutoPetFeed", "AutoSparkClaim",
        )
        val bound = generatedHookEntries.flatMap { it.create(testServices(resolver(), loader)) }
            .filterIsInstance<TaskFeature>().mapTo(mutableSetOf()) { it.id }
        assertEquals(tasks + "ShareFriendGroups", bound)
        val rebind = setOf(
            "ShareFriendGroups",
            "HideFeedAvatarFollow", "HideMessageTopFriends",
            "AllowAnyForward", "HideCommentSearch", "AutoOriginalMedia",
            "RemoveShortDramaAds", "HideChatQuickEmoji", "ShowHiddenEmoji", "DanmakuBlockWords", "FilterFeedVideos",
            "TrimProfileTabs", "HideAvatarRings", "TrimLongPressPanel", "PortraitVideoSize", "TrimSharePanel",
            "SetVideoQuality", "CustomChatBubble", "CustomStreakDays", "KeepProfileTab", "FilterComments",
            "DisableChatEffects", "PreventMessageRecall", "DownloadPost", "CopyMediaLinks", "VideoBottomInfo",
            "CoverInfo", "HideVideoControls", "MessageSendTime", "ReplyBySwipe", "AddAuthorInfoRow",
            "HideCommentButtons", "CommentDetails", "DanmakuMoreInfo", "RepeatMessage", "SaveCommentAudio",
            "SaveStickerDetail", "SaveFavoriteSticker", "SaveCommentEmoji", "LongPressCopy", "RandomLocationGradient",
            "SaveOtherAvatar", "PreventMessageRecall2", "ShowVideoFields",
            "ShowCommentGender", "TrimCommentPanel", "HideCommentTabs", "ColorfulDanmaku", "AllowFeedDownloads",
        )
        val refresh = setOf(
            "TimedClose",
            "SettingsVideoEntry", "SettingsSidebarEntry", "SettingsProfileEntry", "HideStatusBar", "ProgressTime",
            "TransparentNavigationBar", "CleanMode", "ControlOpacity", "HideFeedComponents", "AddDislikeButton",
            "MessageTabMenu", "CommentPanelLook",
        )
        assertEquals(emptySet<String>(), (nextEvent + rebind + refresh + tasks) - rows.map { it.id }.toSet())
        for (feature in rows) {
            val expected = when (feature.id) {
                in tasks -> ActivationTiming.HANDOFF
                in refresh -> ActivationTiming.REFRESH
                in nextEvent -> ActivationTiming.NEXT_EVENT
                in rebind -> ActivationTiming.REBIND
                "DisableHotUpdates" -> ActivationTiming.FORCE_STOP
                "SkipMinorCheck", "SkipMiniAppRealName", "SkipMiniAppRewardAds", "SkipMiniAppInterstitialAds" -> ActivationTiming.NEW_PROCESS
                "CustomDpi" -> ActivationTiming.HOST_START
                "HideHomeBottomTabs", "HideHomeTopTabs", "TransparentBottomBar" -> ActivationTiming.RESTART
                else -> error("Unexpected feature ${feature.id}")
            }
            val policy = defaults.single { it.id == feature.id }.policy
            assertEquals(feature.id, expected, policy.timing)
            assertEquals(feature.id, feature.id in setOf("KeepAutoplayOn", "HideFeedComponents", "TimedClose"), policy.project != null)
            assertEquals(feature.id, feature.id == "BlockPluginUpdates", policy.earlierEventsPending != null)
            val projection = policy.project != null
            val history = policy.earlierEventsPending != null
            println("policy|${feature.id}|${policy.timing}|$projection|$history")
            for (entry in feature.options) {
                val timing = when ("${feature.id}/${entry.option.key}") {
                    "HideAvatarRings/daily" -> ActivationTiming.NEXT_EVENT
                    "TimedClose/scheme", "KeepAutoplayOn/scheme", "HideFeedComponents/like", "HideFeedComponents/favorite",
                    "HideFeedComponents/music", "HideFeedComponents/components" -> ActivationTiming.RESTART
                    "AddDislikeButton/confirm", "PreventMessageRecall/own" -> ActivationTiming.NEXT_EVENT
                    "HideVideoControls/hidden", "VideoBottomInfo/template", "VideoBottomInfo/time-pattern",
                    "KeepAutoplayOn/button", "KeepAutoplayOn/button-style" -> ActivationTiming.REFRESH
                    "ShowPreciseCounts/live" -> ActivationTiming.REBIND
                    else -> expected
                }
                val actual = policy.resolve(false, setOf(entry.option.key))
                val path = "${feature.id}/${entry.option.key}"
                assertEquals(path, timing, actual)
                println("policy|$path|$actual|$projection|$history")
            }
            if (!expected.needsRestart && feature.options.isNotEmpty()) {
                val all = feature.options.map { it.option.key }.toSet()
                assertEquals(feature.id, feature.id in setOf("KeepAutoplayOn", "HideFeedComponents", "TimedClose"), policy.resolve(false, all).needsRestart)
            }
            assertEquals(feature.id, if (expected.needsRestart) expected else ActivationTiming.IMMEDIATE, feature.timing)
            for (entry in feature.options) assertNotNull(optionLabel(feature.id, entry.option.key))
        }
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
        reject("AutoSparkClaim", "friends" to listOf(" "))
        reject("AutoSparkClaim", "friends" to listOf("7\n8"))
        reject("AutoStreak", "friends" to listOf("123"), "mode" to "text", "hitokoto-url" to "bad")
        reject("AutoStreak", "friends" to listOf("123"), "mode" to "hitokoto", "hitokoto-url" to "invalid")
        reject("HideCommentTabs", "page-types" to listOf("3", "x"))
        reject("FilterComments", "words" to listOf("bad\u0000word"))
        controller.setOptions("CustomDpi", mapOf("dpi" to 170))
        assertEquals("170", store.read("CustomDpi", "dpi"))
    }
}
