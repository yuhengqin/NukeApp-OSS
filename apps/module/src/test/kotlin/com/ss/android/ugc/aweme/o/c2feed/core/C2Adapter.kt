package com.ss.android.ugc.aweme.o.c2feed.core

// The home feed inherits getItemCount from the same adapter as the related video panel.
open class C2Adapter(private val items: Int) {
    fun getItemCount(): Int = items
}
