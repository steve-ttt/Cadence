package tech.thorley.cadence

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
        composeRule.onNodeWithText("Import ebook").assertIsDisplayed()

        composeRule.onNodeWithText("Settings").performClick()
        composeRule.onNodeWithText("TTS Provider").assertIsDisplayed()
        composeRule.onNodeWithText("Preview voice").assertIsDisplayed()
        composeRule.onNodeWithText("Phase 2 Providers").assertIsDisplayed()
    }
}
