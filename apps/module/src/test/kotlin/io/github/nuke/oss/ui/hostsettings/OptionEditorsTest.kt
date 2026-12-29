package io.github.nuke.oss.ui.hostsettings

import android.os.Looper
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.descendants
import io.github.nuke.oss.R
import io.github.nuke.oss.app.shared.settings.HostFeature
import io.github.nuke.oss.app.shared.settings.NumberOption
import io.github.nuke.oss.app.shared.settings.Option
import io.github.nuke.oss.app.shared.settings.OptionEntry
import io.github.nuke.oss.app.shared.settings.defaultValue
import io.github.nuke.oss.app.tiktok.feature.playback.LongVideoNotice
import io.github.nuke.oss.app.tiktok.feature.screen.ControlOpacity
import io.github.nuke.oss.core.FeatureState
import io.github.nuke.oss.designsystem.NukeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "en-rUS-w360dp-h780dp")
class OptionEditorsTest {
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
    private var saved: Map<String, Any>? = null

    @Test fun fourVisibleOpacitySlidersKeepTheirRangesAndSaveTogether() {
        open(ControlOpacity.ID, ControlOpacity.OPTIONS)
        val sliders = nodes().filter { SemanticsActions.SetProgress in it }
        assertEquals(4, sliders.size)
        for (option in ControlOpacity.OPTIONS.filterIsInstance<NumberOption>()) {
            val title = activity.getString(optionLabel(ControlOpacity.ID, option.key)!!.title)
            val slider = sliders.single { title in it[SemanticsProperties.ContentDescription] }
            val info = slider[SemanticsProperties.ProgressBarRangeInfo]
            assertEquals(option.min.toFloat()..option.max.toFloat(), info.range)
            assertEquals((option.max - option.min).toInt() - 1, info.steps)
            assertEquals("100%", slider[SemanticsProperties.StateDescription])
            assertTrue(slider[SemanticsActions.SetProgress].action!!.invoke(0f))
        }
        assertNull(saved)
        click(R.string.home_save)
        assertEquals(mapOf("bottom" to 1L, "caption" to 0L, "top" to 1L, "right" to 0L), saved)
    }

    @Test fun changingTheCaptionShowsTheNearestPercentAndCancelDiscardsIt() {
        open(ControlOpacity.ID, ControlOpacity.OPTIONS)
        val title = activity.getString(R.string.host_option_opacity_caption)
        fun caption() = nodes().single { it.getOrNull(SemanticsProperties.ContentDescription)?.contains(title) == true }
        assertTrue(caption()[SemanticsActions.SetProgress].action!!.invoke(37.8f))
        assertEquals("38%", caption()[SemanticsProperties.StateDescription])
        click(R.string.home_cancel)
        assertNull(saved)
    }

    @Test fun otherNumbersStillOpenTheTextEditor() {
        open(LongVideoNotice.ID, LongVideoNotice.OPTIONS)
        assertTrue(nodes().none { SemanticsActions.SetProgress in it })
        click(R.string.host_option_long_video_minutes)
        assertTrue(nodes().any { SemanticsActions.SetText in it })
    }

    private fun open(id: String, options: List<Option>) {
        val feature = HostFeature(id, true, FeatureState.ACTIVE, options = options.map { OptionEntry(it, it.defaultValue(), null) })
        activity.setContent {
            NukeTheme {
                FeatureOptionsDialog(
                    feature, activity.getString(featureLabels.getValue(id).title),
                    onSave = {
                        saved = it
                        true
                    },
                    onDismiss = {},
                    loadContacts = { error("No contacts") },
                )
            }
        }
    }

    private fun click(label: Int) {
        val button = nodes().single { node ->
            node.getOrNull(SemanticsProperties.Text)?.any { it.text == activity.getString(label) } == true
        }
        assertTrue(button[SemanticsActions.OnClick].action!!.invoke())
    }

    private fun nodes(): List<SemanticsConfiguration> {
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        val decor = ShadowDialog.getLatestDialog().window!!.decorView as ViewGroup
        val root = decor.descendants.filterIsInstance<ViewRootForTest>().single()
        return root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
            .filterNot { it.boundsInRoot.isEmpty }
            .map { it.config }
    }
}
