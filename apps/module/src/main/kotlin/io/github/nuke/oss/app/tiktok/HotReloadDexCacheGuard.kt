package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.hook.api.HookCapability
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import java.lang.reflect.Method
import java.lang.reflect.Modifier

// Prevents the host's DexCacheExpandOpt from hooking ClassLinker::RegisterDexFileLocked during debug hot reloads.
// In Douyin's libjato.so that hook routes every newly registered DEX's expanded caches into Runtime::linear_alloc_,
// which is never reclaimed until process exit. Only the plain Java entry points are guarded so class initialization
// and native JNI code remain untouched.
internal class HotReloadDexCacheGuard(
    private val hostClassLoader: ClassLoader,
    private val logger: Logger,
    private val targetClassName: String = TARGET_CLASS,
) : RuntimeFeature {
    override val id = ID

    sealed interface State {
        data object Idle : State
        data class Unavailable(val reason: String) : State
        data class InstallFailed(val reason: String) : State
        data class Active(val hookedMethods: Int) : State
        data object Closed : State
    }

    @Volatile var state: State = State.Idle
        private set

    override fun install(scope: FeatureScope) {
        val methods = try {
            val target = Class.forName(targetClassName, false, hostClassLoader)
            // Method lookup can resolve signature types that were not needed to load the class.
            OVERLOADS.mapNotNull { parameters -> findGuardTarget(target, parameters) }
        } catch (error: ClassNotFoundException) {
            failUnavailable("class_not_found", error)
        } catch (error: LinkageError) {
            failUnavailable(error.javaClass.simpleName, error)
        } catch (error: SecurityException) {
            failUnavailable(error.javaClass.simpleName, error)
        }

        if (methods.isEmpty()) {
            failUnavailable("no_matching_methods", null)
        }

        try {
            methods.forEachIndexed { index, method ->
                method.isAccessible = true
                scope.hooks.install(
                    method,
                    HookSpec(
                        id = "SkipExpand$index",
                        requiredCapabilities = setOf(HookCapability.EARLY_RETURN),
                        before = { it.returnEarly(false) },
                    ),
                )
            }
        } catch (error: Throwable) {
            state = State.InstallFailed(error.message ?: error.javaClass.simpleName)
            logger.log("feature=$id dex_cache_expand_guard_install_failed reason=${error.javaClass.simpleName}")
            throw error
        }
        scope.own(AutoCloseable { state = State.Closed })
        state = State.Active(methods.size)
        logger.log("feature=$id dex_cache_expand_guard_installed methods=${methods.size}")
    }

    private fun failUnavailable(reason: String, cause: Throwable?): Nothing {
        state = State.Unavailable(reason)
        logger.log("feature=$id dex_cache_expand_opt_unavailable reason=$reason")
        throw DexCacheExpandUnavailableException(reason, "DexCacheExpandOpt unavailable ($reason): $targetClassName", cause)
    }

    private fun findGuardTarget(target: Class<*>, parameters: Array<Class<*>>): Method? {
        val method = try {
            target.getDeclaredMethod(METHOD_NAME, *parameters)
        } catch (_: NoSuchMethodException) {
            return null
        } catch (_: SecurityException) {
            return null
        }
        if (method.returnType != Boolean::class.javaPrimitiveType || !Modifier.isStatic(method.modifiers)) {
            return null
        }
        return method
    }

    internal companion object {
        const val ID = "HotReloadDexCacheGuard"
        const val TARGET_CLASS = "com.bytedance.common.jato.boost.DexCacheExpandOpt"
        private const val METHOD_NAME = "expand"
        private val INT: Class<*> = Int::class.javaPrimitiveType!!
        private val OVERLOADS: List<Array<Class<*>>> = listOf(
            arrayOf(INT),
            arrayOf(INT, INT, INT, INT),
        )
    }
}

// Thrown when the host does not expose DexCacheExpandOpt or its expected static boolean expand overloads,
// so FeatureManager marks the guard FAILED rather than reporting a false-positive ACTIVE state.
internal class DexCacheExpandUnavailableException(val reason: String, message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)
