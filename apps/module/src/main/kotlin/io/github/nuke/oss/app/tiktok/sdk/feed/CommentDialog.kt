package io.github.nuke.oss.app.tiktok.sdk.feed

import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.kavaref.extension.toClass
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import java.lang.reflect.Modifier

internal object CommentDialog {
    const val PRESENTER = "com.ss.android.ugc.aweme.feed.quick.presenter.FeedCommentPresenter"

    fun observe(scope: FeatureScope, hostClassLoader: ClassLoader, presenterName: String = PRESENTER, listener: (Boolean) -> Unit) {
        val presenter = presenterName.toClass(hostClassLoader)
        val events = presenter.resolve().optional(silent = true).method { name = "onCommentDialogEvent"; parameterCount = 1; isSynthetic = false }.map { it.self }
        check(events.size == 1) { "Expected one onCommentDialogEvent in ${presenter.name}, found ${events.size}" }
        val dialogEvent = events.single().apply { isAccessible = true }
        val states = dialogEvent.parameterTypes[0].declaredFields.filter {
            !Modifier.isStatic(it.modifiers) && Modifier.isFinal(it.modifiers) && it.type == Int::class.javaPrimitiveType
        }
        check(states.size == 1) { "Expected one final int state in ${dialogEvent.parameterTypes[0].name}, found ${states.size}" }
        val stateField = states.single().apply { isAccessible = true }
        scope.hooks.install(dialogEvent, HookSpec(id = "CommentDialog", after = { call ->
            val event = call.argument(0) ?: return@HookSpec
            listener(stateField.getInt(event) == 1)
        }))
    }
}
