package io.github.justoplane.dailyjournal.pipeline

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Structured output of the formatting model (field names match the JSON schema). */
@Serializable
data class FormattedEntry(
    val body: String,
    val mood: List<String> = emptyList(),
    val energy: String? = null,
    val people: List<String> = emptyList(),
    val places: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    @SerialName("grateful_for") val gratefulFor: List<String> = emptyList(),
) {
    /** Enforces the limits the schema cannot express, and trims junk. */
    fun normalized(): FormattedEntry = copy(
        body = body.trim(),
        mood = mood.clean().take(3),
        energy = energy?.trim()?.lowercase(Locale.ROOT)?.takeIf { it in setOf("low", "medium", "high") },
        people = people.clean(),
        places = places.clean(),
        tags = tags.map { it.trim().trimStart('#').lowercase(Locale.ROOT).replace(Regex("\\s+"), "") }
            .filter { it.isNotEmpty() }.distinct().take(4),
        gratefulFor = gratefulFor.clean(),
    )

    companion object {
        const val NO_SPEECH_BODY = "*(No speech detected.)*"
        fun noSpeech() = FormattedEntry(body = NO_SPEECH_BODY)
    }
}

private fun List<String>.clean() = map { it.trim() }.filter { it.isNotEmpty() }.distinct()

object EntryMarkdown {
    private val headingDate = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.US)
    private val headingTime = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    fun marker(entryId: String) = "<!-- entry:$entryId -->"

    /**
     * Builds one entry per template D. [includeTime] is true when an earlier entry exists for
     * the same date, so the heading gets " (9:42 PM)".
     */
    fun assemble(
        entryId: String,
        recordedAt: ZonedDateTime,
        includeTime: Boolean,
        formatted: FormattedEntry,
        audioLink: String,
        recovered: Boolean,
    ): String {
        val f = formatted.normalized()
        val heading = buildString {
            append("## ").append(recordedAt.format(headingDate))
            if (includeTime) append(" (").append(recordedAt.format(headingTime)).append(")")
        }
        val footer = buildList {
            if (f.mood.isNotEmpty()) add("Mood: " + f.mood.joinToString(", "))
            f.energy?.let { add("Energy: $it") }
            if (f.people.isNotEmpty()) add("People: " + f.people.joinToString(", "))
            if (f.places.isNotEmpty()) add("Places: " + f.places.joinToString(", "))
            if (f.tags.isNotEmpty()) add("Tags: " + f.tags.joinToString(" ") { "#$it" })
            if (f.gratefulFor.isNotEmpty()) add("Grateful for: " + f.gratefulFor.joinToString(", "))
            add("Audio: [recording]($audioLink)")
        }.joinToString(" · ", prefix = "*", postfix = "*")

        return buildString {
            append(marker(entryId)).append('\n')
            append(heading).append("\n\n")
            append(f.body.ifBlank { FormattedEntry.NO_SPEECH_BODY }).append("\n\n")
            if (recovered) append("*(Recording was cut short.)*\n\n")
            append(footer).append('\n')
        }
    }
}

object JournalDocument {
    private val BOM = Char(0xFEFF).toString()
    private val entryMarker = Regex("""<!-- entry:[^>]*-->""")

    fun contains(document: String, entryId: String) = document.contains(EntryMarkdown.marker(entryId))

    /**
     * Inserts [entry] as the newest entry. It goes directly above the first existing entry,
     * which keeps any title or intro text the owner wrote above the entries in place. With no
     * entries yet, it goes below a leading H1 title, or at the very top.
     */
    fun insert(document: String, entry: String): String {
        val doc = document.removePrefix(BOM)
        val block = entry.trim('\n') + "\n"
        val firstEntry = entryMarker.find(doc)
        val splitAt = when {
            firstEntry != null -> firstEntry.range.first
            doc.startsWith("# ") -> doc.indexOf('\n').let { if (it < 0) doc.length else it + 1 }
            else -> 0
        }
        val head = doc.substring(0, splitAt).trimEnd('\n', ' ')
        val tail = doc.substring(splitAt).trimStart('\n', ' ')
        return buildString {
            if (head.isNotEmpty()) append(head).append("\n\n")
            append(block)
            if (tail.isNotEmpty()) append('\n').append(tail)
            if (!endsWith("\n")) append('\n')
        }
    }
}
