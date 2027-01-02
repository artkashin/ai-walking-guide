package com.artkashin.aiwalkingguide

import android.app.Application
import com.artkashin.aiwalkingguide.tour.TourController

class GuideApp: Application() {
    internal var walk: HubRuntime? = null
    internal val live = LiveHandoff()
    val guide by lazy { TourController(this) }
}
