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

    override fun install(scope: FeatureScope) {
        val target = try {
            Class.forName(targetClassName, false, hostClassLoader)
        } catch (_: ClassNotFoundException) {
            logger.log("feature=$id dex_cache_expand_opt_unavailable reason=class_not_found")
            return
        } catch (error: LinkageError) {
            logger.log("feature=$id dex_cache_expand_opt_unavailable reason=${error.javaClass.simpleName}")
            return
        } catch (error: SecurityException) {
            logger.log("feature=$id dex_cache_expand_opt_unavailable reason=${error.javaClass.simpleName}")
            return
        }

        val methods = OVERLOADS.mapNotNull { parameters -> findGuardTarget(target, parameters) }
        if (methods.isEmpty()) {
            logger.log("feature=$id dex_cache_expand_opt_unavailable reason=no_matching_methods")
            return
        }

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
        logger.log("feature=$id dex_cache_expand_guard_installed methods=${methods.size}")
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
