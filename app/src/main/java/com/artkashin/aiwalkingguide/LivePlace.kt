package com.artkashin.aiwalkingguide

import android.app.AlertDialog
import android.os.SystemClock
import android.text.InputFilter
import android.widget.*
import com.artkashin.aiwalkingguide.pack.*
import com.artkashin.aiwalkingguide.tour.*

internal data class LivePlaceDraft(val id: String, val question: String, val answer: String,
                                   val fix: Position?, val links: Set<String>)

internal fun LiveWalkActivity.placeDialog(draft: LivePlaceDraft, guide: TourController): AlertDialog {
    val point = draft.fix?.takeIf { it.freshForPlace(SystemClock.elapsedRealtime()) }
    val name = EditText(this).apply {
        hint = "Название места"
        setSingleLine()
        filters = arrayOf(InputFilter.LengthFilter(240))
        setText(suggestedTitle(draft.question))
    }
    val story = EditText(this).apply { hint = "Рассказ"; setText(draft.answer); maxLines = 7 }
    val gps = CheckBox(this).apply {
        text = if (point == null) "Нет свежего GPS. Сохранится без точки."
        else "Место здесь · ${point.lat}, ${point.lon} (±${point.accuracy.toInt()} м)"
        isEnabled = point != null
    }
    val info = TextView(this).apply {
        text = "Проверьте текст. Место и источники войдут в экспорт ZIP.\n" + draft.links.joinToString("\n")
    }
    val body = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val pad = (resources.displayMetrics.density * 20).toInt()
        setPadding(pad, pad, pad, 0)
        addView(name); addView(story); addView(gps); addView(info)
    }
    val dialog = AlertDialog.Builder(this).setTitle("Место из разговора")
        .setView(ScrollView(this).apply { addView(body) })
        .setPositiveButton("Сохранить",null).setNegativeButton("Отмена",null).create()
    dialog.setOnShowListener {
        val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        save.setOnClickListener {
            save.isEnabled = false
            guide.savePlace(conversationId(draft.id), name.text.toString(), story.text.toString(),
                point?.takeIf { gps.isChecked }, draft.links) { error ->
                if (error == null) {
                    dialog.dismiss()
                    Toast.makeText(applicationContext, "Сохранено в объектах гида", Toast.LENGTH_LONG).show()
                } else {
                    save.isEnabled = true
                    info.text = error
                }
            }
        }
    }
    return dialog
}
