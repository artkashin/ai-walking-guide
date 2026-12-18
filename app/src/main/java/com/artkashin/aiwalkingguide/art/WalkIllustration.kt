package com.artkashin.aiwalkingguide.art

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import com.artkashin.aiwalkingguide.tour.GuideState
import com.artkashin.aiwalkingguide.storyInProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun WalkIllustration(s: GuideState) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val slot = remember(context) {
        IllustrationSlot(scope, walkArtCache(context),
            LocalAssets { path -> context.assets.open(path).use { it.readBytes() } })
    }
    val request = remember(s.current, s.goals, s.pois) {
        travelCatalog.resolve(s.current, s.goals, s.pois)
    }
    val speaking = s.storyInProgress || s.questionBusy || s.playing
    LaunchedEffect(request, speaking) { slot.show(request, ArtAccess(speaking)) }
    if (request == null) return
    val image by slot.image.collectAsState()
    val bytes = image?.takeIf { it.first == request.key }?.second
    key(request.key) {
        val bitmap by produceState<ImageBitmap?>(null, bytes) {
            if (bytes != null) value = withContext(Dispatchers.Default) {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }
        }
        if (bitmap == null) return@key
        Box(Modifier.fillMaxWidth().aspectRatio(request.crop.ratio).background(Color(0xFFFFF9EA))) {
            bitmap?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        }
        if (bitmap != null) Text("Иллюстрация · ${request.reference.subject}", style = MaterialTheme.typography.labelSmall)
    }
}

private var sharedCache: ArtCache? = null

@Synchronized
fun walkArtCache(context: android.content.Context): ArtCache =
    sharedCache ?: ArtCache(File(context.cacheDir, "illustrations")).also { sharedCache = it }
