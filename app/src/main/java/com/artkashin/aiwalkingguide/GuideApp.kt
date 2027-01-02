package com.artkashin.aiwalkingguide

import android.app.Application
import com.artkashin.aiwalkingguide.tour.TourController

class GuideApp: Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = getSharedPreferences("live-edition",0)
        if (previous.contains("group")) {
            WalkOptions.store(this).edit().putBoolean("group",previous.getBoolean("group",false)).apply()
            previous.edit().remove("group").apply()
        }
    }
    internal var walk: HubRuntime? = null
    internal val live = LiveHandoff()
    val guide by lazy { TourController(this) }
}
