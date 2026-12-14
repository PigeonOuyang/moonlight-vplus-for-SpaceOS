package com.limelight.spatial

import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.view.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.preference.ListPreference
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.limelight.KeyboardTestScenario
import com.limelight.PcView
import com.limelight.R
import com.limelight.gamemenu.GameMenu
import com.limelight.nvstream.http.NvApp
import com.limelight.preferences.CustomResolutionsStore
import com.limelight.preferences.DisplayChoicePreference
import com.limelight.preferences.PreferenceConfiguration
import com.limelight.preferences.ResolutionPresets
import com.limelight.preferences.StreamSettings
import com.limelight.preferences.restoreSettingsPreferences
import com.limelight.preferences.snapshotSettingsPreferences
import com.limelight.utils.AppActionSheet
import com.pico.spatial.core.platform.SpatialBuild
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the actual embedded settings and stream action sheets without a host. */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class SpaceOsDisplayChoiceMenusTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var preferences: SharedPreferences
    private lateinit var customPreferences: SharedPreferences
    private lateinit var originalPreferences: Map<String, *>
    private lateinit var originalCustomPreferences: Map<String, *>

    @Before fun prepare() {
        assumeTrue(SpatialBuild.isSpatialPlatform())
        preferences = PreferenceManager.getDefaultSharedPreferences(context)
        customPreferences = context.getSharedPreferences("custom_resolutions", Context.MODE_PRIVATE)
        originalPreferences = snapshotSettingsPreferences(preferences)
        originalCustomPreferences = snapshotSettingsPreferences(customPreferences)
        assertTrue(preferences.edit()
            .putString(PreferenceConfiguration.RESOLUTION_PREF_STRING, "2560x1440")
            .putString(PreferenceConfiguration.FPS_PREF_STRING, "90").commit())
        CustomResolutionsStore.save(context, ResolutionPresets.values)
    }

    @After fun restore() {
        if (::originalPreferences.isInitialized) {
            restoreSettingsPreferences(customPreferences, originalCustomPreferences)
            restoreSettingsPreferences(preferences, originalPreferences)
        }
    }

    @Test fun settingsGroupsExpandInPlaceAndOnlySaveAChosenResolution() {
        ActivityScenario.launch(PcView::class.java).use { scenario ->
            openSettings(scenario)
            var originalDialog: Dialog? = null
            scenario.onActivity {
                val fragment = fragment(it)
                val pref = checkNotNull(fragment.findPreference<DisplayChoicePreference>(PreferenceConfiguration.RESOLUTION_PREF_STRING))
                ResolutionPresets.values.forEach { size ->
                    assertNull(pref.descriptionFor(size.toString()))
                }
                showPreference(fragment, PreferenceConfiguration.RESOLUTION_PREF_STRING)
                originalDialog = settingsDialog(fragment)
            }
            assertGroupState("21:9", false)
            compose.onNodeWithText("21:9").performClick()
            assertEquals("2560x1440", preferences.getString(PreferenceConfiguration.RESOLUTION_PREF_STRING, null))
            scenario.onActivity { assertSame(originalDialog, settingsDialog(fragment(it))) }
            for (value in listOf("3440×1440", "3840×1600", "5120×2160")) {
                assertDimensionOnce(value)
            }
            assertGroupState("21:9", true)
            compose.onNodeWithText("21:9").performClick()
            compose.onAllNodesWithText("3440×1440").assertCountEquals(0)
            scenario.onActivity { assertSame(originalDialog, settingsDialog(fragment(it))) }
            assertGroupState("21:9", false)

            scenario.onActivity { pressBack(checkNotNull(originalDialog)) }
            compose.waitForIdle()
            scenario.onActivity { assertNull(settingsDialog(fragment(it))) }
            assertEquals("2560x1440", preferences.getString(PreferenceConfiguration.RESOLUTION_PREF_STRING, null))
            scenario.onActivity { showPreference(fragment(it), PreferenceConfiguration.RESOLUTION_PREF_STRING) }
            assertGroupState("21:9", false)
            compose.onNodeWithText("21:9").performClick()
            scrollToChoice("3840×1600")
            compose.onNodeWithText("3840×1600").performClick()
            compose.waitForIdle()
            assertEquals("3840x1600", preferences.getString(PreferenceConfiguration.RESOLUTION_PREF_STRING, null))
        }
    }

    @Test fun settingsOfferAllFourFrameRatesAndOnly60HasAMarker() {
        ActivityScenario.launch(PcView::class.java).use { scenario ->
            openSettings(scenario)
            var marked60 = ""
            scenario.onActivity {
                val fragment = fragment(it)
                val pref = checkNotNull(fragment.findPreference<DisplayChoicePreference>(PreferenceConfiguration.FPS_PREF_STRING))
                val values = pref.entryValues.map(CharSequence::toString)
                assertEquals(listOf("30", "45", "60", "90"), values)
                val marker = it.getString(R.string.display_frame_rate_above_refresh_rate_marker)
                values.forEachIndexed { index, value ->
                    assertEquals(value == "60", pref.entries[index].toString().endsWith(marker))
                    assertTrue(value in pref.enabledValues)
                }
                marked60 = pref.entries[values.indexOf("60")].toString()
                showPreference(fragment, PreferenceConfiguration.FPS_PREF_STRING)
            }
            compose.onNodeWithText(marked60).assertIsDisplayed().performClick()
            compose.waitForIdle()
            assertEquals("60", preferences.getString(PreferenceConfiguration.FPS_PREF_STRING, null))
        }
    }

    @Test fun streamGroupsExpandInPlaceWithNoRepeatedDimensionsAndKeepControllerFocus() {
        KeyboardTestScenario.launch().use { scenario ->
            var menu: GameMenu? = null
            var originalDialog: Dialog? = null
            scenario.onActivity {
                menu = GameMenu(it, NvApp("app", 1, false), checkNotNull(it.conn), null) {}
                showMenuSheet(checkNotNull(menu), "showResolutionSheet")
                originalDialog = childDialog(checkNotNull(menu))
            }
            assertGroupState("21:9", false)
            compose.onNodeWithText("21:9").performClick()
            assertDimensionOnce("3440×1440")
            scenario.onActivity { assertSame(originalDialog, childDialog(checkNotNull(menu))) }
            assertGroupState("21:9", true)
            compose.onNodeWithText("21:9").performClick()
            compose.onAllNodesWithText("3440×1440").assertCountEquals(0)
            assertGroupState("21:9", false)
            compose.onNodeWithText("21:9").requestFocus().performKeyInput { pressKey(Key.Enter) }
            assertGroupState("21:9", true)
            compose.onNodeWithText("21:9").assertIsFocused()
            scenario.onActivity { assertSame(originalDialog, childDialog(checkNotNull(menu))) }
            scenario.onActivity {
                childDialog(checkNotNull(menu)).cancel()
                showMenuSheet(checkNotNull(menu), "showFrameRateSheet")
            }
            val marker = context.getString(R.string.display_frame_rate_above_refresh_rate_marker)
            compose.onNodeWithText("60 $marker").assertIsDisplayed()
            compose.onNode(hasText("90") and SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
                .assertIsDisplayed()
            compose.onAllNodesWithText("90 $marker").assertCountEquals(0)
            scenario.onActivity { checkNotNull(menu).dismiss() }
        }
    }

    private fun openSettings(scenario: ActivityScenario<PcView>) {
        scenario.onActivity { assertTrue(it.openEmbeddedSettings()) }
        compose.waitUntil(15_000) {
            var ready = false
            scenario.onActivity {
                val fragment = it.supportFragmentManager.findFragmentById(R.id.preference_container)
                    as? StreamSettings.SettingsFragment
                ready = fragment?.findPreference<DisplayChoicePreference>(PreferenceConfiguration.RESOLUTION_PREF_STRING) != null
            }
            ready
        }
    }

    private fun fragment(activity: PcView): StreamSettings.SettingsFragment =
        activity.supportFragmentManager.findFragmentById(R.id.preference_container) as StreamSettings.SettingsFragment

    private fun showPreference(fragment: StreamSettings.SettingsFragment, key: String) {
        val pref = checkNotNull(fragment.findPreference<DisplayChoicePreference>(key))
        StreamSettings.SettingsFragment::class.java.getDeclaredMethod("showListChoiceSheet",
            ListPreference::class.java, Integer::class.java, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(fragment, pref, null, false)
    }

    private fun assertGroupState(label: String, expanded: Boolean) {
        scrollToChoice(label)
        compose.onNodeWithText(label).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
                context.getString(if (expanded) R.string.display_resolution_group_expanded else R.string.display_resolution_group_collapsed))
        )
    }

    private fun scrollToChoice(label: String) {
        compose.onNodeWithTag(AppActionSheet.ACTION_LIST_TEST_TAG).performScrollToNode(hasText(label))
    }

    private fun assertDimensionOnce(value: String) {
        scrollToChoice(value)
        compose.onAllNodesWithText(value).assertCountEquals(1)
        val row = compose.onNodeWithText(value).assertIsDisplayed().fetchSemanticsNode()
        assertEquals(1, row.config[SemanticsProperties.Text].count { it.text == value })
    }

    private fun settingsDialog(fragment: StreamSettings.SettingsFragment): Dialog? =
        StreamSettings.SettingsFragment::class.java.getDeclaredField("settingsChoiceDialog")
            .apply { isAccessible = true }.get(fragment) as? Dialog

    private fun showMenuSheet(menu: GameMenu, name: String) {
        GameMenu::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(menu)
    }

    private fun childDialog(menu: GameMenu): Dialog =
        GameMenu::class.java.getDeclaredField("activeChildDialog").apply { isAccessible = true }.get(menu) as Dialog

    private fun pressBack(dialog: Dialog) {
        dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_B))
        dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_B))
    }
}
