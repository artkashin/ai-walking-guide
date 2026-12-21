package com.artkashin.aiwalkingguide

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected as isSelected
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artkashin.aiwalkingguide.audio.NarrationItem
import com.artkashin.aiwalkingguide.audio.PlaybackPhase
import com.artkashin.aiwalkingguide.tour.*
import com.artkashin.aiwalkingguide.pack.withLocalPlaces

internal enum class AccessRequest { WALK, AUTOMATIC, ACTION }

internal val GuideState.storyInProgress: Boolean
    get() = playback.phase in setOf(PlaybackPhase.GENERATING, PlaybackPhase.BUFFERING, PlaybackPhase.PLAYING, PlaybackPhase.PAUSED)

@Composable
internal fun AccessDialog(
    s: GuideState, request: AccessRequest, searchConsent: Boolean,
    onDismiss: () -> Unit, onExitReplay: () -> Unit, onAuth: (Boolean) -> Unit, onCancelAuth: () -> Unit,
    onModels: () -> Unit, onVoice: () -> Unit, onUsage: () -> Unit, onConfirm: (Boolean, Boolean) -> Unit
) {
    val blocker = s.inferenceBlocker
    val starting = request == AccessRequest.WALK
    val automatic = request != AccessRequest.ACTION
    val checkVoice = automatic && blocker in listOf(null, InferenceBlocker.CREDITS) && s.voiceReady != true
    val confirmCredits = blocker == InferenceBlocker.CREDITS && !checkVoice
    val needsConfirmation = (blocker == null || confirmCredits) && !checkVoice
    val message = when {
        s.authenticating -> "Завершите вход в браузере и вернитесь в приложение."
        checkVoice && s.voiceReady == null -> "Проверяем установленный русский голос…"
        checkVoice -> "Для автоматических рассказов выберите русский офлайн-голос Android."
        blocker == InferenceBlocker.REPLAY -> "Сетевые действия недоступны в тестовом GPS-реплее."
        blocker == InferenceBlocker.ACCOUNT -> if (s.accountNeedsLogin) "Доступ ChatGPT больше не действует. Войдите снова через ChatGPT."
            else "Подключите аккаунт через официальный вход ChatGPT."
        blocker == InferenceBlocker.PLAN -> "Разрешите приложению использовать включённый лимит подписки ChatGPT."
        blocker == InferenceBlocker.MODEL_LOADING -> "Проверяем доступные модели ChatGPT…"
        blocker == InferenceBlocker.MODEL -> s.modelError.ifBlank { "Доступная модель ChatGPT не выбрана." }
        else -> buildString {
            if (starting && !searchConsent) append("Для поиска мест текущая позиция передаётся Wikipedia. Точки пути сохраняются на телефоне до очистки истории. GPS продолжит работать с уведомлением.\n\n")
            if (automatic) append("Гид будет автоматически отправлять факты о новых местах в ChatGPT с использованием лимита подписки, в том числе поверх Google Maps. В пределах 500 м гид готовит все подходящие места по очереди. Даже если пройти мимо, это может расходовать лимит ChatGPT. Автоозвучка не расходует квоту Gemini.\n\n")
            if (confirmCredits) append("Подтвердите, что дополнительные кредиты и автопокупки отключены для гида в ChatGPT. Приложение не может проверить это на сервере. Если отключить их нельзя, оставьте AI-запросы выключенными.")
        }.trim()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(when (request) {
            AccessRequest.WALK -> "Начать прогулку"
            AccessRequest.AUTOMATIC -> "Автоматические рассказы"
            AccessRequest.ACTION -> "Доступ к ChatGPT"
        }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(message)
                if (s.authenticating || blocker == InferenceBlocker.MODEL_LOADING || checkVoice && s.voiceReady == null)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                if (confirmCredits) TextButton(onClick = onUsage) { Text("Настройки лимитов ChatGPT") }
                if (starting && !s.replay) {
                    if (!searchConsent && !needsConfirmation) Text("Для поиска мест GPS-позиция передаётся Wikipedia. Точки пути сохраняются на телефоне до очистки истории. Прогулка продолжится с уведомлением.")
                    TextButton(onClick = { onConfirm(false, true) }) { Text(if (searchConsent) "Начать без AI" else "Разрешить поиск и начать без AI") }
                }
            }
        },
        confirmButton = {
            when {
                s.authenticating -> TextButton(onClick = onCancelAuth) { Text("Отменить вход") }
                checkVoice && s.voiceReady == false -> TextButton(onClick = onVoice) { Text("Настроить русский голос") }
                blocker == InferenceBlocker.REPLAY -> TextButton(onClick = onExitReplay) { Text("Завершить GPS-реплей") }
                blocker == InferenceBlocker.ACCOUNT -> TextButton(onClick = { onAuth(false) }) { Text("Войти через ChatGPT") }
                blocker == InferenceBlocker.PLAN -> TextButton(onClick = { onAuth(true) }) { Text("Разрешить подписку") }
                blocker == InferenceBlocker.MODEL -> TextButton(onClick = onModels) { Text("Повторить проверку моделей") }
                needsConfirmation -> TextButton(onClick = { onConfirm(confirmCredits, false) }) {
                    Text(when {
                        starting && confirmCredits -> "Подтвердить и начать"
                        starting -> "Разрешить и начать"
                        confirmCredits -> "Подтверждаю"
                        else -> "Включить рассказы"
                    })
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WalkScreen(
    s: GuideState,
    onStart: () -> Unit, onAutomatic: () -> Unit, onRecover: () -> Unit, onStop: () -> Unit,
    onDirections: (Poi) -> Unit, onNarrate: (Poi, String?) -> Unit, onDetails: (Poi) -> Unit, onRetry: () -> Unit,
    onCancelQuestion: () -> Unit, onVoiceSettings: () -> Unit, onPermissionSettings: (() -> Unit)?,
    onAutoMetres: (Int) -> Unit = {},
    linkedObject: @Composable (Poi) -> Unit = {},
    trackMap: @Composable () -> Unit = {}
) {
    Text("Гид рядом", style = MaterialTheme.typography.headlineMedium)
    if (s.replay) Text(s.replayResult, color = MaterialTheme.colorScheme.error)
    if (!s.active) {
        Button(onClick = onStart, modifier = Modifier.fillMaxWidth()) { Text("Начать прогулку") }
        if (onPermissionSettings != null) TextButton(onClick = onPermissionSettings) { Text("Разрешить геолокацию в Android") }
    } else {
        Text(when {
            s.automaticHeld -> "Гид ждёт продолжения"
            s.automatic -> "Автоматические рассказы включены"
            else -> "Автоматический гид выключен"
        }, style = MaterialTheme.typography.titleMedium)
        AutoRadiusButton(s.autoMetres, onAutoMetres)
        val blocker = s.inferenceBlocker
        Text(when {
            s.questionBusy -> "Готовим ответ гида…"
            s.playback.phase == PlaybackPhase.ERROR -> s.message
            s.playback.phase == PlaybackPhase.PAUSED -> "Рассказ на паузе. Продолжите его в плеере."
            s.storyInProgress -> s.playback.phase.label
            s.automaticHeld -> "После остановки рассказа гид ждёт вашей команды."
            s.automatic && blocker == InferenceBlocker.MODEL_LOADING -> "Проверяем доступные модели…"
            s.automatic && blocker != null -> "Нужно восстановить доступ к ChatGPT."
            s.automatic && s.voiceReady == false -> "Нужен русский офлайн-голос."
            s.gpsUncertain -> "Проверяем точность GPS. Автоматические рассказы ждут новой позиции."
            s.position == null -> "Ждём свежую позицию GPS…"
            s.position.accuracy > 15 -> "Ждём более точную позицию GPS (сейчас ±${s.position.accuracy.toInt()} м)."
            s.preparingAhead != null -> "Заранее готовим «${s.preparingAhead}». Автостарт в пределах ${s.autoMetres} м."
            s.busy -> "Ищем места поблизости…"
            s.automatic -> if (s.pois.none { it.id !in s.excluded && it.aliases.none(s.excluded::contains) })
                "Новых мест для рассказа пока нет." else "Рассказ начнётся после двух замеров в пределах ${s.autoMetres} м."
            else -> "Можно выбрать рассказ вручную."
        })
        if (s.automatic && s.queueSize > 0) {
            Text("Готово в радиусе 500 м · ${s.readyAhead.size} из ${s.queueSize}")
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onAutomatic) {
                Text(if (s.automatic && !s.automaticHeld) "Приостановить гида" else "Продолжить с гидом")
            }
            TextButton(onClick = onStop) { Text("Завершить прогулку") }
        }
        if (s.automatic && (blocker != null && blocker != InferenceBlocker.MODEL_LOADING || s.voiceReady == false)) {
            TextButton(onClick = onRecover) { Text("Устранить причину") }
        }
        }
    if (s.playback.phase == PlaybackPhase.ERROR) TextButton(onClick = onVoiceSettings) { Text("Проверить настройки голоса") }
    if (s.questionBusy) TextButton(onClick = onCancelQuestion) { Text("Отменить ответ") }
    s.goals.firstOrNull()?.let { goal ->
        Text("Следующая цель · ${goal.title} · осталось ${s.goals.size}", style = MaterialTheme.typography.titleSmall)
        Directions(goal, s, onDirections)
    }
    if (s.active) trackMap()
    if (s.active) com.artkashin.aiwalkingguide.art.WalkIllustration(s)
    val places = remember(s.pois, s.position, s.cards, s.active, s.replay) { s.position?.let { GuidePolicy.nearby(it, s.withLocalPlaces()) } ?: s.pois }
    if (s.active || places.isNotEmpty()) Text("Рядом", style = MaterialTheme.typography.titleLarge)
    if (s.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (s.active) TextButton(onClick = onRetry, enabled = !s.busy && s.position != null) { Text("Обновить места") }
    places.forEach { place ->
        val heard = place.id in s.listened || place.aliases.any(s.listened::contains)
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text(place.title, style = MaterialTheme.typography.titleMedium)
                Text(place.sourceLabel(), style = MaterialTheme.typography.bodySmall)
                Directions(place, s, onDirections)
                if (heard) Text("Прослушано", style = MaterialTheme.typography.bodySmall)
                linkedObject(place)
                if (place.source.startsWith("guide-pack:")) {
                    Button({ onNarrate(place, null) }) { Text("Слушать сохранённый рассказ") }
                } else StoryButtons(place, s, onChoose = onNarrate)
                TextButton(onClick = { onDetails(place) }) { Text("О месте и маршруте") }
            }
        }
    }
}

@Composable
internal fun StoryLibrary(s: GuideState, onNarrate: (Poi, String?) -> Unit, play: (NarrationItem) -> Unit, guide: TourController? = null) {
    LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text("Истории прогулки", style = MaterialTheme.typography.headlineMedium) }
        if (guide != null) item {
            PackLibrary(guide, s)
            LocalLibrary(guide, s)
        }
        if (s.savedNarrations.isEmpty()) item { Text("Сохранённых рассказов пока нет.") }
        items(s.savedNarrations.distinctBy { if (it.kind == "FOLLOW_UP") it.id else it.poi?.id ?: it.id }, key = { it.id }) { story ->
            val label = when (story.kind) {
                "FOLLOW_UP" -> "Ответ гида"
                "MUSEUM" -> "Музей"
                else -> if (story.id.startsWith("art:")) "Музей" else "Место"
            }
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(story.title, style = MaterialTheme.typography.titleMedium)
                    Text("$label · ${if (story.listened) "Прослушано" else "Сохранено"}", style = MaterialTheme.typography.bodySmall)
                    if (story.kind == "FOLLOW_UP") {
                        Text(story.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (guide != null) SavePlace(guide, s, story.id, story.text)
                    }
                    if (story.poi != null && story.kind != "FOLLOW_UP") {
                        StoryButtons(story.poi, s, onChoose = onNarrate)
                        if (guide != null && story.kind == "POI") RecordingButton(guide, story.poi)
                        s.savedNarrations.forPlace(story.poi).firstOrNull { it.lengthChoice == null }?.let { old ->
                            TextButton(onClick = { play(old) }, enabled = !s.replay) { Text("Повторить прежнюю запись") }
                        }
                    } else TextButton(onClick = { play(story) }, enabled = !s.replay) {
                        Text(if (story.listened) "Повторить рассказ" else "Воспроизвести рассказ")
                    }
                }
            }
        }
        val savedTitles = s.savedNarrations.map { it.title }.toSet()
        val withoutStory = s.history.filter { it.first !in savedTitles }
        items(withoutStory) { (title, status) ->
            Text("$title · ${when(status) { "SKIPPED" -> "Пропущено"; "COMPLETED" -> "Прослушано"; else -> "В работе" }}")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RouteScreen(guide: TourController, s: GuideState, open: (String) -> Unit) {
    val plan = remember(guide.sessionKey()) { guide.review().plan }
    var expanded by remember { mutableStateOf(false) }
    Text(plan?.name ?: "Текущая прогулка",style=MaterialTheme.typography.titleLarge)
    if (s.goals.isEmpty()) Text("Все точки пройдены или пропущены.")
    else {
        val next=s.goals.first()
        val left=s.goals.map { it.id }.toSet()
        plan?.let { Text("По плану осталось ${it.stops.count { stop -> stop.id in left }} из ${it.stops.size}") }
        Text("Дальше · ${next.title}", style=MaterialTheme.typography.titleMedium)
        if (s.active) s.position?.let { fix ->
            if (fix.fixElapsedRealtimeMs?.let { android.os.SystemClock.elapsedRealtime()-it in 0L..30000L } == true)
                Text("По прямой около ${fix.distance(next.position).toInt()} м")
        }
        Text("${next.position.lat}, ${next.position.lon}")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { open(GuidePolicy.mapsUrl(next)) }) { Text("Идти в Google Maps") }
            OutlinedButton(onClick = { guide.confirmVisit(next) },enabled=!s.replay) { Text("Я здесь") }
            TextButton(onClick = { guide.addGoal(next,false) },enabled=!s.replay) { Text("Пропустить точку") }
        }
        TextButton({expanded=!expanded}) { Text(if(expanded) "Свернуть список" else "Все оставшиеся точки") }
        if(expanded) {
            Text("Порядок обновляется по текущей позиции. Исходный план сохранён.")
            s.goals.forEachIndexed { index,place ->
                Text("${index+1}. ${place.title}")
                TextButton({open(GuidePolicy.mapsUrl(place))}) { Text("Идти · ${place.title}") }
            }
        }
    }
}

@Composable
internal fun ReadingDialog(title: String, text: String, close: () -> Unit, actions: @Composable ColumnScope.() -> Unit = {}) {
    AlertDialog(onDismissRequest = close, title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text)
                actions()
            }
        }, confirmButton = { TextButton(onClick = close) { Text("Закрыть") } })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StoryButtons(place: Poi, s: GuideState, selected: String? = null, onChoose: (Poi, String) -> Unit) {
    val versions = s.savedNarrations.forPlace(place)
    val generating = s.playback.phase == PlaybackPhase.GENERATING && s.current?.matchesPlace(place) == true
    val playing = s.selectedNarration?.takeIf { it.poi?.matchesPlace(place) == true }?.lengthChoice
    val current = selected ?: (if (generating) s.requestedLength else playing)
        ?: versions.firstOrNull()?.lengthChoice ?: s.detail
    val action = when {
        selected != null -> "Длина рассказа"
        generating -> "Готовим рассказ"
        place.id in s.readyAhead && current == s.detail -> "Готово · слушать"
        else -> "Слушать"
    }
    Text("$action · ${StoryLengths.label(current)} · ${StoryLengths.target(current)}",
        style = MaterialTheme.typography.labelMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        StoryLengths.all.forEach { length ->
            val saved = versions.any { it.lengthChoice == length }
            val label = StoryLengths.label(length) + if (saved) " ✓" else ""
            val choose = { onChoose(place, length) }
            if (selected != null) {
                FilterChip(selected = selected == length, enabled = !s.replay, onClick = choose, label = { Text(label) })
            } else {
                val padding = PaddingValues(horizontal = 10.dp)
                val marker = Modifier.semantics { isSelected = current == length }
                if (current == length) Button(onClick = choose, modifier = marker,
                    colors = ButtonDefaults.buttonColors(disabledContainerColor = MaterialTheme.colorScheme.primary,
                        disabledContentColor = MaterialTheme.colorScheme.onPrimary),
                    enabled = !s.replay && !generating, contentPadding = padding) { Text(label) }
                else OutlinedButton(onClick = choose, modifier = marker,
                    enabled = !s.replay, contentPadding = padding) { Text(label) }
            }
        }
    }
}

@Composable
private fun Directions(place: Poi, s: GuideState, onDirections: (Poi) -> Unit) {
    val distance = s.position?.distance(place.position)?.toInt()
    TextButton(onClick = { onDirections(place) }, enabled = !s.replay) {
        Text((distance?.let { "$it м по прямой · " } ?: "") + "Маршрут пешком")
    }
}

@Composable
internal fun AutoRadiusButton(metres: Int, onSave: (Int) -> Unit) {
    var draft by remember(metres) { mutableStateOf<Int?>(null) }
    OutlinedButton(onClick = { draft = metres }) { Text("Радиус автостарта · $metres м") }
    val value = draft ?: return
    val radii = GuidePolicy.autoRadii
    AlertDialog(
        onDismissRequest = { draft = null },
        title = { Text("Радиус автостарта · $value м") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Гид по очереди готовит места в пределах ${GuidePolicy.PREPARE_RADIUS_METRES} м. Это расходует лимит ChatGPT даже для мест, мимо которых вы пройдёте. Воспроизведение — после двух точных замеров в пределах $value м.")
                Slider(
                    value = value.toFloat(),
                    onValueChange = { n -> draft = radii.minBy { kotlin.math.abs(it - n) } },
                    valueRange = radii.first.toFloat()..radii.last.toFloat(),
                    steps = radii.count() - 2
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    OutlinedButton({ draft = value - radii.step }, enabled = value > radii.first) { Text("−5 м") }
                    OutlinedButton({ draft = value + radii.step }, enabled = value < radii.last) { Text("+5 м") }
                }
                TextButton({ draft = GuidePolicy.AUTO_METRES }) { Text("По умолчанию · ${GuidePolicy.AUTO_METRES} м") }
                Text("При малом радиусе GPS может пропустить место. Список «Рядом» не изменится.")
            }
        },
        confirmButton = { Button({ draft = null; onSave(value) }) { Text("Применить") } },
        dismissButton = { TextButton({ draft = null }) { Text("Отмена") } }
    )
}
