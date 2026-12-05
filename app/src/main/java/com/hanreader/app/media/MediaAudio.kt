package com.hanreader.app.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.hanreader.app.ai.AiFailure
import kotlinx.coroutines.ensureActive
import java.io.BufferedOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext

/** The sound of a recording on the phone, made small enough to send: mono 16 kHz, AAC in ADTS frames. */
object MediaAudio {
    const val RATE = 16_000
    /** Samples in one loudness frame (100 ms). */
    const val FRAME = RATE / 10
    private const val TIMEOUT_US = 10_000L

    data class Info(val durationMs: Long, val video: Boolean)

    fun info(context: Context, uri: Uri): Info {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            val duration = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val video = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
            if (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "no") throw AiFailure("В этом файле нет звука.")
            return Info(duration, video)
        } finally { r.release() }
    }

    class Decoded(val pcm: File, val samples: Long, val levels: FloatArray)

    /** Decodes the first audio track into 16-bit mono PCM at [RATE] in [out]; [progress] gets 0..1. */
    suspend fun decode(context: Context, uri: Uri, out: File, durationMs: Long, progress: (Float) -> Unit): Decoded {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw AiFailure("В этом файле нет звуковой дорожки.")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val decoder = try { MediaCodec.createDecoderByType(mime) } catch (_: Exception) { throw AiFailure("Телефон не умеет читать этот звук ($mime).") }
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            var channels = format.getIntOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 1)
            var rate = format.getIntOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44_100)
            var float = false
            val resampler = Resampler(rate)
            val levels = LevelMeter()
            var samples = 0L
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            BufferedOutputStream(out.outputStream(), 1 shl 16).use { sink ->
                val bytes = ByteArray(2)
                fun emit(v: Float) {
                    val s = (v * 32767f).toInt().coerceIn(-32768, 32767)
                    bytes[0] = (s and 0xFF).toByte(); bytes[1] = (s shr 8).toByte()
                    sink.write(bytes)
                    levels.add(v)
                    samples++
                }
                while (true) {
                    coroutineContext.ensureActive()
                    if (!inputDone) {
                        val i = decoder.dequeueInputBuffer(TIMEOUT_US)
                        if (i >= 0) {
                            val buffer = decoder.getInputBuffer(i)!!
                            val n = extractor.readSampleData(buffer, 0)
                            if (n < 0) {
                                decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val t = extractor.sampleTime
                                decoder.queueInputBuffer(i, 0, n, t, 0)
                                if (durationMs > 0) progress((t / 1000f / durationMs).coerceIn(0f, 1f))
                                extractor.advance()
                            }
                        }
                    }
                    val o = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                    when {
                        o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val f = decoder.outputFormat
                            channels = f.getIntOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channels)
                            rate = f.getIntOrDefault(MediaFormat.KEY_SAMPLE_RATE, rate)
                            float = f.getIntOrDefault(MediaFormat.KEY_PCM_ENCODING, 2) == 4 // ENCODING_PCM_FLOAT
                            resampler.inputRate = rate
                        }
                        o >= 0 -> {
                            val buffer = decoder.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                            buffer.position(info.offset); buffer.limit(info.offset + info.size)
                            val ch = channels.coerceAtLeast(1)
                            if (float) {
                                val fb = buffer.asFloatBuffer()
                                while (fb.remaining() >= ch) {
                                    var sum = 0f
                                    repeat(ch) { sum += fb.get() }
                                    resampler.push(sum / ch, ::emit)
                                }
                            } else {
                                val sb = buffer.asShortBuffer()
                                while (sb.remaining() >= ch) {
                                    var sum = 0f
                                    repeat(ch) { sum += sb.get() / 32768f }
                                    resampler.push(sum / ch, ::emit)
                                }
                            }
                            decoder.releaseOutputBuffer(o, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                        }
                    }
                }
            }
            progress(1f)
            if (samples < RATE) throw AiFailure("В записи меньше секунды звука.")
            return Decoded(out, samples, levels.done())
        } catch (e: AiFailure) {
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw AiFailure("Не удалось извлечь звук из файла.")
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    /** Samples [from, to) of the decoded PCM as AAC-LC frames with ADTS headers. */
    suspend fun encodeAac(pcm: File, from: Long, to: Long): ByteArray {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 48_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val out = java.io.ByteArrayOutputStream()
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            RandomAccessFile(pcm, "r").use { file ->
                file.seek(from * 2)
                var left = (to - from) * 2
                var fed = 0L
                var inputDone = false
                val info = MediaCodec.BufferInfo()
                val chunk = ByteArray(8192)
                while (true) {
                    coroutineContext.ensureActive()
                    if (!inputDone) {
                        val i = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (i >= 0) {
                            val buffer = codec.getInputBuffer(i)!!
                            buffer.clear()
                            val n = minOf(left, minOf(buffer.remaining(), chunk.size).toLong() / 2 * 2).toInt()
                            val time = fed / 2 * 1_000_000L / RATE
                            if (n <= 0) {
                                codec.queueInputBuffer(i, 0, 0, time, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                file.readFully(chunk, 0, n)
                                buffer.put(chunk, 0, n)
                                codec.queueInputBuffer(i, 0, n, time, 0)
                                left -= n; fed += n
                            }
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                    if (o >= 0) {
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                            val buffer = codec.getOutputBuffer(o)!!
                            buffer.position(info.offset); buffer.limit(info.offset + info.size)
                            out.write(adts(info.size))
                            val frame = ByteArray(info.size)
                            buffer.get(frame)
                            out.write(frame)
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw AiFailure("Не удалось подготовить звук к отправке.")
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
        return out.toByteArray()
    }

    /** ADTS header for one AAC-LC frame, 16 kHz, mono. */
    internal fun adts(payload: Int): ByteArray {
        val len = payload + 7
        val profile = 2 // AAC LC
        val freq = 8 // 16000 Hz
        val chan = 1
        return byteArrayOf(
            0xFF.toByte(), 0xF1.toByte(),
            (((profile - 1) shl 6) or (freq shl 2) or (chan shr 2)).toByte(),
            (((chan and 3) shl 6) or (len shr 11)).toByte(),
            ((len and 0x7FF) shr 3).toByte(),
            (((len and 7) shl 5) or 0x1F).toByte(),
            0xFC.toByte()
        )
    }

    private fun MediaFormat.getIntOrDefault(key: String, default: Int) = if (containsKey(key)) getInteger(key) else default

    /** Averages input samples over each output period (a box filter is enough for speech). */
    internal class Resampler(var inputRate: Int) {
        private var acc = 0f
        private var count = 0
        private var pos = 0.0
        private var last = 0f
        fun push(v: Float, emit: (Float) -> Unit) {
            val step = inputRate.toDouble() / RATE
            acc += v; count++
            pos += 1.0
            if (pos < step) return
            last = acc / count
            acc = 0f; count = 0
            while (pos >= step) { emit(last); pos -= step }
        }
    }

    /** Loudness (RMS) of every 100 ms. */
    private class LevelMeter {
        private var list = FloatArray(4096)
        private var size = 0
        private var sum = 0.0
        private var n = 0
        fun add(v: Float) {
            sum += v * v; n++
            if (n == FRAME) {
                if (size == list.size) list = list.copyOf(size * 2)
                list[size++] = kotlin.math.sqrt(sum / n).toFloat()
                sum = 0.0; n = 0
            }
        }
        fun done(): FloatArray = list.copyOf(size)
    }
}
