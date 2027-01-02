// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import io.github.cyberowl7.flickwort.Network.Answer
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * What a service needs to know who is asking.
 *
 * @param region where a Microsoft resource is, such as `westeurope`, or empty if it is global
 * @param address of the user's LibreTranslate server
 */
data class Access(val key: String, val region: String = "", val address: String = "")

/** What to send to translate a text. The body is JSON. */
data class TranslationRequest(val address: String, val headers: Map<String, String>, val body: String)

/**
 * The services that can translate over the network, each with a key of the user.
 *
 * @param title what it calls itself
 * @param page where to get a key
 */
enum class OnlineService(val title: String, val page: String) {
    /** See https://developers.deepl.com/api-reference/translate. */
    DEEPL("DeepL", "https://www.deepl.com/your-account/keys") {
        /** Keys of the free API belong to another server, but the ending that tells them apart may change. */
        override fun requests(access: Access, text: String, from: String?, to: String): List<TranslationRequest> {
            val body = JSONObject().put("text", JSONArray(listOf(text))).put("target_lang", into(to))
            if (from != null) body.put("source_lang", from.uppercase())
            val hosts = listOf("api", "api-free").let { if (access.key.endsWith(":fx")) it.reversed() else it }
            return hosts.map { host ->
                TranslationRequest("https://$host.deepl.com/v2/translate", mapOf("Authorization" to "DeepL-Auth-Key ${access.key}"), body.toString())
            }
        }

        private fun into(code: String) = when (code) {
            "en" -> "EN-US"
            "pt" -> "PT-BR"
            "zh" -> "ZH-HANS"
            else -> code.uppercase()
        }

        override fun read(answer: String): Pair<String, String?> {
            val found = JSONObject(answer).getJSONArray("translations").getJSONObject(0)
            return found.getString("text") to found.optString("detected_source_language")
        }
    },

    /** See https://learn.microsoft.com/azure/ai-services/translator/text-translation/reference/v3/translate. */
    MICROSOFT("Microsoft Translator", "https://portal.azure.com/#create/Microsoft.CognitiveServicesTextTranslation") {
        override fun requests(access: Access, text: String, from: String?, to: String): List<TranslationRequest> {
            val name = { code: String -> if (code == "zh") "zh-Hans" else code }
            val source = from?.let { "&from=${name(it)}" }.orEmpty()
            val address = "https://api.cognitive.microsofttranslator.com/translate?api-version=3.0&to=${name(to)}$source"
            val headers = mutableMapOf("Ocp-Apim-Subscription-Key" to access.key)
            if (access.region.isNotEmpty()) headers["Ocp-Apim-Subscription-Region"] = access.region
            return listOf(TranslationRequest(address, headers, JSONArray().put(JSONObject().put("Text", text)).toString()))
        }

        override fun read(answer: String): Pair<String, String?> {
            val found = JSONArray(answer).getJSONObject(0)
            return found.getJSONArray("translations").getJSONObject(0).getString("text") to found.optJSONObject("detectedLanguage")?.optString("language")
        }
    },

    /** See https://cloud.google.com/translate/docs/reference/rest/v2/translate. */
    GOOGLE("Google Cloud Translation", "https://console.cloud.google.com/apis/library/translate.googleapis.com") {
        override fun requests(access: Access, text: String, from: String?, to: String): List<TranslationRequest> {
            val name = { code: String -> if (code == "nb") "no" else if (code == "zh") "zh-CN" else code }
            val body = JSONObject().put("q", JSONArray(listOf(text))).put("target", name(to)).put("format", "text")
            if (from != null) body.put("source", name(from))
            val headers = mapOf("X-goog-api-key" to access.key)
            return listOf(TranslationRequest("https://translation.googleapis.com/language/translate/v2", headers, body.toString()))
        }

        override fun read(answer: String): Pair<String, String?> {
            val found = JSONObject(answer).getJSONObject("data").getJSONArray("translations").getJSONObject(0)
            return found.getString("translatedText") to found.optString("detectedSourceLanguage")
        }
    },

    /** See https://docs.libretranslate.com. */
    LIBRE_TRANSLATE("LibreTranslate", "https://docs.libretranslate.com") {
        override fun requests(access: Access, text: String, from: String?, to: String): List<TranslationRequest> {
            val body = JSONObject().put("q", text).put("source", from ?: "auto").put("target", to).put("format", "text")
            if (access.key.isNotEmpty()) body.put("api_key", access.key) // many servers don't need one
            return listOf(TranslationRequest("${access.address}/translate", emptyMap(), body.toString()))
        }

        override fun read(answer: String): Pair<String, String?> {
            val found = JSONObject(answer)
            return found.getString("translatedText") to found.optJSONObject("detectedLanguage")?.optString("language")
        }
    };

    /** What to send. If the first one is refused, the next one can still work. */
    abstract fun requests(access: Access, text: String, from: String?, to: String): List<TranslationRequest>

    /** The translation in the [answer], and what the service calls the language that the text was in, if it says so. */
    protected abstract fun read(answer: String): Pair<String, String?>

    /** @param from what the user has said */
    fun translationIn(answer: String, from: String?): Translation {
        val (text, found) = read(answer)
        return Translation(text, from ?: found?.ifEmpty { null }?.let(::plainCode).orEmpty())
    }

    /** What it can translate into. LibreTranslate has no Afrikaans. */
    val languages get() = if (this == LIBRE_TRANSLATE) LANGUAGES else listOf("af") + LANGUAGES

    /** Whether there is enough in [access] to try it. */
    fun accepts(access: Access) = if (this == LIBRE_TRANSLATE) access.address.isNotEmpty() else access.key.isNotEmpty()

    companion object {
        /** What all of them can translate into. */
        val LANGUAGES = listOf(
            "ar", "bg", "cs", "da", "de", "el", "en", "es", "et", "fi", "fr", "hu", "id", "it", "ja", "ko", "lt", "lv", "nb", "nl", "pl", "pt",
            "ro", "ru", "sk", "sl", "sv", "tr", "uk", "zh",
        )

        /** Services add regions and scripts to the codes of some languages, or have older ones. */
        private fun plainCode(code: String) = when (val plain = code.lowercase().substringBefore('-')) {
            "no" -> "nb"
            "iw" -> "he"
            else -> plain
        }

        /** Reads what the user has typed as the address of their server. Returns null if it can't be one. */
        fun addressOf(typed: String): String? {
            val address = typed.trim().let { if ("://" in it) it else "https://$it" }.trimEnd('/').removeSuffix("/translate")
            return address.takeIf { Regex("https://[^\\s/?#@]+(/[^\\s?#]*)?", RegexOption.IGNORE_CASE).matches(it) }
        }

        /** Why a request did not work. */
        fun problemIn(answer: Answer): TranslationProblem {
            val isKeyWrong = listOf("API_KEY_INVALID", "API key").any { answer.text.contains(it, ignoreCase = true) }
            // Microsoft and Google say this with the same number as for a wrong key
            val isUsedUp = listOf("403001", "LimitExceeded", "quota").any { answer.text.contains(it, ignoreCase = true) }
            return when {
                answer.code == TOO_MANY_REQUESTS || answer.code == USED_UP -> TranslationProblem.LIMIT
                answer.code == FORBIDDEN && isUsedUp -> TranslationProblem.LIMIT
                answer.code == UNAUTHORIZED || answer.code == FORBIDDEN || answer.code == BAD_REQUEST && isKeyWrong -> TranslationProblem.KEY
                answer.code == TOO_LARGE -> TranslationProblem.TOO_LONG
                else -> TranslationProblem.OTHER
            }
        }

        private const val BAD_REQUEST = 400
        private const val UNAUTHORIZED = 401
        private const val FORBIDDEN = 403
        private const val TOO_LARGE = 413
        private const val TOO_MANY_REQUESTS = 429

        /** Only DeepL has this one. */
        private const val USED_UP = 456
    }
}

/** Translates with a [service] that the user has [access] to. This sends it the text. */
class OnlineTranslator(
    private val service: OnlineService,
    private val access: Access,
    private val post: (TranslationRequest) -> Answer = { Network.post(it.address, it.headers, it.body) },
) : TranslationService {
    override val title get() = service.title
    override val languages get() = service.languages

    override fun translate(text: String, from: String?, to: String, cancelled: AtomicBoolean): Translation? {
        // keys only have plain characters, so this one was not copied well, and no other can be sent
        if (access.key.any { it !in ' '..'~' }) throw TranslationException(TranslationProblem.KEY)
        try {
            val answers = service.requests(access, text, from, to).asSequence().map(post)
            var answer: Answer? = null
            for (next in answers) {
                if (cancelled.get()) return null
                // what the first one says about the key counts, unless another one takes it
                if (answer == null || OnlineService.problemIn(next) != TranslationProblem.KEY) answer = next
                if (OnlineService.problemIn(next) != TranslationProblem.KEY) break
            }
            if (answer == null || answer.code != OK) throw TranslationException(OnlineService.problemIn(answer ?: return null))
            return service.translationIn(answer.text, from)
        } catch (error: IOException) {
            throw TranslationException(TranslationProblem.CONNECTION, error)
        } catch (error: JSONException) {
            throw TranslationException(TranslationProblem.OTHER, error)
        }
    }

    private companion object {
        const val OK = 200
    }
}

/**
 * The user's keys for the services. They are stored where only Flickwort can read them, never in backups, and only sent to
 * the service that they are for.
 */
class TranslationKeys private constructor(context: Context) {
    private val stored = StoredText(context, "translation_keys.txt")
    private var all: Map<OnlineService, Access>? = null

    /** Null if there is none, or if the phone was not unlocked since it started. */
    @Synchronized
    operator fun get(service: OnlineService): Access? = load()?.get(service)

    /** Stores [access], or forgets it if that is null. */
    @Synchronized
    fun set(service: OnlineService, access: Access?) {
        val old = load() ?: return
        val new = if (access == null) old - service else old + (service to access)
        all = new
        stored.write(write(new))
    }

    private fun load(): Map<OnlineService, Access>? = all ?: stored.read()?.let(::read).also { all = it }

    companion object {
        fun write(keys: Map<OnlineService, Access>): String {
            val json = JSONObject()
            for ((service, access) in keys) {
                json.put(service.name, JSONObject().put("key", access.key).put("region", access.region).put("address", access.address))
            }
            return json.toString()
        }

        fun read(text: String): Map<OnlineService, Access> = try {
            val json = JSONObject(text.ifEmpty { "{}" })
            OnlineService.entries.filter { json.has(it.name) }.associateWith { service ->
                json.getJSONObject(service.name).let { Access(it.getString("key"), it.getString("region"), it.getString("address")) }
            }
        } catch (error: JSONException) {
            Log.e("Flickwort", "the keys are unreadable", error)
            emptyMap()
        }

        @SuppressLint("StaticFieldLeak") // it is the application's context
        private var keys: TranslationKeys? = null

        @Synchronized
        fun of(context: Context) = keys ?: TranslationKeys(context.applicationContext).also { keys = it }
    }
}
