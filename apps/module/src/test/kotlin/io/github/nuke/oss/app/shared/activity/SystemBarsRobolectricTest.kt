package io.github.nuke.oss.app.shared.activity

import android.app.Activity
import android.graphics.Color
import android.view.View
import android.view.WindowManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Suppress("DEPRECATION")
class SystemBarsRobolectricTest {
    @Test
    @Config(sdk = [27])
    fun `api 27 independent bar requests preserve host flags and restore cleanly`() {
        val window = Robolectric.buildActivity(Activity::class.java).setup().get().window
        val bars = WindowBars()
        val statusOwner = AndroidSystemBars(bars)
        val navOwner = AndroidSystemBars(bars)
        val hostLayout = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        val hostNavColor = Color.rgb(18, 24, 32)
        window.decorView.systemUiVisibility = hostLayout
        window.addFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
        window.navigationBarColor = hostNavColor
        val initialFlags = window.attributes.flags

        bars.update(window, statusOwner, hidden = true, navigation = false)
        assertTrue(window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_FULLSCREEN != 0)
        assertTrue(window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY != 0)
        assertTrue(window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR != 0)

        bars.update(window, navOwner, hidden = false, navigation = true)
        assertEquals(Color.TRANSPARENT, window.navigationBarColor)
        assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS != 0)
        assertEquals(0, window.attributes.flags and WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)

        val clean = AndroidSystemBars(bars)
        bars.update(window, clean, hidden = true, navigation = false)
        bars.update(window, statusOwner, hidden = false, navigation = false)
        assertTrue(window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_FULLSCREEN != 0)
        bars.update(window, clean, hidden = false, navigation = false)
        assertEquals(0, window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_FULLSCREEN)
        assertEquals(Color.TRANSPARENT, window.navigationBarColor)

        bars.update(window, navOwner, hidden = false, navigation = false)
        assertEquals(hostLayout, window.decorView.systemUiVisibility)
        assertEquals(initialFlags, window.attributes.flags)
        assertEquals(hostNavColor, window.navigationBarColor)
    }

    @Test
    @Config(sdk = [29])
    fun `api 29 disables and restores navigation bar contrast enforcement`() {
        val window = Robolectric.buildActivity(Activity::class.java).setup().get().window
        val bars = WindowBars()
        val navOwner = AndroidSystemBars(bars)
        val hostNavColor = Color.rgb(12, 14, 16)
        window.navigationBarColor = hostNavColor
        window.isNavigationBarContrastEnforced = true

        bars.update(window, navOwner, hidden = false, navigation = true)
        assertEquals(Color.TRANSPARENT, window.navigationBarColor)
        assertFalse(window.isNavigationBarContrastEnforced)

        bars.update(window, navOwner, hidden = false, navigation = false)
        assertEquals(hostNavColor, window.navigationBarColor)
        assertTrue(window.isNavigationBarContrastEnforced)
    }

    @Test
    @Config(sdk = [33])
    fun `api 33 keeps navigation layout flags reversible alongside insets controller`() {
        val window = Robolectric.buildActivity(Activity::class.java).setup().get().window
        val bars = WindowBars()
        val navOwner = AndroidSystemBars(bars)
        val hostLayout = window.decorView.systemUiVisibility

        bars.update(window, navOwner, hidden = false, navigation = true)
        assertTrue(window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION != 0)
        assertEquals(Color.TRANSPARENT, window.navigationBarColor)

        bars.update(window, navOwner, hidden = false, navigation = false)
        assertEquals(hostLayout, window.decorView.systemUiVisibility)
    }
}
