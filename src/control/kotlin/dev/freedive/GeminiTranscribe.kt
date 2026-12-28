package dev.freedive

import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Speech to text through the key the user already typed into the app.
 *
 * The phone's own engine is used first; this answers when the phone has no Arabic, and the shipped
 * Whisper model is the last resort because it mishears Egyptian speech. Nothing is hard-coded here:
 * the key and the provider come from the session the user configured.
 */
internal object GeminiTranscribe {
    const val MODEL = "gemini-transcribe-1"
    private const val HOST = "generativelanguage.googleapis.com"
    private const val ROOT = "https://$HOST/v1beta/models/$MODEL:generateContent"
    private const val PROMPT =
        "Transcribe the Arabic speech in this audio exactly as spoken, including Egyptian dialect. " +
            "Return only the transcript, no commentary, no translation."
    private const val LIMIT = 8 * 1024 * 1024

    fun available(config: PlannerConfig?) = config != null &&
        config.provider == ModelProvider.GEMINI && config.token.isNotBlank() && config.isValid

    fun request(config: PlannerConfig, wav: ByteArray): Request {
        require(config.provider == ModelProvider.GEMINI && config.token.isNotBlank())
        require(wav.size in 1..LIMIT)
        val parts = JSONArray()
            .put(JSONObject().put("text", PROMPT))
            .put(
                JSONObject().put(
                    "inline_data",
                    JSONObject().put("mime_type", "audio/wav")
                        .put("data", Base64.encodeToString(wav, Base64.NO_WRAP))
                )
            )
        val body = JSONObject().put(
            "contents",
            JSONArray().put(JSONObject().put("role", "user").put("parts", parts))
        )
        return Request.Builder().url(ROOT).header("x-goog-api-key", config.token)
            .post(body.toString().toRequestBody("application/json".toMediaType()).oneShot()).build()
    }

    /** The transcript, or null when the reply carries none. */
    fun text(body: String): String? {
        if (body.length !in 1..512 * 1024) return null
        val json = try {
            JSONObject(body)
        } catch (_: Exception) {
            return null
        }
        if (!json.isNull("error")) return null
        val candidates = json.optJSONArray("candidates") ?: return null
        val content = candidates.optJSONObject(0)?.optJSONObject("content") ?: return null
        val parts = content.optJSONArray("parts") ?: return null
        val text = buildString {
            for (index in 0 until parts.length()) {
                parts.optJSONObject(index)?.optString("text")?.let(::append)
            }
        }
        return text.trim().takeIf { it.isNotEmpty() }
    }
}
