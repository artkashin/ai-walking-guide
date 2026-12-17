package com.artkashin.aiwalkingguide

import androidx.compose.material3.MaterialTheme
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
    @Test fun startFromListInOneTap() {
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val db=TourStore(ctx,"program-list.db")
        db.clear()
        val plan=db.saveVersion("Odense","History", List(5) {
            Poi("p$it","Site $it",Position(55.4,10.4),"","fixture")
        })
        lateinit var guide:TourController
        compose.runOnIdle { guide=TourController(ctx,db) }
        var starts=0
        try {
            compose.setContent {
                MaterialTheme {
                    ProgramLibrary(guide,GuideState()) { starts++;guide.selectProgram(it) }
                }
            }
            InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let { path ->
                val bitmap=compose.onRoot().captureToImage().asAndroidBitmap()
                java.io.File(path,"walk-program.png").outputStream().use {
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
                }
            }
            compose.onNodeWithText("Начать").performClick()
            compose.runOnIdle {
                assertEquals(1,starts)
                assertEquals(plan,guide.review().plan)
                assertEquals(plan.stops,guide.state.value.goals)
            }
        } finally { compose.runOnIdle { guide.release() } }
    }
}
