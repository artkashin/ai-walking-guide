package com.artkashin.aiwalkingguide.audio

import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.artkashin.aiwalkingguide.net.ServiceFailure
import com.artkashin.aiwalkingguide.tour.GuideState
import com.artkashin.aiwalkingguide.tour.TourController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun SpeechSettings(guide: TourController, state: GuideState) {
    val speaker = guide.speechSettings ?: return
    val scope = rememberCoroutineScope()
    var options by remember { mutableStateOf<List<SpeechChoice>?>(null) }
    var selected by remember { mutableStateOf(speaker.local.choice) }
    var preview by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf("") }
    val idle = state.current == null && !state.questionBusy && !state.museumBusy
    fun cancel() {
        preview?.cancel()
        speaker.cancelPreview()
        preview = null
    }
    DisposableEffect(speaker) { onDispose { cancel() } }
    var scan by remember { mutableIntStateOf(0) }
    LaunchedEffect(state.voiceReady, scan) {
        selected = speaker.local.selected()
        options = speaker.local.options()
    }
    fun choose(value: SpeechChoice) {
        cancel()
        speaker.local.choice = value
        selected = value
        error = ""
        guide.refreshVoice()
    }
    Text("По умолчанию голос создаётся на телефоне без интернета.")
    if (!idle) Text("Завершите воспроизведение перед сменой голоса.")
    val current = options?.find { it.model == selected?.model && it.voice == selected?.voice }
    if (options == null) LinearProgressIndicator()
    else if (options.isNullOrEmpty()) Text("Русский офлайн-голос не найден. В настройках Android откройте «Синтез речи» → шестерёнка → «Установка голосовых данных» → «Русский». Вернитесь и обновите список.")
    else {
        Text(options.orEmpty().first().model)
        var expanded by remember { mutableStateOf(false) }
        OutlinedButton(onClick = { expanded = true }, enabled = idle) { Text(current?.voice ?: "Выбрать голос Android") }
        DropdownMenu(expanded, { expanded = false }) {
            options.orEmpty().forEach { option ->
                DropdownMenuItem(text = { Text(option.voice) }, onClick = {
                    expanded = false
                    choose(option.copy(delivery = selected?.delivery ?: Delivery.NORMAL))
                }, enabled = idle)
            }
        }
    }
    TextButton(enabled = idle, onClick = {
        cancel()
        options = null
        speaker.local.reconnect()
        scan++
        guide.refreshVoice()
    }) { Text("Обновить список голосов") }
    if (current != null) {
        Delivery.entries.forEach { style ->
            FilterChip(selected = selected?.delivery == style, enabled = idle,
                onClick = { choose(current.copy(delivery = style)) }, label = { Text(style.label) })
        }
        if (!state.active && idle) {
            listOf("Проверить звук" to SAMPLE, "Длинный пример" to EXTENDED).forEach { (label, sample) ->
                TextButton(onClick = {
                    cancel()
                    error = ""
                    preview = scope.launch {
                        try { speaker.preview(sample) }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { error = (e as? ServiceFailure)?.safeMessage ?: "Не удалось озвучить пример." }
                    }
                }) { Text(label) }
            }
            if (preview != null) TextButton(onClick = { cancel() }) { Text("Остановить пример") }
            if (error.isNotBlank()) Text(error)
        }
    }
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
