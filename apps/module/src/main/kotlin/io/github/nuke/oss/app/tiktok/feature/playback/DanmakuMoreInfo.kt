package io.github.nuke.oss.app.tiktok.feature.playback

import android.os.Bundle
import android.view.View
import com.highcapable.kavaref.extension.toClass
import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.dex.methods
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.query.FeedQueries
import io.github.nuke.oss.app.tiktok.sdk.chat.ChatMessageFinder
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.hook.api.CallOutcome
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

internal interface DanmakuMenu : AutoCloseable {
    override fun close() = Unit
    fun attach(panel: View, details: DanmakuDetails?)
}

internal data class DanmakuDetails(val text: String?, val senderId: String?, val danmakuId: String?, val raw: String) {
    companion object {
        private val senderUid = Regex("[1-9][0-9]*")

        fun read(text: String?, raw: String): DanmakuDetails {
            // Only the prefix precedes user-controlled text. A message can itself contain ", userId=...".
            val header = if (raw.startsWith("DanmakuStruct(")) {
                raw.removePrefix("DanmakuStruct(").removeSuffix(")").split(", ").takeWhile { !it.startsWith("text=") }
            } else emptyList()
            fun id(name: String) = header.singleOrNull { it.startsWith("$name=") }?.substringAfter('=')
                ?.takeIf { it.isNotBlank() && it != "null" && it != "0" }
            val sender = id("userId")?.takeIf(senderUid::matches)
            return DanmakuDetails(text?.takeIf { it.isNotBlank() }, sender, id("danmakuId"), raw)
        }
    }
}

@HookEntry
internal class DanmakuMoreInfo(
    private val resolver: DexResolver,
    private val hostClassLoader: ClassLoader,
    private val menu: () -> DanmakuMenu,
    private val logger: Logger,
    private val panelName: String = PANEL,
) : RuntimeFeature, UsesDexQueries {
    override val id = ID
    override val dexQueries = listOf(FeedQueries.DANMAKU_STRUCT)

    override fun install(scope: FeatureScope) {
        val panel = panelName.toClass(hostClassLoader)
        val created = panel.getDeclaredMethod("onViewCreated", View::class.java, Bundle::class.java)
        // The panel owns the same item the native copy action uses. Never pair it with a previous bubble event.
        val params = panel.declaredFields.singleOrNull {
            !Modifier.isStatic(it.modifiers) && it.type.simpleName == "DanmakuDetailPanelParams"
        }?.apply { isAccessible = true } ?: error("No unique danmaku parameters on ${panel.name}")
        val item = params.type.declaredFields.singleOrNull { field ->
            !Modifier.isStatic(field.modifiers) && field.type.isInterface && field.type.methods.any {
                it.name == "getText" && it.parameterCount == 0 && it.returnType == String::class.java
            }
        }?.apply { isAccessible = true } ?: error("No unique danmaku item on ${params.type.name}")
        val getText = item.type.getMethod("getText")
        val struct = resolver.methods(hostClassLoader, FeedQueries.DANMAKU_STRUCT).single().declaringClass
        val finder = ChatMessageFinder(struct)
        val ui = scope.own(menu())
        val missing = AtomicBoolean()
        scope.hooks.install(created, HookSpec(id = "DanmakuPanel", after = { call ->
            if (scope.isClosed || call.outcome !is CallOutcome.Returned) return@HookSpec
            val view = call.argument(0) as? View ?: return@HookSpec
            val selected = params.get(call.receiver)?.let(item::get)
            val details = finder.find(selected)?.let { DanmakuDetails.read(getText.invoke(selected) as? String, it.toString()) }
            if (details == null && missing.compareAndSet(false, true)) logger.log("feature=$ID entry_skipped no danmaku in panel")
            ui.attach(view, details)
        }))
    }

    companion object : TikTokFeature {
        const val ID = "DanmakuMoreInfo"
        private const val PANEL = "com.ss.android.ugc.aweme.feed.danmaku.ui.detail.frame.DanmakuDetailPanel"

        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(DanmakuMoreInfo(resolver, hostClassLoader, danmakuMenu, logger))
        }
    }
}
