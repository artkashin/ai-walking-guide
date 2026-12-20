package com.artkashin.aiwalkingguide

import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import com.artkashin.aiwalkingguide.audio.NarrationItem
import com.artkashin.aiwalkingguide.tour.*

@Composable
internal fun PackLibrary(guide: TourController, s: GuideState, linked: String? = null) {
    var open by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let { uri -> guide.transferPack(uri, false) }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {
        it?.let { uri -> guide.transferPack(uri, true) }
    }
    OutlinedButton(onClick = { selected = linked; open = true }) { Text(if (linked != null) "Открыть из пакета" else "Объекты гида · ${s.cards.size}") }
    if (!open) return
    val links = LocalUriHandler.current
    val card = s.cards.firstOrNull { it.id == selected }
    val cards = remember(s.cards, s.position, query) {
        s.cards.filter { c ->
            (c.locales.values.mapNotNull { it.title } + c.keys).any { it.contains(query.trim(), true) }
        }.sortedBy { it.location?.let { pos -> s.position?.distance(pos) } ?: Double.MAX_VALUE }
    }
    fun back() { if (card == null || linked != null) open = false else selected = null }
    Dialog(onDismissRequest = ::back) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                TextButton(onClick = ::back) { Text(if (card == null || linked != null) "Закрыть" else "← К объектам") }
                if (card == null) {
                    Text("Объекты гида", style = MaterialTheme.typography.titleLarge)
                    Row {
                        TextButton({ picker.launch(arrayOf("application/zip", "application/x-zip-compressed")) }, enabled = !s.packBusy) { Text("Открыть ZIP") }
                        TextButton({ save.launch("objects.guide.zip") }, enabled = !s.packBusy && s.cards.isNotEmpty()) { Text("Сохранить ZIP") }
                    }
                    if (s.packStatus.isNotEmpty()) Text(s.packStatus)
                    if (s.cards.isEmpty()) Text("Добавьте пакет с телефона. Его тексты и записи будут доступны без интернета.")
                    else {
                        OutlinedTextField(query, { query = it }, label = { Text("Название или ID") }, singleLine = true)
                        LazyColumn(Modifier.weight(1f, fill = false)) {
                            items(cards, key = { it.id }) { row ->
                                val distance = row.location?.let { s.position?.distance(it)?.toInt() }
                                TextButton({ selected = row.id }, Modifier.fillMaxWidth()) {
                                    Text(row.title + (distance?.let { " · $it м" } ?: ""))
                                }
                            }
                        }
                    }
                } else key(card.id) {
                    var language by rememberSaveable { mutableStateOf(card.locales.keys.firstOrNull { it.startsWith("ru") } ?: card.locales.keys.firstOrNull()) }
                    val tr = card.locales[language]
                    var video by remember { mutableStateOf(false) }
                    LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { Text(tr?.title ?: card.title, style = MaterialTheme.typography.titleLarge) }
                        if (card.locales.size > 1) item {
                            androidx.compose.foundation.lazy.LazyRow {
                                items(card.locales.keys.toList()) { tag ->
                                    FilterChip(language == tag, { video = false; language = tag }, { Text(tag) })
                                }
                            }
                        }
                        if (tr?.audio != null || tr?.text != null && language?.startsWith("ru") == true) item {
                            Button(onClick = {
                                open = false
                                guide.playNarrationItem(NarrationItem(tr?.audio ?: "pack:${card.id}:$language",
                                    null, tr?.text.orEmpty(), if (tr?.audio == null) "PACK_TEXT" else "PACK",
                                    title = tr?.title ?: card.title))
                            }, enabled = !s.replay) { Text(if (tr?.audio == null) "Озвучить текст" else "Слушать запись") }
                        }
                        tr?.video?.let { path ->
                            item {
                                if (!video) TextButton({ guide.pause(); video = true }) { Text("Смотреть видео") }
                                else AndroidView(factory = { ctx ->
                                    VideoView(ctx).apply {
                                        setMediaController(MediaController(ctx))
                                        setVideoPath(guide.videoFile(path).path)
                                        start()
                                    }
                                }, modifier = Modifier.fillMaxWidth().height(200.dp), onRelease = { it.stopPlayback() })
                            }
                        }
                        tr?.text?.let { item { Text(it) } }
                        card.location?.let { pos -> item { Text("${pos.lat}, ${pos.lon}") } }
                        items(card.links.toList()) { url ->
                            TextButton({ runCatching { links.openUri(url) } }) { Text(url) }
                        }
                        item { Text(card.keys.joinToString("\n"), style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }
    }
}
