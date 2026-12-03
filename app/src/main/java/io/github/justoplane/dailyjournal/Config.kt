package io.github.justoplane.dailyjournal

/**
 * Every tunable that might need changing later lives here, so model renames or audio
 * tweaks never require hunting through the code.
 */
object Config {
    // --- OpenAI models -------------------------------------------------------------------
    /** Speech-to-text model for /v1/audio/transcriptions. */
    const val TRANSCRIBE_MODEL = "gpt-transcribe"

    /**
     * Small text model for cleanup + metadata via the Responses API with Structured Outputs.
     * gpt-6-luna is the cheapest current model with structured-output support
     * (gpt-5.4-nano is deprecated and shuts down on 2027-04-01).
     */
    const val FORMAT_MODEL = "gpt-6-luna"

    /** Reasoning effort for FORMAT_MODEL; cleanup needs no reasoning. */
    const val FORMAT_REASONING_EFFORT = "none"

    /** ISO-639-1 language hint(s) for transcription. */
    val TRANSCRIBE_LANGUAGES = listOf("en")

    /**
     * Transcription prompt. Written in clean prose on purpose: transcription models tend to
     * mirror the prompt's style, so a prompt without fillers nudges the model to drop um/uh.
     * Add names and terms you use often to [TRANSCRIBE_KEYWORDS].
     */
    const val TRANSCRIBE_PROMPT =
        "A personal daily voice journal, spoken in the first person. Clean, well-punctuated prose " +
            "without filler words."

    /** Names and uncommon terms that should be spelled correctly. One term per entry. */
    val TRANSCRIBE_KEYWORDS: List<String> = emptyList()

    /** Characters of the previous chunk's transcript passed to the next chunk for continuity. */
    const val CHUNK_CONTEXT_CHARS = 200

    // --- Audio ---------------------------------------------------------------------------
    const val AUDIO_SAMPLE_RATE = 16_000
    const val AUDIO_BIT_RATE = 32_000
    const val AUDIO_CHANNELS = 1

    /** Recordings longer than this are split into chunks of this length before transcription. */
    const val CHUNK_MINUTES = 20

    /** A transcript with fewer words than this is treated as "no speech". */
    const val MIN_TRANSCRIPT_WORDS = 3

    // --- Pipeline ------------------------------------------------------------------------
    const val BACKOFF_SECONDS = 30L

    /** After this many failed attempts with a non-transient, entry-specific error, the
     *  entry is skipped so it cannot block newer entries forever. */
    const val MAX_ENTRY_ATTEMPTS = 5

    /**
     * The daily reminder always fires. Swiping it away re-posts it unless an entry was recorded
     * after it appeared, or within this many minutes before it (so an entry made just before
     * reminder time lets you dismiss it).
     */
    const val REMINDER_GRACE_MINUTES = 60L

    // --- Defaults ------------------------------------------------------------------------
    const val DEFAULT_REMINDER_HOUR = 21
    const val DEFAULT_REMINDER_MINUTE = 30
    const val JOURNAL_FILE_NAME = "journal.md"
    const val AUDIO_FOLDER_NAME = "audio"
}
