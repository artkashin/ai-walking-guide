package com.artkashin.aiwalkingguide

import android.Manifest
import com.artkashin.aiwalkingguide.pack.linkedCard
import com.artkashin.aiwalkingguide.pack.localNarration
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artkashin.aiwalkingguide.tour.*
import com.artkashin.aiwalkingguide.audio.PersistentPlayer
import com.artkashin.aiwalkingguide.audio.SpeechSettings
import com.artkashin.aiwalkingguide.voice.VoiceSettingsPanel
import com.artkashin.aiwalkingguide.voice.VoiceSessionPanel
import com.artkashin.aiwalkingguide.audio.PlaybackPhase
import com.artkashin.aiwalkingguide.voice.ConversationPanel
import java.io.File

class MainActivity: ComponentActivity() {
    internal var incomingRoute by mutableStateOf<Uri?>(null)
    private fun receive(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND) return
        val uri = if (intent.type == "application/json") {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.takeIf {
                it.scheme=="content" && it.authority!="$packageName.photos" &&
                    intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
            }
        } else intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.takeIf {
            it.length <= 2048 && it.startsWith("https://")
        }?.let(Uri::parse)
        incomingRoute=uri
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == Intent.ACTION_MAIN) {
            startActivity(Intent(this, LiveWalkActivity::class.java).putExtra("liveEdition", true))
            finish()
            return
        }
        if (savedInstanceState == null) receive(intent)
        volumeControlStream = android.media.AudioManager.STREAM_MUSIC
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

internal enum class GuideDestination { HOME, WALK, MUSEUM, SETTINGS, QUESTION, LIBRARY, ROUTE, VOICE }

@Composable
fun GuideHome() {
    val guide = (LocalContext.current.applicationContext as GuideApp).guide
    val state by guide.state.collectAsStateWithLifecycle()
    GuideHome(guide, state)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GuideHome(guide: TourController, s: GuideState,
    initial: GuideDestination = if(s.active) GuideDestination.WALK else GuideDestination.HOME,
    capturePhoto: ((Uri) -> Unit)? = null) {
    val context = LocalContext.current
    var destination by rememberSaveable { mutableStateOf(initial) }
    var section by rememberSaveable { mutableStateOf(WalkSection.MENU) }
    var parent by rememberSaveable { mutableStateOf(GuideDestination.HOME) }
    var showRoute by rememberSaveable { mutableStateOf(false) }
    var replacePlan by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingPlan by rememberSaveable { mutableStateOf<String?>(null) }
    var fromPhoto by rememberSaveable { mutableStateOf(false) }
    var captureOnEntry by rememberSaveable { mutableStateOf(initial==GuideDestination.MUSEUM && !s.active) }
    var request by rememberSaveable { mutableStateOf<AccessRequest?>(null) }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var automaticApproved by rememberSaveable { mutableStateOf(false) }
    var automaticStart by rememberSaveable { mutableStateOf(false) }
    var permissionsDenied by rememberSaveable { mutableStateOf(false) }
    var listenOnEntry by remember { mutableStateOf(false) }
    var lengthSheet by remember { mutableStateOf<Poi?>(null) }
    var textSheet by rememberSaveable { mutableStateOf(false) }
    var placeDetails by remember { mutableStateOf<Poi?>(null) }
    var clearConfirm by rememberSaveable { mutableStateOf(false) }
    var newConfirm by rememberSaveable { mutableStateOf(false) }
    val stateHolder = rememberSaveableStateHolder()
    val snackbar = remember { SnackbarHostState() }

    fun open(url: String) {
        try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (_: Exception) {
            if (Uri.parse(url).host == "auth.openai.com") {
                guide.cancelAuth()
                guide.notice("Не удалось открыть вход. Установите браузер и назначьте его по умолчанию.")
            } else guide.notice("Нет приложения для открытия ссылки.")
        }
    }
    fun voiceSettings() {
        val opened = listOf("com.android.settings.TTS_SETTINGS", Settings.ACTION_ACCESSIBILITY_SETTINGS,
            Settings.ACTION_SETTINGS).any { action ->
            runCatching { context.startActivity(Intent(action)) }.isSuccess
        }
        if (!opened) guide.notice("Откройте настройки Android и найдите «Синтез речи».")
    }
    fun navigate(to: GuideDestination) {
        if (destination == GuideDestination.QUESTION && to != destination) {
            request = null
            pendingAction = null
            guide.closeQuestion()
        }
        if (to == GuideDestination.QUESTION) fromPhoto = destination == GuideDestination.MUSEUM
        if (to == GuideDestination.MUSEUM) {
            guide.beginPhoto()
        }
        if (destination == GuideDestination.MUSEUM && to != GuideDestination.QUESTION) {
            guide.leavePhoto()
        }
        if(to==GuideDestination.SETTINGS && destination!=GuideDestination.ROUTE && destination!=GuideDestination.LIBRARY) section=WalkSection.MENU
        destination = to
        listenOnEntry = to == GuideDestination.QUESTION && s.voiceModelReady &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (to == GuideDestination.QUESTION) guide.openQuestion()
    }
    fun openChild(to: GuideDestination) {
        parent = destination
        navigate(to)
    }
    fun goBack() {
        if(destination==GuideDestination.SETTINGS && section!=WalkSection.MENU) {
            section=WalkSection.MENU
            return
        }
        val target = when (destination) {
            GuideDestination.WALK -> GuideDestination.HOME
            GuideDestination.QUESTION -> if(fromPhoto || s.detour) GuideDestination.MUSEUM else GuideDestination.WALK
            else -> parent
        }
        if(target==GuideDestination.SETTINGS) parent=if(s.active || s.replay) GuideDestination.WALK else GuideDestination.HOME
        navigate(target)
    }
    fun stopWalk(finish: Boolean=false) {
        automaticApproved = false
        if(finish)guide.finishWalk() else guide.stop()
        navigate(GuideDestination.HOME)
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
        else { navigate(GuideDestination.WALK); guide.notice("Доступ к геолокации не предоставлен.") }
    }
    fun beginWalk(automatic: Boolean) {
        pendingPlan?.let { guide.selectProgram(it) }
        pendingPlan=null
        navigate(GuideDestination.WALK)
        if (showRoute && guide.state.value.goals.isNotEmpty()) openChild(GuideDestination.ROUTE)
        showRoute = false
        automaticStart = automatic
        val missing = buildList {
            if (!hasLocation()) addAll(listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
            if (Build.VERSION.SDK_INT >= 33 && !hasPermission(Manifest.permission.POST_NOTIFICATIONS)) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (missing.isEmpty()) startService() else permissions.launch(missing.toTypedArray())
    }
    fun startRoute(version: String?) {
        pendingPlan=version
        showRoute=true
        if(guide.searchConsent() && hasLocation()) beginWalk(automaticApproved && s.inferenceBlocker == null && s.voiceReady == true)
        else request=AccessRequest.WALK
    }
    val incoming = (androidx.activity.compose.LocalActivity.current as? MainActivity)?.incomingRoute
    LaunchedEffect(incoming) {
        if (incoming!=null && destination!=GuideDestination.ROUTE) {
            parent=GuideDestination.HOME
            navigate(GuideDestination.ROUTE)
        }
    }
    fun withAccess(action: () -> Unit) {
        if (guide.state.value.inferenceBlocker == null) action()
        else { pendingAction = action; request = AccessRequest.ACTION }
    }
    fun narrate(poi: Poi, length: String?) {
        val saved = s.savedNarrations.forPlace(poi)
        val ready = saved.any { it.lengthChoice == (length ?: s.detail) || (length == null && it.lengthChoice == null) }
        if (s.replay || ready || s.localNarration(poi) != null || guide.recordingDraft(poi, length ?: s.detail) != null || guide.cachedStory(poi, length ?: s.detail) != null) guide.narrate(poi, length = length)
        else withAccess { guide.narrate(poi, length = length) }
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
    BackHandler(destination != GuideDestination.HOME) { goBack() }

    // Scaffold subcomposes its bars and body independently. Render one destination snapshot.
    val screen = destination
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        topBar = {
            if (screen != GuideDestination.HOME) {
                Surface(Modifier.fillMaxWidth().testTag("guide-toolbar")) {
                    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
                        if (screen == GuideDestination.WALK) {
                            WalkShortcuts(s.voice.enabled, s, guide, ::openChild)
                        } else {
                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                TextButton(onClick = ::goBack, modifier = Modifier.padding(horizontal = 8.dp)) {
                                    Text(when {
                                        screen==GuideDestination.SETTINGS && section!=WalkSection.MENU || parent==GuideDestination.SETTINGS -> "← Настройки"
                                        parent==GuideDestination.WALK -> "← Прогулка"
                                        else -> "← На главную"
                                    })
                                }
                                if (screen == GuideDestination.SETTINGS) Text(section.title, style = MaterialTheme.typography.titleLarge)
                            }
                        }
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            val question = screen == GuideDestination.QUESTION
            Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(
                WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
                val editing = question && WindowInsets.ime.getBottom(LocalDensity.current) > 0
                if (!editing && (screen !in setOf(GuideDestination.HOME,GuideDestination.SETTINGS) || s.storyInProgress)) {
                    PersistentPlayer(s.playback, onPlay = {
                        if (s.playback.phase == PlaybackPhase.ERROR && s.selectedNarration == null && s.inferenceBlocker != null)
                            withAccess(guide::resume)
                        else guide.resume()
                    }, onPause = guide::pause, onStop = guide::stopPlayback, onSeek = guide::seekTo,
                        onLength = s.selectedNarration?.takeIf { it.kind !in setOf("FOLLOW_UP", "PACK", "PACK_TEXT") }?.poi?.let { place ->
                            { lengthSheet = place }
                        },
                        onText = if (s.selectedNarration?.text.isNullOrBlank()) null else { { textSheet = true } })
                }
                if (editing) {
                    Text("${s.playback.title.ifBlank { "Плеер гида" }} · ${s.playback.phase.label}",
                        Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    ) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding)
            .fillMaxSize().clipToBounds().testTag("guide-viewport")) {
            key(screen,if(screen==GuideDestination.SETTINGS) section else null) {
                stateHolder.SaveableStateProvider(if(screen==GuideDestination.SETTINGS) "settings-${section.name}" else screen.name) {
                    val scroll = if (screen == GuideDestination.SETTINGS || screen == GuideDestination.VOICE) {
                        remember { androidx.compose.foundation.ScrollState(0) }
                    } else rememberScrollState()
                    if (screen == GuideDestination.MUSEUM) {
                        LaunchedEffect(s.photoDraft?.key, s.photoError, s.museumAnswer) { scroll.scrollTo(0) }
                    }
                    if (screen == GuideDestination.HOME) {
                        WalkHome(onStart={
                            context.startActivity(Intent(context,GuideHubActivity::class.java))
                        },onSettings={openChild(GuideDestination.SETTINGS)})
                    } else if (screen == GuideDestination.LIBRARY) {
                        StoryLibrary(s, ::narrate, guide::playNarrationItem, guide)
                    } else Column(
                        Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        when (screen) {
                            GuideDestination.WALK -> WalkScreen(s,
                                onAutoMetres = guide::setAutoMetres,
                                onStart = { request = AccessRequest.WALK },
                                onAutomatic = {
                                    if (s.automatic && !s.automaticHeld) guide.automatic(false)
                                    else if (automaticApproved && s.inferenceBlocker == null && s.voiceReady == true) guide.automatic(true)
                                    else request = AccessRequest.AUTOMATIC
                                },
                                onRecover = { request = AccessRequest.AUTOMATIC },
                                onStop = { stopWalk(true) },
                                linkedObject = { place ->
                                    remember(s.cards, place) { s.cards.linkedCard(place) }?.let { PackLibrary(guide, s, it.id) }
                                },
                                trackMap = {
                                    if (s.cards.isNotEmpty()) PackLibrary(guide, s)
                                    TrackMap(guide, guide.sessionKey(), s.position)
                                },
                                onDirections = { open(GuidePolicy.mapsUrl(it)) },
                                onNarrate = ::narrate, onDetails = { placeDetails = it },
                                onRetry = guide::searchAgain, onCancelQuestion = guide::cancelQuestion, onVoiceSettings = { openChild(GuideDestination.SETTINGS) },
                                onPermissionSettings = if (!permissionsDenied) null else { {
                                    locationSettings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                                } })
                            GuideDestination.QUESTION -> ConversationPanel(guide, s, listenOnEntry, { listenOnEntry = false }, onAsk = { shareLocation ->
                                withAccess {
                                    if (hasPermission(Manifest.permission.RECORD_AUDIO)) {
                                        guide.askQuestion(shareLocation = shareLocation)
                                        goBack()
                                    } else guide.notice("Разрешите микрофон для голосового вопроса.")
                                }
                            }, onCancel = { guide.cancelQuestion(); goBack() })
                            GuideDestination.ROUTE -> {
                                val hasPlan = remember(s.goals,s.active,guide.sessionKey()) { guide.hasProgram() }
                                if (s.goals.isNotEmpty() || hasPlan) {
                                    RouteScreen(guide,s,::open)
                                    if (!s.active && s.goals.isNotEmpty()) {
                                        Button({ startRoute(null) }) { Text("Продолжить прогулку") }
                                    }
                                    if (s.active) TextButton({ stopWalk(true) }) { Text("Завершить прогулку") }
                                    HorizontalDivider()
                                }
                                if (!s.replay) ProgramLibrary(guide,s) { version ->
                                    if (s.active || hasPlan || s.goals.isNotEmpty() || s.history.isNotEmpty() || guide.review().events.isNotEmpty())
                                        replacePlan=version
                                    else startRoute(version)
                                } else Button({guide.exitReplay()}) { Text("Завершить GPS-реплей") }
                                if (s.goals.isEmpty()) TextButton({
                                    if(s.active) navigate(GuideDestination.WALK) else request=AccessRequest.WALK
                                }) { Text("Найти места рядом") }
                            }
                            GuideDestination.VOICE -> VoiceSessionPanel(guide, s, onSettings = { navigate(GuideDestination.SETTINGS) })
                            GuideDestination.MUSEUM -> {
                                MuseumScreen(guide, s, ::withAccess, ::narrate,
                                onQuestion = { navigate(GuideDestination.QUESTION) },
                                capturePhoto = capturePhoto, captureOnEntry = captureOnEntry, accessPending = request != null, onCaptureStarted = { captureOnEntry = false })
                            }
                            GuideDestination.SETTINGS -> {
                                WalkOptionsPanel(section,s.connected && s.planEnabled) { section=it }
                                if(section==WalkSection.ACCOUNT) AccountSettings(guide,s,::open)
                                if(section==WalkSection.MORE) {
                                    SettingRow("По маршруту") { openChild(GuideDestination.ROUTE) }
                                    SettingRow("Истории") { openChild(GuideDestination.LIBRARY) }
                                    SettingRow("Что рядом?") {
                                        showRoute=false
                                        if(s.active || s.replay) navigate(GuideDestination.WALK)
                                        else request=AccessRequest.WALK
                                    }
                                    SettingRow("Другие режимы Live") {
                                        context.startActivity(Intent(context,LiveWalkActivity::class.java))
                                    }
                                    SettingRow("Диагностика M02S") {
                                        context.startActivity(Intent(context,com.artkashin.aiwalkingguide.m02s.PreviewActivity::class.java))
                                    }
                                    HorizontalDivider()
                                    val version = remember { context.packageManager.getPackageInfo(context.packageName,0).versionName.orEmpty() }
                                    GuideSettings(guide,s,version,::open,::voiceSettings,
                                        onNew={newConfirm=true}, onClear={clearConfirm=true},
                                        onReplay={stopWalk();guide.replay();navigate(GuideDestination.WALK)})
                                }
                            }
                            GuideDestination.HOME, GuideDestination.LIBRARY -> Unit
                        }
                    }
                }
            }
        }
    }

    replacePlan?.let { id ->
        AlertDialog(onDismissRequest={replacePlan=null}, title={Text("Начать новую прогулку?")},
            text={Text("Текущая прогулка завершится и останется в журнале.")},
            confirmButton={Button({replacePlan=null;startRoute(id)}) {Text("Начать заново")}},
            dismissButton={TextButton({replacePlan=null}) {Text("Отмена")}})
    }
    var showSpeech by remember { mutableStateOf(false) }
    if (showSpeech) AlertDialog(
        onDismissRequest = { showSpeech = false },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            SpeechSettings(guide, s)
            TextButton(onClick = ::voiceSettings) { Text("Настройки Android") }
        } },
        confirmButton = { TextButton(onClick = { showSpeech = false }) { Text("Готово") } }
    )
    else request?.let { current ->
        AccessDialog(s, current, guide.searchConsent(), onDismiss = { request = null; pendingAction = null; pendingPlan=null; showRoute = false },
            onExitReplay = guide::exitReplay, onAuth = { guide.beginAuth(::open, it) }, onCancelAuth = guide::cancelAuth,
            onModels = guide::loadModels, onVoice = { showSpeech = true },
            onConfirm = { gpsOnly ->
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
    lengthSheet?.let { place ->
        ReadingDialog(place.title, "Выберите длину рассказа. Сохранённые версии отмечены галочкой.", { lengthSheet = null }) {
            StoryButtons(place, s) { poi, length ->
                lengthSheet = null
                narrate(poi, length)
            }
        }
    }
    if (textSheet) ReadingDialog(s.selectedNarration?.title.orEmpty(), s.selectedNarration?.text.orEmpty(), { textSheet = false }) {
        s.selectedNarration?.takeIf { it.kind == "FOLLOW_UP" }?.let { SavePlace(guide, s, it.id, it.text) }
    }
    placeDetails?.let { place ->
        ReadingDialog(place.title, place.extract, { placeDetails = null }) {
            TextButton(onClick = { open(place.source) }) { Text(place.sourceLabel()) }
            TextButton(onClick = { guide.addGoal(place, true); placeDetails = null }, enabled = !s.replay) { Text("Добавить в маршрут") }
        }
    }
    if(clearConfirm) AlertDialog(onDismissRequest={clearConfirm=false},title={Text("Удалить локальные данные?")},text={Text("История экскурсий, импортированные объекты, видео и звук будут удалены. Это действие необратимо.")},confirmButton={TextButton(onClick={context.stopService(Intent(context,GuideService::class.java));guide.clearData();clearConfirm=false}){Text("Удалить")}},dismissButton={TextButton(onClick={clearConfirm=false}){Text("Отмена")}})
    if(newConfirm) AlertDialog(onDismissRequest={newConfirm=false},title={Text("Новая экскурсия?")},text={Text("Текущая прогулка остановится. В новой экскурсии места могут быть рассказаны заново.")},confirmButton={TextButton(onClick={context.stopService(Intent(context,GuideService::class.java));guide.newSession();newConfirm=false}){Text("Начать новую")}},dismissButton={TextButton(onClick={newConfirm=false}){Text("Отмена")}})
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WalkShortcuts(microphoneEnabled: Boolean, s: GuideState, guide: TourController, navigate: (GuideDestination) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { navigate(GuideDestination.QUESTION) }, enabled = !s.replay && !s.questionBusy) { Text("Спросить") }
        if(s.active && s.storyInProgress) TextButton(onClick={ if(s.playing)guide.pause() else guide.resume() }) {
            Text(if(s.playing)"Пауза" else "Продолжить")
        }
        Box {
            TextButton(onClick = { expanded = true }) { Text(if (microphoneEnabled) "Ещё · Микр. вкл." else "Ещё") }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                listOf(
                    GuideDestination.LIBRARY to "Истории",
                    GuideDestination.ROUTE to "Маршрут",
                    GuideDestination.VOICE to if (microphoneEnabled) "Микрофон вкл." else "Микрофон",
                    GuideDestination.SETTINGS to "Настройки"
                ).forEach { (target, label) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { expanded = false; navigate(target) })
                }
            }
        }
    }
}

@Composable
private fun AccountSettings(guide: TourController,s: GuideState,open: (String) -> Unit) {
    Text("Имя для нового подключения: ${guide.account.registrationName}", style=MaterialTheme.typography.bodyMedium)
    val context = LocalContext.current
    if (!s.connected && !s.authenticating) {
        var registered by remember(s.authStatus) { mutableStateOf(guide.account.hasRegistration()) }
        var confirmReset by remember { mutableStateOf(false) }
        if (!registered) {
            Text("При первом входе вставьте это имя в поле названия в ChatGPT.", style=MaterialTheme.typography.bodySmall)
            TextButton(onClick = {
                context.getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("AI Walking Guide", guide.account.registrationName))
                android.widget.Toast.makeText(context, "Имя скопировано", android.widget.Toast.LENGTH_SHORT).show()
            }) { Text("Скопировать имя подключения") }
        } else {
            Text("При входе будет использовано прежнее подключение ChatGPT.", style=MaterialTheme.typography.bodySmall)
            TextButton(onClick = { confirmReset = true }) { Text("Забыть привязку на телефоне") }
        }
        if (confirmReset) AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Забыть привязку?") },
            text = { Text("Используйте для смены аккаунта или после удаления подключения в ChatGPT. Следующий вход может создать ещё одну запись. Старая запись в ChatGPT не удалится.") },
            confirmButton = { TextButton(onClick = {
                guide.account.forgetRegistration()
                registered = guide.account.hasRegistration()
                confirmReset = false
            }) { Text("Забыть") } },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Отмена") } }
        )
    } else Text("У старых подключений в ChatGPT может остаться имя без кода.", style=MaterialTheme.typography.bodySmall)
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
    Text("Лимиты и автопокупки настраиваются в ChatGPT. Гид не видит эти настройки.")
    if(s.connected && s.planEnabled) {
        if(s.modelsLoading)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(s.modelError.isNotBlank())Text(s.modelError)
        OutlinedButton(onClick={guide.loadModels()},enabled=!s.modelsLoading && !s.accountNeedsLogin) { Text("Обновить модели") }
        var expanded by remember { mutableStateOf(false) }
        Box {
            OutlinedButton(onClick={expanded=true},enabled=s.models.isNotEmpty()) { Text(s.models.firstOrNull{it.first==s.model}?.second?:"Выберите модель") }
            DropdownMenu(expanded,onDismissRequest={expanded=false}) { s.models.forEach { (id,name) -> DropdownMenuItem(text={Text(name)},onClick={guide.model(id);expanded=false}) } }
        }
        Button(onClick={guide.testSubscription()},enabled=s.inferenceBlocker == null) { Text("Проверить связь по подписке") }
    }
    HorizontalDivider()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GuideSettings(
    guide: TourController, s: GuideState, version: String,
    open: (String) -> Unit, openVoiceSettings: () -> Unit,
    onNew: () -> Unit, onClear: () -> Unit, onReplay: () -> Unit
) {
    AutoRadiusButton(s.autoMetres, guide::setAutoMetres)
    Text("Гид говорит через Realtime 2.1. Для озвучки подготовленного рассказа его текст передаётся в ChatGPT.")
    Text("Русская озвучка",style=MaterialTheme.typography.titleLarge)
    SpeechSettings(guide, s)
    OutlinedButton(onClick=openVoiceSettings) { Text("Настроить русский голос") }
    HorizontalDivider()
    Text("По умолчанию для новых рассказов · ${StoryLengths.target(s.detail)}. Для каждого места можно выбрать другую длину.")
    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) { StoryLengths.all.forEach { detail -> FilterChip(selected=s.detail==detail,onClick={guide.detail(detail)},label={Text(StoryLengths.label(detail))}) } }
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
private fun MuseumScreen(guide: TourController,s: GuideState,withAccess: (() -> Unit) -> Unit,onNarrate: (Poi, String?) -> Unit,
    onQuestion: () -> Unit,
    capturePhoto: ((Uri) -> Unit)?, captureOnEntry: Boolean, accessPending: Boolean, onCaptureStarted: () -> Unit) {
    val context=LocalContext.current
    var includeRoute by remember { mutableStateOf(false) }
    var museum by rememberSaveable{mutableStateOf("")}
    var confirm by remember { mutableStateOf(false) }
    var zoo by rememberSaveable { mutableStateOf(false) }
    var camera by rememberSaveable{mutableStateOf<String?>(null)}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(guide::selectPhoto)}
    val capture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) {
            val result = camera
            camera = null
            if (result == null) guide.interruptPhoto("Не удалось получить снимок. Выберите его из галереи.")
            else guide.selectPhoto(Uri.parse(result))
        }
        if (!ok) {
            camera?.let { uri -> runCatching { context.contentResolver.delete(Uri.parse(uri), null, null) } }
            camera = null
        }
    }
    fun launchCapture() {
        val dir = File(context.cacheDir, "museum")
        var image: File? = null
        try {
            dir.mkdirs()
            val file = File.createTempFile("capture-", ".jpg", dir)
            image = file
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.photos", file)
            camera = uri.toString()
            if (capturePhoto == null) capture.launch(uri) else capturePhoto(uri)
        } catch (_: Exception) {
            image?.delete()
            camera = null
            guide.interruptPhoto("Камера недоступна. Выберите готовую фотографию.")
        }
    }
    val photoPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) launchCapture() else guide.interruptPhoto("Нет доступа к камере. Выберите фото из галереи.")
    }
    fun takePicture() {
        if (capturePhoto != null || ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
            launchCapture()
        else photoPermission.launch(Manifest.permission.CAMERA)
    }
    LaunchedEffect(captureOnEntry) {
        if (captureOnEntry) {
            onCaptureStarted()
            if (s.photoDraft == null && !s.museumBusy) takePicture()
        }
    }
    Text("Что на фото?", style = MaterialTheme.typography.headlineMedium)
    if (s.photoError.isNotEmpty()) Text(s.photoError, color = MaterialTheme.colorScheme.error)
    if (s.museumBusy) {
        val reading = s.photoDraft == null
        AlertDialog(onDismissRequest = { guide.interruptPhoto() },
            title = { Text(if (reading) "Открываем фото…" else "Ждём ответ ChatGPT…") },
            text = {
                Column {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(if (reading) "Уменьшаем снимок на телефоне. Отправки нет."
                        else "Проверяем снимок. Если за 90 секунд ответа не будет, можно повторить.")
                }
            },
            confirmButton = { TextButton({ guide.interruptPhoto() }) { Text("Отменить обработку") } })
    }
    val draft = s.photoDraft
    if (draft != null) {
        val image = remember(draft.key) {
            android.graphics.BitmapFactory.decodeByteArray(draft.jpeg, 0, draft.jpeg.size)?.asImageBitmap()
        }
        image?.let { androidx.compose.foundation.Image(it, "Выбранное фото", Modifier.fillMaxWidth().heightIn(max = 180.dp)) }
        if (draft.saved) Text("Фото сохранено в журнале на телефоне")
        if (draft.analysisSaved) Text("Описание сохранено вместе со снимком")
    }
    if (s.museumAnswer.isNotBlank()) {
        Card { Text(s.museumAnswer,Modifier.padding(16.dp)) }
        s.museumCandidate?.let { p ->
            var length by remember(p) { mutableStateOf<String?>(null) }
            StoryButtons(p, s, selected = length ?: s.detail) { _, choice -> length = choice }
            Button(onClick={onNarrate(p, length)},enabled=!s.replay) {
                Text(if(s.storyInProgress)"Подтверждаю — переключить рассказ" else "Подтверждаю — рассказать")
            }
        }
        TextButton(onClick = onQuestion) { Text("Спросить о фото") }
        if (s.detour && draft?.saved == true) TextButton({ guide.proposePhoto() }) { Text("Предложить для программы") }
    }
    if (draft == null) {
        Text("Снимите объект или табличку. Фото можно сохранить без сети. Распознавание в ChatGPT — по желанию.")
        Button(onClick = ::takePicture, enabled = !s.museumBusy, modifier = Modifier.fillMaxWidth()) { Text("Сфотографировать") }
        OutlinedButton(onClick = {
            picker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }, enabled = !s.museumBusy, modifier = Modifier.fillMaxWidth()) { Text("Выбрать фотографию") }
    }
    if (s.museumAnswer.isBlank()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !zoo, onClick = { zoo = false }, label = { Text("Музей") })
            FilterChip(selected = zoo, onClick = { zoo = true }, label = { Text("Зоопарк") })
        }
        if (zoo && museum != "Odense ZOO") TextButton({ museum = "Odense ZOO" }) { Text("Выбрать Odense ZOO") }
        OutlinedTextField(value=museum,onValueChange={museum=it.take(300)},
            label={Text(if (zoo) "Зоопарк или вольер" else "Место или музей (необязательно)")},modifier=Modifier.fillMaxWidth())
        if (s.active && s.goals.isNotEmpty()) {
            FilterChip(selected = includeRoute, onClick = { includeRoute = !includeRoute },
                label = { Text("Добавить к фото названия первых трёх оставшихся целей") })
        }
    }
    if (draft != null) {
        if (!draft.saved || (!draft.analysisSaved && s.museumAnswer.isNotBlank())) OutlinedButton({ guide.savePhoto(museum, zoo) }, enabled = !s.replay && !s.museumBusy) {
            Text(if (draft.saved) "Сохранить описание к фото" else "Сохранить фото на телефоне")
        }
        Button({ confirm = true }, enabled = !s.replay && !s.museumBusy) {
            Text(if (s.photoError.isBlank() && s.museumAnswer.isBlank()) "Распознать в ChatGPT" else "Повторить распознавание")
        }
        TextButton({ guide.cancelMuseum() }) { Text(if (draft.saved) "Следующий снимок" else "Убрать без сохранения") }
        if (confirm && !accessPending) AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Отправить фото в ChatGPT?") },
            text = { Text("OpenAI получит уменьшенное фото без EXIF, указанное место, названия ближайших объектов и выбранный контекст маршрута. Используется лимит подписки. Избегайте снимков людей и документов.") },
            confirmButton = { TextButton({
                confirm = false
                withAccess { guide.recognizePhoto(draft.key, museum, includeRoute, zoo) }
            }) { Text("Отправить") } },
            dismissButton = { TextButton({ confirm = false }) { Text("Отмена") } })
    } else if (!s.museumBusy) {
        val photos = remember(guide.sessionKey(), s.photoDraft) {
            guide.review().events.filter { it.kind == Evidence.PHOTO && it.hasMedia }.asReversed()
        }
        if (photos.isNotEmpty()) Text("Фото этой прогулки · ${photos.size}", style = MaterialTheme.typography.titleMedium)
        photos.forEachIndexed { index, photo ->
            TextButton({
                if (photo.source.startsWith("Зоопарк") || photo.source.startsWith("Музей")) {
                    zoo = photo.source.startsWith("Зоопарк")
                    museum = photo.text.substringBefore('\n').takeUnless { it == "Фото из музея" }.orEmpty()
                }
                guide.reopenPhoto(photo.key)
            }) { Text("${photos.size-index}. ${photo.place?.title ?: photo.text.substringBefore('\n').take(70)}") }
        }
    }
}
