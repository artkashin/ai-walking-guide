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
                    Text(v.stops.joinToString(" → ") { it.title+" "+it.note })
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
        LocalSuggestions(guide,revision) { revision++ }
        if(s.active) {
            var detail by remember { mutableStateOf("") }
            OutlinedTextField(detail,{detail=it.take(500)},label={Text("Находка или деталь")})
            TextButton({guide.note(Observation(Evidence.DETAIL,detail,"User",confirmed=true));detail="";revision++},enabled=detail.isNotBlank()) { Text("Записать без привязки") }
            s.position?.let { pos ->
                TextButton({
                    guide.confirmVisit(Poi("local:"+java.util.UUID.randomUUID(),detail,pos,"","User"))
                    detail="";revision++
                },enabled=detail.isNotBlank()) { Text("Отметить посещение здесь по GPS") }
            }
        }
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
    RevisionEditor(guide,walk,refresh)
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

@Composable
private fun RevisionEditor(guide: TourController,walk: WalkReview,refresh: ()->Unit) {
    var open by remember(walk) { mutableStateOf(false) }
    TextButton({open=!open}) { Text(if(walk.plan==null)"Сохранить прогулку как программу" else "Предложения к программе") }
    if(!open)return
    val options=remember(walk) { walk.proposals() }
    var selected by remember(walk) { mutableStateOf(mapOf<Int,Suggestion>()) }
    var name by remember { mutableStateOf(walk.plan?.name?:walk.actual.firstOrNull()?.title.orEmpty()) }
    var theme by remember { mutableStateOf(walk.plan?.theme?:"Находки прогулки") }
    var branch by remember { mutableStateOf(false) }
    OutlinedTextField(name,{name=it.take(100)},label={Text("Название программы")})
    OutlinedTextField(theme,{theme=it.take(100)},label={Text("Тема программы")})
    options.forEachIndexed { index,option ->
        val current=selected[index]?:option
        Row {
            Checkbox(index in selected,{ selected=if(it)selected+(index to option) else selected-index })
            Text(option.reason+" "+option.place?.title.orEmpty())
        }
        option.evidence?.let {
            Text("${it.source} · ${java.util.Date(it.time)} · ${if(it.uncertain)"не проверено" else if(it.confirmed)"подтверждено" else "со слов пользователя"} · ${it.text}")
        }
        if(index in selected && option.change==Change.DETAIL) {
            val e=requireNotNull(current.evidence)
            OutlinedTextField(e.text,{selected=selected+(index to current.copy(evidence=e.copy(text=it.take(500))))})
            Text("Остановка: ${current.place?.title?:"выберите"}")
            (walk.plan?.stops.orEmpty()+walk.actual).distinctBy { it.id }.forEach { p ->
                TextButton({selected=selected+(index to current.copy(place=p))}) { Text(p.title) }
            }
        }
    }
    val changes=selected.toSortedMap().values.toList()
    val preview=walk.preview(changes)
    Text("Итог · "+preview.joinToString(" → ") { it.title+" "+it.note })
    if(walk.plan!=null)Row { Checkbox(branch,{branch=it});Text("Отдельная программа") }
    Button({
        if(guide.savePlan(name,theme,preview,walk.plan?.id,branch)) { open=false;refresh() }
    },enabled=name.isNotBlank() && preview.isNotEmpty() && changes.isNotEmpty() &&
        changes.none { c -> c.change==Change.DETAIL && preview.none { it.id==c.place?.id } }) { Text("Сохранить выбранное") }
    TextButton({ open=false }) { Text("Отклонить и закрыть") }
}

@Composable
private fun LocalSuggestions(guide: TourController, revision: Int, refresh: ()->Unit) {
    var enabled by remember { mutableStateOf(guide.learning) }
    Row {
        Checkbox(enabled,{ enabled=it;guide.learning=it;refresh() })
        Text("Предлагать места по журналу только на этом устройстве")
    }
    if(!enabled)return
    TextButton({ guide.resetLearning();refresh() }) { Text("Забыть прежние предпочтения") }
    val ranked=remember(revision) { guide.interestList() }
    if(ranked.isEmpty()) { Text("Нет подтверждённых сигналов.");return }
    val options=mixedPlaces(ranked,guide.knownPlaces()).take(12)
    var selected by remember(revision) { mutableStateOf(emptyList<Poi>()) }
    var title by remember { mutableStateOf("Необычные места") }
    var parent by remember(revision) { mutableStateOf<ProgramVersion?>(null) }
    Text("Выберите места для отдельной программы. Оценка — гипотеза.")
    for(place in options) {
        val interest=ranked.find { it.place.id==place.id }
        Row {
            Checkbox(place in selected,{ selected=if(it)selected+place else selected-place })
            Text(place.title)
        }
        if(interest==null)Text("Для разнообразия") else {
            for(signal in interest.signals) {
                val e=signal.observation
                Text("${signal.walk.take(6)} · ${signal.version?.take(6)?:"без плана"} · ${e.kind} · +${signal.weight} · ${e.text}")
            }
            TextButton({ guide.ignorePlace(place.id);refresh() }) { Text("Не учитывать это место") }
        }
    }
    OutlinedTextField(title,{title=it.take(100)},label={Text("Новая тема")})
    guide.programs().distinctBy { it.program }.forEach { v ->
        TextButton({parent=if(parent==v)null else v}) { Text("Основа: ${v.name} v${v.number}") }
    }
    val stops=(parent?.stops.orEmpty()+selected).distinctBy { it.id }
    Text(stops.joinToString(" → ") { it.title })
    Button({
        if(guide.savePlan(title,title,stops,parent?.id,true))refresh()
    },enabled=selected.isNotEmpty() && title.isNotBlank()) { Text("Сохранить отдельную программу") }
}
