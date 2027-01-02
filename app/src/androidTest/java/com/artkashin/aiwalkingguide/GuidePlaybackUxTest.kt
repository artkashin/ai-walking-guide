package com.artkashin.aiwalkingguide

import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.artkashin.aiwalkingguide.audio.*
import com.artkashin.aiwalkingguide.tour.*
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class GuidePlaybackUxTest {
    @Test fun objectPackOpensFromLibraryAndSwitchesLanguagesOffline() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val database = "pack-library-test.db"
        ctx.deleteDatabase(database)
        lateinit var guide: TourController
        compose.runOnUiThread { guide = TourController(ctx, TourStore(ctx, database), ::Audio) }
        val card = com.artkashin.aiwalkingguide.pack.GuideCard(
            "afd6ab06-0740-4991-a78d-5ee05f3e4151",
            locales = mapOf(
                "ru" to com.artkashin.aiwalkingguide.pack.Translation("Жираф", "Описание жирафа"),
                "da" to com.artkashin.aiwalkingguide.pack.Translation("Giraf", "Beskrivelse")
            )
        )
        try {
            compose.setContent {
                val state by guide.state.collectAsState()
                GuideTheme { GuideHome(guide, state.copy(active = true, cards = listOf(card))) }
            }
            compose.onNodeWithText("Ещё").performClick()
            compose.onNodeWithText("Истории").performClick()
            compose.onNodeWithText("Объекты гида · 1").performClick()
            compose.onNodeWithText("Название или ID").performTextInput("giraf")
            compose.onNodeWithText("Жираф").performClick()
            compose.onNodeWithText("Описание жирафа").assertIsDisplayed()
            compose.onNodeWithText("da").performClick()
            compose.onNodeWithText("Beskrivelse").assertIsDisplayed()
            compose.onNodeWithText("ru").performClick()
            compose.onNodeWithText("Озвучить текст").performClick()
            compose.onNodeWithContentDescription("Пауза рассказа").assertIsDisplayed()
        } finally {
            compose.runOnUiThread { guide.release() }
            ctx.deleteDatabase(database)
        }
    }

    @Test fun walkMenuReplacesWalkContentAndReturnsAfterScrollingSettings() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val database = "walk-menu-test.db"
        ctx.deleteDatabase(database)
        lateinit var guide: TourController
        compose.runOnUiThread { guide = TourController(ctx, TourStore(ctx, database), ::Audio) }
        try {
            compose.setContent {
                val state by guide.state.collectAsState()
                GuideTheme { GuideHome(guide, state.copy(active = true)) }
            }
            for (item in listOf("Настройки", "Микрофон", "Настройки")) {
                compose.onNodeWithText("Гид рядом").assertIsDisplayed()
                compose.onNodeWithText("Ещё").performClick()
                compose.onNodeWithText(item).performClick()
                compose.onNodeWithText("Гид рядом").assertDoesNotExist()
                compose.onNodeWithText("Ещё").assertDoesNotExist()
                if (item == "Настройки") {
                    compose.onNodeWithText("Настройки").assertIsDisplayed()
                    compose.onNodeWithText("Дополнительно").performScrollTo().performClick()
                    compose.onNodeWithText("Запустить GPS-реплей без сети").performScrollTo()
                    compose.onNodeWithText("← Настройки").performClick()
                } else {
                    compose.onNodeWithText("Микрофон на прогулке").assertIsDisplayed()
                    compose.onNodeWithText("Фраза пробуждения:", substring = true).assertIsDisplayed()
                }
                compose.onNodeWithText("← Прогулка").performClick()
                compose.onNodeWithText("Гид рядом").assertIsDisplayed()
            }
        } finally {
            compose.runOnUiThread { guide.release() }
            ctx.deleteDatabase(database)
        }
    }

    @Test fun walkPhotosCanSaveAndReopenWithoutUploadOrCamera() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val database = "museum-visit-test.db"
        ctx.deleteDatabase(database)
        lateinit var guide: TourController
        compose.runOnUiThread { guide = TourController(ctx, TourStore(ctx, database), ::Audio) }
        val original = File.createTempFile("zoo", ".jpg", ctx.cacheDir)
        try {
            compose.setContent {
                val state by guide.state.collectAsState()
                GuideTheme { GuideHome(guide, state.copy(active = true),GuideDestination.MUSEUM) { error("Unexpected camera launch") } }
            }
            compose.onNodeWithText("Зоопарк").performScrollTo().performClick()
            compose.onNodeWithText("Выбрать Odense ZOO").performScrollTo().performClick()
            val uri = android.net.Uri.fromFile(original)
            compose.runOnIdle { guide.selectPhoto(uri) }
            compose.waitUntil(5000) { guide.state.value.photoError.isNotEmpty() }
            compose.onNodeWithText("Не удалось прочитать фото", substring = true).assertExists()
            val bmp = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
            original.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            bmp.recycle()
            compose.runOnIdle {
                guide.selectPhoto(uri)
                guide.interruptPhoto()
                guide.selectPhoto(uri)
            }
            compose.waitUntil(5000) { guide.state.value.photoDraft != null && !guide.state.value.museumBusy }
            compose.onNodeWithContentDescription("Выбранное фото").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Распознать в ChatGPT").performScrollTo().performClick()
            compose.onNodeWithText("Отправить фото в ChatGPT?").assertExists()
            compose.onNodeWithText("Отмена").performClick()
            compose.onNodeWithText("Сохранить фото на телефоне").performScrollTo().performClick()
            compose.onNodeWithText("Следующий снимок").performScrollTo().performClick()
            compose.onNodeWithText("1. Odense ZOO").performScrollTo().performClick()
            compose.onNodeWithText("Фото сохранено в журнале на телефоне").performScrollTo().assertIsDisplayed()
            compose.runOnIdle {
                val s = guide.state.value
                assertTrue(!s.active && s.museumAnswer.isEmpty() && s.photoError.isEmpty())
                assertEquals(1, guide.review().events.count { it.hasMedia })
                assertTrue(original.exists())
            }
        } finally {
            compose.runOnUiThread { guide.release() }
            ctx.deleteDatabase(database)
            original.delete()
        }
    }

    @Test fun zooRecognitionSeparatesLabelsFromArtAndAllowsUncertainty() {
        val raw = """{"title":"Жираф","facts":"Видна табличка Giraf","confidence":"high","artist":"неизвестно"}"""
        val (animal, answer) = photoResult(raw, "Odense ZOO", true, null)
        assertEquals("Жираф", animal?.title)
        assertTrue(!answer.contains("неизвестно"))
        assertTrue(StoryPrompts.story(requireNotNull(animal), "Обычный").contains("натуралист"))
        assertTrue(photoResult(raw.replace("high","low"), "", true, null).first == null)
        assertTrue(runCatching { photoResult("{", "", true, null) }.isFailure)
    }

    @get:Rule val compose = createComposeRule()

    @Test fun enlargedHomeActionsDispatchOnceEach() {
        val actions=mutableListOf<String>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density,1.5f)) {
                GuideTheme {
                    WalkHome({actions.add("start")},{actions.add("settings")})
                }
            }
        }
        screenshot("large-text")
        compose.onNodeWithText("Начать прогулку").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithContentDescription("Настройки").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("start","settings"),actions) }
    }

    @Test fun standalonePhotoLaunchesOnceWithoutWalkOrUpload() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = "home-photo-fixture.db"
        context.deleteDatabase(database)
        lateinit var guide: TourController
        var captures = 0
        compose.runOnUiThread { guide = TourController(context, TourStore(context, database), ::Audio) }
        try {
            compose.setContent {
                val state by guide.state.collectAsState()
                GuideTheme {
                    GuideHome(guide, state,GuideDestination.MUSEUM) { uri ->
                        captures++
                        context.contentResolver.delete(uri, null, null)
                    }
                }
            }
            compose.onNodeWithText("Музей и зоопарк").assertDoesNotExist()
            compose.onNodeWithText("Выбрать фотографию").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Отправить фото в ChatGPT?").assertDoesNotExist()
            screenshot("camera-cancel")
            compose.onNodeWithText("← На главную").performClick()
            compose.runOnIdle {
                assertEquals(1, captures)
                assertTrue(!guide.state.value.active && !guide.state.value.museumBusy)
            }
        } finally {
            compose.runOnUiThread { guide.release() }
            context.deleteDatabase(database)
        }
    }

    @Test fun playerQuestionLibraryAndMuseumSharePlayback() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = "guide-ux-playback-fixture.db"
        val museum = Poi("art:fixture", "Музейный экспонат", Position(55.75,37.62), "Тестовые факты", "Музейная этикетка")
        val story = NarrationItem("walk:fixture", null, "Синтетический рассказ о прогулке.", title = "История о прогулке")
        val answer = NarrationItem("answer:fixture", null, "Синтетический ответ на вопрос.", "FOLLOW_UP", title = "Ответ гида")
        val art = NarrationItem(museum.id, museum, "Синтетический рассказ об экспонате.", "MUSEUM")
        context.deleteDatabase(database)
        lateinit var guide: TourController
        compose.runOnUiThread {
            val store = TourStore(context, database)
            val session = store.session()
            listOf(art, answer, story).forEach { store.saveNarration(session, it) }
            store.markListened(session, story.id)
            guide = TourController(context, store, ::Audio)
            guide.automatic(true)
        }
        val initial=androidx.compose.runtime.mutableStateOf(GuideDestination.WALK)
        try {
            compose.setContent {
                val state by guide.state.collectAsState()
                androidx.compose.runtime.key(initial.value) { GuideTheme {
                    GuideHome(guide, state.copy(active = true, connected = true, planEnabled = true,
                        model = "fixture", voiceReady = true, museumCandidate = museum,
                        museumAnswer = "Гипотеза: музейный экспонат. Сверьте подпись с этикеткой."), initial=initial.value,capturePhoto = { uri -> context.contentResolver.delete(uri,null,null) }) }
                }
            }
            compose.onNodeWithText("Ещё").performClick()
            compose.onNodeWithText("Истории").assertIsDisplayed().performClick()
            compose.onNodeWithText("Место · Прослушано").assertIsDisplayed()
            compose.onNodeWithText("Повторить рассказ").performClick()
            compose.onNodeWithContentDescription("Пауза рассказа").assertIsDisplayed()
            screenshot("after-history-replay")
            compose.onNodeWithText("← Прогулка").performClick()
            screenshot("after-active")
            compose.onNodeWithContentDescription("Пауза рассказа").performClick()
            compose.onNodeWithContentDescription("Продолжить рассказ").assertIsDisplayed()
            screenshot("after-paused")
            compose.onNodeWithText("Спросить").assertIsDisplayed().performClick()
            compose.onNodeWithText("Спросить гида").assertIsDisplayed()
            screenshot("after-question")
            compose.onNodeWithText("Вопрос гиду").assertDoesNotExist()
            compose.onNodeWithText("Спросить и озвучить").assertDoesNotExist()
            compose.onNodeWithText("Разрешить микрофон").assertExists()
            compose.onNodeWithText("Отменить вопрос").performScrollTo().performClick()
            compose.onNodeWithContentDescription("Продолжить рассказ").performClick()
            compose.runOnIdle {
                assertEquals(PlaybackPhase.PLAYING, guide.state.value.playback.phase)
                assertTrue(guide.state.value.automatic)
            }
            screenshot("after-resumed")
            compose.onNodeWithContentDescription("Пауза рассказа").performClick()
            compose.onNodeWithText("Фото").assertDoesNotExist()
            compose.runOnIdle { initial.value=GuideDestination.MUSEUM }
            compose.onNodeWithText("Подтверждаю — переключить рассказ").performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals("Музейный экспонат", guide.state.value.playback.title)
                assertTrue(guide.state.value.automatic)
            }
            screenshot("after-museum-handoff")
        } finally {
            compose.runOnUiThread { guide.release() }
            context.deleteDatabase(database)
        }
    }

    private fun screenshot(name: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let { File(it) } ?: context.filesDir
        dir.mkdirs()
        File(dir, "walk-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private class Audio(private val events: PlaybackCallbacks): NarrationAudio {
        private var state = PlaybackState()
        override suspend fun prepare(text: String) = listOf(File("fixture.wav"))
        override fun play(files: List<File>,id: String,title: String) {
            state = PlaybackState(id, title, PlaybackPhase.PLAYING, 12000, 35000)
            events.state(state)
        }
        override fun pause() { state = state.copy(phase = PlaybackPhase.PAUSED); events.state(state) }
        override fun resume() { state = state.copy(phase = PlaybackPhase.PLAYING); events.state(state) }
        override fun seekTo(position: Long) { state = state.copy(positionMs = position); events.state(state) }
        override fun stop(clear: Boolean) {
            state = if (clear) PlaybackState() else state.copy(phase = PlaybackPhase.STOPPED)
            events.state(state)
        }
        override fun clearCache() = stop(true)
        override fun release() = Unit
    }
}
