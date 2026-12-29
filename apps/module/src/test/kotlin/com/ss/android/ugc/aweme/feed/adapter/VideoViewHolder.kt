package com.ss.android.ugc.aweme.feed.adapter

import android.view.View

// The holder keeps its item in a final View field and may also hold other mutable views.
class VideoViewHolder(@JvmField val item: View, private val select: () -> Unit = {}) {
    @JvmField var overlay: View? = null
    fun onPageSelected() = select()
}
