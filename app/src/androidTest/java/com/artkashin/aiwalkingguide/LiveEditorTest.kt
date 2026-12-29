package com.artkashin.aiwalkingguide

import androidx.test.core.app.ActivityScenario
import org.junit.Assert.*
import org.junit.Test

class LiveEditorTest {
    @Test fun syntheticVoiceTurnsEditWithoutOpeningAMicrophoneOrCallingTheNetwork() {
        val type = LiveRuntime::class.java
        val receive = type.getDeclaredMethod("receive", Boolean::class.javaPrimitiveType, String::class.java)
            .apply { isAccessible = true }
        val editor = type.getDeclaredField("voicePlace").apply { isAccessible = true }
        ActivityScenario.launch(LiveWalkActivity::class.java).use { activity ->
            fun say(user: Boolean, text: String) {
                activity.onActivity { receive.invoke(it.runtime,user,text) }
            }
            fun waitFor(condition: (LivePlaceDraft?) -> Boolean) {
                repeat(100) {
                    var ok = false
                    activity.onActivity { ok = condition((editor.get(it.runtime) as LivePlaceVoice).draft) }
                    if (ok) return
                    Thread.sleep(60)
                }
                fail("No editor transition")
            }
            say(true,"Расскажи о Коворкинг Плюс")
            say(false,"Первая деталь.")
            say(true,"А что там ещё?")
            say(false,"Вторая деталь.")
            say(true,"Сделай досто")
            say(true,"примечательность Coworking Plus")
            waitFor { it?.title == "Coworking Plus" && it.answer.contains("Первая") && it.answer.contains("Вторая") }
            say(false,"Сохрани")
            say(true,"Замени на В основном безвредна")
            waitFor { it?.answer == "В основном безвредна" && it.base.contains("Smith") }
            say(true,"Отмени")
            waitFor { it == null }
        }
    }
}
