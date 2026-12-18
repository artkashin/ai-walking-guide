package com.artkashin.aiwalkingguide

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class GuideHomeTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    @org.junit.After fun leaveReplay() {
        compose.runOnIdle { (compose.activity.application as GuideApp).guide.exitReplay() }
    }

    @Test fun homeShowsThreeActionsWithoutOpeningAnIdlePlayer() {
        compose.onNodeWithText("Гид рядом").assertIsDisplayed()
        for (title in listOf("Что рядом?", "По маршруту", "Что на фото?")) {
            compose.onNodeWithText(title).assertIsDisplayed().assertHasClickAction()
        }
        compose.onNodeWithTag("persistent-player").assertDoesNotExist()
        compose.onNodeWithText("Настройки").assertDoesNotExist()
        compose.onNodeWithText("Что рядом?").performClick()
        compose.onNodeWithText("Начать прогулку").assertIsDisplayed()
        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithText("По маршруту").assertIsDisplayed()
    }

    @Test fun emptyRouteHasAnActionAndBackReturnsHome() {
        compose.onNodeWithText("По маршруту").performClick()
        compose.onNodeWithText("Выберите прогулку").assertIsDisplayed()
        compose.onNodeWithText("Открыть файл").performScrollTo().assertHasClickAction()
        compose.onNodeWithText("Пример · Париж без сети").performScrollTo().performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithText("Начать прогулку").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("1. Эйфелева башня").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Закрыть").performClick()
        compose.onNodeWithText("Найти места рядом").performScrollTo().assertHasClickAction()
        compose.onNodeWithText("← На главную").performClick()
        compose.onNodeWithText("Что рядом?").assertIsDisplayed()
    }

    @Test fun historyIsSecondary() {
        compose.onNodeWithContentDescription("Ещё").performClick()
        compose.onNodeWithText("Истории").performClick()
        compose.onNodeWithText("Истории прогулки").assertIsDisplayed()
        compose.onNodeWithText("← На главную").performClick()
        compose.onNodeWithText("Что на фото?").assertIsDisplayed()
    }

    @Test fun soundSetupIsReachableWithoutAccountOrInstalledVoice() {
        compose.onNodeWithContentDescription("Ещё").performClick()
        compose.onNodeWithText("Настройки").performClick()
        compose.onNodeWithText("Русская озвучка").assertIsDisplayed()
        compose.onNodeWithText("Обновить список голосов").performScrollTo().assertHasClickAction()
        compose.onNodeWithText("Настроить русский голос").performScrollTo().assertHasClickAction()
    }

    @Test fun geminiSetupIsVisibleButOptInOnStandardApp() {
        compose.onNodeWithContentDescription("Ещё").performClick()
        compose.onNodeWithText("Настройки").performClick()
        compose.onNodeWithText("Подключить Gemini TTS").performScrollTo().performClick()
        compose.onNodeWithText("Ключ Gemini API").performScrollTo().assertIsDisplayed()
        val enable = compose.onNodeWithText("Включить на этот сеанс")
        enable.performScrollTo().assertIsNotEnabled()
        val key = compose.onNodeWithText("Ключ Gemini API")
        key.performTextReplacement("short")
        compose.onNodeWithText("Проверьте ключ.", substring = true).assertExists()
        enable.assertIsNotEnabled()
        key.performTextReplacement("  " + "fixture".repeat(4) + "  ")
        compose.onNodeWithText("Отметьте оба флажка", substring = true).assertExists()
        val free = compose.onNodeWithText("Я проверил Free Tier", substring = true)
        val allow = compose.onNodeWithText("Разрешаю отправлять в Google", substring = true)
        free.assertIsOff().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        free.assertIsOn()
        compose.onNodeWithText("Для озвучки нужно разрешить", substring = true).assertExists()
        enable.assertIsNotEnabled()
        allow.assertIsOff().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        enable.assertIsEnabled()
        free.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.onNodeWithText("Подтвердите бесплатный тариф", substring = true).assertExists()
        enable.assertIsNotEnabled()
        compose.onNodeWithText("Скрыть настройки Gemini TTS").performScrollTo().performClick()
        compose.onNodeWithText("Ключ Gemini API").assertDoesNotExist()
    }

    @Test fun comparingVoicesDoesNotSwitchNarratorOrForgetGemini() {
        val guide = (compose.activity.application as GuideApp).guide
        val speaker = requireNotNull(guide.speechSettings)
        val saved = speaker.cloud
        val trial = if (saved.voice == "Puck") "Kore" else "Puck"
        // No synthesis or network call. Only visit the selector with a synthetic session.
        try {
            compose.runOnIdle { speaker.gemini.enable("fixture".repeat(4), true, true) }
            compose.onNodeWithContentDescription("Ещё").performClick()
            compose.onNodeWithText("Настройки").performClick()
            compose.onNodeWithText(saved.voice).assertIsSelected()
            // Leave room under the chip for the app's temporary snackbar on small emulators.
            compose.onNodeWithText("Проверить звук").performScrollTo()
            compose.onNodeWithText(trial).performScrollTo().assertIsDisplayed().performClick()
            compose.onNodeWithText(trial).assertIsSelected()
            compose.onNodeWithText("Применить голос").performScrollTo().assertIsEnabled()
            compose.onNodeWithText("Офлайн").performScrollTo().assertIsDisplayed().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            compose.runOnIdle { check(speaker.gemini.enabled && speaker.cloud == saved) }
            compose.onNodeWithText("Gemini").performScrollTo().assertIsDisplayed().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            compose.onNodeWithText(trial).assertIsSelected()
            compose.onNodeWithText("Применить голос").performScrollTo().assertIsDisplayed().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            compose.runOnIdle { check(speaker.cloud.voice == trial) }
            compose.onNodeWithText("Отключить Gemini и вернуться к офлайн-голосу").performScrollTo().assertIsDisplayed().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            compose.onNodeWithText("Подключить Gemini TTS").assertExists()
            compose.runOnIdle { check(!speaker.gemini.enabled) }
        } finally {
            compose.runOnIdle {
                speaker.cloud = saved
                speaker.gemini.disable()
                guide.refreshVoice()
            }
        }
    }

    @Test fun replayRunsWithoutLocationOrAccount() {
        compose.onNodeWithContentDescription("Ещё").performClick()
        compose.onNodeWithText("Настройки").performClick()
        compose.onNodeWithText("Запустить GPS-реплей без сети").performScrollTo().assertIsDisplayed().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        val guide = (compose.activity.application as GuideApp).guide
        compose.waitUntil(5000) { guide.state.value.replay }
        compose.waitForIdle()
        compose.onNodeWithText("GPS-реплей (не реальная позиция): найден=true, после завершения молчание=true, при отклонении найден=true. Выйти: начните обычную прогулку.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Спросить").performClick()
        compose.onNodeWithText("Вопрос гиду").performTextInput("Где мы?")
        compose.onNodeWithText("Отменить вопрос").performScrollTo().performClick()
        compose.onNodeWithText("Спросить").performClick()
        compose.onNodeWithText("Где мы?").assertDoesNotExist()
    }
}
