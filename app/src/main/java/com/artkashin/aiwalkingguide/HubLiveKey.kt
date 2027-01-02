package com.artkashin.aiwalkingguide

import android.app.Activity
import android.app.AlertDialog
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import kotlinx.coroutines.*

/** Prompt before arming any devices. A project secret never crosses the WebView bridge. */
internal fun askHubKey(host: Activity, scope: CoroutineScope, result: (Boolean) -> Unit): AlertDialog {
    val input = EditText(host).apply {
        hint = "sk-…"
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_DONE
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        filters = arrayOf(InputFilter.LengthFilter(600))
    }
    val padding = (22 * host.resources.displayMetrics.density).toInt()
    val dialog = AlertDialog.Builder(host)
        .setTitle("Ключ GPT-Live")
        .setMessage("Для прогулки нужен ключ проекта OpenAI. Голос и видео оплачиваются отдельно от подписки ChatGPT. Ключ сохранится на телефоне в зашифрованном виде.")
        .setView(FrameLayout(host).apply { setPadding(padding,0,padding,0); addView(input) })
        .setNegativeButton("Отмена",null).setPositiveButton("Сохранить и начать",null).create()
    dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    var saved = false
    dialog.setOnDismissListener { input.text.clear(); result(saved) }
    dialog.show()
    val start = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
    start.setOnClickListener {
        val key = input.text.toString().trim()
        if (!LiveSession.valid(key)) {
            input.error = "Нужен ключ проекта с префиксом sk-"
            return@setOnClickListener
        }
        start.isEnabled = false
        start.text = "Сохраняю…"
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { LiveKeyStore.save(host.applicationContext,key) }.isSuccess }
            if (!dialog.isShowing || host.isFinishing) return@launch
            if (ok) { saved = true; dialog.dismiss() }
            else {
                input.error = "Не удалось сохранить ключ. Проверьте блокировку экрана."
                start.text = "Повторить"
                start.isEnabled = true
            }
        }
    }
    return dialog
}
