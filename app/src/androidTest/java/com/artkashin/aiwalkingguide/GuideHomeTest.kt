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

    private fun more() {
        compose.onNodeWithContentDescription("Настройки").performClick()
        compose.onNodeWithText("Дополнительно").performScrollTo().performClick()
    }

    @Test fun oneStartAndOneSettingsEntry() {
        compose.onNodeWithText("Гид рядом").assertIsDisplayed()
        compose.onNodeWithText("Начать прогулку").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithTag("persistent-player").assertDoesNotExist()
        compose.onAllNodes(hasClickAction()).assertCountEquals(2)
        compose.onNodeWithContentDescription("Настройки").performClick()
        for(title in listOf("ChatGPT","Очки M02S","Слушать группой","Автогид","Дополнительно"))
            compose.onNodeWithText(title).assertHasClickAction()
        for(title in listOf("Что на фото?","Музей","Мои очки","Настройки гида","GPT-Live · эксперимент"))
            compose.onNodeWithText(title).assertDoesNotExist()
        compose.onNodeWithText("ChatGPT").performClick()
        compose.onNodeWithText("Голосовой режим").assertIsDisplayed()
        compose.onNodeWithText("← Настройки").performClick()
        compose.onNodeWithText("← На главную").performClick()
        compose.onNodeWithText("Начать прогулку").assertIsDisplayed()
    }

    @Test fun groupIsOptInAndGlassesUseSavedChoice() {
        val prefs=WalkOptions.store(compose.activity)
        val before=prefs.all
        try {
            prefs.edit().remove("group").putBoolean("photos",false).putString("model","LIVE").apply()
            compose.onNodeWithContentDescription("Настройки").performClick()
            compose.onNodeWithText("Слушать группой").performClick()
            compose.onNode(isToggleable()).assertIsOff().performClick()
            compose.runOnIdle {
                val walk=WalkOptions.read(prefs)
                check(walk.share && !walk.useGlasses && walk.model==GuideVoice.REALTIME)
            }
            compose.onNodeWithText("← Настройки").performClick()
            compose.onNodeWithText("Очки M02S").performClick()
            compose.onNode(isToggleable()).assertIsOff().performClick()
            compose.onNodeWithText("Проверить и выбрать очки").assertExists()
            compose.runOnIdle { check(WalkOptions.read(prefs).useGlasses) }
            compose.onNodeWithText("← Настройки").performClick()
            compose.onNodeWithText("Слушать группой").performClick()
            compose.onNode(isToggleable()).assertIsOn().performClick()
            compose.runOnIdle { check(!WalkOptions.read(prefs).share) }
        } finally {
            val edit=prefs.edit()
            for(key in listOf("group","photos","model")) when(val value=before[key]) {
                is Boolean -> edit.putBoolean(key,value)
                is String -> edit.putString(key,value)
                else -> edit.remove(key)
            }
            edit.apply()
        }
    }

    @Test fun emptyRouteHasAnActionAndBackReturnsHome() {
        more()
        compose.onNodeWithText("По маршруту").performClick()
        compose.onNodeWithText("Выберите прогулку").assertIsDisplayed()
        compose.onNodeWithText("Открыть файл").performScrollTo().assertHasClickAction()
        compose.onNodeWithText("Пример · Париж без сети").performScrollTo().performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithText("Начать прогулку").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("1. Эйфелева башня").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Закрыть").performClick()
        compose.onNodeWithText("Найти места рядом").performScrollTo().assertHasClickAction()
        compose.onNodeWithText("← Настройки").performClick()
        compose.onNodeWithText("← Настройки").performClick()
        compose.onNodeWithText("← На главную").performClick()
        compose.onNodeWithText("Начать прогулку").assertIsDisplayed()
    }

    @Test fun historyIsSecondary() {
        more()
        compose.onNodeWithText("Истории").performClick()
        compose.onNodeWithText("Истории прогулки").assertIsDisplayed()
        compose.onNodeWithText("← Настройки").performClick()
        compose.onNodeWithText("← Настройки").performClick()
        compose.onNodeWithText("← На главную").performClick()
        compose.onNodeWithText("Начать прогулку").assertIsDisplayed()
    }

    @Test fun soundSetupIsReachableWithoutAccountOrInstalledVoice() {
        more()
        compose.onNodeWithText("Русская озвучка").assertIsDisplayed()
        compose.onNodeWithText("Обновить список голосов").performScrollTo().assertHasClickAction()
        compose.onNodeWithText("Настроить русский голос").performScrollTo().assertHasClickAction()
    }

    @Test fun geminiSetupIsVisibleButOptInOnStandardApp() {
        more()
        compose.onNodeWithText("Подключить Gemini TTS").performScrollTo().performClick()
        compose.onNodeWithText("Ключ Gemini API").performScrollTo().assertIsDisplayed()
        val enable = compose.onNodeWithText("Включить Gemini")
        enable.performScrollTo().assertIsNotEnabled()
        val key = compose.onNodeWithText("Ключ Gemini API")
        key.performTextReplacement("short")
        compose.onNodeWithText("Проверьте ключ.", substring = true).assertExists()
        enable.assertIsNotEnabled()
        val dotted = "AQ." + "fixture_7-".repeat(5)
        key.performTextReplacement(dotted + ".")
        enable.assertIsNotEnabled()
        key.performTextReplacement("  $dotted  ")
        val speaker = requireNotNull((compose.activity.application as GuideApp).guide.speechSettings)
        try {
            compose.runOnIdle { check(!speaker.gemini.enabled) }
            // Keep the tap clear of the temporary snackbar at the bottom of the screen.
            compose.onNodeWithText("Обновить список голосов").performScrollTo()
            enable.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            compose.waitUntil(5000) { speaker.gemini.enabled }
            compose.onNodeWithText("Ключ Gemini API").assertDoesNotExist()
            compose.onNodeWithText("Gemini включён на этот сеанс.", substring = true).assertExists()
            compose.runOnIdle { check(speaker.gemini.enabled) }
            compose.onNodeWithText("Отключить Gemini")
                .performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            compose.runOnIdle { check(!speaker.gemini.enabled) }
        } finally {
            compose.runOnIdle { speaker.gemini.disable() }
        }
    }

    @Test fun comparingVoicesDoesNotSwitchNarratorOrForgetGemini() {
        val guide = (compose.activity.application as GuideApp).guide
        val speaker = requireNotNull(guide.speechSettings)
        val saved = speaker.cloud
        val trial = if (saved.voice == "Puck") "Kore" else "Puck"
        // No synthesis or network call. Only visit the selector with a synthetic session.
        try {
            compose.runOnIdle { speaker.gemini.enable("fixture".repeat(4), true) }
            more()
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
            compose.onNodeWithText("Отключить Gemini").performScrollTo().assertIsDisplayed().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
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

    private fun checkScrollBounds() {
        val top = compose.onNodeWithTag("guide-toolbar").fetchSemanticsNode().boundsInRoot
        val content = compose.onNodeWithTag("guide-viewport").fetchSemanticsNode().boundsInRoot
        val player = compose.onNodeWithTag("persistent-player").fetchSemanticsNode().boundsInRoot
        check(content.height > 0 && content.top >= top.bottom - 1 && content.bottom <= player.top + 1) {
            "Content $content overlaps toolbar $top or player $player"
        }
    }

    @Test fun replayRunsWithoutLocationOrAccount() {
        more()
        compose.onNodeWithText("Запустить GPS-реплей без сети").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("persistent-player").assertDoesNotExist()
        compose.onNodeWithText("Русская озвучка").assertIsNotDisplayed()
        compose.onNodeWithText("Запустить GPS-реплей без сети").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        val guide = (compose.activity.application as GuideApp).guide
        compose.waitUntil(5000) { guide.state.value.replay }
        compose.waitForIdle()
        compose.onNodeWithText("GPS-реплей (не реальная позиция): найден=true, после завершения молчание=true, при отклонении найден=true. Выйти: начните обычную прогулку.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Спросить").assertIsNotEnabled()
        checkScrollBounds()
        compose.onNodeWithText("О месте и маршруте").performScrollTo().assertIsDisplayed()
        checkScrollBounds()
    }
}
