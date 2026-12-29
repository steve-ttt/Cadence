package tech.thorley.cadence

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CadenceInstrumentationTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun launchesLibraryAndNavigatesToSettingsWithPreviewVoiceAndComingSoonSlots() {
        composeRule.onNodeWithText("Cadence").assertIsDisplayed()
        composeRule.onNodeWithText("Import ebook", useUnmergedTree = true).assertExists()

        composeRule.onNodeWithText("Settings").performClick()
        composeRule.onNodeWithText("TTS Provider").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasText("Preview voice"))
        composeRule.onNodeWithText("Preview voice", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasText("Phase 2 Providers"))
        composeRule.onNodeWithText("Phase 2 Providers", useUnmergedTree = true).assertIsDisplayed()
    }
}
