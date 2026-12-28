package dev.freedive

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Speaks an answer aloud. One seam, so another voice can replace the platform engine later. */
internal interface AnswerSpeech {
    /** Hands the words to the voice. Stays silent when the phone has no Arabic voice. */
    fun speak(text: String)
    fun stop()
    fun close()
}

internal object SilentAnswerSpeech : AnswerSpeech {
    override fun speak(text: String) = Unit
    override fun stop() = Unit
    override fun close() = Unit
}

/**
 * The platform voice in Egyptian Arabic. The answer card is shown either way: this only adds sound,
 * and nothing is spoken unless the engine reports an Arabic voice on this phone.
 */
internal class AndroidAnswerSpeech(context: Context) : AnswerSpeech {
    private companion object {
        val EGYPTIAN: Locale = Locale("ar", "EG")
        const val UTTERANCE = "pip-answer"
    }

    private val app = context.applicationContext
    private var engine: TextToSpeech? = null
    private var initialized = false
    private var arabic = false
    private var closed = false
    private var waiting: String? = null

    fun start() {
        if (engine != null || closed) return
        engine = TextToSpeech(app) { status -> ready(status) }
    }

    private fun ready(status: Int) {
        initialized = true
        val voice = engine ?: return
        if (status != TextToSpeech.SUCCESS) return
        val language = voice.setLanguage(EGYPTIAN)
        arabic = language != TextToSpeech.LANG_MISSING_DATA && language != TextToSpeech.LANG_NOT_SUPPORTED
        if (!arabic) return
        voice.setSpeechRate(1f)
        val words = waiting ?: return
        waiting = null
        say(words)
    }

    override fun speak(text: String) {
        val words = text.trim()
        if (words.isEmpty() || closed) return
        if (engine == null) {
            waiting = words
            start()
            return
        }
        // The first answer can arrive while the engine is still starting.
        if (!initialized) {
            waiting = words
            return
        }
        if (arabic) say(words)
    }

    private fun say(words: String) {
        val voice = engine ?: return
        if (!arabic) return
        voice.speak(words, TextToSpeech.QUEUE_FLUSH, null as Bundle?, UTTERANCE)
    }

    override fun stop() {
        engine?.stop()
    }

    override fun close() {
        closed = true
        waiting = null
        engine?.stop()
        engine?.shutdown()
        engine = null
    }
}
