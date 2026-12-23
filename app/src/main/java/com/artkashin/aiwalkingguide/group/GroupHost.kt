package com.artkashin.aiwalkingguide.group

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.net.Inet4Address
import java.net.NetworkInterface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlinx.coroutines.*
import org.json.JSONObject
import kotlin.math.sin

/** Android adapter. Only PCM ingestion runs on the WebView bridge thread. */
internal class GroupHost(
    private val host: ComponentActivity,
    private val evaluate: (String) -> Unit,
    private val allowed: () -> Boolean,
    private val hot: () -> Boolean,
    private val prepareGroup: () -> Unit,
    private val endPrivateCall: () -> Unit,
    private val notifyChange: () -> Unit,
    private val interfaces: (() -> List<Hotspot>)? = null
) {
    private val scope get() = host.lifecycleScope
    private val audioManager by lazy { host.getSystemService(AudioManager::class.java) }
    private val routes = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(devices: Array<out AudioDeviceInfo>) {
            // Do not keep broadcasting a different microphone after a headset disconnects.
            if (enabled && mode != "private" && devices.any { it.isSource || it.isSink }) pause(true)
        }
    }
    private var dialog: AlertDialog? = null
    private var watching: Job? = null
    private var checkSound: Job? = null
    private var attempt = 0
    private var epoch = 0
    private var call = 0
    private var mode = ""
    private var joinedAt = 0L
    private var previous = ""
    @Volatile private var session: GroupSession? = null
    val enabled get() = session != null
    val privatePause get() = enabled && mode == "private"
    var notice = ""
        private set

    @Suppress("DEPRECATION")
    private fun candidates(): List<Hotspot> = interfaces?.invoke() ?: runCatching {
        val cm = host.getSystemService(ConnectivityManager::class.java)
        val upstream = cm.allNetworks.mapNotNull { cm.getLinkProperties(it)?.interfaceName }.toSet()
        NetworkInterface.getNetworkInterfaces().toList().flatMap { iface ->
            // Android has no public, universal SoftAP name. Exclude managed networks and modem/VPN links.
            if (iface.name in upstream || !iface.name.matches(Regex("(wlan|swlan|wifi|ap|softap|br|bridge|sap|wl)[a-zA-Z0-9_.-]*"))) emptyList()
            else iface.interfaceAddresses.mapNotNull {
                val ip = it.address as? Inet4Address ?: return@mapNotNull null
                val prefix = it.networkPrefixLength.toInt()
                if (ip.isSiteLocalAddress && prefix in 16..30) Hotspot(iface.name,ip,prefix) else null
            }
        }
    }.getOrDefault(emptyList())

    private fun status(text: String) {
        if (previous == text) return
        previous = text
        evaluate("groupStatus('$mode',${JSONObject.quote(text)})")
    }

    private fun refresh() {
        val server = session ?: return
        val label = when (mode) {
            "private" -> "Приватно · гости ждут"
            "mixed" -> "Гид и ваш микрофон"
            else -> "Только гид"
        }
        val state = when {
            checkSound?.isActive == true -> " · проверка звука"
            call == 0 || mode == "private" -> " · ожидание"
            SystemClock.elapsedRealtime() - maxOf(server.audio.lastFrame,joinedAt) > 4000 -> " · нет звука от Live, откройте экран"
            else -> ""
        }
        val text = "Группа · ${server.audio.count()}/10 · $label$state"
        status(text)
        if (notice != text) {
            notice = text
            notifyChange()
        }
    }

    fun action(action: String) {
        when {
            action == "Stop" -> stop()
            action == "Start" && !enabled -> choose()
            !enabled -> return
            action == "Invite" -> invite()
            action == "Test" && call == 0 && mode != "private" -> testSound()
            action == "Test" -> Toast.makeText(host,"Проверка доступна в ожидании гида",Toast.LENGTH_SHORT).show()
            action == "Pause" -> pause(mode != "private")
            action == "Voice" && mode == "mixed" -> change("guide")
            action == "Voice" && mode == "guide" -> {
                val current = session
                dialog = AlertDialog.Builder(host).setTitle("Передавать ваш голос?")
                    .setMessage("Пока идёт разговор Live, гости услышат микрофон, в том числе людей рядом. Предупредите их. В ожидании микрофон в эфир не попадает.")
                    .setNegativeButton("Отмена",null)
                    .setPositiveButton("Передавать голос") { _,_ ->
                        if (current === session && mode == "guide") change("mixed")
                    }.show()
            }
        }
    }

    private fun choose() {
        if (!allowed()) return status("Сначала завершите личный Live и включите точку доступа с паролем.")
        val ticket = ++attempt
        scope.launch {
            val options = withContext(Dispatchers.IO) { candidates() }
            if (ticket != attempt || !allowed()) return@launch
            if (options.isEmpty()) {
                status("Нет адреса точки доступа. Включите раздачу Wi-Fi с паролем и мобильные данные, отключите обычный Wi-Fi и повторите.")
                return@launch
            }
            val list = RadioGroup(host)
            options.forEach { item ->
                list.addView(RadioButton(host).apply {
                    id = android.view.View.generateViewId()
                    text = "${item.name} · ${item.ip.hostAddress}"
                })
            }
            list.check(list.getChildAt(0).id)
            val manual = EditText(host).apply { hint = "IP точки доступа, если нужно"; isSingleLine = true }
            list.addView(manual)
            dialog = AlertDialog.Builder(host).setTitle("Слушать группой")
                .setMessage("Выберите свою точку доступа с паролем. Только для доверенной группы. HTTP без шифрования, ссылка действует до 4 часов. Гости услышат гида, который может повторять ваши слова. Текущий личный разговор завершится. Личные карточки и отправка GPS отключатся.")
                .setView(list).setNegativeButton("Отмена",null)
                .setPositiveButton("Включить") { _,_ ->
                    val ip = manual.text.toString().trim()
                    val chosen = if (ip.isEmpty()) options.getOrNull(options.indices.firstOrNull { list.getChildAt(it).id == list.checkedRadioButtonId } ?: -1)
                        else options.singleOrNull { it.ip.hostAddress == ip }
                    if (chosen == null) status("IP не принадлежит доступной точке. Проверьте адрес.")
                    else if (ticket == attempt && allowed()) start(chosen,ticket)
                }.show()
        }
    }

    private fun start(network: Hotspot, ticket: Int) {
        scope.launch {
            var pending: GroupSession? = null
            try {
                withContext(Dispatchers.IO) {
                    check(network in candidates())
                    val bytes = host.assets.open("group/listen.html").use { it.readBytes() }
                    pending = GroupSession(network,bytes,SystemClock::elapsedRealtime).start()
                }
                if (!allowed() || hot() || ticket != attempt) return@launch
                val server = checkNotNull(pending)
                prepareGroup()
                call = 0
                session = server
                pending = null
                audioManager.registerAudioDeviceCallback(routes,android.os.Handler(host.mainLooper))
                change("guide")
                invite()
                watching = scope.launch {
                    while (session === server) {
                        delay(1000)
                        val available = withContext(Dispatchers.IO) { network in candidates() }
                        if (session !== server) break
                        if (!available || server.closed || hot()) {
                            stop(if (hot()) "Нагрев телефона. Трансляция остановлена." else "Сеть изменилась или ссылка истекла. Создайте новый QR-код.")
                            break
                        }
                        if (audioManager.mode == AudioManager.MODE_IN_CALL && mode != "private") pause(true)
                        refresh()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (ticket == attempt) stop("Не удалось открыть точку доступа. Проверьте Wi-Fi и разрешения локальной сети.")
            } finally { pending?.close() }
        }
    }

    private fun invite() {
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
                if (server === session) host.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Группа",url))
            }.show()
    }

    private fun testSound() {
        val server = session ?: return
        if (checkSound?.isActive == true) return
        val generation = ++epoch
        server.audio.attach(-1,generation)
        checkSound = scope.launch {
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

    fun attach(id: Int) {
        call = id
        val server = session ?: return
        checkSound?.cancel()
        joinedAt = SystemClock.elapsedRealtime()
        val source = if (mode == "private") 0 else id
        server.audio.attach(source,++epoch)
        evaluate("groupMode($source,$epoch,'$mode')")
        refresh()
    }

    fun frame(id: Int, generation: Int, encoded: String) {
        val server = session ?: return
        if (id <= 0 || server.closed || server.audio.generation != generation || encoded.length != 4268) return
        val pcm = try { Base64.getDecoder().decode(encoded) } catch (_: IllegalArgumentException) { return }
        server.audio.publish(id,generation,pcm,SystemClock.elapsedRealtime())
    }

    fun failure(generation: Int) {
        if (enabled && generation == epoch) stop("WebView не передаёт звук. Обновите Android System WebView.")
    }

    private fun pause(value: Boolean) {
        if (value) {
            dialog?.dismiss()
            change("private")
        }
        else if (mode == "private") {
            // Never reopen the tap on a conversation that may contain private answers.
            if (call != 0) {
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
            "сколько человек подключено", "сколько слушателей" -> "Подключено слушателей — ${server.audio.count()}."
            else -> null
        }
    }

    fun stop(text: String = "Трансляция завершена") {
        attempt++
        dialog?.dismiss()
        dialog = null
        val server = session ?: return
        session = null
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
