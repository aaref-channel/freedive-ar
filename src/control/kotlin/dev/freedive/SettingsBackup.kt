package dev.freedive

import android.content.Context
import org.json.JSONObject

/**
 * One JSON file with the app's own preferences, so a reinstall does not lose them.
 * The model choice and its key are not stored by the app at all, so they are entered again.
 */
internal object SettingsBackup {
    private val stores = listOf(
        "control_options", "freedive.chat", "model_registration", "personal_phrases", "pip_skills"
    )

    fun export(context: Context): String {
        val root = JSONObject()
        root.put("format", FORMAT)
        root.put("package", context.packageName)
        for (name in stores) {
            val values = JSONObject()
            for ((key, value) in context.getSharedPreferences(name, Context.MODE_PRIVATE).all) {
                val entry = JSONObject()
                when (value) {
                    is String -> entry.put("s", value)
                    is Boolean -> entry.put("b", value)
                    is Int -> entry.put("i", value)
                    is Long -> entry.put("l", value)
                    is Float -> entry.put("f", value.toDouble())
                    is Set<*> -> entry.put("t", value.joinToString(SEPARATOR))
                }
                if (entry.length() == 1) values.put(key, entry)
            }
            root.put(name, values)
        }
        return root.toString(2)
    }

    /** Returns how many values were written back. Unknown stores and values are ignored. */
    fun restore(context: Context, text: String): Int {
        val root = try {
            JSONObject(text)
        } catch (_: Exception) {
            return 0
        }
        if (root.optInt("format") != FORMAT) return 0
        var restored = 0
        for (name in stores) {
            val values = root.optJSONObject(name) ?: continue
            val edit = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            for (key in values.keys()) {
                val entry = values.optJSONObject(key) ?: continue
                when {
                    entry.has("s") -> edit.putString(key, entry.optString("s"))
                    entry.has("b") -> edit.putBoolean(key, entry.optBoolean("b"))
                    entry.has("i") -> edit.putInt(key, entry.optInt("i"))
                    entry.has("l") -> edit.putLong(key, entry.optLong("l"))
                    entry.has("f") -> edit.putFloat(key, entry.optDouble("f").toFloat())
                    entry.has("t") -> edit.putStringSet(key, entry.optString("t").split(SEPARATOR).toSet())
                    else -> continue
                }
                restored++
            }
            edit.commit()
        }
        return restored
    }

    private const val FORMAT = 1
    private const val SEPARATOR = "\u0000"
}
