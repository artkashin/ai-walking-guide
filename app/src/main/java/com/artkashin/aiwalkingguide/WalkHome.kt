package com.artkashin.aiwalkingguide

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** No service, sensor, model or permission request is triggered by rendering this screen. */
@Composable
internal fun WalkHome(
    active: Boolean, next: String?,
    onNearby: () -> Unit, onRoute: () -> Unit, onPhoto: () -> Unit,
    onSettings: () -> Unit, onHistory: () -> Unit
) {
    val host = androidx.compose.ui.platform.LocalContext.current
    var menu by remember { mutableStateOf(false) }
    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFFFAF9F5), contentColor = Color(0xFF192D27)) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp).verticalScroll(rememberScrollState()).padding(vertical = 20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Гид рядом", Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Medium, fontFamily = FontFamily.Serif)
                Box {
                    IconButton(onClick = { menu = true }, modifier = Modifier.semantics {
                        contentDescription = "Ещё"
                    }) { Text("⋮", style = MaterialTheme.typography.headlineMedium) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Истории") }, onClick = { menu = false; onHistory() })
                        DropdownMenuItem(text = { Text("GPT-Live · эксперимент") }, onClick = {
                            menu = false
                            host.startActivity(android.content.Intent(host, LiveWalkActivity::class.java))
                        })
                        DropdownMenuItem(text = { Text("Настройки") }, onClick = { menu = false; onSettings() })
                    }
                }
            }
            if (active) Text("Прогулка продолжается", style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = { host.startActivity(android.content.Intent(host, LiveWalkActivity::class.java)) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp),
                shape = RoundedCornerShape(16.dp),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Окей, Лайв", style = MaterialTheme.typography.headlineSmall)
                    Text("Голосовой гид по команде", style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.width(12.dp))
                VoiceMark()
            }
            Spacer(Modifier.height(12.dp))
            WalkAction(HomeAction.LISTEN, "Что рядом?",
                if (active) "Вернуться к гиду" else "Свободная прогулка", onNearby)
            ActionDivider()
            WalkAction(HomeAction.ROUTE, "По маршруту", next, onRoute)
            ActionDivider()
            WalkAction(HomeAction.CAMERA, "Что на фото?", null, onPhoto)
        }
    }
}

@Composable
private fun VoiceMark() {
    val ink = LocalContentColor.current
    Canvas(Modifier.size(48.dp, 32.dp)) {
        listOf(4, 12, 24, 12, 28, 20, 8, 16, 4).forEachIndexed { index, barHeight ->
            val x = (4 + index * 5).dp.toPx()
            val half = barHeight.dp.toPx() / 2
            drawLine(ink, Offset(x, center.y - half), Offset(x, center.y + half), 2.dp.toPx(), StrokeCap.Round)
        }
    }
}

@Composable
private fun ActionDivider() {
    HorizontalDivider(Modifier.padding(start = 52.dp), color = LocalContentColor.current.copy(alpha = .12f))
}

private enum class HomeAction { LISTEN, ROUTE, CAMERA }

@Composable
private fun WalkAction(action: HomeAction, title: String, subtitle: String?, onClick: () -> Unit) {
    val ink = LocalContentColor.current
    val secondary = Color(0xFF51605A)
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = ink),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 16.dp)
    ) {
        Canvas(Modifier.size(24.dp)) {
            val w = size.width
            val pen = Stroke(w * .075f, cap = StrokeCap.Round)
            when (action) {
                HomeAction.LISTEN -> {
                    drawArc(ink, 180f, 180f, false, Offset(.1f*w, .08f*w), Size(.8f*w,.84f*w), style = pen)
                    for (x in listOf(.1f, .72f)) {
                        drawRect(ink, Offset(x*w, .5f*w), Size(.18f*w,.36f*w), style = pen)
                    }
                }
                HomeAction.ROUTE -> {
                    drawCircle(ink, .115f*w, Offset(.18f*w, .8f*w), style = pen)
                    drawCircle(ink, .115f*w, Offset(.82f*w, .2f*w), style = pen)
                    val path = Path().apply {
                        moveTo(.30f*w, .8f*w)
                        cubicTo(1.45f*w, .74f*w, -.45f*w, .26f*w, .70f*w, .2f*w)
                    }
                    drawPath(path, ink, style = pen)
                }
                HomeAction.CAMERA -> {
                    drawRect(ink, Offset(.06f*w,.25f*w), Size(.88f*w,.62f*w), style = pen)
                    drawLine(ink, Offset(.35f*w,.12f*w), Offset(.65f*w,.12f*w), pen.width, StrokeCap.Round)
                    drawCircle(ink, .17f*w, Offset(.5f*w,.56f*w), style = pen)
                }
            }
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = secondary)
            }
        }
    }
}
