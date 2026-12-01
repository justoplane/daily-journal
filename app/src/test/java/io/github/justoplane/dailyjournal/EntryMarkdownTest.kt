package io.github.justoplane.dailyjournal

import io.github.justoplane.dailyjournal.pipeline.EntryMarkdown
import io.github.justoplane.dailyjournal.pipeline.FormattedEntry
import io.github.justoplane.dailyjournal.pipeline.JournalDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class EntryMarkdownTest {
    private val time = ZonedDateTime.of(2026, 12, 1, 21, 42, 0, 0, ZoneId.of("America/New_York"))

    @Test
    fun fullTemplate() {
        val md = EntryMarkdown.assemble(
            entryId = "abc",
            recordedAt = time,
            includeTime = false,
            formatted = FormattedEntry(
                body = "Long day at work.\n\nGot out for a walk after dinner.",
                mood = listOf("tired", "relieved"),
                energy = "Low",
                people = listOf("Sam"),
                places = listOf("office"),
                tags = listOf("#Work", "exercise"),
                gratefulFor = listOf("the evening walk"),
            ),
            audioLink = "https://drive.google.com/x",
            recovered = false,
        )
        assertEquals(
            """
            <!-- entry:abc -->
            ## Tuesday, December 1, 2026

            Long day at work.

            Got out for a walk after dinner.

            *Mood: tired, relieved · Energy: low · People: Sam · Places: office · Tags: #work #exercise · Grateful for: the evening walk · Audio: [recording](https://drive.google.com/x)*

            """.trimIndent(),
            md,
        )
    }

    @Test
    fun emptyFieldsOmittedAudioAlwaysPresent_timeAndRecovered() {
        val md = EntryMarkdown.assemble("id2", time, includeTime = true, FormattedEntry.noSpeech(), "L", recovered = true)
        assertEquals(
            """
            <!-- entry:id2 -->
            ## Tuesday, December 1, 2026 (9:42 PM)

            *(No speech detected.)*

            *(Recording was cut short.)*

            *Audio: [recording](L)*

            """.trimIndent(),
            md,
        )
    }

    @Test
    fun normalizationLimits() {
        val f = FormattedEntry(
            body = " x ",
            mood = listOf("a", "b", "c", "d"),
            energy = "extreme",
            tags = listOf("one", "Two Words", "three", "four", "five"),
        ).normalized()
        assertEquals(listOf("a", "b", "c"), f.mood)
        assertEquals(null, f.energy)
        assertEquals(listOf("one", "twowords", "three", "four"), f.tags)
    }

    private fun entry(id: String) = "${EntryMarkdown.marker(id)}\n## Day $id\n\nBody $id\n\n*Audio: [recording](x)*\n"

    @Test
    fun insertIntoEmptyFile() {
        assertEquals(entry("1"), JournalDocument.insert("", entry("1")))
    }

    @Test
    fun newestOnTopWithOneBlankLine() {
        val doc = JournalDocument.insert(JournalDocument.insert("", entry("1")), entry("2"))
        assertEquals(entry("2") + "\n" + entry("1"), doc)
    }

    @Test
    fun insertBelowH1Title() {
        val doc = JournalDocument.insert("# My Journal\n", entry("1"))
        assertEquals("# My Journal\n\n" + entry("1"), doc)
        val doc2 = JournalDocument.insert(doc, entry("2"))
        assertEquals("# My Journal\n\n" + entry("2") + "\n" + entry("1"), doc2)
    }

    @Test
    fun keepsIntroTextAboveEntries() {
        val start = "# Journal\n\nSome notes I wrote.\n\n" + entry("1")
        val doc = JournalDocument.insert(start, entry("2"))
        assertEquals("# Journal\n\nSome notes I wrote.\n\n" + entry("2") + "\n" + entry("1"), doc)
    }

    @Test
    fun containsMarker() {
        assertTrue(JournalDocument.contains(entry("7"), "7"))
    }
}
