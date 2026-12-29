package com.ss.android.ugc.aweme.homepage.tab.bottom.ui.tabbar.container

import android.content.Context
import android.widget.FrameLayout

class MainBottomTabContainer(context: Context, created: (MainBottomTabContainer) -> Unit) : FrameLayout(context) {
    init { created(this) }
}
