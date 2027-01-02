// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import io.github.cyberowl7.flickwort.Network.Answer
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import org.json.JSONArray
import org.json.JSONObject

/** The answers are written down from the documentation of each service. */
class OnlineTranslatorTest {
    private val sent = ArrayList<TranslationRequest>()

    private fun translate(service: OnlineService, access: Access, vararg answers: Answer, from: String? = null, to: String = "de"): Translation? {
        val left = answers.toMutableList()
        val translator = OnlineTranslator(service, access) { request ->
            sent += request
            left.removeAt(0)
        }
        return translator.translate("Hello \"you\"", from, to, AtomicBoolean())
    }

    private fun problem(service: OnlineService, vararg answers: Answer) =
        assertFailsWith<TranslationException> { translate(service, Access("key"), *answers) }.problem

    @Test
    fun `asks DeepL`() {
        val answer = Answer(200, """{"translations":[{"detected_source_language":"EN","text":"Hallo „du“"}]}""")
        assertEquals(Translation("Hallo „du“", "en"), translate(OnlineService.DEEPL, Access("abc:fx"), answer))
        val request = sent.single()
        assertEquals("https://api-free.deepl.com/v2/translate", request.address)
        assertEquals(mapOf("Authorization" to "DeepL-Auth-Key abc:fx"), request.headers)
        val body = JSONObject(request.body)
        assertEquals("Hello \"you\"", body.getJSONArray("text").getString(0))
        assertEquals("DE", body.getString("target_lang"))
        assertEquals(false, body.has("source_lang"))
    }

    @Test
    fun `tries DeepL's other server if the first one refuses the key`() {
        val answer = Answer(200, """{"translations":[{"detected_source_language":"NB","text":"Hi"}]}""")
        assertEquals(Translation("Hi", "nb"), translate(OnlineService.DEEPL, Access("abc"), Answer(403, ""), answer, to = "en"))
        assertEquals(listOf("api.deepl.com", "api-free.deepl.com"), sent.map { it.address.split('/')[2] })
        assertEquals("EN-US", JSONObject(sent[0].body).getString("target_lang"))
    }

    @Test
    fun `asks Microsoft`() {
        val answer = Answer(200, """[{"detectedLanguage":{"language":"zh-Hans","score":1.0},"translations":[{"text":"Hallo","to":"de"}]}]""")
        assertEquals(Translation("Hallo", "zh"), translate(OnlineService.MICROSOFT, Access("abc", "westeurope"), answer))
        val request = sent.single()
        assertEquals("https://api.cognitive.microsofttranslator.com/translate?api-version=3.0&to=de", request.address)
        assertEquals(mapOf("Ocp-Apim-Subscription-Key" to "abc", "Ocp-Apim-Subscription-Region" to "westeurope"), request.headers)
        assertEquals("Hello \"you\"", JSONArray(request.body).getJSONObject(0).getString("Text"))
    }

    @Test
    fun `asks Google`() {
        val answer = Answer(200, """{"data":{"translations":[{"translatedText":"Hallo"}]}}""")
        // it says nothing about the language if it was told
        assertEquals(Translation("Hallo", "nb"), translate(OnlineService.GOOGLE, Access("abc"), answer, from = "nb"))
        val request = sent.single()
        assertEquals(mapOf("X-goog-api-key" to "abc"), request.headers)
        val body = JSONObject(request.body)
        assertEquals(listOf("no", "de", "text"), listOf("source", "target", "format").map(body::getString))
    }

    @Test
    fun `asks a LibreTranslate server`() {
        val answer = Answer(200, """{"detectedLanguage":{"confidence":90,"language":"en"},"translatedText":"Hallo"}""")
        assertEquals(Translation("Hallo", "en"), translate(OnlineService.LIBRE_TRANSLATE, Access("", address = "https://example.org/lt"), answer))
        val request = sent.single()
        assertEquals("https://example.org/lt/translate", request.address)
        val body = JSONObject(request.body)
        assertEquals("auto", body.getString("source"))
        assertEquals(false, body.has("api_key"))
    }

    @Test
    fun `says what is wrong`() {
        assertEquals(TranslationProblem.KEY, problem(OnlineService.DEEPL, Answer(403, ""), Answer(403, "")))
        assertEquals(TranslationProblem.LIMIT, problem(OnlineService.DEEPL, Answer(456, "")))
        assertEquals(TranslationProblem.KEY, problem(OnlineService.MICROSOFT, Answer(401, """{"error":{"code":401000}}""")))
        assertEquals(TranslationProblem.LIMIT, problem(OnlineService.MICROSOFT, Answer(403, """{"error":{"code":403001}}""")))
        assertEquals(TranslationProblem.KEY, problem(OnlineService.GOOGLE, Answer(400, """{"error":{"details":[{"reason":"API_KEY_INVALID"}]}}""")))
        assertEquals(TranslationProblem.LIMIT, problem(OnlineService.GOOGLE, Answer(403, """{"error":{"errors":[{"reason":"userRateLimitExceeded"}]}}""")))
        assertEquals(TranslationProblem.KEY, problem(OnlineService.LIBRE_TRANSLATE, Answer(403, """{"error":"Invalid API key"}""")))
        assertEquals(TranslationProblem.OTHER, problem(OnlineService.LIBRE_TRANSLATE, Answer(500, "")))
        assertEquals(TranslationProblem.OTHER, problem(OnlineService.LIBRE_TRANSLATE, Answer(200, "<html>")))
        val offline = OnlineTranslator(OnlineService.GOOGLE, Access("key")) { throw IOException() }
        val error = assertFailsWith<TranslationException> { offline.translate("Hello", null, "de", AtomicBoolean()) }
        assertEquals(TranslationProblem.CONNECTION, error.problem)
    }

    @Test
    fun `never sends a key that can't be one`() {
        for (key in listOf("k\u00e9y", "key\u200b", "key\nHost: example.org")) {
            val error = assertFailsWith<TranslationException> { translate(OnlineService.DEEPL, Access(key)) }
            assertEquals(TranslationProblem.KEY, error.problem)
        }
        assertEquals(emptyList(), sent)
    }

    @Test
    fun `only takes addresses with encryption`() {
        assertEquals("https://example.org", OnlineService.addressOf(" example.org/ "))
        assertEquals("https://example.org:5000/a", OnlineService.addressOf("https://example.org:5000/a/translate"))
        for (wrong in listOf("", "http://example.org", "https://", "https://me:secret@example.org", "example.org?a=b", "two words")) {
            assertNull(OnlineService.addressOf(wrong), wrong)
        }
    }

    @Test
    fun `stores keys`() {
        val keys = mapOf(OnlineService.MICROSOFT to Access("a\"b", "westeurope"), OnlineService.LIBRE_TRANSLATE to Access("", address = "https://example.org"))
        assertEquals(keys, TranslationKeys.read(TranslationKeys.write(keys)))
        assertEquals(emptyMap(), TranslationKeys.read(""))
    }
}
