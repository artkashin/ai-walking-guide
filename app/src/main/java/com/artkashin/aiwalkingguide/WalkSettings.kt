package com.artkashin.aiwalkingguide

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal enum class WalkSection(val title:String) {
    MENU("Настройки"), ACCOUNT("ChatGPT"), GLASSES("Очки M02S"), GROUP("Слушать группой"),
    GUIDE("Автогид"), MORE("Дополнительно")
}

/** One snapshot per walk. Keep the keys of existing installations. */
internal data class WalkOptions(val model:GuideVoice,val photos:Boolean,val group:Boolean,
    val stories:Boolean,val gps:Boolean,val local:Boolean,val map:Boolean,val downloadMap:Boolean=true) {
    val useGlasses get()=photos && model!=GuideVoice.LOCAL
    val share get()=group && model!=GuideVoice.LOCAL
    companion object {
        fun store(context:Context)=context.getSharedPreferences("walk-hub",0)
        fun read(p:SharedPreferences)=WalkOptions(
            GuideVoice.saved(p.getString("model",null)),
            p.getBoolean("photos",true),p.getBoolean("group",false),p.getBoolean("stories",true),
            p.getBoolean("gps",true),p.getBoolean("local",true),p.getBoolean("map",true),p.getBoolean("downloadMap",true))
    }
}

private val GuideVoice.label get()=when(this) {
    GuideVoice.REALTIME -> "GPT-Live 1.2"
    GuideVoice.LOCAL -> "Только карта и база"
}

@Composable
internal fun SettingRow(title:String,detail:String="",open:()->Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick=open).heightIn(min=56.dp).padding(vertical=8.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title,style=MaterialTheme.typography.titleMedium)
            if(detail.isNotEmpty()) Text(detail,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("›",style=MaterialTheme.typography.headlineSmall,color=MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun CheckOption(label:String,value:Boolean,change:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=56.dp).toggleable(value,role=Role.Checkbox,onValueChange=change),
        verticalAlignment=Alignment.CenterVertically) {
        Text(label,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
        Checkbox(value,onCheckedChange=null,modifier=Modifier.padding(10.dp))
    }
}

@Composable
internal fun WalkOptionsPanel(page:WalkSection,connected:Boolean,open:(WalkSection)->Unit) {
    val context=LocalContext.current
    val prefs=remember { WalkOptions.store(context) }
    var opt by remember { mutableStateOf(WalkOptions.read(prefs)) }
    fun set(key:String,value:Boolean) {
        prefs.edit().putBoolean(key,value).apply()
        opt=WalkOptions.read(prefs)
    }
    when(page) {
        WalkSection.MENU -> {
            SettingRow("ChatGPT",opt.model.label) { open(WalkSection.ACCOUNT) }
            SettingRow("Очки M02S",if(opt.useGlasses) "Автоподключение" else "Выключены") { open(WalkSection.GLASSES) }
            SettingRow("Слушать группой",if(opt.share) "Включено" else "Выключено") { open(WalkSection.GROUP) }
            SettingRow("Автогид","Рассказы, GPS и карта") { open(WalkSection.GUIDE) }
            HorizontalDivider()
            SettingRow("Дополнительно") { open(WalkSection.MORE) }
        }
        WalkSection.ACCOUNT -> {
            var expanded by remember { mutableStateOf(false) }
            Box {
                SettingRow("Голосовой режим",opt.model.label) { expanded=true }
                DropdownMenu(expanded,{expanded=false}) {
                    GuideVoice.entries.forEach { voice ->
                        DropdownMenuItem(text={Text(voice.label)},onClick={
                            prefs.edit().putString("model",voice.name).apply()
                            opt=WalkOptions.read(prefs)
                            expanded=false
                        })
                    }
                }
            }
            Text("GPT-Live работает по ключу OpenAI API. Сеанс оплачивается и в паузах. Начните вопрос со слова «Гид». Подписка ChatGPT нужна только для дополнительных функций.")
            var stored by remember { mutableStateOf(LiveKeyStore.present(context)) }
            if (stored) OutlinedButton(onClick={
                runCatching { LiveKeyStore.forget(context) }
                stored=LiveKeyStore.present(context)
            }) { Text("Удалить ключ GPT-Live") }
            else Text("Приложение запросит ключ при запуске прогулки.")
            HorizontalDivider()
        }
        WalkSection.GLASSES -> {
            CheckOption("Использовать очки M02S",opt.photos) { set("photos",it) }
            if(opt.photos) {
                Text("Включите Bluetooth и очки. Если с телефоном сопряжена одна пара M02S, гид найдёт её сам. Если пар несколько, выберите свою один раз.")
                OutlinedButton(onClick={
                    context.startActivity(Intent(context,GuideHubActivity::class.java).putExtra("glasses",true))
                }) { Text("Проверить и выбрать очки") }
                Text("Видео запускается сразу с прогулкой через Wi-Fi Direct. Кадры передаются в GPT-Live, пока открыт экран прогулки. Если камера не подключилась, голос продолжит работать.")
            } else Text("Гид не ищет очки и не делает снимки.")
        }
        WalkSection.GROUP -> {
            CheckOption("Слушать группой",opt.group) { set("group",it) }
            Text("При включении каждая прогулка автоматически открывает эфир на вашей точке доступа Wi-Fi. Используйте сеть с паролем. Звук передаётся по HTTP без шифрования.")
            Text("Гости подключаются к вашей сети, сканируют QR-код и нажимают «Начать слушать». Гид может назвать место, описать снимок или повторить ваш вопрос.")
            Text("По умолчанию слышен только гид. Можно добавить ваши вопросы, начинающиеся со слова «Гид».")
        }
        WalkSection.GUIDE -> {
            CheckOption("Рассказывать без вопроса",opt.stories) { set("stories",it) }
            CheckOption("GPS телефона",opt.gps) { set("gps",it) }
            CheckOption("Местные карточки",opt.local) { set("local",it) }
            CheckOption("Места OpenStreetMap",opt.map) { set("map",it) }
            if(opt.map) {
                CheckOption("Загружать недостающие районы",opt.downloadMap) { set("downloadMap",it) }
                Text("Вне сохранённых районов приложение отправляет округлённые координаты в overpass-api.de. Места хранятся в кэше до 7 дней.")
            }
            if(opt.stories && (!opt.gps || !(opt.local || opt.map))) Text("Для авторассказов включите GPS и хотя бы один источник мест.")
            Text("Во время прогулки модель может получать координаты и сведения о местах рядом.")
        }
        WalkSection.MORE -> Unit
    }
    if(opt.model==GuideVoice.LOCAL && page in listOf(WalkSection.GROUP,WalkSection.GLASSES,WalkSection.GUIDE))
        Text("В режиме «Только карта и база» голос, очки и эфир недоступны. Выберите голосовой режим в разделе ChatGPT.")
}
