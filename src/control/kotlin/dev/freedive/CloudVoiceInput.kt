package dev.freedive

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.speech.SpeechRecognizer
import android.util.Log
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Records one utterance and transcribes it with the model provider the user configured.
 *
 * This is the path that understands Egyptian speech. When it cannot run (no key, no network, a quota
 * error) the utterance goes to the shipped Whisper model instead, so the user still gets text and the
 * app can say plainly that it is in the degraded mode.
 */
internal class CloudVoiceInput(private val context: Context) : VoiceInput {
    private companion object {
        const val RATE = 16_000
        const val FRAME_MS = 20
        const val SPEECH_LEVEL = 700.0
        const val SILENCE_MS = 900L
        const val LEAD_MS = 6_000L
        const val LIMIT_MS = 15_000L
    }

    private val stopped = AtomicBoolean(false)
    @Volatile private var recorder: AudioRecord? = null

    override fun checkLocale(languageTag: String?, result: (SpeechSupport) -> Unit) =
        result(SpeechSupport.INSTALLED)

    override fun listen(listener: VoiceInput.Listener, languageTag: String?) {
        stopped.set(false)
        Thread({ capture(listener) }, "cloud-voice").apply { isDaemon = true }.start()
    }

    override fun cancel() {
        stopped.set(true)
        release()
    }

    override fun destroy() = cancel()

    private fun release() {
        val open = recorder ?: return
        recorder = null
        try {
            open.stop()
        } catch (_: RuntimeException) {
        }
        try {
            open.release()
        } catch (_: RuntimeException) {
        }
    }

    private fun capture(listener: VoiceInput.Listener) {
        val frame = RATE * FRAME_MS / 1000
        val minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val open = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                minimum.coerceAtLeast(frame * 2 * 8)
            )
        } catch (_: RuntimeException) {
            listener.error(SpeechRecognizer.ERROR_CLIENT)
            return
        }
        if (open.state != AudioRecord.STATE_INITIALIZED) {
            open.release()
            listener.error(SpeechRecognizer.ERROR_CLIENT)
            return
        }
        recorder = open
        val pcm = ShortSink(RATE * 16)
        val buffer = ShortArray(frame)
        var speech = false
        var silence = 0L
        var elapsed = 0L
        try {
            open.startRecording()
            listener.ready()
            while (!stopped.get() && elapsed < LIMIT_MS) {
                val read = open.read(buffer, 0, buffer.size)
                if (read <= 0) break
                var energy = 0.0
                for (i in 0 until read) energy += buffer[i].toDouble() * buffer[i].toDouble()
                val level = sqrt(energy / read)
                pcm.add(buffer, read)
                elapsed += FRAME_MS
                listener.level((20.0 * log10((level / 32767.0).coerceAtLeast(1e-7))).toFloat())
                if (level >= SPEECH_LEVEL) {
                    if (!speech) {
                        speech = true
                        listener.speechStarted()
                    }
                    silence = 0L
                } else if (speech) {
                    silence += FRAME_MS
                    if (silence >= SILENCE_MS) break
                } else if (elapsed >= LEAD_MS) {
                    break
                }
            }
        } catch (_: RuntimeException) {
            release()
            listener.error(SpeechRecognizer.ERROR_CLIENT)
            return
        } finally {
            release()
        }
        if (stopped.get()) return
        if (!speech) {
            listener.error(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
            return
        }
        listener.processing()
        val samples = pcm.toFloatArray()
        val heard = cloud(samples) ?: shipped(samples)
        if (heard == null) {
            listener.error(SpeechRecognizer.ERROR_NETWORK)
            return
        }
        listener.result(heard)
    }

    /** The provider's transcript, or null when this path cannot answer. */
    private fun cloud(samples: FloatArray): String? {
        val session = ModelSession.current ?: return null
        if (!GeminiTranscribe.available(session.config)) return null
        val wav = wav(samples) ?: return null
        return try {
            val call = session.transcribeRequest(wav)
            call.execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    Log.w("ArabicBench", "transcribe http ${response.code}")
                    return null
                }
                GeminiTranscribe.text(body)?.also { Log.i("ArabicBench", "cloud heard \"$it\"") }
            }
        } catch (error: Throwable) {
            Log.w("ArabicBench", "transcribe failed", error)
            null
        }
    }

    private fun shipped(samples: FloatArray): String? = try {
        BundledVoice.decode(context, samples).takeIf { it.isNotBlank() }
    } catch (_: Throwable) {
        null
    }

    /** A 16 kHz mono PCM16 wav, which every provider accepts as audio input. */
    private fun wav(samples: FloatArray): ByteArray? {
        if (samples.isEmpty()) return null
        val data = ByteArray(samples.size * 2)
        for (index in samples.indices) {
            val value = (samples[index].coerceIn(-1f, 1f) * 32767).toInt()
            data[index * 2] = (value and 0xff).toByte()
            data[index * 2 + 1] = ((value shr 8) and 0xff).toByte()
        }
        val out = ByteArrayOutputStream(44 + data.size)
        fun ascii(text: String) = out.write(text.toByteArray(Charsets.US_ASCII))
        fun le32(value: Int) {
            out.write(value and 0xff)
            out.write((value shr 8) and 0xff)
            out.write((value shr 16) and 0xff)
            out.write((value shr 24) and 0xff)
        }
        fun le16(value: Int) {
            out.write(value and 0xff)
            out.write((value shr 8) and 0xff)
        }
        ascii("RIFF"); le32(36 + data.size); ascii("WAVE")
        ascii("fmt "); le32(16); le16(1); le16(1); le32(RATE)
        le32(RATE * 2); le16(2); le16(16)
        ascii("data"); le32(data.size); out.write(data)
        return out.toByteArray()
    }
}

/** A growable ShortArray without the boxing an ArrayList<Short> would cost for a full utterance. */
private class ShortSink(capacity: Int) {
    private var data = ShortArray(capacity.coerceAtLeast(1024))
    private var size = 0

    fun add(source: ShortArray, count: Int) {
        if (size + count > data.size) data = data.copyOf((data.size * 2).coerceAtLeast(size + count))
        source.copyInto(data, size, 0, count)
        size += count
    }

    fun toFloatArray(): FloatArray = FloatArray(size) { data[it] / 32768f }
}
