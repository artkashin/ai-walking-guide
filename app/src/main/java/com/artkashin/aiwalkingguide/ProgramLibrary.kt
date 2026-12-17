package com.artkashin.aiwalkingguide

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.artkashin.aiwalkingguide.tour.*

@Composable
internal fun ProgramLibrary(guide: TourController, s: GuideState, start: (String)->Unit) {
    var revision by remember { mutableIntStateOf(0) }
    val versions=remember(revision) { guide.programs() }
    var editing by remember { mutableStateOf(false) }
    var base by remember { mutableStateOf<ProgramVersion?>(null) }
    var name by remember { mutableStateOf("") }
    var theme by remember { mutableStateOf("") }
    var stops by remember { mutableStateOf(emptyList<Poi>()) }
    var showJournal by remember { mutableStateOf(false) }
    val review=remember(revision,s.goals,s.history,s.voiceTurns) { guide.review() }
    review.plan?.let { Text("Текущая программа · ${it.name} · v${it.number}") }
    if(!s.active) {
        versions.forEach { v ->
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("${v.name} · v${v.number}",style=MaterialTheme.typography.titleMedium)
                    Text("${v.theme} · остановок: ${v.stops.size}")
                    Text(v.stops.joinToString(" → ") { it.title })
                    Row {
                        Button({ start(v.id) }) { Text("Начать") }
                        if(versions.first { it.program==v.program }==v)
                            TextButton({ base=v;name=v.name;theme=v.theme;stops=v.stops;editing=true }) { Text("Изменить") }
                    }
                }
            }
        }
    }
    TextButton({ base=null;name="";theme="";stops=s.goals;editing=true }) { Text("Создать программу") }
    if(editing) {
        OutlinedTextField(name,{name=it.take(100)},label={Text("Название")})
        OutlinedTextField(theme,{theme=it.take(100)},label={Text("Тема")})
        stops.forEachIndexed { index,p ->
            Text("${index+1}. ${p.title}")
            Row {
                TextButton({ stops=stops.toMutableList().apply { add(index-1,removeAt(index)) } },enabled=index>0) { Text("Выше") }
                TextButton({ stops=stops-p }) { Text("Убрать остановку") }
            }
        }
        val choices=(s.goals+s.pois+guide.knownPlaces()).distinctBy { it.id }.filter { p -> stops.none { it.id==p.id } }
        if(choices.isEmpty() && stops.isEmpty())Text("Сначала найдите места рядом или добавьте цели.")
        choices.forEach { p -> TextButton({ stops=stops+p }) { Text("+ ${p.title}") } }
        Button({
            if(guide.savePlan(name,theme,stops,base?.id)) { revision++;editing=false }
        },enabled=name.isNotBlank() && stops.isNotEmpty()) { Text("Сохранить версию") }
        TextButton({editing=false}) { Text("Отмена") }
    }
    TextButton({showJournal=!showJournal}) { Text("Журнал прогулок") }
    if(showJournal) {
        guide.reviews().filter { it.plan!=null || it.events.isNotEmpty() || it.actual.isNotEmpty() || guide.stories(it.id).isNotEmpty() }.forEach { walk ->
            WalkSummary(guide,walk) { revision++ }
        }
    }
}

@Composable
private fun WalkSummary(guide: TourController, walk: WalkReview, refresh: ()->Unit) {
    var expanded by remember(walk.id) { mutableStateOf(false) }
    TextButton({ expanded=!expanded }) { Text("${walk.plan?.name?:"Свободная прогулка"} · ${walk.id.take(6)}") }
    if(!expanded)return
    walk.plan?.let { Text("План v${it.number} · "+it.stops.joinToString { p->p.title }) }
    Text("Посещения · "+walk.actual.joinToString { it.title }.ifEmpty { "нет отметок" })
    var correction by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<String?>(null) }
    for(e in walk.events) {
        Text("${java.util.Date(e.time)} · ${e.source} · ${if(e.uncertain)"гипотеза" else e.kind.name}")
        Text(e.text)
        e.place?.let { Text(it.source) }
        if(e.hasMedia) JournalPhoto(guide,walk.id,e.key)
        Row {
            TextButton({ selected=e.key;correction="" }) { Text("Уточнить") }
            TextButton({ guide.deleteEvidence(walk.id,e.key);refresh() }) { Text("Удалить") }
        }
        if(selected==e.key) {
            OutlinedTextField(correction,{correction=it.take(500)})
            Button({
                guide.correct(walk.id,e,correction)
                selected=null;refresh()
            },enabled=correction.isNotBlank()) { Text("Записать уточнение") }
        }
    }
    guide.stories(walk.id).forEach { item ->
        Text(item.title)
        item.poi?.let { Text(it.source) }
        if(!guide.state.value.active || guide.review().id==walk.id)TextButton({ guide.replayFromJournal(walk.id,item) }) { Text("Прослушать") }
    }
}

@Composable
private fun JournalPhoto(guide: TourController, id:String,key:String) {
    val bitmap=remember(id,key) { guide.photo(id,key)?.let {
        android.graphics.BitmapFactory.decodeByteArray(it,0,it.size)?.asImageBitmap()
    } }
    bitmap?.let { androidx.compose.foundation.Image(it,"Фото из журнала",Modifier.heightIn(max=200.dp)) }
}
