package io.github.justoplane.dailyjournal.record

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteBuffer

/**
 * Lossless container changes for AAC audio (no re-encoding):
 *  - ADTS (.aac, crash-safe while recording) → MP4 (.m4a, what Drive and OpenAI expect)
 *  - splitting an .m4a into time-based chunks on AAC frame boundaries.
 */
object AudioRemuxer {
    private const val TAG = "AudioRemuxer"

    data class Result(val durationUs: Long, val samples: Int)

    /**
     * Copies every readable AAC frame from [input] into an MP4 at [output]. A truncated
     * last frame (from a crash) is dropped. Returns the audio duration.
     */
    fun toM4a(input: File, output: File): Result {
        val tmp = File(output.parentFile, output.name + ".tmp")
        tmp.delete()
        val parts = split(input, tmp.parentFile!!, Long.MAX_VALUE) { tmp }
        check(parts.size == 1) { "Expected one output file" }
        if (!tmp.renameTo(output)) {
            tmp.copyTo(output, overwrite = true)
            tmp.delete()
        }
        return parts.single().second
    }

    /**
     * Splits [input] into consecutive files of at most [chunkUs] microseconds each.
     * Each chunk's timestamps start at zero. [nameFor] gives the file for chunk index i.
     */
    fun split(input: File, dir: File, chunkUs: Long, nameFor: (Int) -> File = { File(dir, "chunk_$it.m4a") }): List<Pair<File, Result>> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(input.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("No audio track in ${input.name}")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val maxSize = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
            } else 64 * 1024
            val buffer = ByteBuffer.allocate(maxOf(maxSize, 64 * 1024))
            val info = MediaCodec.BufferInfo()

            val results = mutableListOf<Pair<File, Result>>()
            var muxer: MediaMuxer? = null
            var muxTrack = -1
            var chunkIndex = 0
            var chunkStartUs = 0L
            var chunkSamples = 0
            var lastUs = 0L
            var currentFile: File? = null

            fun closeChunk() {
                val m = muxer ?: return
                m.stop()
                m.release()
                muxer = null
                results += currentFile!! to Result(lastUs - chunkStartUs, chunkSamples)
            }

            while (true) {
                val size = try {
                    extractor.readSampleData(buffer, 0)
                } catch (e: Exception) {
                    Log.w(TAG, "Stopping at unreadable sample", e)
                    -1
                }
                if (size < 0) break
                val timeUs = extractor.sampleTime
                if (muxer == null || timeUs - chunkStartUs >= chunkUs) {
                    closeChunk()
                    currentFile = nameFor(chunkIndex++).also { it.delete() }
                    muxer = MediaMuxer(currentFile!!.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                    muxTrack = muxer!!.addTrack(format)
                    muxer!!.start()
                    chunkStartUs = timeUs
                    chunkSamples = 0
                }
                info.offset = 0
                info.size = size
                info.presentationTimeUs = timeUs - chunkStartUs
                info.flags = MediaCodec.BUFFER_FLAG_KEY_FRAME
                muxer!!.writeSampleData(muxTrack, buffer, info)
                chunkSamples++
                lastUs = timeUs
                if (!extractor.advance()) break
            }
            closeChunk()
            if (results.isEmpty()) error("No audio frames in ${input.name}")
            return results
        } finally {
            extractor.release()
        }
    }
}
