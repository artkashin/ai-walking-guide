package com.artkashin.aiwalkingguide

import android.app.AlertDialog
import android.os.SystemClock
import android.text.InputFilter
import android.widget.*
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import com.artkashin.aiwalkingguide.pack.*
import com.artkashin.aiwalkingguide.tour.*

internal fun LiveWalkActivity.placeDialog(draft: LivePlaceDraft, guide: TourController): AlertDialog {
    val point = draft.fix?.takeIf { it.freshForPlace(SystemClock.elapsedRealtime()) }
    val name = EditText(this).apply {
        hint = "Название места"
        setSingleLine()
        filters = arrayOf(InputFilter.LengthFilter(240))
        setText(draft.title)
        isEnabled = draft.existing == null && draft.location == null
    }
    val story = EditText(this).apply { hint = "Новые факты или заметка"; setText(draft.answer); maxLines = 7 }
    val gps = CheckBox(this).apply {
        if (draft.location != null) visibility = android.view.View.GONE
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
        addView(name)
        if (draft.base.isNotBlank()) addView(TextView(context).apply { text = "Уже в карточке\n" + draft.base })
        addView(TextView(context).apply { text = "Что добавить" })
        addView(story)
        addView(gps)
        addView(info)
    }
    var extraction: Job? = null
    if (LiveWeb.planProblem(guide.state.value) == null) {
        val button = Button(this).apply { text = "Выбрать интересные факты с ChatGPT" }
        body.addView(button,body.indexOfChild(story)+1)
        body.addView(TextView(this).apply {
            text = "По кнопке в ChatGPT уйдут выбранные реплики и текст карточки. Ответ заменит черновик дополнения."
        },body.indexOfChild(button)+1)
        button.setOnClickListener {
            val model = guide.state.value.model
            button.isEnabled = false
            story.isEnabled = false
            button.text = "Выбираю факты…"
            extraction = lifecycleScope.launch {
                try {
                    val result = withTimeoutOrNull(30000L) {
                        val access = guide.account.access()
                        check(LiveWeb.planProblem(guide.state.value) == null && guide.state.value.model == model)
                        PlanSearch.execute(LiveWeb.factsRequest(LiveSession.client(), access, model, draft, name.text.toString()),true,true)
                    }
                    val facts = result?.getString("summary")
                    if (facts.isNullOrBlank()) info.text = "Новых фактов не найдено или истекло время ожидания. Черновик не изменён."
                    else story.setText(facts)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { info.text = "ChatGPT не ответил. Можно сохранить вручную." }
                finally {
                    button.text = "Выбрать интересные факты с ChatGPT"
                    button.isEnabled = true
                    story.isEnabled = true
                }
            }
        }
    }
    val dialog = AlertDialog.Builder(this).setTitle(if (draft.base.isBlank()) "Место из разговора" else "Дополнить место")
        .setView(ScrollView(this).apply { addView(body) })
        .setPositiveButton("Сохранить",null).setNegativeButton("Отмена") { _,_ -> extraction?.cancel() }.create()
    dialog.setOnShowListener {
        val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        save.setOnClickListener {
            if (extraction?.isActive == true) return@setOnClickListener
            val extra = story.text.toString().trim()
            if (extra.isBlank()) {
                story.error = "Введите новые факты"
                return@setOnClickListener
            }
            save.isEnabled = false
            val full = listOf(draft.base,extra).filter { it.isNotBlank() }.joinToString("\n\n")
            guide.savePlace(draft.id, name.text.toString(), full,
                draft.location ?: point?.takeIf { gps.isChecked }, draft.links, draft.existing) { error ->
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
    dialog.setOnCancelListener { extraction?.cancel() }
    return dialog
}
