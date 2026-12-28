package dev.freedive

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File
import java.util.concurrent.Executors

/**
 * An Arabic voice that travels inside the app (Piper, through sherpa-onnx).
 *
 * The platform voice is only used when this one cannot start, because the phone's own engine may have
 * no Arabic data at all. Everything here runs on one worker thread; nothing blocks the UI.
 */
internal class BundledArabicSpeech(context: Context) : AnswerSpeech {
    private companion object {
        const val ASSET = "arabic-voice"
        const val FOLDER = "arabic-voice-1"
        const val LIMIT = 400
    }

    private val app = context.applicationContext
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "bundled-speech").apply { isDaemon = true }
    }
    private val lock = Any()
    @Volatile private var engine: OfflineTts? = null
    @Volatile private var broken = false
    @Volatile private var closed = false
    private var track: AudioTrack? = null

    /** True when the shipped voice could not start; the caller can fall back to the platform one. */
    internal val failed get() = broken

    fun start() {
        worker.execute { engine() }
    }

    override fun speak(text: String) {
        val words = text.trim().take(LIMIT)
        if (words.isEmpty() || closed) return
        worker.execute { say(words) }
    }

    override fun stop() {
        worker.execute {
            val playing = track
            track = null
            try {
                playing?.pause()
                playing?.flush()
                playing?.release()
            } catch (_: RuntimeException) {
            }
        }
    }

    override fun close() {
        closed = true
        worker.execute {
            stopNow()
            engine?.release()
            engine = null
        }
        worker.shutdown()
    }

    private fun stopNow() {
        val playing = track
        track = null
        try {
            playing?.stop()
            playing?.release()
        } catch (_: RuntimeException) {
        }
    }

    /** The raw samples for a phrase, so a device test can check the voice without a speaker. */
    internal fun synthesize(text: String): Pair<FloatArray, Int>? {
        val voice = engine() ?: return null
        val audio = try {
            voice.generate(text.trim().take(LIMIT), 0, 1.0f)
        } catch (error: Throwable) {
            Log.e("ArabicBench", "generate failed", error)
            return null
        }
        if (audio.samples.isEmpty()) return null
        return audio.samples to (audio.sampleRate.takeIf { it > 0 } ?: voice.sampleRate())
    }

    private fun say(words: String) {
        if (closed) return
        val voice = engine() ?: return
        val audio = try {
            voice.generate(words, 0, 1.0f)
        } catch (_: Throwable) {
            return
        }
        val samples = audio.samples
        if (samples.isEmpty()) return
        stopNow()
        val rate = audio.sampleRate.takeIf { it > 0 } ?: voice.sampleRate()
        val minimum = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val size = (samples.size * 4).coerceAtLeast(minimum.coerceAtLeast(4096))
        val player = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(size)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: RuntimeException) {
            return
        }
        if (player.state != AudioTrack.STATE_INITIALIZED) {
            player.release()
            return
        }
        track = player
        try {
            player.play()
            var written = 0
            while (written < samples.size && !closed) {
                val count = player.write(samples, written, samples.size - written, AudioTrack.WRITE_BLOCKING)
                if (count <= 0) break
                written += count
            }
            player.stop()
        } catch (_: RuntimeException) {
        } finally {
            if (track === player) track = null
            try {
                player.release()
            } catch (_: RuntimeException) {
            }
        }
    }

    private fun engine(): OfflineTts? = synchronized(lock) {
        engine?.let { return it }
        if (broken) return null
        try {
            val dir = extract()
            val config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(
                        model = File(dir, "voice.onnx").absolutePath,
                        tokens = File(dir, "tokens.txt").absolutePath,
                        dataDir = File(dir, "espeak-ng-data").absolutePath
                    ),
                    numThreads = 2
                ),
                maxNumSentences = 1
            )
            // Absolute file paths: sherpa-onnx refuses to read them when an asset manager is set.
            OfflineTts(null, config).also { engine = it }
        } catch (error: Throwable) {
            Log.e("ArabicBench", "voice engine failed", error)
            broken = true
            null
        }
    }

    /** The engine reads real files, so the shipped copy lands in the app's own directory once. */
    private fun extract(): File {
        val dir = File(app.filesDir, FOLDER)
        if (File(dir, ".ready").isFile) return dir
        dir.mkdirs()
        copy(ASSET, dir)
        File(dir, ".ready").writeText("ok")
        return dir
    }

    private fun copy(asset: String, target: File) {
        val names = app.assets.list(asset).orEmpty()
        if (names.isEmpty()) {
            app.assets.open(asset).use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            return
        }
        target.mkdirs()
        for (name in names) copy("$asset/$name", File(target, name))
    }
}
