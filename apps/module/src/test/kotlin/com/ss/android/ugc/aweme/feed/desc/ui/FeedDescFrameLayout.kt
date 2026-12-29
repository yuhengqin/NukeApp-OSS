package com.ss.android.ugc.aweme.feed.desc.ui

import android.content.Context
import android.widget.FrameLayout

class FeedDescFrameLayout(context: Context, created: (FeedDescFrameLayout) -> Unit) : FrameLayout(context) {
    init { created(this) }
}
