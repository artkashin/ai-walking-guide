package com.artkashin.aiwalkingguide

import androidx.test.core.app.ActivityScenario
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Test

class LivePriorityTest {
    @Test fun spokenStopCancelsRefinementAndAllowsNextQuestion() {
        val type = LiveWalkActivity::class.java
        fun field(name: String) = type.getDeclaredField(name).apply { isAccessible = true }
        val receive = type.getDeclaredMethod("receive",Boolean::class.javaPrimitiveType,String::class.java)
            .apply { isAccessible = true }
        ActivityScenario.launch(type).use { scenario ->
            scenario.onActivity { activity ->
                val job = Job()
                field("lookup").set(activity,job)
                field("previousInput").setBoolean(activity,true)
                (field("search").get(activity) as QuestionSearch).claim()
                receive.invoke(activity,true,"Останови ")
                receive.invoke(activity,true,"поиск!")
                assertTrue(job.isCancelled)
                assertTrue((field("search").get(activity) as QuestionSearch).stopped)
                assertEquals("",field("delegation").get(activity))
                receive.invoke(activity,true,"Расскажи о музее")
                assertFalse((field("search").get(activity) as QuestionSearch).stopped)
            }
        }
    }

    @Test fun resolvesKnownPlaceAndShortQuestionBeforeWebAndHonorsDisabledSearch() {
        val type = LiveWalkActivity::class.java
        fun field(name: String) = type.getDeclaredField(name).apply { isAccessible = true }
        val receive = type.getDeclaredMethod("receive",Boolean::class.javaPrimitiveType,String::class.java)
            .apply { isAccessible = true }
        // No API key, account, active WebRTC session or microphone. Tests use the bundled Odense catalogue.
        ActivityScenario.launch(LiveWalkActivity::class.java).use { activity ->
            fun question(text: String, web: Boolean, token: String) {
                lateinit var job: Job
                activity.onActivity {
                    field("internet").setBoolean(it,web)
                    receive.invoke(it,true,text)
                    field("delegation").set(it,token)
                    job = field("lookup").get(it) as Job
                }
                kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(10000L) { job.join() } }
                assertFalse(job.isCancelled)
                activity.onActivity {
                    assertEquals("Coworking Plus",field("subject").get(it))
                    val search = field("search").get(it) as QuestionSearch
                    assertFalse(search.attempted)
                    assertTrue("Expected a local source", (field("links").get(it) as Set<*>).contains("https://coworkingplus.dk/om-os/"))
                    receive.invoke(it,false,"Ответ по карточке.")
                }
            }
            question("Что находится в Коворкинг Плюс?",true,"first")
            question("А кто там работает?",true,"second")
            question("Обнови информацию",false,"third")
            question("Не ищи в интернете, какие компании там работают?",true,"fourth")
        }
    }
}
