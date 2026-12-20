package com.artkashin.aiwalkingguide

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artkashin.aiwalkingguide.tour.*

@Composable
internal fun LocalLibrary(guide: TourController, s: GuideState) {
    var open by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) guide.importTracks(it)
    }
    OutlinedButton(onClick = { open = true }) { Text("Мои аудиозаписи · ${s.localTracks.size}") }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Мои аудиозаписи") },
        text = {
            Column {
                Text("Выберите сразу несколько файлов. Название файла станет названием рассказа. Повторный импорт с тем же именем заменит запись.")
                Button(onClick = { picker.launch(arrayOf("audio/*")) }, enabled = !s.importing) {
                    Text("Добавить с телефона")
                }
                if (s.importStatus.isNotEmpty()) Text(s.importStatus)
                OutlinedTextField(query, { query = it }, label = { Text("Найти запись") }, singleLine = true)
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(s.localTracks.filter { it.title.contains(query.trim(), ignoreCase = true) }, key = { it.id }) { track ->
                        TextButton(onClick = { open = false; guide.playNarrationItem(track) },
                            enabled = !s.replay, modifier = Modifier.fillMaxWidth()) { Text("▶  ${track.title}") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Закрыть") } }
    )
}
