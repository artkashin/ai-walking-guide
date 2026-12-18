package com.artkashin.aiwalkingguide

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.artkashin.aiwalkingguide.tour.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DayEditor(guide: TourController, saved: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = !open }) { Text("Маршрут из прогулки") }
    if (!open) return
    val days = remember { dayRoutes(guide.reviews()) }
    if (days.isEmpty()) {
        Text("Пока нет прослушанных мест, посещений или прикреплённых фото.")
        return
    }
    var day by remember { mutableStateOf(days.keys.max()) }
    val format = DateTimeFormatter.ofPattern("dd.MM.yyyy")
    val clock = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    var chooseDate by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { chooseDate = true }) {
            Text((if (day == LocalDate.now()) "Сегодня · " else "") + format.format(day) + " ▾")
        }
        DropdownMenu(chooseDate, { chooseDate = false }) {
            days.keys.sortedDescending().forEach { date ->
                DropdownMenuItem(text = { Text(format.format(date)) }, onClick = { day = date; chooseDate = false })
            }
        }
    }
    val route = days.getValue(day)
    var name by remember(day) { mutableStateOf("Прогулка · ${format.format(day)}") }
    var stops by remember(day) { mutableStateOf(route.stops.map { it.copy(included = guide.stars(it.place) != 1) }) }
    var links by remember(day) { mutableStateOf(route.photos.mapNotNull { photo ->
        photo.event.place?.id?.let { photo.ref to it }
    }.toMap()) }
    OutlinedTextField(name, { name = it.take(100) }, label = { Text("Название маршрута") })
    Text("Выберите остановки. Одна звезда убирает место из подборки и отключает автоматический рассказ о нём. Пять — обязательно посетить. Оценки сохраняются на телефоне сразу.")
    stops.forEachIndexed { index, stop ->
        key(day, stop.place.id) {
            var rating by remember { mutableIntStateOf(guide.stars(stop.place)) }
            fun update(next: DayStop) { stops = stops.toMutableList().apply { set(index, next) } }
            fun move(to: Int) { stops = stops.toMutableList().apply { add(to, removeAt(index)) } }
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("${clock.format(Date(stop.time))} · " + when {
                        stop.visited -> "Посещение"
                        stop.place.id.startsWith("art:") -> "По фото · проверьте место"
                        else -> "Рассказ · посещение не подтверждено"
                    }, style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(stop.included, { update(stop.copy(included = it)) })
                        Text(stop.place.title, style = MaterialTheme.typography.titleMedium)
                    }
                    FlowRow {
                        for (value in 1..5) {
                            TextButton(onClick = {
                                rating = if (rating == value) 0 else value
                                guide.rate(stop.place, rating)
                                update(stop.copy(included = rating != 1))
                            }, modifier = Modifier.width(48.dp).semantics { contentDescription = "Оценка $value из 5 для ${stop.place.title}" },
                                contentPadding = PaddingValues(0.dp)) {
                                Text(if (value <= rating) "★" else "☆", style = MaterialTheme.typography.headlineSmall)
                            }
                        }
                    }
                    if (stop.included) {
                        Row {
                            TextButton({ move(index - 1) }, enabled = index > 0) { Text("Выше") }
                            TextButton({ move(index + 1) }, enabled = index < stops.lastIndex) { Text("Ниже") }
                        }
                        OutlinedTextField(stop.place.note, { update(stop.copy(place = stop.place.copy(note = it.take(500)))) },
                            label = { Text("Заметка к остановке") })
                    }
                }
            }
        }
    }
    route.photos.forEach { photo ->
        Text("${clock.format(Date(photo.event.time))} · Фото · ${photo.event.text.substringBefore('\n')}")
        if (photo.event.hasMedia) JournalPhoto(guide, photo.ref.walk, photo.ref.key)
        var menu by remember(day, photo.ref) { mutableStateOf(false) }
        val target = stops.find { it.included && it.place.id == links[photo.ref] }
        Box {
            TextButton({ menu = true }) { Text(target?.place?.title ?: "Привязать к остановке") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(text = { Text("Оставить в журнале") }, onClick = { links = links - photo.ref; menu = false })
                stops.filter { it.included }.forEach { item ->
                    DropdownMenuItem(text = { Text(item.place.title) }, onClick = {
                        links = links + (photo.ref to item.place.id)
                        menu = false
                    })
                }
            }
        }
    }
    val preview = route.preview(stops, links)
    Text("Остановок · ${preview.size}")
    Text(preview.joinToString(" → ") { it.title }.ifEmpty { "Выберите хотя бы одно место с координатами." })
    Button(onClick = {
        if (guide.savePlan(name, "По событиям ${format.format(day)}", preview, null)) {
            open = false
            saved()
            guide.notice("Маршрут сохранён в «Мои». Журнал прогулки сохранён.")
        }
    }, enabled = name.isNotBlank() && preview.isNotEmpty()) { Text("Сохранить маршрут") }
    TextButton({ open = false }) { Text("Закрыть без сохранения маршрута") }
}
