package com.artkashin.aiwalkingguide.pack

import com.artkashin.aiwalkingguide.tour.Position
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.*
import java.util.zip.*

class GuidePackTest {
    @get:Rule val folder = TemporaryFolder()
    private val a = GuideCard("fa46dbe4-c122-424f-84ae-c4609ad38b4e")
    private val b = GuideCard("448f14d4-c498-45a1-963c-0f898edd8d23")
    private val source = a.copy(xrefs = setOf("wd:Q42", "wiki:da:42"),
        locales = mapOf("ru" to Translation("Пример", "Рассказ")), links = setOf("https://example.org/"))

    @Test fun exactWikiMatchesOnly() {
        val place = com.artkashin.aiwalkingguide.tour.Poi("wd:Q42", "Пример",
            Position(55.0,10.0), "", "", setOf("wiki:da:42"))
        assertEquals(source, listOf(source).linkedCard(place))
        assertNull(listOf(source.copy(xrefs=emptySet())).linkedCard(place))
        assertNull(listOf(source).linkedCard(place.copy(id="wd:Q40")))
        assertNull(listOf(source.copy(xrefs=setOf("wd:Q42")), b.copy(xrefs=setOf("wiki:da:42"))).linkedCard(place))
    }

    @Test fun missingFieldsAndDifferentIdentifiers() {
        val addition = b.copy(xrefs = setOf("wiki:da:42"), location = Position(55.1, 10.1),
            locales = mapOf("da" to Translation("Eksempel")))
        val merged = GuidePack.merge(listOf(a), listOf(source, addition)).single()
        assertTrue("awg:${b.id}" in merged.keys)
        assertEquals(2, merged.locales.size)
        assertEquals(source.links, merged.links)
        assertEquals(addition.location, merged.location)
        assertEquals(listOf(merged), GuidePack.merge(listOf(merged), listOf(source, b, addition)))
        assertEquals(2, GuidePack.merge(listOf(source), listOf(source.copy(id=b.id, xrefs=emptySet()))).size)
        assertThrows(IllegalArgumentException::class.java) {
            GuidePack.merge(listOf(source), listOf(a.copy(locales=mapOf("ru" to Translation("Конфликт")))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GuidePack.merge(listOf(source, b), listOf(addition))
        }
    }

    private fun zip(cards: List<GuideCard>, vararg paths: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            out.putNextEntry(ZipEntry("manifest.json"))
            out.write(GuidePack.write(cards))
            out.closeEntry()
            for (p in paths) {
                out.putNextEntry(ZipEntry(p))
                out.write(p.toByteArray())
                out.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    @Test fun roundTripAndRollback() = runBlocking {
        val store = PackStore(folder.newFolder())
        val audio = "media/voice.mp3"
        val video = "media/clip.mp4"
        val patch = a.copy(locales = mapOf("ru" to Translation(audio=audio, video=video)))
        store.install(zip(listOf(source)).inputStream())
        val installed = store.install(zip(listOf(patch), audio, video).inputStream())
        assertEquals(1, installed.size)
        assertEquals("Рассказ", installed.single().locales.getValue("ru").text)
        for (invalid in listOf(zip(listOf(b), "../escape"), zip(listOf(patch), audio),
            zip(listOf(b, a.copy(location=Position(0.0,0.0)), a.copy(location=Position(1.0,1.0)))))) {
            assertTrue(runCatching { store.install(invalid.inputStream()) }.isFailure)
            assertEquals(installed, store.read())
        }
        val out = ByteArrayOutputStream()
        store.export(out)
        val restored = PackStore(folder.newFolder())
        assertEquals(installed, restored.install(out.toByteArray().inputStream()))
        assertEquals(listOf(audio, video), restored.read().single().files.map { restored.file(it).readText() })
    }

    @Test fun invalidInput() {
        val json = GuidePack.write(listOf(source.copy(location=Position(55.0, 10.0)))).decodeToString()
        for (bad in listOf(json.replace("55.0", "155.0"), json.replace("https:", "file:"),
            json.replace("wd:Q42", "wiki:ru:0"), json.replaceFirst("{", "{\"schemaVersion\":1,"),
            json.replace("ai-walking-guide.pack", "ai-walking-guide.route"))) {
            assertTrue(runCatching { GuidePack.read(bad.toByteArray()) }.isFailure)
        }
    }
}
