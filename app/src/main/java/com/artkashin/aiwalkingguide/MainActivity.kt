package com.artkashin.aiwalkingguide

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artkashin.aiwalkingguide.tour.*
import com.artkashin.aiwalkingguide.audio.PersistentPlayer
import com.artkashin.aiwalkingguide.voice.VoiceSettingsPanel
import com.artkashin.aiwalkingguide.voice.VoiceSessionPanel
import com.artkashin.aiwalkingguide.audio.PlaybackPhase
import com.artkashin.aiwalkingguide.voice.ConversationPanel
import java.io.File

class MainActivity: ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { GuideTheme { GuideHome() } }
    }
    override fun onResume() {
        super.onResume()
        (application as GuideApp).guide.refreshConnection()
    }
}

@Composable
internal fun GuideTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF176B59), secondary = Color(0xFF715930)), content = content)
}

private enum class GuideDestination { WALK, MUSEUM, SETTINGS, QUESTION, LIBRARY, ROUTE, VOICE }

@Composable
fun GuideHome() {
    val guide = (LocalContext.current.applicationContext as GuideApp).guide
    val state by guide.state.collectAsStateWithLifecycle()
    GuideHome(guide, state)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GuideHome(guide: TourController, s: GuideState) {
    val context = LocalContext.current
    var destination by rememberSaveable { mutableStateOf(GuideDestination.WALK) }
    var request by rememberSaveable { mutableStateOf<AccessRequest?>(null) }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var automaticApproved by rememberSaveable { mutableStateOf(false) }
    var automaticStart by rememberSaveable { mutableStateOf(false) }
    var permissionsDenied by rememberSaveable { mutableStateOf(false) }
    var textSheet by rememberSaveable { mutableStateOf(false) }
    var placeDetails by remember { mutableStateOf<Poi?>(null) }
    var clearConfirm by rememberSaveable { mutableStateOf(false) }
    var newConfirm by rememberSaveable { mutableStateOf(false) }
    val stateHolder = rememberSaveableStateHolder()
    val snackbar = remember { SnackbarHostState() }

    fun open(url: String) {
        try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (_: Exception) { guide.notice("Нет приложения для открытия ссылки.") }
    }
    fun voiceSettings() {
        try { context.startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
        catch (_: Exception) { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }
    fun navigate(to: GuideDestination) {
        if (destination == GuideDestination.QUESTION && to != destination) {
            request = null
            pendingAction = null
            guide.closeQuestion()
        }
        destination = to
        if (to == GuideDestination.QUESTION) guide.openQuestion()
    }
    fun stopWalk() {
        automaticApproved = false
        guide.stop()
        context.stopService(Intent(context, GuideService::class.java))
    }
    fun hasPermission(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    fun hasLocation() = hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION) || hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
    fun startService() {
        try {
            ContextCompat.startForegroundService(context, Intent(context, GuideService::class.java).putExtra("automatic", automaticStart))
        } catch (_: Exception) {
            guide.notice("Не удалось запустить прогулку. Откройте приложение и проверьте разрешение геолокации.")
        }
    }
    val locationSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (permissionsDenied && hasLocation()) {
            permissionsDenied = false
            startService()
        }
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionsDenied = !hasLocation()
        if (!permissionsDenied) startService()
        else guide.notice("Доступ к геолокации не предоставлен.")
    }
    fun beginWalk(automatic: Boolean) {
        automaticStart = automatic
        val missing = buildList {
            if (!hasLocation()) addAll(listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
            if (Build.VERSION.SDK_INT >= 33 && !hasPermission(Manifest.permission.POST_NOTIFICATIONS)) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (missing.isEmpty()) startService() else permissions.launch(missing.toTypedArray())
    }
    fun withAccess(action: () -> Unit) {
        if (guide.state.value.inferenceBlocker == null) action()
        else { pendingAction = action; request = AccessRequest.ACTION }
    }
    fun narrate(poi: Poi) {
        if (s.replay || s.savedNarrations.any { it.id == poi.id || it.id in poi.aliases }) guide.narrate(poi)
        else withAccess { guide.narrate(poi) }
    }

    LaunchedEffect(s.feedback) {
        s.feedback?.let { snackbar.showSnackbar(it.message, duration = SnackbarDuration.Short) }
    }
    LaunchedEffect(destination) {
        if (destination == GuideDestination.QUESTION) guide.openQuestion()
    }
    LaunchedEffect(request, s.inferenceBlocker) {
        if (request == AccessRequest.ACTION) {
            val action = pendingAction
            if (action == null || s.inferenceBlocker == null) {
                pendingAction = null
                request = null
                action?.invoke()
            }
        }
    }
    BackHandler(destination.ordinal > GuideDestination.SETTINGS.ordinal) { navigate(GuideDestination.WALK) }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            val question = destination == GuideDestination.QUESTION
            val playerInsets = if (question) Modifier.navigationBarsPadding() else Modifier
            Column(playerInsets.imePadding()) {
                val editing = question && WindowInsets.ime.getBottom(LocalDensity.current) > 0
                if (!editing) {
                    PersistentPlayer(s.playback, onPlay = {
                        if (s.playback.phase == PlaybackPhase.ERROR && s.selectedNarration == null && s.inferenceBlocker != null)
                            withAccess(guide::resume)
                        else guide.resume()
                    }, onPause = guide::pause, onStop = guide::stopPlayback, onSeek = guide::seekTo,
                        onText = if (s.selectedNarration == null) null else { { textSheet = true } })
                }
                if (editing) {
                    Text("${s.playback.title.ifBlank { "Плеер гида" }} · ${s.playback.phase.label}",
                        Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                } else if (!question) NavigationBar {
                    listOf(GuideDestination.WALK, GuideDestination.MUSEUM, GuideDestination.SETTINGS).forEachIndexed { i, to ->
                        NavigationBarItem(selected = destination == to || (to == GuideDestination.WALK && destination.ordinal > 2),
                            onClick = { navigate(to) }, icon = { Text(listOf("↗", "▣", "☰")[i]) },
                            label = { Text(listOf("Прогулка", "Музей", "Настройки")[i]) })
                    }
                }
            }
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (destination == GuideDestination.WALK) {
                WalkShortcuts(s.voice.enabled, ::navigate)
            } else if (destination.ordinal > GuideDestination.SETTINGS.ordinal) {
                TextButton(onClick = { navigate(GuideDestination.WALK) }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("← Прогулка") }
            }
            stateHolder.SaveableStateProvider(destination.name) {
                if (destination == GuideDestination.LIBRARY) {
                    StoryLibrary(s) { guide.playNarrationItem(it) }
                } else Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    when (destination) {
                        GuideDestination.WALK -> WalkScreen(s,
                            onStart = { request = AccessRequest.WALK },
                            onAutomatic = {
                                if (s.automatic && !s.automaticHeld) guide.automatic(false)
                                else if (automaticApproved && s.inferenceBlocker == null && s.voiceReady == true) guide.automatic(true)
                                else request = AccessRequest.AUTOMATIC
                            },
                            onRecover = { request = AccessRequest.AUTOMATIC },
                            onStop = ::stopWalk,
                            onNarrate = ::narrate, onDetails = { placeDetails = it },
                            onRetry = guide::searchAgain, onCancelQuestion = guide::cancelQuestion, onVoiceSettings = ::voiceSettings,
                            onPermissionSettings = if (!permissionsDenied) null else { {
                                locationSettings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                            } })
                        GuideDestination.QUESTION -> ConversationPanel(guide, s, onAsk = { shareLocation ->
                            withAccess {
                                guide.askQuestion(shareLocation = shareLocation)
                                navigate(GuideDestination.WALK)
                            }
                        }, onCancel = { guide.cancelQuestion(); navigate(GuideDestination.WALK) })
                        GuideDestination.ROUTE -> RouteScreen(guide, s, ::open)
                        GuideDestination.VOICE -> VoiceSessionPanel(guide, s, onSettings = { navigate(GuideDestination.SETTINGS) })
                        GuideDestination.MUSEUM -> MuseumScreen(guide, s, ::withAccess, ::narrate)
                        GuideDestination.SETTINGS -> {
                            val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
                            GuideSettings(guide, s, version, ::open, ::voiceSettings,
                                onNew = { newConfirm = true }, onClear = { clearConfirm = true },
                                onReplay = { stopWalk(); guide.replay(); navigate(GuideDestination.WALK) })
                        }
                        GuideDestination.LIBRARY -> Unit
                    }
                }
            }
        }
    }

    request?.let { current ->
        AccessDialog(s, current, guide.searchConsent(), onDismiss = { request = null; pendingAction = null },
            onExitReplay = guide::exitReplay, onAuth = { guide.beginAuth(::open, it) }, onCancelAuth = guide::cancelAuth,
            onModels = guide::loadModels, onVoice = ::voiceSettings, onUsage = { open("https://chatgpt.com/settings/usage") },
            onConfirm = { acknowledgeCredits, gpsOnly ->
                if (acknowledgeCredits) guide.billingConfirmed(true)
                if (current != AccessRequest.ACTION) {
                    request = null
                    automaticApproved = !gpsOnly
                    if (current == AccessRequest.WALK) {
                        guide.consentSearch(true)
                        beginWalk(!gpsOnly)
                    } else guide.automatic(true)
                }
            })
    }
    if (textSheet) ReadingDialog(s.selectedNarration?.title.orEmpty(), s.selectedNarration?.text.orEmpty(), { textSheet = false })
    placeDetails?.let { place ->
        ReadingDialog(place.title, place.extract, { placeDetails = null }) {
            TextButton(onClick = { open(place.source) }) { Text("Wikipedia · CC BY-SA") }
            TextButton(onClick = { guide.addGoal(place, true); placeDetails = null }, enabled = !s.replay) { Text("Добавить в маршрут") }
        }
    }
    if(clearConfirm) AlertDialog(onDismissRequest={clearConfirm=false},title={Text("Удалить локальные данные?")},text={Text("История экскурсий, сохранённые места и звук будут удалены. Это действие необратимо.")},confirmButton={TextButton(onClick={context.stopService(Intent(context,GuideService::class.java));guide.clearData();clearConfirm=false}){Text("Удалить")}},dismissButton={TextButton(onClick={clearConfirm=false}){Text("Отмена")}})
    if(newConfirm) AlertDialog(onDismissRequest={newConfirm=false},title={Text("Новая экскурсия?")},text={Text("Текущая прогулка остановится. В новой экскурсии места могут быть рассказаны заново.")},confirmButton={TextButton(onClick={context.stopService(Intent(context,GuideService::class.java));guide.newSession();newConfirm=false}){Text("Начать новую")}},dismissButton={TextButton(onClick={newConfirm=false}){Text("Отмена")}})
}

@Composable
private fun WalkShortcuts(microphoneEnabled: Boolean, navigate: (GuideDestination) -> Unit) {
    val shortcuts = listOf(
        GuideDestination.QUESTION to "Спросить",
        GuideDestination.LIBRARY to "Истории",
        GuideDestination.ROUTE to "Маршрут",
        GuideDestination.VOICE to if (microphoneEnabled) "Микрофон вкл." else "Микрофон"
    )
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        val fontScale = LocalDensity.current.fontScale
        val columns = if (maxWidth >= 344.dp * fontScale) 4 else 2
        Column {
            shortcuts.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { (target, label) ->
                        TextButton(onClick = { navigate(target) }, modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp)) { Text(label) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GuideSettings(
    guide: TourController, s: GuideState, version: String,
    open: (String) -> Unit, openVoiceSettings: () -> Unit,
    onNew: () -> Unit, onClear: () -> Unit, onReplay: () -> Unit
) {
    Text("ChatGPT и голос",style=MaterialTheme.typography.titleLarge)
    Text(if(s.connected)"Аккаунт ChatGPT подключён. ${if(s.planEnabled)"Разрешение использовать подписку подтверждено." else "Разрешение использовать подписку пока не предоставлено."}" else "Вход через официальный OAuth с PKCE. Пароли, cookie и API-ключи не запрашиваются.")
    if(s.authStatus.isNotBlank())Text("Статус входа: ${s.authStatus}",style=MaterialTheme.typography.bodyMedium)
    if(s.authenticating) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text("Завершите вход в браузере и вернитесь. Ожидание — до трёх минут.")
        OutlinedButton(onClick={guide.cancelAuth()}) { Text("Отменить вход") }
    } else Button(onClick={guide.beginAuth(open)},Modifier.fillMaxWidth()) { Text("Continue with ChatGPT") }
    if(s.connected) {
        if(!s.planEnabled && !s.authenticating)Button(onClick={guide.beginAuth(open,true)}) { Text("Разрешить использование подписки") }
        TextButton(onClick={guide.logout()}) { Text("Выйти и удалить токены с телефона") }
        Text(if(s.planEnabled)"Разрешение подписки предоставлено. Управляйте лимитами в ChatGPT; приложение не покупает кредиты и не переключается на API-ключ." else "Вход в профиль выполнен. AI-запросы отключены, пока использование подписки не будет отдельно разрешено.")
    }
    TextButton(onClick={open("https://chatgpt.com/settings/usage")}) { Text("Управлять использованием ChatGPT") }
    Text("Перед AI-запросами отключите использование дополнительных кредитов и автоматические покупки для этого приложения в ChatGPT. Приложение не может проверить эти настройки на сервере. Если отключить их нельзя — не включайте AI-запросы.")
    Row { Checkbox(s.creditsDisabled,{guide.billingConfirmed(it)});Text("Подтверждаю: дополнительные кредиты и автопокупки отключены",Modifier.padding(top=12.dp)) }
    if(s.connected && s.planEnabled) {
        if(s.modelsLoading)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(s.modelError.isNotBlank())Text(s.modelError)
        OutlinedButton(onClick={guide.loadModels()},enabled=!s.modelsLoading && !s.accountNeedsLogin) { Text("Обновить модели") }
        var expanded by remember { mutableStateOf(false) }
        Box {
            OutlinedButton(onClick={expanded=true},enabled=s.models.isNotEmpty()) { Text(s.models.firstOrNull{it.first==s.model}?.second?:"Выберите модель") }
            DropdownMenu(expanded,onDismissRequest={expanded=false}) { s.models.forEach { (id,name) -> DropdownMenuItem(text={Text(name)},onClick={guide.model(id);expanded=false}) } }
        }
        Button(onClick={guide.testSubscription()},enabled=s.creditsDisabled && s.model.isNotBlank()) { Text("Проверить связь по подписке") }
    }
    HorizontalDivider()
    Text("Русская озвучка",style=MaterialTheme.typography.titleLarge)
    Text("Используется установленный офлайн-голос телефона. Звук создан ИИ. Если голоса нет, установите русский язык в настройках синтеза речи. Облачная платная озвучка не подключена.")
    OutlinedButton(onClick=openVoiceSettings) { Text("Настроить русский голос") }
    Text("Объём рассказа: ${s.detail}. Длительность зависит от содержания.")
    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) { listOf("Краткий","Обычный","Подробный").forEach { detail -> FilterChip(selected=s.detail==detail,onClick={guide.detail(detail)},label={Text(detail)}) } }
    HorizontalDivider()
    VoiceSettingsPanel(guide,s)
    Text("Данные и тестирование",style=MaterialTheme.typography.titleLarge)
    Text("История мест и звук хранятся локально. Во время поиска координаты отправляются Wikipedia; для AI-рассказа — факты о выбранном объекте. Фото отправляется OpenAI только после отдельного подтверждения. Весь трек прогулки на сервер не загружается.")
    TextButton(onClick=onNew) { Text("Новая экскурсия") }
    TextButton(onClick=onClear) { Text("Удалить историю и кэш") }
    TextButton(onClick=onReplay) { Text("Запустить GPS-реплей без сети") }
    if(s.replay)TextButton(onClick={guide.exitReplay()}) { Text("Завершить GPS-реплей") }
    TextButton(onClick={open("https://github.com/artkashin/ai-walking-guide")}) { Text("Исходный код и ограничения") }
    Text("Версия $version · личный тестовый выпуск",style=MaterialTheme.typography.bodySmall)
}

@Composable
private fun MuseumScreen(guide: TourController,s: GuideState,withAccess: (() -> Unit) -> Unit,onNarrate: (Poi) -> Unit) {
    val context=LocalContext.current
    var museum by rememberSaveable{mutableStateOf("")}
    var pending by rememberSaveable{mutableStateOf<String?>(null)}
    var camera by rememberSaveable{mutableStateOf<String?>(null)}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->pending=uri?.toString()}
    val capture=rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->pending=if(ok)camera else null;if(!ok)File(context.cacheDir,"museum").listFiles()?.forEach{it.delete()} }
    Text("Музейный режим",style=MaterialTheme.typography.headlineMedium)
    Text("Сфотографируйте произведение или этикетку. Гид использует доступный контекст музея и предложит гипотезу. Сверяйте атрибуцию с этикеткой.")
    OutlinedTextField(value=museum,onValueChange={museum=it.take(300)},label={Text("Название музея или зала")},modifier=Modifier.fillMaxWidth())
    Button(onClick={withAccess{picker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))}},enabled=!s.museumBusy,modifier=Modifier.fillMaxWidth()) { Text("Выбрать фотографию") }
    OutlinedButton(onClick={withAccess {
        val file=File(File(context.cacheDir,"museum").apply{mkdirs()},"capture-${System.currentTimeMillis()}.jpg")
        val uri=FileProvider.getUriForFile(context,"${context.packageName}.photos",file);camera=uri.toString()
        try { capture.launch(uri) } catch(_: Exception) { file.delete();guide.notice("Камера недоступна. Выберите готовую фотографию.") }
    }},enabled=!s.museumBusy,modifier=Modifier.fillMaxWidth()) { Text("Сфотографировать") }
    if(s.museumBusy) { LinearProgressIndicator(Modifier.fillMaxWidth());TextButton(onClick={guide.cancelMuseum()}) { Text("Отменить распознавание") } }
    if(s.museumAnswer.isNotBlank()) {
        Card { Text(s.museumAnswer,Modifier.padding(16.dp)) }
        s.museumCandidate?.let { p -> Button(onClick={onNarrate(p)},enabled=!s.replay) {
            Text(if(s.storyInProgress)"Этикетка совпадает — переключить рассказ" else "Подтверждаю по этикетке — рассказать")
        } }
        TextButton(onClick={guide.cancelMuseum()}) { Text("Не подтверждаю — очистить") }
    }
    if(pending!=null) AlertDialog(onDismissRequest={pending=null},title={Text("Отправить фото в ChatGPT?")},text={Text("Фото будет уменьшено, метаданные EXIF удалены. Изображение, название музея и названия ближайших объектов отправятся OpenAI с использованием выбранной модели и лимита подписки. Не отправляйте фотографии людей и документов без необходимости. После обработки локальная копия снимка камеры удаляется.")},confirmButton={TextButton(onClick={val uri=Uri.parse(pending);pending=null;guide.museum(uri,museum)}){Text("Отправить")}},dismissButton={TextButton(onClick={pending=null;File(context.cacheDir,"museum").listFiles()?.forEach{it.delete()}}){Text("Отмена")}})
}
