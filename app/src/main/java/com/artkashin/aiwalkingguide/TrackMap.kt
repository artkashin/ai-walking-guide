package com.artkashin.aiwalkingguide

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.artkashin.aiwalkingguide.tour.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.io.File

@Composable
internal fun TrackMap(guide: TourController, id: String, latest: Position? = null) {
    var open by remember(id) { mutableStateOf(false) }
    if (!open) {
        TextButton(onClick = { open = true }) { Text("Показать мой путь на карте") }
        return
    }
    val points by produceState<List<TrackPoint>>(emptyList(), id, latest) {
        value = withContext(Dispatchers.IO) { guide.track(id) }
    }
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    AlertDialog(onDismissRequest = { open = false }, title = { Text("Пройденный путь") },
        text = {
            Column {
                if (points.isEmpty()) Text("Ждём точную позицию GPS…")
                else {
                    val map = remember(id) {
                        Configuration.getInstance().apply {
                            userAgentValue = "AIWalkingGuide/0.4 (https://github.com/artkashin/ai-walking-guide)"
                            osmdroidBasePath = File(context.cacheDir, "map")
                            osmdroidTileCache = File(osmdroidBasePath, "tiles")
                        }
                        MapView(context).apply {
                            setTileSource(TileSourceFactory.MAPNIK)
                            setMultiTouchControls(true)
                            controller.setZoom(17.0)
                            controller.setCenter(GeoPoint(points.last().position.lat, points.last().position.lon))
                        }
                    }
                    DisposableEffect(map) { onDispose { map.onDetach() } }
                    AndroidView(factory = { map }, modifier = Modifier.fillMaxWidth().weight(1f, fill = false).height(350.dp))
                    LaunchedEffect(points) {
                        val coordinates = points.map { GeoPoint(it.position.lat, it.position.lon) }
                        val initial = map.overlays.isEmpty()
                        map.overlays.clear()
                        val starts = points.indices.filter { it == 0 || points[it].startsSegment } + points.size
                        for ((start, end) in starts.zipWithNext()) {
                            if (end - start < 2) continue
                            map.overlays.add(Polyline(map).apply {
                                setPoints(coordinates.subList(start, end))
                                outlinePaint.color = android.graphics.Color.rgb(24, 78, 196)
                                outlinePaint.strokeWidth = 9f
                            })
                        }
                        for (i in listOf(0, coordinates.lastIndex).distinct()) {
                            map.overlays.add(Marker(map).apply {
                                position = coordinates[i]
                                title = if (i == coordinates.lastIndex) "Последняя точка" else "Начало"
                            })
                        }
                        if (initial && coordinates.size > 1) {
                            val box = BoundingBox.fromGeoPoints(coordinates)
                            map.post {
                                if (map.isAttachedToWindow && box.diagonalLengthInMeters > 50)
                                    map.zoomToBoundingBox(box, false, 60, 18.0, null)
                            }
                        }
                        map.invalidate()
                    }
                }
                TextButton(onClick = { runCatching { uri.openUri("https://www.openstreetmap.org/copyright") } }) {
                    Text("© OpenStreetMap contributors")
                }
                Text("Точек GPS · ${points.size}. Разрывы показывают потерю сигнала.", style = MaterialTheme.typography.bodySmall)
            }
        }, confirmButton = { TextButton(onClick = { open = false }) { Text("Закрыть") } })
}
