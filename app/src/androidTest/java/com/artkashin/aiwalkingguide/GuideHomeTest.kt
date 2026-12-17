package com.artkashin.aiwalkingguide

import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class GuideHomeTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    @Test fun homeAndMuseumRequireExplicitActions() {
        compose.onNodeWithText("Гид рядом").assertIsDisplayed()
        val dir=requireNotNull(InstrumentationRegistry.getArguments().getString("additionalTestOutputDir"))
        val image=compose.onRoot().captureToImage().asAndroidBitmap()
        java.io.File(dir,"walk-before.png").outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
        compose.onNodeWithText("Начать прогулку").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Музей",useUnmergedTree=true).performClick()
        compose.onNodeWithTag("persistent-player").assertIsDisplayed()
        compose.onNodeWithText("Название музея или зала").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Выбрать фотографию").performScrollTo().assertIsDisplayed()
    }
    @Test fun replayRunsWithoutLocationOrAccount() {
        compose.onNodeWithText("Настройки",useUnmergedTree=true).performClick()
        compose.onNodeWithText("Запустить GPS-реплей без сети").performScrollTo().performClick()
        compose.onNodeWithText("GPS-реплей (не реальная позиция): найден=true, после завершения молчание=true, при отклонении найден=true. Выйти: начните обычную прогулку.").performScrollTo().assertIsDisplayed()
    }
    @Test fun questionAndHistoryOpenDirectlyAndQuestionCancels() {
        compose.onNodeWithText("Маршрут").assertIsDisplayed()
        compose.onNodeWithText("Спросить").assertIsDisplayed().performClick()
        compose.onNodeWithText("Вопрос гиду").performTextInput("Что рядом?")
        compose.onNodeWithText("Отменить вопрос").performScrollTo().performClick()
        compose.onNodeWithText("Истории").assertIsDisplayed().performClick()
        compose.onNodeWithText("Истории прогулки").assertIsDisplayed()
        compose.onNodeWithTag("persistent-player").assertIsDisplayed()
        compose.onNodeWithText("← Прогулка").performClick()
        compose.onNodeWithText("Спросить").performClick()
        compose.onNodeWithText("Что рядом?").assertDoesNotExist()
    }
}
