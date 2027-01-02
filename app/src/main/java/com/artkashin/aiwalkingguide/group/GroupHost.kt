package com.artkashin.aiwalkingguide.group

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock
import android.widget.*
import androidx.activity.ComponentActivity
import android.content.Context
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlinx.coroutines.*
import org.json.JSONObject
import kotlin.math.sin

// A walk in guide-only mode publishes post-pause Realtime PCM from WebView.
// A local headset change cannot switch that source to a microphone.
internal fun pauseGroupOnRemoval(walk:Boolean,mode:String)=
    mode!="private" && !(walk && mode=="guide")

/** Android adapter. Only audio ingestion runs on the WebView bridge thread. */
internal class GroupHost(
    private val app: Context,
    private val scope: CoroutineScope,
    private val screen: () -> ComponentActivity?,
    private val evaluate: (String) -> Unit,
    private val allowed: () -> Boolean,
    private val hot: () -> Boolean,
    private val prepareGroup: () -> Unit,
    private val endPrivateCall: () -> Unit,
    private val notifyChange: () -> Unit,
    private val interfaces: (() -> List<Hotspot>)? = null,
    private val walk: Boolean = false,
    private val activeGuide: (() -> Int)? = null
) {
    private val audioManager by lazy { app.getSystemService(AudioManager::class.java) }
    private val routes = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(devices: Array<out AudioDeviceInfo>) {
            // Do not keep broadcasting a different microphone after a headset disconnects.
            if (enabled && pauseGroupOnRemoval(walk,mode) && devices.any { it.isSource || it.isSink }) pause(true)
        }
    }
    private var dialog: AlertDialog? = null
    private var watching: Job? = null
    private var checkSound: Job? = null
    private var attempt = 0
    private var epoch = 0
    private var call = 0
    private var local: Job? = null
    private var mode = ""
    private var useSfu = false
    private var incompatible = false
    private var diagnostics: GroupMetrics? = null
    private var repairs = 0
    private var joinedAt = 0L
    private var previous = ""
    @Volatile private var session: GroupSession? = null
    val enabled get() = session != null
    val privatePause get() = enabled && mode == "private"
    var notice = ""
        private set

    private val discovery = HotspotDiscovery(app)
    private var selecting: Job? = null
    private var automatic: Job? = null
    private var resumeSetup = false
    private fun snapshot() = interfaces?.let { HotspotSnapshot(it(),confirmed=true) } ?: discovery.read()

    // Returning from Quick Settings must never start a broadcast without confirmation.
    fun hostPaused() {
        if (selecting == null) return
        resumeSetup = true
        cancelSelection()
    }

    fun windowRemoved() {
        if (selecting != null) cancelSelection()
        dialog?.dismiss()
        dialog = null
    }

    fun hostResumed() {
        if (!resumeSetup) return
        resumeSetup = false
        if (!enabled && allowed()) choose()
    }

    private fun cancelSelection() {
        attempt++
        automatic?.cancel()
        automatic=null
        selecting?.cancel()
        selecting = null
        dialog?.dismiss()
        dialog = null
        discovery.close()
        status("")
    }

    private fun status(text: String, waiting:Boolean=false) {
        if (previous == text) return
        previous = text
        val flag=if(walk) ",$waiting" else ""
        evaluate("groupStatus('$mode',${JSONObject.quote(text)}$flag)")
    }

    private fun refresh() {
        val server = session ?: return
        val label = when (mode) {
            "private" -> "Приватно · гости ждут"
            "mixed" -> "Гид и ваш микрофон"
            else -> "Только гид"
        }
        val state = when {
            !server.listening -> " · жду прежнюю точку доступа и IP для возврата по той же ссылке"
            checkSound?.isActive == true -> " · проверка звука"
            local != null && mode != "private" -> " · рассказ с телефона"
            call == 0 || mode == "private" -> " · ожидание"
            incompatible -> " · Live не передаёт совместимый Opus. Остановите трансляцию и выберите PCM."
            SystemClock.elapsedRealtime() - maxOf(server.lastFrame,joinedAt) > 4000 -> " · жду звук Live"
            else -> ""
        }
        val text = "Группа · ${server.count()}/10 · $label$state"
        status(text)
        diagnostics?.sample(server)?.let { evaluate("groupMetrics(" + JSONObject.quote(it) + ")") }
        if (notice != text) {
            notice = text
            notifyChange()
        }
    }

    /** The persisted group checkbox authorizes guide audio on a single Android-reported
     * hotspot. Inferred interfaces still need the existing manual picker. */
    fun startWithWalk() {
        if (!walk || enabled || automatic!=null || selecting!=null) return
        val ticket=++attempt
        useSfu=false
        if(interfaces==null) discovery.begin()
        automatic=scope.launch {
            while(isActive && ticket==attempt && !enabled) {
                if(allowed() && !hot()) {
                    val result=withContext(Dispatchers.IO) { snapshot() }
                    if(ticket!=attempt) break
                    if(allowed() && !hot()) {
                        val single=result.choices.singleOrNull()
                        if(single!=null && result.confirmed) {
                            status("Включаю эфир…",true)
                            start(single,ticket,false,automaticStart=true)
                            return@launch
                        }
                        if(result.choices.isNotEmpty()) {
                            status("Подтвердите точку доступа для группы")
                            return@launch
                        }
                        status("Для группы включите точку доступа Wi-Fi на телефоне. Гид работает и без группы.")
                    }
                }
                delay(2000)
            }
        }
    }

    fun action(action: String) {
        val host = screen() ?: return
        when {
            action == "Stop" -> stop()
            (action == "Start" || action == "StartSfu") && !enabled && selecting == null -> {
                automatic?.cancel()
                automatic=null
                useSfu = action == "StartSfu"
                choose()
            }
            !enabled -> return
            action == "Invite" -> invite()
            action == "Test" && local == null && call == 0 && mode != "private" -> testSound()
            action == "Test" -> Toast.makeText(app,"Проверка доступна в ожидании гида",Toast.LENGTH_SHORT).show()
            action == "Pause" -> pause(mode != "private")
            action == "Voice" && mode == "mixed" -> change("guide")
            action == "Voice" && mode == "guide" -> {
                val current = session
                dialog = AlertDialog.Builder(host).setTitle("Передавать ваш голос?")
                    .setMessage(if(walk) "Гости услышат ваши вопросы со словом «Гид». В момент вопроса могут быть слышны и люди рядом. Предупредите их." else "Пока идёт разговор Live, гости услышат микрофон, в том числе людей рядом. Предупредите их. В ожидании микрофон в эфир не попадает.")
                    .setNegativeButton("Отмена",null)
                    .setPositiveButton("Передавать голос") { _,_ ->
                        if (current === session && mode == "guide") change("mixed")
                    }.show()
            }
        }
    }

    private fun choose() {
        val host = screen() ?: return
        if (selecting != null || enabled) return
        if (!allowed()) return status("Дождитесь готовности Live и нажмите «Слушать группой» ещё раз.")
        val ticket = ++attempt
        if (interfaces == null) discovery.begin()
        val list = RadioGroup(host)
        val state = TextView(host).apply {
            text = "Проверяю Portable hotspot…"
            setPadding(36,24,36,16)
        }
        val box = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            addView(state)
            addView(list)
        }
        var options = emptyList<Hotspot>()
        fun selected(): Hotspot? = options.indices.firstOrNull {
            list.getChildAt(it).id == list.checkedRadioButtonId
        }?.let { options[it] }
        val transport = if (useSfu) "SFU · Opus" else "PCM · 24 кГц"
        val security = if (useSfu) "Аудио WebRTC зашифровано, страница и приглашение по HTTP." else "Звук по HTTP без шифрования."
        val privacy = if (walk)
            "Начнётся новый разговор. Гости получат только звук. Гид может вслух назвать место, описать снимок или повторить ваши слова."
        else "Гид может повторять ваши слова. Личный разговор завершится, передача карточек и GPS отключится."
        val chooser = AlertDialog.Builder(host).setTitle(if (walk) "Слушать группой" else transport)
            .setView(ScrollView(host).apply { addView(box) })
            .setNegativeButton("Отмена") { _,_ -> cancelSelection() }
            .setOnCancelListener { cancelSelection() }
            .setPositiveButton("Включить") { _,_ ->
                val network = selected()
                if (ticket == attempt && network != null && allowed()) {
                    selecting?.cancel()
                    selecting = null
                    dialog = null
                    start(network,ticket,useSfu)
                } else cancelSelection()
            }.show()
        dialog = chooser
        val confirm = chooser.getButton(AlertDialog.BUTTON_POSITIVE)
        confirm.isEnabled = false
        selecting = scope.launch {
            while (isActive && ticket == attempt && chooser.isShowing) {
                val result = withContext(Dispatchers.IO) { snapshot() }
                if (ticket != attempt || !chooser.isShowing) break
                if (result.choices != options) {
                    val prior = selected()
                    options = result.choices
                    list.clearCheck()
                    list.removeAllViews()
                    options.forEach { item ->
                        list.addView(RadioButton(host).apply {
                            id = android.view.View.generateViewId()
                            text = "Точка доступа · " + item.ip.hostAddress + " (" + item.name + ")"
                        })
                    }
                    val index = options.indexOf(prior).takeIf { it >= 0 } ?: 0
                    if (options.isNotEmpty()) list.check(list.getChildAt(index).id)
                }
                val info = if (options.isEmpty()) result.message + "\n\nЖду точку доступа. Проверяю автоматически. Обычный Wi-Fi на телефоне ведущего не требуется."
                    else "Подключите слушателей к этой точке с паролем. После включения появится QR-код. $security Ссылка действует до 4 часов. $privacy"
                if (state.text != info) state.text = info
                confirm.isEnabled = options.isNotEmpty() && allowed()
                delay(800L)
            }
        }
    }

    private fun start(network: Hotspot, ticket: Int, sfu: Boolean, automaticStart:Boolean=false) {
        scope.launch {
            var pending: GroupSession? = null
            try {
                withContext(Dispatchers.IO) {
                    val current=snapshot()
                    check(network in current.choices && (!automaticStart ||
                        current.confirmed && current.choices.singleOrNull()==network)) { "Hotspot changed" }
                    val bytes = app.assets.open("group/listen.html").bufferedReader().use {
                        it.readText().replace("const sfu=false;", "const sfu=$sfu;").toByteArray()
                    }
                    val relay = if (sfu) OpusRelay(network.ip.hostAddress!!) else null
                    pending = GroupSession(network,bytes,SystemClock::elapsedRealtime,relay=relay,
                        comparison={ app.assets.open("group/compare.html") }).start()
                }
                if (ticket != attempt) return@launch
                if (!allowed() || hot()) {
                    stop("Запуск отложен. Проверьте состояние Live и нагрев телефона.")
                    return@launch
                }
                val server = checkNotNull(pending)
                prepareGroup()
                call = activeGuide?.invoke() ?: 0
                diagnostics = if (walk) null else GroupMetrics(app)
                session = server
                pending = null
                audioManager.registerAudioDeviceCallback(routes,android.os.Handler(app.mainLooper))
                change("guide")
                invite()
                watching = scope.launch {
                    while (session === server) {
                        delay(1000)
                        if (server.closed || hot()) {
                            stop(if (hot()) "Нагрев телефона. Трансляция остановлена." else "Время действия ссылки истекло.")
                            break
                        }
                        withContext(Dispatchers.IO) {
                            val available = runCatching { network in snapshot().choices }.getOrDefault(false)
                            if (!available) server.suspendNetwork()
                            else if (!server.listening) runCatching { server.restore() }
                            Unit
                        }
                        if (session !== server) break
                        if (local == null && server.relay == null && call != 0 && mode != "private" && checkSound?.isActive != true) {
                            val last = server.audio.lastFrame
                            if (last > joinedAt) repairs = 0
                            if (SystemClock.elapsedRealtime() - maxOf(last, joinedAt) > 4500 && repairs < 3) {
                                repairs++
                                attach(call)
                            }
                        }
                        if (audioManager.mode == AudioManager.MODE_IN_CALL && mode != "private") pause(true)
                        refresh()
                    }
                }
            } catch (e: LinkageError) {
                if (ticket == attempt) stop("SFU недоступен на этом устройстве. Выберите PCM.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (ticket == attempt) stop(when (e) {
                    is IllegalStateException -> "Адрес точки доступа изменился. Нажмите «Слушать группой» ещё раз."
                    is java.net.BindException -> "Сервер не смог занять адрес точки доступа. Проверьте раздачу и повторите."
                    else -> "Не удалось запустить трансляцию. Проверьте доступ к локальной сети."
                })
            } finally { pending?.close() }
        }
    }

    private fun invite() {
        val host = screen() ?: return
        val server = session ?: return
        val url = server.url
        val code = QRCodeWriter().encode(url,BarcodeFormat.QR_CODE,600,600)
        val pixels = IntArray(600*600) { if (code[it%600,it/600]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
        val box = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            addView(ImageView(host).apply {
                adjustViewBounds = true
                contentDescription = "QR-код для слушателей"
                setImageBitmap(Bitmap.createBitmap(pixels,600,600,Bitmap.Config.ARGB_8888))
            })
            addView(TextView(host).apply {
                setPadding(32,12,32,12)
                text = "Подключитесь к Wi-Fi ведущего, откройте ссылку и нажмите «Начать слушать».\n\n$url"
                setTextIsSelectable(true)
            })
        }
        dialog = AlertDialog.Builder(host).setTitle("Пригласить в группу")
            .setView(ScrollView(host).apply { addView(box) })
            .setPositiveButton("Готово",null)
            .setNeutralButton("Копировать") { _,_ ->
                if (server === session) app.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Группа",url))
            }.show()
    }

    private fun testSound() {
        val server = session ?: return
        if (checkSound?.isActive == true) return
        val generation = ++epoch
        server.audio.attach(-1,generation)
        val relay = server.relay
        relay?.attach(-1,generation,false)
        checkSound = scope.launch {
            val file = if (relay == null) "check.pcm" else "check.opus"
            val sample = withContext(Dispatchers.IO) {
                runCatching { app.assets.open("group/$file").use { it.readBytes() } }.getOrNull()
            }
            if (sample != null) {
                val input = ByteBuffer.wrap(sample)
                val period = if (relay == null) 50L else 20L
                val start = SystemClock.elapsedRealtime()
                var i = 0L
                while (input.hasRemaining()) {
                    val data = ByteArray(input.short.toInt())
                    input.get(data)
                    val now = SystemClock.elapsedRealtime()
                    if (now-start-i*period < 100) {
                        if (relay == null) server.audio.publish(-1,generation,data,now)
                        else relay.send(-1,generation,0,i*960,data,now)
                    }
                    delay(start+(++i)*period-SystemClock.elapsedRealtime())
                }
                server.audio.attach(0,++epoch)
                relay?.attach(0,epoch,false)
                return@launch
            }
            if (relay != null) {
                relay.attach(0,++epoch,false)
                return@launch
            }
            repeat(20) { i ->
                val data = ByteBuffer.allocate(3200).order(ByteOrder.LITTLE_ENDIAN)
                repeat(1600) { n ->
                    val value = if (i%10 in 2..6) 2400*sin(2*Math.PI*n*(if (i<10) 440 else 660)/16000) else 0.0
                    data.putShort(value.toInt().toShort())
                }
                server.audio.publish(-1,generation,data.array(),SystemClock.elapsedRealtime())
                delay(100)
            }
            server.audio.attach(0,++epoch)
        }
        refresh()
    }

    private fun change(next: String) {
        mode = next
        attach(call)
    }

    // A native story temporarily owns the bus even if the WebRTC peer goes away.
    // Called on Main. No microphone, system playback capture or guest file access.
    fun startStory(file: java.io.File, position: () -> Int): (() -> Unit)? {
        val server = session ?: return null
        if (!walk || mode == "private" || server.relay != null) return null
        local?.cancel()
        checkSound?.cancel()
        val job = scope.launch(start=CoroutineStart.LAZY) {
            try {
                val wav = withContext(Dispatchers.IO) {
                    require(file.length() in 44L..32000000L)
                    StoryPcm(file.readBytes())
                }
                var last = -1
                while (isActive && session === server && mode != "private") {
                    val block = position().coerceAtLeast(0)/50
                    if (block>last) {
                        val bytes = wav.block(block) ?: break
                        server.audio.publish(-2,epoch,bytes,SystemClock.elapsedRealtime())
                        last=block
                    }
                    delay(15)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status("Не удалось передать группе озвучку телефона") }
        }
        local=job
        attach(call)
        job.start()
        return {
            job.cancel()
            if (local===job) {
                local=null
                attach(call)
            }
        }
    }

    fun attach(id: Int) {
        if (call != id) repairs = 0
        call = id
        val server = session ?: return
        checkSound?.cancel()
        joinedAt = SystemClock.elapsedRealtime()
        val source = if (mode == "private") 0 else if (local!=null) -2 else id
        server.audio.attach(source,++epoch)
        incompatible = false
        server.relay?.attach(source,epoch,mode == "mixed")
        val sfu = server.relay != null
        evaluate("groupMode(${source.coerceAtLeast(0)},$epoch,'$mode',$sfu)")
        refresh()
    }

    fun opus(id: Int, generation: Int, track: Int, timestamp: Long, encoded: String) {
        val server = session ?: return
        val relay = server.relay ?: return
        if (id <= 0 || !server.listening || server.closed || timestamp !in 0L..4294967295L ||
            encoded.length !in 4..1700 || server.audio.generation != generation) return
        val data = try { Base64.getDecoder().decode(encoded) } catch (_: IllegalArgumentException) { return }
        relay.send(id,generation,track,timestamp,data,SystemClock.elapsedRealtime())
    }

    fun frame(id: Int, generation: Int, encoded: String) {
        val server = session ?: return
        if (server.relay != null || id <= 0 || server.closed || server.audio.generation != generation || encoded.length !in 72..3204) return
        val pcm = try { Base64.getDecoder().decode(encoded) } catch (_: IllegalArgumentException) { return }
        server.audio.publish(id,generation,pcm,SystemClock.elapsedRealtime())
    }

    fun failure(generation: Int) {
        if (!enabled || generation != epoch) return
        if (session?.relay != null) {
            incompatible = true
            refresh()
        } else status("Восстанавливаю передачу звука группе…")
    }

    private fun pause(value: Boolean) {
        if (value) {
            dialog?.dismiss()
            local?.cancel()
            local=null
            change("private")
        }
        else if (mode == "private") {
            // Never reopen the tap on a conversation that may contain private answers.
            if (walk || call != 0) {
                call = 0
                endPrivateCall()
            }
            change("guide")
        }
    }

    fun command(text: String): String? {
        if (text == "включи трансляцию") {
            if (enabled) {
                if (mode != "private") return "Группа уже подключена."
                pause(false)
                return "Группа услышит следующий разговор."
            }
            if (!allowed()) return "Откройте Live на экране и выберите «Слушать группой»."
            choose()
            return "Проверьте точку доступа и подтвердите включение на экране."
        }
        val server = session ?: return null
        return when (text) {
            "выключи трансляцию", "останови трансляцию" -> { stop(); "Трансляция завершена." }
            "только голос гида" -> {
                if (mode == "private") "Сначала вернитесь к группе."
                else { change("guide"); "Группа слышит только гида." }
            }
            "приватный разговор" -> { pause(true); "Гости вас не слышат." }
            "вернись к группе", "вернуться к группе" -> { pause(false); "Группа услышит следующий разговор." }
            "сколько человек подключено", "сколько слушателей" -> "Подключено слушателей — ${server.count()}."
            else -> null
        }
    }

    fun stop(text: String = "Трансляция завершена") {
        attempt++
        automatic?.cancel()
        automatic=null
        selecting?.cancel()
        selecting = null
        discovery.close()
        dialog?.dismiss()
        dialog = null
        val server = session ?: run {
            if (text != "Трансляция завершена") status(text)
            return
        }
        local?.cancel()
        local=null
        session = null
        diagnostics = null
        watching?.cancel()
        checkSound?.cancel()
        server.close()
        runCatching { audioManager.unregisterAudioDeviceCallback(routes) }
        mode = ""
        notice = ""
        evaluate("groupMode(0,${++epoch},'')")
        status(text)
        notifyChange()
    }
}
