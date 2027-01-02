package com.artkashin.aiwalkingguide

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** Window and runtime permissions only. Reattachment must never dial or re-arm Live. */
class LiveWalkActivity : ComponentActivity() {
    internal lateinit var runtime: LiveRuntime
        private set

    internal val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        runtime.mediaPermission(this, it)
    }
    internal val locationPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        runtime.locationPermission(this)
    }
    internal val glassesPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        runtime.glassesPermission(this, it.isNotEmpty() && it.values.all { granted -> granted })
    }
    internal val mic = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        runtime.micPermission(this, it)
    }
    internal val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        runtime.notificationPermission(this, it)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val app = application as GuideApp
        runtime = app.live.current ?: LiveRuntime(app, intent.getBooleanExtra("liveEdition", false))
        runtime.attach(this)
        setContentView(runtime.page)
        ViewCompat.setOnApplyWindowInsetsListener(runtime.page) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    override fun onResume() {
        super.onResume()
        runtime.resume(this)
    }
    override fun onPause() {
        runtime.pause(this)
        super.onPause()
    }
    override fun onStop() {
        runtime.stopWindow(this)
        super.onStop()
    }
    override fun onDestroy() {
        runtime.detach(this)
        super.onDestroy()
    }
}
