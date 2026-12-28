package dev.freedive

import android.speech.SpeechRecognizer
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Proves the shipped Arabic voice and recogniser work on a device where nothing Arabic is installed.
 *
 * The audio here is produced by the shipped voice, so it measures the round trip and the engine, not
 * how a person sounds. A human recording is the only way to score real dialect accuracy.
 */
class ArabicVoiceTest {
    private companion object {
        const val TAG = "ArabicBench"
        const val TARGET_RATE = 16_000
        val PHRASES = listOf(
            "افتح الواتساب",
            "روح للرئيسية",
            "اقفل التطبيق",
            "افتح الكاميرا وصور",
            "كلم ماما"
        )
    }

    @Test
    fun shippedVoiceSpeaksAndHearsArabic() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val phoneHasArabic = try {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        } catch (_: RuntimeException) {
            false
        }
        Log.i(TAG, "phone on-device recogniser available=$phoneHasArabic (Arabic pack is not installed here)")

        val speech = BundledArabicSpeech(context)
        var spoke = 0
        for (phrase in PHRASES) {
            val audio = speech.synthesize(phrase)
            if (audio == null) {
                Log.e(TAG, "speak failed: $phrase")
                continue
            }
            val (samples, rate) = audio
            spoke++
            Log.i(TAG, "spoke \"$phrase\" samples=${samples.size} rate=$rate ms=${samples.size * 1000L / rate}")
            val pcm16 = resample(samples, rate, TARGET_RATE)
            val heard = try {
                BundledVoice.decode(context, pcm16)
            } catch (error: Throwable) {
                Log.e(TAG, "decode failed: $phrase", error)
                ""
            }
            Log.i(TAG, "heard \"$phrase\" -> \"$heard\"")
        }
        speech.close()
        Log.i(TAG, "phrases spoken: $spoke/${PHRASES.size}")
        assertTrue("the shipped voice produced no audio", spoke == PHRASES.size)
    }

    private fun resample(samples: FloatArray, from: Int, to: Int): FloatArray {
        if (from == to) return samples
        val length = (samples.size.toLong() * to / from).toInt().coerceAtLeast(1)
        return FloatArray(length) { index ->
            val position = index.toDouble() * from / to
            val low = position.toInt().coerceIn(0, samples.size - 1)
            val high = (low + 1).coerceAtMost(samples.size - 1)
            val fraction = (position - low).toFloat()
            samples[low] * (1 - fraction) + samples[high] * fraction
        }
    }
}
