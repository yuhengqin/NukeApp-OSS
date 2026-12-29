package com.ss.android.ugc.aweme.feed.ui

import android.content.Context
import android.widget.FrameLayout

class AwemeIntroInfoLayout(context: Context, created: (AwemeIntroInfoLayout) -> Unit) : FrameLayout(context) {
    init { created(this) }
}
