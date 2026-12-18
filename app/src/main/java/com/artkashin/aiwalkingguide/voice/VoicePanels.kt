package com.artkashin.aiwalkingguide.voice

import android.Manifest
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.*
import com.artkashin.aiwalkingguide.audio.PlaybackPhase
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.artkashin.aiwalkingguide.tour.*

@Composable
fun VoiceSettingsPanel(guide: TourController,s: GuideState) {
    var modelConsent by remember { mutableStateOf(false) }
    var phrase by rememberSaveable(s.voice.phrase) { mutableStateOf(s.voice.phrase) }
    Text("Офлайн-распознавание", style = MaterialTheme.typography.titleLarge)
    if (!s.voiceModelReady) {
        Text("Для голосовых команд нужна русская модель: около 45 МБ загрузки и 90 МБ на телефоне.")
        val progress = s.modelDownload
        if (progress == null) OutlinedButton(onClick = { modelConsent = true }) { Text("Загрузить офлайн-модель") }
        else {
            LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
            Text("Загрузка $progress%")
        }
    } else {
        OutlinedTextField(phrase, { phrase = it.take(50) }, enabled = !s.voice.enabled,
            label = { Text("Фраза пробуждения, 2–4 русских слова") }, modifier = Modifier.fillMaxWidth())
        if (!s.voice.enabled) TextButton(onClick = { guide.wakePhrase(phrase) }) { Text("Сохранить фразу") }
    }
    if(modelConsent)AlertDialog(onDismissRequest={modelConsent=false},title={Text("Загрузить русскую модель?")},text={Text("Около 45 МБ будут загружены с alphacephei.com и проверены по контрольной сумме. Требуется около 90 МБ постоянного и до 200 МБ временного места. Модель Vosk распространяется по Apache 2.0; микрофон во время загрузки не включается.")},confirmButton={TextButton(onClick={modelConsent=false;guide.installVoiceModel()}){Text("Загрузить")}},dismissButton={TextButton(onClick={modelConsent=false}){Text("Отмена")}})
}

@Composable
fun VoiceSessionPanel(guide: TourController,s: GuideState,onSettings: () -> Unit) {
    val context=LocalContext.current;val owner=LocalLifecycleOwner.current
    var micConsent by remember{mutableStateOf(false)}
    fun service(action: String) {
        if(!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)){guide.notice("Откройте экран гида и включите микрофон вручную.");return}
        try{ContextCompat.startForegroundService(context,Intent(context,GuideService::class.java).setAction(action))}
        catch(_: Exception){guide.notice("Не удалось включить микрофон из текущего состояния Android. Откройте приложение и повторите.")}
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted->
        if(granted && guide.state.value.active)service("voice_on") else guide.notice("Микрофон не разрешён или прогулка завершена. Голосовой режим не включён.")
    }
    Text("Микрофон на прогулке", style = MaterialTheme.typography.headlineMedium)
    Text(s.voice.phase.label)
    Text("Фраза пробуждения: «${s.voice.phrase}»")
    if (s.voice.error.isNotBlank()) Text(s.voice.error)
    Text("Во время рассказа микрофон выключен. Нажмите паузу и через две секунды произнесите фразу и команду.")
    if (s.voice.enabled) {
        Button(onClick = { service("voice_off") }) { Text("Выключить микрофон") }
    } else if (!s.voiceModelReady) {
        Text("Для распознавания нужна русская офлайн-модель.")
        Button(onClick = onSettings) { Text("Открыть настройки модели") }
    } else if (!s.active || s.replay) {
        Text("Начните обычную прогулку, чтобы включить микрофон.")
    } else {
        Button(onClick = { micConsent = true }) { Text("Включить на эту прогулку") }
    }
    if(micConsent)AlertDialog(onDismissRequest={micConsent=false},title={Text("Включить микрофон на прогулке?")},text={Text("Микрофон будет работать с постоянным уведомлением, в том числе при заблокированном экране на поддерживаемых телефонах. Фраза и команда распознаются локально; звук ожидания не отправляется и не сохраняется. После фразы вопрос, контекст рассказов/диалога, цели и свежая приблизительная позиция отправятся в ChatGPT с использованием включённого лимита подписки. Команды паузы/продолжения выполняются локально. Во время речи и звонков микрофон отключён. Завершение прогулки останавливает запись. Для запросов нужны разрешённая подписка и отключённые дополнительные кредиты.")},confirmButton={TextButton(onClick={micConsent=false;if(ContextCompat.checkSelfPermission(context,Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)service("voice_on") else permission.launch(Manifest.permission.RECORD_AUDIO)}){Text("Разрешить на эту прогулку")}},dismissButton={TextButton(onClick={micConsent=false}){Text("Отмена")}})
}

@Composable
fun ConversationPanel(guide: TourController, s: GuideState, listenOnEntry: Boolean, consumed: () -> Unit, onAsk: (Boolean) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var shareLocation by rememberSaveable { mutableStateOf(true) }
    var allowed by remember { mutableStateOf(context.canRecord()) }
    var denied by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf<Job?>(null) }
    var message by remember { mutableStateOf("") }
    val playing = s.playback.phase in setOf(PlaybackPhase.PLAYING, PlaybackPhase.BUFFERING, PlaybackPhase.GENERATING)
    val scope = rememberCoroutineScope()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted
        denied = !granted
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) allowed = context.canRecord()
            if (event == Lifecycle.Event.ON_PAUSE) recording?.cancel()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); recording?.cancel() }
    }
    fun listen() {
        allowed = context.canRecord()
        if (!allowed || !s.voiceModelReady || playing || s.questionBusy || s.replay || recording != null ||
            !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        guide.editQuestion("")
        message = "Готовим микрофон…"
        recording = scope.launch {
            try {
                val text = recognizeQuestion(context) { message = "Говорите. После паузы запись остановится." }
                ensureActive()
                allowed = context.canRecord()
                if (allowed) guide.editQuestion(text)
                message = if (text.isBlank()) "Не расслышал. Попробуйте ещё раз." else ""
            } catch (e: CancellationException) {
                message = "Запись остановлена."
                throw e
            } catch (_: LinkageError) {
                message = "Не удалось запустить распознавание на этом телефоне."
            } catch (_: Exception) {
                allowed = context.canRecord()
                message = "Микрофон недоступен. Проверьте доступ и повторите."
            } finally { recording = null }
        }
    }
    LaunchedEffect(listenOnEntry, playing) {
        if (listenOnEntry && !playing) {
            consumed()
            listen()
        }
    }
    LaunchedEffect(playing, s.questionBusy, s.replay) {
        if (playing || s.questionBusy || s.replay) recording?.cancel()
    }
    Text("Спросить гида", style = MaterialTheme.typography.headlineMedium)
    Text("Голос распознаётся на телефоне. Аудио не сохраняется.")
    when {
        !allowed -> {
            Button(onClick = { permission.launch(Manifest.permission.RECORD_AUDIO) }) { Text("Разрешить микрофон") }
            if (denied) TextButton(onClick = {
                context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:${context.packageName}")))
            }) { Text("Открыть разрешения Android") }
        }
        !s.voiceModelReady -> VoiceSettingsPanel(guide, s)
        playing -> Text("Чтобы задать вопрос, поставьте рассказ на паузу.")
        s.questionBusy -> Text("Готовим ответ…")
        else -> {
            if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.titleMedium)
            if (recording != null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(onClick = { recording?.cancel() }) { Text("Остановить запись") }
            } else {
                if (s.questionDraft.isNotBlank()) {
                    Text(s.questionDraft, style = MaterialTheme.typography.titleLarge)
                    Text("В ChatGPT отправятся текст вопроса, контекст рассказов и диалог.")
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(shareLocation, { shareLocation = it })
                        Text("Учесть свежую приблизительную позицию")
                    }
                    Button(onClick = {
                        allowed = context.canRecord()
                        if (allowed) onAsk(shareLocation)
                    }) { Text("Спросить и озвучить") }
                }
                Button(onClick = ::listen, enabled = !s.replay) {
                    Text(if (s.questionDraft.isBlank()) "Задать вопрос голосом" else "Сказать заново")
                }
            }
        }
    }
    TextButton(onClick = { recording?.cancel(); onCancel() }) {
        Text(if (s.questionBusy) "Отменить ответ" else "Отменить вопрос")
    }
}
