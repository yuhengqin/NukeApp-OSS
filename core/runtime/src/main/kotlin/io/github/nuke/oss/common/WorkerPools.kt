package io.github.nuke.oss.common

import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

// Android 13 finalizes ThreadPoolExecutor even after termination. A module subclass or a
// retained factory makes the loader finalizer-reachable when ART tries to release its DexFile.
fun fixedWorkerPool(size: Int, factory: ThreadFactory) =
    ThreadPoolExecutor(size, size, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue(), factory)

fun ThreadPoolExecutor.releaseThreadFactory() {
    check(isShutdown)
    threadFactory = Executors.defaultThreadFactory()
}
