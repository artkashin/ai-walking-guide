package com.artkashin.aiwalkingguide.audio

import androidx.compose.material3.*
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineStart
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import com.artkashin.aiwalkingguide.net.ServiceFailure
import com.artkashin.aiwalkingguide.tour.GuideState
import com.artkashin.aiwalkingguide.tour.TourController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SpeechSettings(guide: TourController, state: GuideState) {
    val speaker = guide.speechSettings ?: return
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var options by remember { mutableStateOf<List<SpeechChoice>?>(null) }
    val cloud by speaker.gemini.authorization.collectAsState()
    var appliedLocal by remember { mutableStateOf<SpeechChoice?>(null) }
    var appliedCloud by remember(cloud) { mutableStateOf(speaker.cloud) }
    val applied = if (cloud) appliedCloud else appliedLocal
    var draft by remember(cloud) {
        mutableStateOf(VoiceDraft(appliedLocal, if (cloud) appliedCloud else null,
            if (cloud) SpeechSource.GEMINI else SpeechSource.ANDROID))
    }
    var preview by remember { mutableStateOf<Job?>(null) }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val idle = state.current == null && !state.questionBusy && !state.museumBusy
    fun cancel() {
        if (preview?.isActive == true && draft.current?.source == SpeechSource.GEMINI) speaker.gemini.cancel()
        preview?.cancel()
        speaker.cancelPreview()
        preview = null
        status = ""
        error = ""
    }
    DisposableEffect(speaker, cloud, idle, state.active) { onDispose { cancel() } }
    var scan by remember { mutableIntStateOf(0) }
    LaunchedEffect(scan, cloud, state.voiceReady) {
        appliedLocal = speaker.local.selected()
        options = speaker.local.options()
        val previous = draft.local
        val valid = options.orEmpty().any { it.model == previous?.model && it.voice == previous.voice }
        if (!valid) draft = draft.copy(local = appliedLocal)
    }
    fun choose(value: SpeechChoice) {
        cancel()
        draft = draft.pick(value)
    }
    Text("Голос рассказчика", style = MaterialTheme.typography.titleMedium)
    Text(applied?.description() ?: if (options == null) "Ищем русский голос…" else "Офлайн-голос не найден")
    if (!idle) Text("Завершите воспроизведение перед сменой голоса.")
    if (!cloud) {
        var expand by remember { mutableStateOf(false) }
        OutlinedButton(onClick = { expand = !expand }) { Text(if (expand) "Скрыть настройки Gemini TTS" else "Подключить Gemini TTS") }
        if (expand) {
            var key by remember { mutableStateOf("") }
            val validKey = GeminiSpeech.keyFormat.matches(key)
            val hint = when {
                key.isEmpty() -> "Вставьте ключ из Google AI Studio целиком. Если он начинается с AQ., оставьте точку."
                !validKey -> "Проверьте ключ. Нужно от 20 до 256 символов без пробелов и кавычек. Сохраните точку после AQ и проверьте, нет ли лишней точки в конце."
                state.current != null -> "Завершите воспроизведение, чтобы включить Gemini."
                !idle -> "Дождитесь ответа гида, чтобы включить Gemini."
                else -> null
            }
            Text("Ключ хранится в памяти до отключения Gemini или завершения процесса приложения.")
            OutlinedTextField(value = key, onValueChange = { key = it.trim() }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), isError = key.isNotEmpty() && !validKey,
                label = { Text("Ключ Gemini API") }, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            if (hint != null) Text(hint,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = if (key.isNotEmpty() && !validKey) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            Text("Для тестирования разработчиком 18+. Чтобы избежать расходов, используйте проект без биллинга. Гид не видит ваш тариф.",
                style = MaterialTheme.typography.bodySmall)
            Text("При озвучке Google получит текст, включая ответы и названия мест, и параметры голоса.")
            Button(enabled = hint == null, onClick = {
                cancel()
                speaker.gemini.enable(key, consent = true)
                key = ""
                expand = false
                error = ""
                guide.refreshVoice()
            }) { Text("Согласен, включить Gemini") }
        }
    }
    if (cloud) {
        val requests by speaker.gemini.requests.collectAsState()
        val restriction by speaker.gemini.restriction.collectAsState()
        Text("Запросов озвучки за сеанс — $requests. Длинный рассказ может состоять из нескольких запросов. Пробы голоса тоже учитываются.")
        restriction?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        TextButton(onClick = {
            runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse("https://aistudio.google.com/rate-limit"))) }
                .onFailure { error = "Откройте раздел Rate limits в Google AI Studio." }
        }) { Text("Лимиты проекта в AI Studio") }
        Text("Gemini включён на этот сеанс. Нажмите «Проверить звук». Для новых записей нужен интернет.")
        TextButton(onClick = {
            cancel()
            speaker.gemini.disable()
            guide.refreshVoice()
        }) { Text("Отключить Gemini и вернуться к офлайн-голосу") }
        Text("Сравните на одном отрывке. Выбор для пробы не меняет рассказчика.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SpeechSource.entries.forEach { source ->
                FilterChip(selected = draft.source == source, enabled = idle, onClick = {
                    cancel()
                    draft = draft.copy(source = source)
                }, label = { Text(if (source == SpeechSource.ANDROID) "Офлайн" else "Gemini") })
            }
        }
    }
    val current = draft.current
    if (draft.source == SpeechSource.GEMINI && current != null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GeminiSpeech.models.forEach { model ->
                FilterChip(selected = current.model == model, enabled = idle,
                    onClick = { choose(current.copy(model = model)) },
                    label = { Text(if ("lite" in model) "Flash Lite" else "Flash") })
            }
        }
        Text("Голос для пробы", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GeminiSpeech.voices.forEach { name ->
                FilterChip(selected = current.voice == name, enabled = idle,
                    onClick = { choose(current.copy(voice = name)) }, label = { Text(name) })
            }
        }
    } else {
        if (options == null) LinearProgressIndicator()
        else if (options.isNullOrEmpty()) Text("Русский офлайн-голос не найден. В настройках Android откройте «Синтез речи» → шестерёнка → «Установка голосовых данных» → «Русский». Вернитесь и обновите список.")
        else if (current != null) {
            val choices = options.orEmpty()
            Text(current.model, style = MaterialTheme.typography.bodySmall)
            VoiceMenu("Голос", current.voice, choices.map { it.voice }, idle) { name ->
                choices.find { it.voice == name }?.let { choose(it.copy(delivery = current.delivery)) }
            }
        }
        if (options?.isEmpty() == true) {
            TextButton(onClick = {
                try {
                    context.startActivity(android.content.Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
                } catch (_: Exception) {
                    error = "Установка недоступна. Откройте настройки Android и найдите «Синтез речи». Если движка нет, установите его из магазина приложений."
                }
            }) { Text("Установить голосовые данные") }
        }
        TextButton(enabled = idle, onClick = {
            cancel()
            draft = draft.copy(local = null)
            options = null
            speaker.local.reconnect()
            scan++
            guide.refreshVoice()
        }) { Text("Обновить список голосов") }
    }
    if (state.active) Text("Для проверки звука завершите прогулку.")
    if (current != null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Delivery.entries.forEach { style ->
                FilterChip(selected = current.delivery == style, enabled = idle,
                    onClick = { choose(current.copy(delivery = style)) }, label = { Text(style.label) })
            }
        }
        if (!state.active && idle) {
            if (current.source == SpeechSource.GEMINI) Text("Новый пример расходует квоту Gemini. Готовые записи воспроизводятся из кэша.")
            listOf("Проверить звук" to SAMPLE, "Длинный пример" to EXTENDED).forEach { (label, sample) ->
                OutlinedButton(onClick = {
                    cancel()
                    val audio = context.getSystemService(android.media.AudioManager::class.java)
                    if (audio?.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) == 0) {
                        error = "Громкость мультимедиа на нуле. Прибавьте звук и повторите."
                        return@OutlinedButton
                    }
                    val job = scope.launch(start = CoroutineStart.LAZY) {
                        try {
                            status = "Готовим пример · ${current.voice}"
                            speaker.preview(sample, current)
                            while (true) {
                                val playback = speaker.snapshot()
                                if (playback.id != "preview" || playback.phase == PlaybackPhase.STOPPED) break
                                if (playback.phase == PlaybackPhase.COMPLETED) {
                                    status = "Пример завершён · ${current.voice}"
                                    break
                                }
                                if (playback.phase == PlaybackPhase.ERROR) throw ServiceFailure("Не удалось воспроизвести пример.")
                                status = "${playback.phase.label} · ${current.voice} · ${PlaybackTimeline.time(playback.positionMs)}"
                                delay(250)
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            if (preview == coroutineContext[Job]) {
                                status = ""
                                error = (e as? ServiceFailure)?.safeMessage ?: "Не удалось озвучить пример."
                            }
                        } finally {
                            if (preview == coroutineContext[Job]) preview = null
                        }
                    }
                    preview = job
                    job.start()
                }) { Text(label) }
            }
            if (status.isNotBlank()) Text(status)
            if (preview != null) TextButton(onClick = { cancel() }) { Text("Остановить пример") }
        }
        if (current != applied) {
            val disconnect = cloud && current.source == SpeechSource.ANDROID
            if (disconnect) Text("Применение офлайн-голоса отключит Gemini и удалит ключ из памяти.")
            Button(enabled = idle, onClick = {
                cancel()
                if (current.source == SpeechSource.GEMINI) {
                    speaker.cloud = current
                    appliedCloud = current
                } else {
                    speaker.local.choice = current
                    appliedLocal = current
                    if (disconnect) speaker.gemini.disable()
                }
                guide.refreshVoice()
            }) { Text(if (disconnect) "Применить офлайн и отключить Gemini" else "Применить голос") }
            TextButton(onClick = { applied?.let { choose(it) } }) { Text("Вернуть текущий голос") }
        }
    }
    if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
    var diagnostics by remember { mutableStateOf(false) }
    TextButton(onClick = { diagnostics = !diagnostics }) { Text("Диагностика озвучки") }
    if (diagnostics) {
        val d = speaker.diagnostics
        Text("Последняя подготовка: ${d.preparationMs} мс. Фрагментов из кэша: ${d.hits}. " +
            "Ошибок: ${d.failures}, из них лимитов: ${d.quotaFailures}. " +
            "Создано: ${d.generatedMs} мс, ${d.inputCharacters} знаков. " +
            "Оценка облачного расхода для Android: 0. Отчёт сервиса: ${d.reportedTokens ?: "нет"}.")
    }
}

@Composable
private fun VoiceMenu(label: String, current: String, values: List<String>, enabled: Boolean, pick: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, enabled = enabled) { Text("$label · $current ▾") }
        DropdownMenu(expanded, { expanded = false }) {
            values.forEach { value ->
                DropdownMenuItem(text = { Text(value) }, enabled = enabled,
                    onClick = { expanded = false; pick(value) })
            }
        }
    }
}
