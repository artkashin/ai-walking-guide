package com.artkashin.aiwalkingguide

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.artkashin.aiwalkingguide.routes.*
import com.artkashin.aiwalkingguide.tour.*
import kotlinx.coroutines.*
import java.io.File

private const val SAMPLE_CATALOG = "https://raw.githubusercontent.com/artkashin/ai-walking-guide/main/docs/routes/v1/catalog.json"

@Composable
private fun RouteDialog(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content)
    }, confirmButton = { TextButton(close) { Text("Закрыть") } })
}

@Composable
private fun ExportRoute(plan: ProgramVersion, initialCity: String, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var city by rememberSaveable { mutableStateOf(initialCity) }
    var selected by remember { mutableStateOf(plan.stops) }
    var error by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<ByteArray?>(null) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            try {
                val data = requireNotNull(pending)
                withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).use { it.write(data) }
                }
                close()
            } catch (_: Exception) { error = "Не удалось записать файл. Выберите другую папку." }
        }
    }
    fun send(share: Boolean) {
        scope.launch {
            try {
                val data = RouteFormat.export(plan,city,plan.stops.filter { it in selected })
                if (!share) {
                    pending = data
                    create.launch("route.walk.json")
                } else {
                    val file = withContext(Dispatchers.IO) {
                        val dir = File(context.cacheDir,"shared-routes").apply { mkdirs() }
                        dir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis()-86400000L }?.forEach { it.delete() }
                        File.createTempFile("route-", ".walk.json", dir).apply { writeBytes(data) }
                    }
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.photos", file)
                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = "application/json"
                        putExtra(Intent.EXTRA_STREAM,uri)
                        clipData = android.content.ClipData.newRawUri("route",uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }, "Поделиться маршрутом"))
                }
            } catch (_: Exception) { error = "Проверьте название, город и число остановок (до 150)." }
        }
    }
    RouteDialog("Поделиться маршрутом", close) {
        Text(plan.name)
        Text("Получатель увидит название, город, названия и координаты отмеченных мест. Снимите отметки с личных точек. История и заметки останутся на телефоне.")
        OutlinedTextField(city,{ city=it.take(160) },label={ Text("Город") })
        plan.stops.forEach { p ->
            FilterChip(selected = p in selected, onClick = {
                selected = if (p in selected) selected - p else selected + p
            }, label = { Text("${p.title} · ${p.position.lat}, ${p.position.lon}") })
        }
        Button({ send(true) },enabled=city.isNotBlank() && selected.isNotEmpty()) { Text("Поделиться файлом") }
        OutlinedButton({ send(false) },enabled=city.isNotBlank() && selected.isNotEmpty()) { Text("Сохранить на диск") }
        if (error.isNotBlank()) Text(error)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RouteShelf(guide: TourController, versions: List<ProgramVersion>, imported: Map<String,Summary>,
    changed: () -> Unit, edit: (ProgramVersion) -> Unit, start: (String) -> Unit) {
    val context = LocalContext.current
    val activity = androidx.activity.compose.LocalActivity.current as? MainActivity
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("route-catalog",0) }
    val dir = File(context.cacheDir,"catalogs")
    var saved by remember { mutableStateOf(prefs.getString("url","").orEmpty()) }
    var address by remember { mutableStateOf(saved.ifEmpty { SAMPLE_CATALOG }) }
    var catalog by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var entries by remember { mutableStateOf(emptyList<CatalogEntry>()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var candidate by remember { mutableStateOf<WalkFile?>(null) }
    var selected by remember { mutableStateOf<ProgramVersion?>(null) }
    var share by remember { mutableStateOf<ProgramVersion?>(null) }
    var conflict by remember { mutableStateOf(false) }
    var detailError by remember { mutableStateOf("") }
    var direct by remember { mutableStateOf("") }
    var showLink by remember { mutableStateOf(false) }
    var limit by remember(query,catalog) { mutableIntStateOf(12) }

    fun load(work: () -> (() -> Unit)) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try { withContext(Dispatchers.IO) { work() }.invoke() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val reason = e.message.orEmpty()
                message = if (e is IllegalArgumentException && reason.isNotEmpty() && reason.first() in 'А'..'Я') reason
                    else "Проверьте файл .walk.json, адрес HTTPS и соединение. Сохранённые прогулки доступны без сети."
            } finally { busy = false }
        }
    }
    fun preview(source: RouteSource, entry: CatalogEntry? = null) {
        load {
            val result = source.fetch(entry)
            return@load { candidate = result; conflict = false; detailError = "" }
        }
    }
    fun open(uri: Uri) {
        if (uri.scheme != "content") { message = "Выберите файл через проводник Android."; return }
        preview(FileRouteSource { requireNotNull(context.contentResolver.openInputStream(uri)) })
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(::open) }
    LaunchedEffect(saved) {
        if (saved.isNotEmpty()) {
            val result = withContext(Dispatchers.IO) { runCatching { WebRoutes(saved,dir).list() }.getOrNull() }
            if (result != null) entries = result
        }
    }
    val incoming = activity?.incomingRoute
    if (activity != null && incoming != null) {
        AlertDialog(onDismissRequest = { activity.incomingRoute = null },
            title = { Text("Открыть присланный маршрут?") },
            text = { Text(if (incoming.scheme=="content") "Сначала проверим файл и покажем остановки." else "Загрузить с сайта ${incoming.host}?") },
            confirmButton = { TextButton({
                activity.incomingRoute = null
                if (incoming.scheme == "content") open(incoming) else {
                    direct=incoming.toString()
                    showLink=true
                }
            }) { Text("Открыть") } },
            dismissButton = { TextButton({ activity.incomingRoute=null }) { Text("Отмена") } })
    }

    Text("Выберите прогулку",style=MaterialTheme.typography.headlineSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(!catalog,{ catalog=false }, label={ Text("Мои") })
        FilterChip(catalog,{ catalog=true; address=saved.ifEmpty { SAMPLE_CATALOG } }, label={ Text("Каталог") })
    }
    OutlinedTextField(query,{ query=it.take(100) },Modifier.fillMaxWidth(),singleLine=true,
        label={ Text("Город или название") })
    fun matches(text: String) = text.contains(query.trim(),ignoreCase=true)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ picker.launch(arrayOf("*/*")) },enabled=!busy) { Text("Открыть файл") }
        TextButton({ direct=""; showLink=true },enabled=!busy) { Text("По ссылке") }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (message.isNotBlank()) Text(message)
    if (showLink) RouteDialog("Прямая ссылка", { showLink=false }) {
        OutlinedTextField(direct,{direct=it.trim().take(2048)},label={ Text("https://…/route.walk.json") })
        val url = runCatching { publicUrl(direct) }.getOrNull()
        Text("Для страниц Google Drive и OneDrive используйте «Открыть файл» через системный проводник.")
        if (url == null && direct.isNotBlank()) Text("Нужна прямая ссылка HTTPS на файл.")
        if (url != null) Button({
            showLink=false
            preview(WebRoutes(direct,dir))
            direct=""
        }) { Text("Загрузить с ${url.host}") }
    }
    if (catalog) {
        if (address == SAMPLE_CATALOG) Text("Пример каталога из репозитория гида. Нажмите «Обновить» или вставьте свой адрес.")
        OutlinedTextField(address,{address=it.trim().take(2048)},Modifier.fillMaxWidth(),label={Text("HTTPS-адрес catalog.json")})
        val url = runCatching { publicUrl(address) }.getOrNull()?.takeIf { it.query == null }
        if (url == null) Text("Укажите общедоступный адрес HTTPS без паролей и параметров.")
        else Button(enabled=!busy,onClick={
            val requested=address
            load {
                val items=WebRoutes(requested,dir).refresh()
                return@load {
                    prefs.edit().putString("url",requested).apply()
                    saved=requested
                    entries=items
                    message="Каталог обновлён"
                }
            }
        }) { Text("Обновить · ${url.host}") }
        if (saved.isNotEmpty()) {
            Text("Сохранённый каталог · ${Uri.parse(saved).host}")
            TextButton(enabled=!busy,onClick={
                prefs.edit().remove("url").apply()
                saved=""
                entries=emptyList()
                address=SAMPLE_CATALOG
                message=""
                dir.deleteRecursively()
            }) { Text("Забыть каталог") }
        }
        val results=entries.filter { matches(it.info.title+" "+it.info.city) }
        results.take(limit).forEach { item ->
            RouteCard(item.info.title,item.info.caption(),"Открыть") { preview(WebRoutes(saved,dir),item) }
        }
        if (results.size>limit) TextButton({limit+=12}) { Text("Показать ещё") }
    } else {
        val results=versions.filter { matches(it.name+" "+imported[it.id]?.city.orEmpty()) }
        if (versions.isEmpty()) Text("Откройте .walk.json из Google Drive, OneDrive или «Загрузок». Можно начать с примера.")
        else if (results.isEmpty()) Text("Ничего не найдено")
        results.take(limit).forEach { v ->
            RouteCard(v.name, (imported[v.id]?.caption() ?: "Остановок · ${v.stops.size}")+" · v${v.number}",
                "Посмотреть") { selected=v }
        }
        if (results.size>limit) TextButton({limit+=12}) { Text("Показать ещё") }
    }
    if (matches("Париж от башни до Трокадеро")) TextButton({
        preview(FileRouteSource { context.assets.open("routes/paris.walk.json") })
    },enabled=!busy) { Text("Пример · Париж без сети") }

    fun dismiss() { selected=null;candidate=null;detailError="";conflict=false }
    val plan=selected
    val file=candidate
    if (plan!=null || file!=null) {
        fun accept(andStart: Boolean, copy: Boolean=false) {
            try {
                val v = plan ?: guide.importRoute(requireNotNull(file),copy)
                changed()
                dismiss()
                if (andStart) start(v.id) else {
                    catalog=false;query="";message="Сохранено в «Мои» · ${v.name}"
                }
            } catch (_: RouteConflict) { conflict=true }
            catch (_: Exception) { detailError="Не удалось сохранить. Проверьте повторы остановок." }
        }
        RouteDialog(plan?.name ?: file!!.info.title, ::dismiss) {
            val info = file?.info ?: plan?.let { imported[it.id] }
            if (info!=null) Text(info.caption())
            Text(if (plan!=null) "Сохранено на телефоне" else if (file?.origin=="file") "Файл маршрута" else "Загружено по HTTPS")
            val description=plan?.theme ?: file!!.description
            if (description.isNotBlank()) Text(description)
            val stops=plan?.stops ?: file!!.stops
            if (!conflict) Button({accept(true)}) { Text("Начать прогулку") }
            if (plan==null && !conflict) OutlinedButton({accept(false)}) { Text("Сохранить в «Мои»") }
            if (conflict) {
                Text("Редакции различаются. Существующая прогулка останется без изменений.")
                Button({accept(false,true)}) { Text("Сохранить копию") }
            }
            if (detailError.isNotEmpty()) Text(detailError)
            stops.forEachIndexed { index,p ->
                Text("${index+1}. ${p.title}")
                if (plan != null) RecordingButton(guide, p)
                if (p.note.isNotBlank()) Text(p.note)
                p.photos.forEach { JournalPhoto(guide, it.walk, it.key) }
                Text("${p.position.lat}, ${p.position.lon}",style=MaterialTheme.typography.bodySmall)
            }
            if (plan!=null) {
                OutlinedButton({ dismiss();share=plan }) { Text("Поделиться") }
                if (versions.first { it.program==plan.program }==plan)
                    TextButton({dismiss();edit(plan)}) { Text("Изменить") }
            }
        }
    }
    share?.let { ExportRoute(it,imported[it.id]?.city.orEmpty()) {share=null} }
}

@Composable
private fun RouteCard(title: String, description: String, action: String, click: () -> Unit) {
    OutlinedCard(onClick=click, modifier=Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text(title,style=MaterialTheme.typography.titleMedium)
            Text(description,style=MaterialTheme.typography.bodyMedium)
            Text(action, color=MaterialTheme.colorScheme.primary)
        }
    }
}
