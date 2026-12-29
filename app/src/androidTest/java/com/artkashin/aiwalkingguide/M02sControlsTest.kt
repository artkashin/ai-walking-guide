package com.artkashin.aiwalkingguide

import android.bluetooth.BluetoothManager
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.artkashin.aiwalkingguide.m02s.PreviewActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class M02sControlsTest {
    private val checks = listOf("Живое видео с очков", "Видео и микрофон очков",
        "Только микрофон очков", "Фото и микрофон очков", "Фото с очков и микрофон телефона")

    private fun View.controls(): List<TextView> = when (this) {
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).controls() }
        is TextView -> listOf(this)
        else -> emptyList()
    }

    private fun PreviewActivity.button(title: String) =
        window.decorView.controls().filterIsInstance<Button>().single { it.text.toString() == title }

    @Test fun clearLabelsBeforeConnecting() {
        ActivityScenario.launch(PreviewActivity::class.java).use { screen ->
            screen.onActivity { activity ->
                checks.forEach { label ->
                    val button = activity.button(label)
                    assertFalse(button.isEnabled)
                    assertEquals(View.VISIBLE, button.visibility)
                }
                assertTrue(activity.button("1. Найти очки").isEnabled)
                assertFalse(activity.button("Подключить те же очки").isShown)
                assertFalse(activity.window.decorView.controls().any {
                    it.isShown && Regex("RTSP|HFP|SCO|BLE|P2P").containsMatchIn(it.text)
                })
            }
        }
    }

    @Test fun microphoneRateIsOptionalAndSwitchableWithoutCapture() {
        ActivityScenario.launch(PreviewActivity::class.java).use { screen ->
            screen.onActivity { activity ->
                val option = activity.button("Начать сразу с 8 кГц вместо 16") as CheckBox
                assertTrue(option.isShown)
                assertFalse(option.isChecked)
                option.performClick()
                assertTrue(option.isChecked)
                option.performClick()
                assertFalse(option.isChecked)
                assertFalse(activity.button("Стоп").isEnabled)
                activity.retryMic()
                assertTrue(activity.window.decorView.controls().any {
                    it.isShown && it.text.contains("Повтор на 8 кГц")
                })
            }
        }
    }

    @Test fun lostDeviceOffersRetryWithoutStartingCapture() {
        ActivityScenario.launch(PreviewActivity::class.java).use { screen ->
            screen.onActivity { activity ->
                // Construct a handle only. Never scan, pair, record or open a GATT connection.
                val adapter = activity.getSystemService(BluetoothManager::class.java)!!.adapter!!
                val device = adapter.getRemoteDevice("02:00:00:00:00:01")
                val selected = PreviewActivity::class.java.getDeclaredField("selected")
                selected.isAccessible = true
                selected.set(activity, device)
                activity.deviceReady()
                assertFalse(activity.button("Подключить те же очки").isShown)
                activity.lost("BLE · тестовый разрыв")
                assertSame(device, selected.get(activity))
                assertEquals(View.VISIBLE, activity.button("Подключить те же очки").visibility)
                assertTrue(activity.button("Подключить те же очки").isEnabled)
                assertTrue(activity.button("1. Найти очки").isEnabled)
                checks.forEach { assertFalse(activity.button(it).isEnabled) }
                assertFalse(activity.button("Стоп").isEnabled)
                activity.deviceReady()
                assertEquals(View.GONE, activity.button("Подключить те же очки").visibility)
                assertFalse(activity.button("Стоп").isEnabled)
            }
        }
    }
}
