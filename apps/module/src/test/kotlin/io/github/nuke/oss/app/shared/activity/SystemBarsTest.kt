package io.github.nuke.oss.app.shared.activity

import android.view.View
import android.view.WindowManager
import org.junit.Assert.assertEquals
import org.junit.Test

@Suppress("DEPRECATION")
class SystemBarsTest {
    @Test fun `legacy transitions preserve every host bit including shared layout and fullscreen bits`() {
        val bits = listOf(
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR, View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR,
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE, View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN,
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION, View.SYSTEM_UI_FLAG_HIDE_NAVIGATION,
            View.SYSTEM_UI_FLAG_FULLSCREEN, View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY,
        )
        val hide = 0x1504
        val nav = 0x710
        for (mask in 0 until (1 shl bits.size)) {
            val original = bits.filterIndexed { index, _ -> mask and (1 shl index) != 0 }.fold(0, Int::or)
            val changes = FlagChanges()
            var value = original
            fun apply(hidden: Boolean, transparent: Boolean) {
                value = changes.merge(value, layoutFlags(hidden, transparent))
                assertEquals(original or (if (hidden) hide else 0) or (if (transparent) nav else 0), value)
            }
            apply(false, false)
            apply(true, false)
            apply(true, true)
            apply(false, true)
            apply(true, true)
            apply(true, false)
            apply(false, false)
        }
    }

    @Test fun `unrelated host edits survive and windows own separate changes`() {
        val first = FlagChanges()
        val second = FlagChanges()
        val original = WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION
        val draw = WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
        val added = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val a = first.merge(original, draw, original)
        val b = second.merge(draw, draw, original)
        assertEquals(draw, a)
        assertEquals(original or added, first.merge(a or added, 0))
        assertEquals(draw, second.merge(b, 0))
    }
}
