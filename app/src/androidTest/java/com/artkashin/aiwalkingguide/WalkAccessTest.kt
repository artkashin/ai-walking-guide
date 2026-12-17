package com.artkashin.aiwalkingguide

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.artkashin.aiwalkingguide.tour.GuideState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class WalkAccessTest {
    @get:Rule val compose = createComposeRule()

    @Test fun returningWalkConfirmsBillingAndAutomaticNarrationInOneDialog() {
        var confirmations = 0
        compose.setContent {
            var start by remember { mutableStateOf(false) }
            MaterialTheme {
                androidx.compose.material3.Button(onClick = { start = true }) { androidx.compose.material3.Text("Начать прогулку") }
                if (start) AccessDialog(
                    GuideState(connected = true, planEnabled = true, model = "fixture", voiceReady = true),
                    AccessRequest.WALK, searchConsent = true, onDismiss = { start = false }, onExitReplay = {},
                    onAuth = {}, onCancelAuth = {}, onModels = {}, onVoice = {}, onUsage = {},
                    onConfirm = { confirmed, gpsOnly ->
                        assertEquals(true, confirmed)
                        assertFalse(gpsOnly)
                        confirmations++
                        start = false
                    }
                )
            }
        }
        compose.onNodeWithText("Начать прогулку").performClick()
        compose.onNodeWithText("Подтвердите, что дополнительные кредиты", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Подтвердить и начать").performClick()
        compose.runOnIdle { assertEquals(1, confirmations) }
    }
}
