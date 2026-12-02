package io.github.justoplane.dailyjournal

import io.github.justoplane.dailyjournal.pipeline.ProgressRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Test

class ProgressRequestBodyTest {
    @Test
    fun reportsAllBytesAndPassesContentThrough() {
        val bytes = ByteArray(200_000) { it.toByte() }
        val seen = mutableListOf<Pair<Long, Long>>()
        val body = ProgressRequestBody(bytes.toRequestBody()) { w, t -> seen += w to t }
        val out = Buffer()
        body.writeTo(out)
        assertEquals(bytes.size.toLong(), out.size)
        assertEquals(bytes.size.toLong() to bytes.size.toLong(), seen.last())
        assertEquals(seen.map { it.first }.sorted(), seen.map { it.first })
    }
}
