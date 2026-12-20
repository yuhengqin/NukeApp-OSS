package io.github.nuke.oss.ui

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

// The standalone app lives for its process. An injected host settings screen supplies its generation's worker.
internal val LocalUiWorker = staticCompositionLocalOf<CoroutineDispatcher> { Dispatchers.IO }
