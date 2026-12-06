package com.hanreader.app.reader

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Silent stretches of a recorded sentence: where the voice starts, stops and breathes between phrases. */
internal data class AudioPauses(val durationMs: Int, val speechStartMs: Int, val speechEndMs: Int,
    /** Silences inside the speech, in order, as [start, end) in milliseconds. */
    val gaps: List<IntRange>)

internal sealed interface WavAnalysis {
    data class Sound(val pauses: AudioPauses?) : WavAnalysis
    data object Silent : WavAnalysis
}

internal object WavPauses {
    private const val FRAME_MS = 10
    private const val MIN_GAP_MS = 120

    /** Reads a 16-bit PCM WAV written by the speech engine; null when the format is anything else. */
    fun read(file: File): WavAnalysis? = runCatching {
        RandomAccessFile(file, "r").use { f ->
            val header = ByteArray(12)
            f.readFully(header)
            if (String(header, 0, 4, Charsets.US_ASCII) != "RIFF" || String(header, 8, 4, Charsets.US_ASCII) != "WAVE") return null
            var channels = 0
            var rate = 0
            var bits = 0
            while (f.filePointer + 8 <= f.length()) {
                val chunk = ByteArray(8)
                f.readFully(chunk)
                val id = String(chunk, 0, 4, Charsets.US_ASCII)
                val size = ByteBuffer.wrap(chunk, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
                when (id) {
                    "fmt " -> {
                        val fmt = ByteArray(size.toInt().coerceAtMost(64))
                        f.readFully(fmt)
                        val b = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                        if (b.getShort(0).toInt() != 1) return null
                        channels = b.getShort(2).toInt()
                        rate = b.getInt(4)
                        bits = b.getShort(14).toInt()
                        f.seek(f.filePointer + size - fmt.size + (size and 1))
                    }
                    "data" -> {
                        if (channels <= 0 || rate <= 0 || bits != 16) return null
                        // Engines writing to a file may leave the size unset (0 or 0xFFFFFFFF).
                        val available = f.length() - f.filePointer
                        val length = if (size in 1..available) size else available
                        // Leave unusually large files to MediaPlayer.
                        if (length > 8 * 1024 * 1024) return null
                        val bytes = ByteArray(length.toInt())
                        f.readFully(bytes)
                        val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val mono = ShortArray(samples.remaining() / channels) {
                            val start = it * channels
                            var peak = 0
                            for (i in start until start + channels) peak = maxOf(peak, abs(samples.get(i).toInt()))
                            peak.coerceAtMost(Short.MAX_VALUE.toInt()).toShort()
                        }
                        if (mono.all { it == 0.toShort() }) return WavAnalysis.Silent
                        return WavAnalysis.Sound(of(mono, rate))
                    }
                    else -> f.seek(f.filePointer + size + (size and 1))
                }
            }
            null
        }
    }.getOrNull()

    /** Silences of mono 16-bit [samples] at [rate] Hz. */
    fun of(samples: ShortArray, rate: Int): AudioPauses? {
        val frame = rate * FRAME_MS / 1000
        if (frame <= 0 || samples.size < frame) return null
        val levels = IntArray(samples.size / frame) { i ->
            var sum = 0L
            for (j in i * frame until (i + 1) * frame) sum += abs(samples[j].toInt())
            (sum / frame).toInt()
        }
        val loudest = levels.max()
        if (loudest == 0) return null
        // Quiet relative to this recording: voices differ in volume, breaths are not silent.
        val threshold = maxOf(loudest / 25, 60)
        val loud = levels.map { it > threshold }
        val first = loud.indexOfFirst { it }
        val last = loud.indexOfLast { it }
        if (first < 0) return null
        val gaps = ArrayList<IntRange>()
        var i = first
        while (i <= last) {
            if (!loud[i]) {
                val s = i
                while (i <= last && !loud[i]) i++
                if ((i - s) * FRAME_MS >= MIN_GAP_MS) gaps += (s * FRAME_MS) until (i * FRAME_MS)
            } else i++
        }
        return AudioPauses(samples.size * 1000 / rate, first * FRAME_MS, (last + 1) * FRAME_MS, gaps)
    }
}
