package dev.freedive

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.speech.SpeechRecognizer
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Arabic recognition that ships inside the app: multilingual Whisper through sherpa-onnx.
 *
 * The phone's own recogniser is used when Arabic is installed on it. This is the path that works on a
 * phone where nothing Arabic is installed, which is the state the app has to survive.
 */
internal object BundledVoice {
    private const val ASSET = "arabic-asr"
    private const val FOLDER = "arabic-asr-1"
    private const val RATE = 16_000

    private val lock = Any()
    @Volatile private var recognizer: OfflineRecognizer? = null
    @Volatile private var broken = false

    /** The model travels in the APK, so presence is all a caller needs before listening. */
    fun shipped(context: Context): Boolean = try {
        !broken && !context.assets.list(ASSET).isNullOrEmpty()
    } catch (_: Throwable) {
        false
    }

    fun input(context: Context): VoiceInput? =
        if (shipped(context)) BundledVoiceInput(context.applicationContext) else null

    internal fun decode(context: Context, samples: FloatArray): String {
        val engine = engine(context) ?: return ""
        val stream = engine.createStream()
        return try {
            stream.acceptWaveform(samples, RATE)
            engine.decode(stream)
            engine.getResult(stream).text.orEmpty()
        } finally {
            stream.release()
        }
    }

    private fun engine(context: Context): OfflineRecognizer? = synchronized(lock) {
        recognizer?.let { return it }
        if (broken) return null
        try {
            val dir = extract(context)
            val config = OfflineRecognizerConfig(
                modelConfig = OfflineModelConfig(
                    whisper = OfflineWhisperModelConfig(
                        encoder = File(dir, "encoder.int8.onnx").absolutePath,
                        decoder = File(dir, "decoder.int8.onnx").absolutePath,
                        language = "ar",
                        task = "transcribe",
                        tailPaddings = -1
                    ),
                    tokens = File(dir, "tokens.txt").absolutePath,
                    numThreads = 2,
                    debug = false
                )
            )
            // Absolute file paths: sherpa-onnx refuses to read them when an asset manager is set.
            OfflineRecognizer(null, config).also { recognizer = it }
        } catch (error: Throwable) {
            Log.e("ArabicBench", "recogniser failed", error)
            broken = true
            null
        }
    }

    /** The engine reads real files, so the shipped copy lands in the app's own directory once. */
    private fun extract(context: Context): File {
        val dir = File(context.filesDir, FOLDER)
        if (File(dir, ".ready").isFile) return dir
        dir.mkdirs()
        for (name in context.assets.list(ASSET).orEmpty()) {
            context.assets.open("$ASSET/$name").use { input ->
                File(dir, name).outputStream().use { output -> input.copyTo(output) }
            }
        }
        File(dir, ".ready").writeText("ok")
        return dir
    }
}

/** Records one utterance on its own thread and hands it to the shipped engine. */
internal class BundledVoiceInput(private val context: Context) : VoiceInput {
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

    // The shipped model always handles Arabic, so there is no language to negotiate here.
    override fun checkLocale(languageTag: String?, result: (SpeechSupport) -> Unit) =
        result(SpeechSupport.INSTALLED)

    override fun listen(listener: VoiceInput.Listener, languageTag: String?) {
        stopped.set(false)
        Thread({ capture(listener) }, "bundled-voice").apply { isDaemon = true }.start()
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
        val samples = ShortArrayList(RATE * 16)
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
                samples.add(buffer, read)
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
        val text = try {
            BundledVoice.decode(context, samples.toFloatArray())
        } catch (error: Throwable) {
            Log.e("ArabicBench", "decode failed", error)
            listener.error(SpeechRecognizer.ERROR_CLIENT)
            return
        }
        listener.result(text)
    }
}

/** A growable ShortArray without the boxing an ArrayList<Short> would cost for a full utterance. */
private class ShortArrayList(capacity: Int) {
    private var data = ShortArray(capacity.coerceAtLeast(1024))
    private var size = 0

    fun add(source: ShortArray, count: Int) {
        if (size + count > data.size) data = data.copyOf((data.size * 2).coerceAtLeast(size + count))
        source.copyInto(data, size, 0, count)
        size += count
    }

    fun toFloatArray(): FloatArray = FloatArray(size) { data[it] / 32768f }
}
