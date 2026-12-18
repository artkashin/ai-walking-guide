package com.artkashin.aiwalkingguide

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.artkashin.aiwalkingguide.tour.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LibraryTest {
    @get:Rule val compose=createComposeRule()
    @Test fun previewThenStartFromList() {
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val db=TourStore(ctx,"program-list.db")
        db.clear()
        val plan=db.saveVersion("Оденсе","Старый город", List(5) {
            Poi("p$it",listOf("Ратуша","Собор Святого Кнуда","Сад Андерсена","Старый двор","Музей")[it],Position(55.4,10.4),"","fixture")
        })
        lateinit var guide:TourController
        compose.runOnIdle { guide=TourController(ctx,db) }
        var starts=0
        try {
            compose.setContent {
                GuideTheme {
                    Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.padding(16.dp)) {
                            ProgramLibrary(guide,GuideState()) { starts++;guide.selectProgram(it) }
                        }
                    }
                }
            }
            InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let { path ->
                val bitmap=compose.onRoot().captureToImage().asAndroidBitmap()
                java.io.File(path,"walk-program.png").outputStream().use {
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
                }
            }
            compose.onNodeWithText("Посмотреть").performClick()
            compose.runOnIdle { assertEquals(0,starts) }
            compose.onNodeWithText("Начать прогулку").performClick()
            compose.runOnIdle {
                assertEquals(1,starts)
                assertEquals(plan,guide.review().plan)
                assertEquals(plan.stops,guide.state.value.goals)
            }
        } finally { compose.runOnIdle { guide.release() } }
    }

    @Test fun dayEditorKeepsVisitAndDropsOneStarStoryWithoutDeletingHistory() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val db = TourStore(ctx, "day-editor.db")
        db.clear()
        val walk = db.session()
        val church = Poi("test:church", "Собор", Position(55.4,10.4), "Описание", "fixture")
        val town = church.copy(id = "test:municipality", title = "Муниципалитет")
        db.visit(walk, church)
        db.record(walk, Observation(Evidence.HEARD, town.title, "Player", town))
        lateinit var guide: TourController
        compose.runOnIdle {
            guide = TourController(ctx, db)
            guide.rate(town, 0)
        }
        try {
            compose.setContent {
                GuideTheme {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        DayEditor(guide) {}
                    }
                }
            }
            compose.onNodeWithText("Маршрут из прогулки").performClick()
            compose.onNodeWithContentDescription("Оценка 1 из 5 для Муниципалитет").performScrollTo().performClick()
            compose.onNodeWithText("Остановок · 1").assertExists()
            compose.onNodeWithText("Сохранить маршрут").performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals(1, guide.stars(town))
                assertEquals(listOf(church), db.versions().single().stops)
                assertEquals(2, db.journal(walk).size)
            }
        } finally { compose.runOnIdle { guide.rate(town, 0); guide.release() } }
    }
}
