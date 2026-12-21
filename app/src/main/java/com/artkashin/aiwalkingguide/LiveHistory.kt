package com.artkashin.aiwalkingguide

import android.app.AlertDialog
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import com.artkashin.aiwalkingguide.tour.Position
import com.artkashin.aiwalkingguide.tour.TourController
import java.text.DateFormat
import java.util.Date

internal fun LiveWalkActivity.historyDialog(
    guide: TourController, rows: List<DiscussionTurn>, target: LiveTopic?, fix: Position?,
    onClear: () -> Unit, open: (LivePlaceDraft) -> Unit
): AlertDialog {
    val catalogue = guide.liveCatalogue()
    val cards = guide.state.value.cards
    val selected = mutableSetOf<String>()
    val search = EditText(this).apply {
        hint = "Найти место или фразу"
        setSingleLine()
        setText(target?.title.orEmpty())
    }
    val count = TextView(this)
    val choose = Button(this)
    val format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
    val list = ListView(this)
    var shown = rows
    fun update() {
        count.text = "Найдено ${shown.size} · выбрано ${selected.size}"
        choose.text = "Сделать достопримечательность"
        choose.isEnabled = selected.isNotEmpty()
    }
    val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val row = getItem(position)
            return ((recycled as? CheckBox) ?: CheckBox(this@historyDialog)).apply {
                setOnCheckedChangeListener(null)
                text = listOfNotNull(format.format(Date(row.time)) + " · " + row.topic.title,
                    row.question.takeIf { it.isNotBlank() }?.let { "Вы · $it" },
                    row.answer.takeIf { it.isNotBlank() }?.let { "Гид · $it" },
                    row.research.takeIf { it.isNotBlank() }?.let { "Поиск · $it" }).joinToString("\n")
                isEnabled = !row.control && !LiveDiscussion.command(row.question)
                isChecked = row.id in selected
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selected.add(row.id) else selected.remove(row.id)
                    update()
                }
            }
        }
    }
    list.adapter = adapter
    fun filter() {
        val query = search.text.toString().trim()
        val known = LiveDiscussion.match(query, catalogue, cards)
        shown = rows.filter { it.contains(query) || known != null && known.key == it.topic.key }
        selected.retainAll(shown.map { it.id }.toSet())
        adapter.notifyDataSetChanged()
        update()
    }
    if (target != null) {
        LivePlaceVoice.select(rows,target).forEach { selected.add(it.id) }
    }
    filter()
    search.doAfterTextChanged { filter() }
    val body = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val pad = (resources.displayMetrics.density * 16).toInt()
        setPadding(pad, 0, pad, 0)
        addView(search)
        addView(count)
        addView(list, LinearLayout.LayoutParams(-1, resources.displayMetrics.heightPixels / 3, 1f))
        addView(choose)
    }
    val dialog = AlertDialog.Builder(this).setTitle("История Live").setView(body)
        .setNegativeButton("Закрыть", null).setNeutralButton("Очистить", null).create()
    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            AlertDialog.Builder(this).setMessage("Удалить все разговоры Live с телефона? Карточки останутся.")
                .setNegativeButton("Отмена",null).setPositiveButton("Удалить") { _,_ ->
                    guide.clearLiveHistory()
                    onClear()
                    dialog.dismiss()
                }.show()
        }
    }
    choose.setOnClickListener {
        val turns = rows.filter { it.id in selected }.asReversed()
        val suggested = LiveDiscussion.match(search.text.toString(), catalogue, cards) ?: turns.last().topic
        val saved = cards.map { LiveTopic(it.title,"awg:${it.id}") }
        val topics = (listOf(suggested) + saved + catalogue.map { LiveTopic(it.first.title,it.first.id) })
            .distinctBy { it.key }
        val labels = topics.map { it.title + if (it.key == null) " · новое" else " · дополнить" } + "Новое место…"
        AlertDialog.Builder(this).setTitle("Куда добавить факты?").setItems(labels.toTypedArray()) { _,i ->
            val topic = topics.getOrNull(i) ?: LiveTopic("")
            dialog.dismiss()
            open(LiveDiscussion.draft(turns,topic,catalogue,cards,fix))
        }.setNegativeButton("Назад",null).show()
    }
    return dialog
}
