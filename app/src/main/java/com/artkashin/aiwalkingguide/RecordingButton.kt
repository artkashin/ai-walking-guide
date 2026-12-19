package com.artkashin.aiwalkingguide

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artkashin.aiwalkingguide.audio.*
import com.artkashin.aiwalkingguide.net.ServiceFailure
import com.artkashin.aiwalkingguide.tour.*
import kotlinx.coroutines.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecordingButton(guide: TourController, place: Poi) {
    val speaker = guide.speechSettings ?: return
    if (place.id.startsWith("art:")) return
    var open by remember(place) { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text("Подготовить озвучку Gemini") }
    if (!open) return
    val state by guide.state.collectAsState()
    val connected by speaker.gemini.authorization.collectAsState()
    val voice = speaker.cloud
    var detail by remember(place) { mutableStateOf(state.detail) }
    var item by remember(place, detail) { mutableStateOf(guide.recordingDraft(place, detail)) }
    var ready by remember(item) { mutableStateOf<Boolean?>(null) }
    var error by remember(detail) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(item, voice) { ready = item?.let { speaker.recorded(it) } }
    fun runAction(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = (e as? ServiceFailure)?.safeMessage ?: "Не удалось подготовить запись." }
            finally { busy = false }
        }
    }
    AlertDialog(onDismissRequest = { open = false }, title = { Text(place.title) },
        confirmButton = { TextButton({ open = false }) { Text(if (busy) "Отменить" else "Закрыть") } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StoryLengths.all.forEach { length ->
                        FilterChip(selected = length == detail, enabled = !busy, onClick = { detail = length },
                            label = { Text(StoryLengths.label(length)) })
                    }
                }
                val story = item
                Text(voice.description())
                when {
                    busy -> LinearProgressIndicator()
                    state.active || state.replay || state.storyInProgress || state.questionBusy || state.museumBusy ->
                        Text("Завершите прогулку и воспроизведение перед подготовкой.")
                    ready == true && story != null -> {
                        Text("Запись на телефоне. Ключ для прослушивания не нужен.")
                        Button({ open = false; guide.playNarrationItem(story) }) { Text("Прослушать") }
                    }
                    !connected -> Text("В настройках озвучки подключите Gemini TTS.")
                    story == null -> {
                        if (state.inferenceBlocker != null) Text("Для создания нового текста нужен доступ к ChatGPT.")
                        else Button({ runAction { item = guide.createDraft(place, detail) } }) { Text("Создать текст в ChatGPT") }
                    }
                    ready == false -> {
                        Text("Google получит текст ниже. Запросов до ${SpeechChunks.split(story.spokenText()).size}.")
                        Button({ runAction { guide.recordStory(story, voice); ready = true } }) { Text("Записать в Gemini") }
                    }
                }
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                story?.let { Text(it.spokenText()) }
            }
        })
}
