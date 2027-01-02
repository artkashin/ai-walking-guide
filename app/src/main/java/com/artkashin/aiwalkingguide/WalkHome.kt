package com.artkashin.aiwalkingguide

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Rendering home does not open a voice connection, examine the network or request permissions. */
@Composable
internal fun WalkHome(onStart: () -> Unit, onSettings: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color=Color(0xFFFFF9EC), contentColor=Color(0xFF103F35)) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal=24.dp)) {
            val artSize = (maxHeight * .39f).coerceIn(120.dp,300.dp)
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min=maxHeight),
                horizontalAlignment=Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth().padding(top=10.dp),verticalAlignment=Alignment.CenterVertically) {
                    Image(painterResource(R.drawable.ic_guide),null,Modifier.size(32.dp))
                    Text("AI Walking Guide",Modifier.weight(1f).padding(start=9.dp),
                        style=MaterialTheme.typography.titleMedium)
                    IconButton(onClick=onSettings) {
                        Icon(painterResource(R.drawable.ic_preferences),"Настройки",Modifier.size(26.dp))
                    }
                }
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.height(24.dp))
                Image(painterResource(R.drawable.walk_landscape),null,Modifier.size(artSize))
                Spacer(Modifier.height(24.dp))
                Text("Гид рядом", style=MaterialTheme.typography.headlineLarge,
                    fontWeight=FontWeight.Bold,fontFamily=FontFamily.Serif)
                Spacer(Modifier.height(32.dp))
                Text("GPT-Live 1.2 · платный API", style=MaterialTheme.typography.bodyMedium)
                Text(if (WalkOptions.read(WalkOptions.store(androidx.compose.ui.platform.LocalContext.current)).useGlasses)
                    "Видео M02S включится сразу" else "Без видео", style=MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(12.dp))
                Button(onClick=onStart, modifier=Modifier.widthIn(max=420.dp).fillMaxWidth().heightIn(min=68.dp),
                    shape=RoundedCornerShape(24.dp),colors=ButtonDefaults.buttonColors(containerColor=Color(0xFF104C40))) {
                    Text("Начать прогулку",style=MaterialTheme.typography.titleLarge)
                }
                Spacer(Modifier.height(32.dp))
                Spacer(Modifier.weight(1.4f))
            }
        }
    }
}
