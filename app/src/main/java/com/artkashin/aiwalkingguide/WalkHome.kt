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
import androidx.compose.ui.text.style.TextOverflow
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
    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFFFFF9EC), contentColor = Color(0xFF103F35)) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp).verticalScroll(rememberScrollState()).padding(vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Гид рядом", Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif)
                Box {
                    IconButton(onClick = { menu = true }, modifier = Modifier.semantics {
                        contentDescription = "Ещё"
                    }) { Text("⋮", style = MaterialTheme.typography.headlineMedium) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Истории") }, onClick = { menu = false; onHistory() })
                        DropdownMenuItem(text = { Text("Настройки гида") }, onClick = {
                            menu = false
                            host.startActivity(android.content.Intent(host, GuideHubActivity::class.java).putExtra("setup",true))
                        })
                        DropdownMenuItem(text = { Text("Мои очки") }, onClick = {
                            menu = false
                            host.startActivity(android.content.Intent(host, GuideHubActivity::class.java).putExtra("glasses",true))
                        })
                        DropdownMenuItem(text = { Text("GPT-Live · эксперимент") }, onClick = {
                            menu = false
                            host.startActivity(android.content.Intent(host, LiveWalkActivity::class.java))
                        })
                        DropdownMenuItem(text = { Text("Очки M02S") }, onClick = {
                            menu = false
                            host.startActivity(android.content.Intent(host, com.artkashin.aiwalkingguide.m02s.PreviewActivity::class.java))
                        })
                        DropdownMenuItem(text = { Text("Настройки") }, onClick = { menu = false; onSettings() })
                    }
                }
            }
            if (active) Text("Прогулка продолжается", style = MaterialTheme.typography.bodyLarge)
            val shape = RoundedCornerShape(22.dp)
            val target = Modifier.fillMaxWidth().heightIn(min = 80.dp)
            Button(onClick = {
                host.startActivity(android.content.Intent(host, GuideHubActivity::class.java))
            }, modifier = target, shape = shape) {
                Column(Modifier.fillMaxWidth()) {
                    Text("Начать прогулку", style = MaterialTheme.typography.titleLarge)
                    Text("В фоне · голос, GPS и автофото с моих M02S", style = MaterialTheme.typography.bodyMedium)
                }
            }
            OutlinedButton(onClick = onNearby, modifier = target, shape = shape) {
                ActionLabel(HomeAction.LISTEN, "Что рядом?", if (active) "Вернуться к гиду" else "Свободная прогулка")
            }
            OutlinedButton(onClick = onRoute, modifier = target, shape = shape) {
                ActionLabel(HomeAction.ROUTE, "По маршруту", next)
            }
            OutlinedButton(onClick = onPhoto, modifier = target, shape = shape) {
                ActionLabel(HomeAction.CAMERA, "Что на фото?", null)
            }
        }
    }
}

private enum class HomeAction { LISTEN, ROUTE, CAMERA }

@Composable
private fun ActionLabel(action: HomeAction, title: String, subtitle: String?) {
    val ink = LocalContentColor.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(28.dp)) {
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
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
