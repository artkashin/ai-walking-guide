package com.artkashin.aiwalkingguide.art

import com.artkashin.aiwalkingguide.tour.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

class IllustrationsTest {
    @get:Rule val folder = TemporaryFolder()
    private val city = Poi("wd:Q25331", "Odense", Position(55.4, 10.4), "", "")
    private val tower = city.copy(id = "wd:Q243")
    private fun cover(poi: Poi) = travelCatalog.resolve(null, emptyList(), listOf(poi))
    private val a = cover(city)!!
    private val b = cover(tower)!!

    @Test fun canonicalGrounding() {
        assertNull(cover(city.copy(id = "unknown")))
        assertNull(travelCatalog.resolve(city.copy(id = "unknown"), listOf(tower), listOf(city)))
        assertEquals(Crop.COVER, travelCatalog.resolve(city, listOf(tower), emptyList())?.crop)
        assertNull(travelCatalog.resolve(null, emptyList(), listOf(city, tower)))
        assertEquals(a, cover(city.copy(position = Position(55.4001, 10.4))))
        assertEquals(b, travelCatalog.resolve(null, listOf(tower), listOf(city)))
        assertNotEquals(b.key, travelCatalog.resolve(tower, listOf(city), emptyList())!!.key)
        assertNotEquals(a.key, a.copy(style = ArtStyle("v2")).key)
        assertNotEquals(a.key, a.copy(reference = a.reference.copy(details = "new")).key)
    }

    private suspend fun IllustrationSlot.awaitImage() =
        withTimeout(5000) { image.filterNotNull().first() }

    @Test fun jitterReopenOfflineEvictionAndDeletion() = runBlocking {
        val dir = folder.newFolder()
        val calls = AtomicInteger()
        val provider = LocalAssets { calls.incrementAndGet(); byteArrayOf(1,2) }
        val scope = CoroutineScope(Job())
        try {
            val first = IllustrationSlot(scope, ArtCache(dir, 2), provider)
            repeat(50) { first.show(a, ArtAccess()) }
            assertEquals(a.key, first.awaitImage().first)
            val cache = ArtCache(dir, 2)
            val second = IllustrationSlot(scope, cache, provider)
            second.show(a, ArtAccess())
            assertEquals(a.key, second.awaitImage().first)
            assertEquals(1, calls.get())
            second.show(b, ArtAccess())
            assertEquals(b.key, second.awaitImage().first)
            assertNull(cache.read(a.key))
            second.clear()
            assertNull(cache.read(b.key))
            assertNull(second.image.value)
        } finally { scope.cancel() }
    }

    @Test fun staleResultCannotReplaceNewCity() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val scope = CoroutineScope(Job())
        val cache = ArtCache(folder.newFolder())
        val slot = IllustrationSlot(scope, cache, IllustrationProvider {
            if (it == a) withContext(NonCancellable) {
                started.complete(Unit)
                release.await()
            }
            byteArrayOf(7)
        })
        try {
            slot.show(a, ArtAccess())
            withTimeout(5000) { started.await() }
            slot.show(b, ArtAccess())
            release.complete(Unit)
            assertEquals(b.key, slot.awaitImage().first)
            assertNull(cache.read(a.key))
        } finally { release.complete(Unit); scope.cancel() }
    }

    @Test fun deniedRemoteAndSpeechPriority() = runBlocking {
        val ready = ArtAccess(online = true, consent = true, entitled = true, quota = true)
        val scope = CoroutineScope(Job())
        try {
            for (access in listOf(ready.copy(consent = false), ready.copy(online = false),
                ready.copy(entitled = false), ready.copy(quota = false), ready.copy(speaking = true))) {
                val calls = AtomicInteger()
                val remote = AtomicInteger()
                val slot = IllustrationSlot(scope, ArtCache(folder.newFolder()), IllustrationProvider {
                    calls.incrementAndGet()
                    if (it == b) byteArrayOf(1) else null
                }, IllustrationProvider { remote.incrementAndGet(); byteArrayOf(2) })
                slot.show(a, access)
                delay(100)
                slot.show(b, ArtAccess())
                assertEquals(b.key, slot.awaitImage().first)
                assertEquals(0, remote.get())
                if (access.speaking) assertEquals(1, calls.get())
            }
        } finally { scope.cancel() }
    }
}
