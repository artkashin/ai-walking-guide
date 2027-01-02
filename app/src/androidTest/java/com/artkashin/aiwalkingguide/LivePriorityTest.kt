package com.artkashin.aiwalkingguide

import androidx.test.core.app.ActivityScenario
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Test

class LivePriorityTest {
    @Test fun packagedLocalGuideWordRejectsSilenceWithoutOpeningAMicrophone() = kotlinx.coroutines.runBlocking {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val input = kotlinx.coroutines.channels.Channel<AddressSample>(2)
        val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
        val silent = java.util.Base64.getEncoder().encodeToString(ByteArray(GuideWord.samples*2))
        input.send(AddressSample(8,silent))
        input.send(AddressSample(8,silent,true))
        input.close()
        val photos = mutableListOf<Pair<Int,Boolean>>()
        val replies = mutableListOf<Pair<Int,Boolean>>()
        kotlinx.coroutines.withTimeout(60_000L) {
            LiveWake(context).classify(input,ready,photo={ ticket,allowed -> photos.add(ticket to allowed) }) { ticket,accepted -> replies.add(ticket to accepted) }
        }
        assertTrue(ready.isCompleted)
        assertEquals(listOf(8 to false),replies)
        assertEquals(listOf(8 to false),photos)
    }

    @Test fun earlyDelegationSurvivesFirstTranscriptAndDebounce() {
        val type = LiveRuntime::class.java
        fun field(name: String) = type.getDeclaredField(name).apply { isAccessible = true }
        val receive = type.getDeclaredMethod("receive",Boolean::class.javaPrimitiveType,String::class.java)
            .apply { isAccessible = true }
        ActivityScenario.launch(LiveWalkActivity::class.java).use { scenario ->
            scenario.onActivity { screen ->
                val activity = screen.runtime
                val job = Job()
                field("lookup").set(activity,job)
                field("delegation").set(activity,"early-id")
                receive.invoke(activity,true,"Поищи в ")
                receive.invoke(activity,true,"интернете")
                assertTrue(job.isCancelled)
                assertEquals("early-id",field("delegation").get(activity))
                (field("lookup").get(activity) as Job).cancel()
            }
        }
    }

    @Test fun transportLossReleasesTheCallButKeepsTheWalkUntilStop() {
        val type = LiveRuntime::class.java
        fun field(name: String) = type.getDeclaredField(name).apply { isAccessible = true }
        val lost = type.getDeclaredMethod("lostConnection",Int::class.javaPrimitiveType,Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
        ActivityScenario.launch(LiveWalkActivity::class.java).use { scenario ->
            scenario.onActivity { screen ->
                val activity = screen.runtime
                val job = Job()
                field("lookup").set(activity,job)
                field("armed").setBoolean(activity,true)
                field("share").setBoolean(activity,true)
                field("activeId").setInt(activity,42)
                field("readyAt").setLong(activity,1L)
                val memory = field("memory").get(activity) as WalkMemory
                memory.observe("Мы зашли внутрь")
                lost.invoke(activity,41,true)
                assertFalse(job.isCancelled)
                lost.invoke(activity,42,true)
                assertTrue(job.isCancelled)
                assertTrue(activity.recovering)
                assertTrue(field("armed").getBoolean(activity))
                assertEquals(0,field("activeId").getInt(activity))
                assertSame(memory,field("memory").get(activity))
                activity.stopLive("Завершить")
                lost.invoke(activity,42,true)
                assertFalse(field("armed").getBoolean(activity))
                assertFalse(activity.recovering)
                assertNotSame(memory,field("memory").get(activity))
            }
        }
    }

    @Test fun walkContextOutlivesTheCallButRespectsSharingAndDisarm() {
        val type = LiveRuntime::class.java
        fun field(name: String) = type.getDeclaredField(name).apply { isAccessible = true }
        val context = type.getDeclaredMethod("contextFor",String::class.java,List::class.java).apply { isAccessible=true }
        ActivityScenario.launch(LiveWalkActivity::class.java).use { scenario ->
            scenario.onActivity { screen ->
                val activity = screen.runtime
                fun snapshot() = context.invoke(activity,"",emptyList<Any>()) as org.json.JSONObject
                field("share").setBoolean(activity,true)
                field("subject").set(activity,"Coworking Plus")
                field("answerId").set(activity,"test-walk-memory")
                field("spokenQuestion").set(activity,"Мы зашли внутрь")
                field("spokenAnswer").set(activity,"История первого этажа")
                type.getDeclaredMethod("endTurn").apply { isAccessible=true }.invoke(activity)
                assertTrue(snapshot().getJSONObject("walk").toString().contains("История первого этажа"))
                assertEquals("inside",snapshot().getJSONObject("walk").getString("setting"))
                assertFalse(snapshot().has("current_location"))
                field("share").setBoolean(activity,false)
                assertFalse(snapshot().has("walk"))
                type.getDeclaredMethod("clearAttempt").apply { isAccessible=true }.invoke(activity)
                field("share").setBoolean(activity,true)
                assertEquals(0,snapshot().getJSONObject("walk").getJSONArray("recent").length())
                assertEquals("outside",snapshot().getJSONObject("walk").getString("setting"))
            }
        }
    }

    @Test fun spokenStopCancelsRefinementAndAllowsNextQuestion() {
        val type = LiveRuntime::class.java
        fun field(name: String) = type.getDeclaredField(name).apply { isAccessible = true }
        val receive = type.getDeclaredMethod("receive",Boolean::class.javaPrimitiveType,String::class.java)
            .apply { isAccessible = true }
        ActivityScenario.launch(LiveWalkActivity::class.java).use { scenario ->
            scenario.onActivity { screen ->
                val activity = screen.runtime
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
        val type = LiveRuntime::class.java
        fun field(name: String) = type.getDeclaredField(name).apply { isAccessible = true }
        val receive = type.getDeclaredMethod("receive",Boolean::class.javaPrimitiveType,String::class.java)
            .apply { isAccessible = true }
        // No API key, account, active WebRTC session or microphone. Tests use the bundled Odense catalogue.
        ActivityScenario.launch(LiveWalkActivity::class.java).use { activity ->
            fun question(text: String, web: Boolean, token: String) {
                lateinit var job: Job
                activity.onActivity {
                    field("internet").setBoolean(it.runtime,web)
                    receive.invoke(it.runtime,true,text)
                    field("delegation").set(it.runtime,token)
                    job = field("lookup").get(it.runtime) as Job
                }
                kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(10000L) { job.join() } }
                assertFalse(job.isCancelled)
                activity.onActivity {
                    assertEquals("Coworking Plus",field("subject").get(it.runtime))
                    val search = field("search").get(it.runtime) as QuestionSearch
                    assertFalse(search.attempted)
                    assertTrue("Expected a local source", (field("links").get(it.runtime) as Set<*>).contains("https://coworkingplus.dk/om-os/"))
                    receive.invoke(it.runtime,false,"Ответ по карточке.")
                }
            }
            question("Что находится в Коворкинг Плюс?",true,"first")
            question("А кто там работает?",true,"second")
            question("Обнови информацию",false,"third")
            question("Не ищи в интернете, какие компании там работают?",true,"fourth")
        }
    }
}
