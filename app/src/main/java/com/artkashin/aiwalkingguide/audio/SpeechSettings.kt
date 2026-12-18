package com.artkashin.aiwalkingguide.audio

import androidx.compose.material3.*
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import com.artkashin.aiwalkingguide.BuildConfig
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
    val context = androidx.compose.ui.platform.LocalContext.current
    var options by remember { mutableStateOf<List<SpeechChoice>?>(null) }
    var selected by remember { mutableStateOf(speaker.local.choice) }
    var preview by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf("") }
    val idle = state.current == null && !state.questionBusy && !state.museumBusy
    fun cancel() {
        if (preview?.isActive == true) speaker.gemini.cancel()
        preview?.cancel()
        speaker.cancelPreview()
        preview = null
    }
    DisposableEffect(speaker) { onDispose { cancel() } }
    var cloud by remember { mutableStateOf(speaker.gemini.enabled) }
    var config by remember { mutableStateOf(speaker.cloud) }
    var scan by remember { mutableIntStateOf(0) }
    LaunchedEffect(state.voiceReady, scan, cloud) {
        if (cloud) return@LaunchedEffect
        selected = speaker.local.selected()
        options = speaker.local.options()
    }
    fun choose(value: SpeechChoice) {
        cancel()
        if (cloud) {
            speaker.cloud = value
            config = value
        } else {
            speaker.local.choice = value
            selected = value
        }
        error = ""
        guide.refreshVoice()
    }
    Text("По умолчанию голос создаётся на телефоне без интернета.")
    if (!idle) Text("Завершите воспроизведение перед сменой голоса.")
    if (!BuildConfig.PERSONAL_TTS) {
        Text("Gemini TTS доступен только в отдельной сборке «Гид рядом · Тест». Здесь используется голос Android.")
    }
    if (BuildConfig.PERSONAL_TTS && !cloud) {
        var expand by remember { mutableStateOf(false) }
        TextButton(onClick = { expand = !expand }) { Text("Gemini TTS · эксперимент") }
        if (expand) {
            var key by remember { mutableStateOf("") }
            var free by remember { mutableStateOf(false) }
            var allow by remember { mutableStateOf(false) }
            Text("Только для личного тестирования разработчиком 18+. Проверьте квоту в AI Studio. Приложение не видит тариф. Ключ остаётся в памяти до отключения или завершения процесса.")
            OutlinedTextField(value = key, onValueChange = { key = it.trim() }, singleLine = true,
                label = { Text("Ключ Gemini API") }, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            FilterChip(selected = free, onClick = { free = !free },
                label = { Text("Проверил Free Tier без биллинга и право использования") })
            FilterChip(selected = allow, onClick = { allow = !allow },
                label = { Text("Разрешаю отправлять Google тексты озвучки, включая ответы и названия мест, и параметры голоса") })
            Button(enabled = idle && free && allow && key.matches(Regex("[A-Za-z0-9_-]{20,256}")), onClick = {
                cancel()
                speaker.gemini.enable(key, free, allow)
                key = ""
                cloud = true
                expand = false
                error = ""
                guide.refreshVoice()
            }) { Text("Включить на этот сеанс") }
        }
    }
    val current = if (cloud) config else options?.find { it.model == selected?.model && it.voice == selected?.voice }
    if (cloud) {
        Text("Активна озвучка Gemini TTS · нужен интернет")
        Button(onClick = {
            cancel()
            speaker.gemini.disable()
            cloud = false
            error = ""
            guide.refreshVoice()
        }) { Text("Отключить Gemini и вернуться к офлайн-голосу") }
        GeminiSpeech.models.forEach { model ->
            FilterChip(selected = config.model == model, enabled = idle,
                onClick = { choose(config.copy(model = model)) }, label = { Text(model) })
        }
        GeminiSpeech.voices.forEach { voice ->
            FilterChip(selected = config.voice == voice, enabled = idle,
                onClick = { choose(config.copy(voice = voice)) }, label = { Text(voice) })
        }
    } else {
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
        if (options?.isEmpty() == true) {
            TextButton(onClick = {
                try {
                    context.startActivity(android.content.Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
                } catch (_: Exception) {
                    error = "Установка недоступна. Откройте настройки Android и найдите «Синтез речи». Если движка нет, установите его из магазина приложений."
                }
            }) { Text("Установить голосовые данные") }
            if (error.isNotBlank()) Text(error)
        }
        TextButton(enabled = idle, onClick = {
            cancel()
            options = null
            speaker.local.reconnect()
            scan++
            guide.refreshVoice()
        }) { Text("Обновить список голосов") }
    }
    if (state.active) Text("Для проверки звука завершите прогулку.")
    if (current != null) {
        Delivery.entries.forEach { style ->
            FilterChip(selected = current.delivery == style, enabled = idle,
                onClick = { choose(current.copy(delivery = style)) }, label = { Text(style.label) })
        }
        if (!state.active && idle) {
            listOf("Проверить звук" to SAMPLE, "Длинный пример" to EXTENDED).forEach { (label, sample) ->
                TextButton(onClick = {
                    cancel()
                    error = ""
                    val audio = context.getSystemService(android.media.AudioManager::class.java)
                    if (audio?.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) == 0) {
                        error = "Громкость мультимедиа на нуле. Прибавьте звук и повторите."
                        return@TextButton
                    }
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
