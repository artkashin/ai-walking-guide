package com.artkashin.aiwalkingguide

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artkashin.aiwalkingguide.pack.*
import com.artkashin.aiwalkingguide.tour.*

@Composable
internal fun SavePlace(guide: TourController, s: GuideState, answerId: String, answer: String) {
    val id = conversationId(answerId)
    if (s.cards.any { it.id == id }) {
        Text("Сохранено в объектах гида")
        return
    }
    var editing by remember(answerId) { mutableStateOf(false) }
    TextButton(onClick = { editing = true }, enabled = !s.replay && !s.packBusy) { Text("Сохранить как место") }
    if (!editing) return
    val question = s.voiceTurns.find { it.answerId == answerId }?.question.orEmpty()
    var title by remember { mutableStateOf(suggestedTitle(question)) }
    var text by remember { mutableStateOf(answer) }
    var point by remember { mutableStateOf<Position?>(null) }
    var error by remember { mutableStateOf("") }
    val gps = s.position?.takeIf { s.active && !s.gpsUncertain && it.freshForPlace(SystemClock.elapsedRealtime()) }
    AlertDialog(onDismissRequest = { editing = false }, title = { Text("Новое место") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it.take(240) }, label = { Text("Название") }, singleLine = true)
                OutlinedTextField(text, { text = it }, label = { Text("Рассказ") }, maxLines = 6)
                Text("Проверьте факты. При экспорте место попадёт в ZIP.")
                if (point != null) {
                    Text("Точка · ${point!!.lat}, ${point!!.lon}")
                    TextButton({ point = null }) { Text("Убрать точку") }
                } else {
                    Text("Без точки рассказ сохранится в библиотеке. Привяжите GPS, только если вы у самого места.")
                    OutlinedButton({ point = gps?.takeIf { it.freshForPlace(SystemClock.elapsedRealtime()) } }, enabled = gps != null) {
                        Text("Я здесь · добавить GPS")
                    }
                }
                if (error.isNotBlank()) Text(error)
            }
        },
        confirmButton = {
            Button(onClick = {
                guide.savePlace(id, title, LiveDiscussion.appendNote("",text), point, emptySet()) { message ->
                    if (message == null) editing = false else error = message
                }
            }, enabled = !s.packBusy && title.isNotBlank() && text.isNotBlank()) { Text("Сохранить") }
        },
        dismissButton = { TextButton({ editing = false }) { Text("Отмена") } })
}
