package io.github.justoplane.dailyjournal.pipeline

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.MediaType
import okhttp3.RequestBody
import okio.Buffer
import okio.BufferedSink
import okio.ForwardingSink
import okio.buffer

/** What the pipeline is doing right now, for the settings screen. In memory only. */
data class PipelineProgress(
    val entryId: String,
    val step: String,
    /** 0..1 for steps with measurable progress (uploads); null shows an indeterminate bar. */
    val fraction: Float? = null,
)

object ProgressTracker {
    private val _current = MutableStateFlow<PipelineProgress?>(null)
    val current: StateFlow<PipelineProgress?> = _current

    fun set(entryId: String, step: String, fraction: Float? = null) {
        _current.value = PipelineProgress(entryId, step, fraction)
    }

    fun clear() {
        _current.value = null
    }

    /** Upload callback that updates [step] with a percentage, at most once per percent. */
    fun uploadReporter(entryId: String, step: String): (Long, Long) -> Unit {
        var lastPercent = -1
        return { written, total ->
            val percent = if (total > 0) (written * 100 / total).toInt() else -1
            if (percent != lastPercent) {
                lastPercent = percent
                set(entryId, step, if (total > 0) written.toFloat() / total else null)
            }
        }
    }
}

/** Wraps a request body and reports bytes written. */
class ProgressRequestBody(
    private val delegate: RequestBody,
    private val onProgress: (written: Long, total: Long) -> Unit,
) : RequestBody() {
    override fun contentType(): MediaType? = delegate.contentType()
    override fun contentLength(): Long = delegate.contentLength()

    override fun writeTo(sink: BufferedSink) {
        val total = contentLength()
        val counting = object : ForwardingSink(sink) {
            var written = 0L
            override fun write(source: Buffer, byteCount: Long) {
                super.write(source, byteCount)
                written += byteCount
                onProgress(written, total)
            }
        }.buffer()
        delegate.writeTo(counting)
        counting.flush()
    }
}
