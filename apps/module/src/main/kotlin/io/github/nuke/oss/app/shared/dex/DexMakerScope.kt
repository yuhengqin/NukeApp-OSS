package io.github.nuke.oss.app.shared.dex

import io.github.nuke.oss.BuildConfig

// DexMaker 2.28.6 uses dalvik-dx 9.0.0_r3. Each proxy build leaves a RegisterSpec.ForComparison
// on the caller, often a long-lived Binder thread. Its class pins the whole module generation.
// clearInternTable() only clears the shared map. Remove the scratch value on this very thread.
internal fun <T> withDexMaker(build: () -> T): T {
    if (!BuildConfig.DEBUG) return build()
    val scratch = Class.forName("com.android.dx.rop.code.RegisterSpec")
        .getDeclaredField("theInterningItem").apply { isAccessible = true }.get(null) as ThreadLocal<*>
    return try {
        build()
    } finally {
        scratch.remove()
    }
}
