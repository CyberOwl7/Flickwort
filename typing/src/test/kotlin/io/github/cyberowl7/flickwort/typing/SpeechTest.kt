// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpeechTest {
    /** Corrects "teh", and remembers what it was asked. */
    private class English : SuggestionEngine {
        val contexts = mutableListOf<String>()
        val judged = mutableListOf<List<String>>()

        override fun setKeyboard(keys: List<Key>, keyWidth: Float, keyHeight: Float) = Unit

        override fun suggest(touches: List<Touch>, before: String, limit: Int): Suggestions {
            contexts += before
            val isTypo = touches.joinToString("") { it.typed.toString() } == "teh"
            return if (isTypo) Suggestions(listOf("the"), "the") else Suggestions(listOf("the", "hello"))
        }

        override fun revise(words: List<FinishedWord>, before: String, ends: Boolean): List<String?> {
            judged += words.map { it.shown }
            return words.map { null }
        }

        override fun glide(path: List<PathPoint>, capitals: Capitals, before: String, limit: Int) = listOf("friend", "fried")
        override fun next(before: String, capitals: Capitals, limit: Int) = listOf("my", "me", "you")
        override fun knows(word: String) = false
    }

    private val english = English()
    private val field = OwnField()
    private val learned = mutableListOf<String>()

    private fun session(speech: Speech, mends: Boolean = false) = TypingSession(
        field, SpeakingEngine(english, speech), suggests = true, corrects = { true }, mends = { mends }, offersNext = { true },
        learner = object : Learner {
            override fun learn(word: String) = learned.plusAssign(word)
            override fun notice(word: String) = learned.plusAssign(word)
            override fun study(text: String, words: List<String>) = learned.plusAssign(words)
        },
    )

    private fun TypingSession.write(text: String) = text.forEach {
        when (it) {
            ' ' -> space(0)
            '\n' -> newLine()
            else -> type(Touch(0f, 0f, 0, it))
        }
    }

    @Test fun `every word is said another way`() {
        session(Speech.PIRATE).write("Hello my friend, I'm looking for teh treasure ")
        assertEquals("Ahoy me matey, I be lookin' fer th' treasure ", field.text)
        // the engine still reads English
        assertEquals("Hello my friend, I be looking for the ", english.contexts.last())
        assertEquals(listOf("looking", "for", "the", "treasure"), english.judged.last().takeLast(4))
    }

    @Test fun `UwU speech changes the letters`() {
        session(Speech.UWU).write("I really love you, this is NOT normal ")
        assertEquals("I weawwy wuv yuw, dis iz NYOT nyowmaw ", field.text)
    }

    @Test fun `backspace brings back what was typed and it stays`() {
        val session = session(Speech.PIRATE)
        session.write("are you ")
        assertEquals("be ye ", field.text)
        session.backspace()
        session.write("there ")
        assertEquals("be you thar ", field.text)
    }

    @Test fun `nothing is learned from it`() {
        val session = session(Speech.UWU)
        session.write("you qwertz ")
        session.backspace()
        session.write(" hello ")
        session.switchTo(english, null)
        session.leave()
        assertEquals(emptyList(), learned)
    }

    @Test fun `glided words can be plain too`() {
        val session = session(Speech.PIRATE)
        session.glide(listOf(PathPoint(0f, 0f, 0)), Capitals.NONE)
        assertEquals("matey", field.text)
        assertEquals(listOf("matey", "friend", "fried"), session.suggestions)
    }

    @Test fun `the next words are offered in the same speech`() {
        val session = session(Speech.PIRATE)
        session.start()
        assertEquals(listOf("me", "ye"), session.suggestions)
    }

    @Test fun `some sentences get an ending, which backspace removes`() {
        val sentence = (0..20).map { "see you " + "a".repeat(it + 1) }.first { Speech.UWU.endingFor(it, false) != null }
        val session = session(Speech.UWU, mends = true)
        session.write("$sentence!")
        val spoken = "see yuw ${sentence.substringAfterLast(' ')}"
        assertEquals("$spoken${Speech.UWU.endingFor(sentence, false)}!", field.text)
        session.backspace()
        assertEquals("$spoken!", field.text)
    }

    @Test fun `a whole text can be changed, and only once`() {
        val text = "You and iPhone users: see www.the.com, me@you.org or #love.\nIT'S THE END"
        for ((speech, expected) in listOf(
            Speech.PIRATE to "Ye an' iPhone users: see www.the.com, me@you.org or #love.\n'TIS TH' END",
            Speech.UWU to "Yuw and iPhone usews: see www.the.com, me@you.org ow #love.\nIT'S DA END",
        )) {
            val changed = change(speech, text)
            assertEquals(expected, changed)
            assertEquals(expected, change(speech, changed))
        }
    }

    private fun change(speech: Speech, text: String) =
        speech.changesIn(text).reversed().fold(text) { old, it -> old.replaceRange(it.start, it.end, it.text) }

    @Test fun `what is said once is not changed again`() {
        val words = File("../engine/words/words_en.txt").readLines().map { it.substringBefore('\t') }
        for (speech in Speech.entries) {
            val wrong = words.filter { word -> speech.speak(word).split(' ').any { speech.speak(it) != it } }
            assertTrue(wrong.isEmpty(), "$speech ${wrong.size} ${wrong.take(20)}")
        }
    }

    @Test fun `a mix has the words of one and the sound of the other`() {
        for ((plain, mixed) in listOf(
            "Hello my friend, where is your treasure" to "Ahoyy me matey, whaw be yer shiny tweasuwe",
            "I'm looking for the little dog" to "I be wookin' fer da smol doggo",
            "REALLY" to "WEAWWY",
        )) assertEquals(mixed, change(Speech.PIRATE_UWU, plain))
        assertEquals(Speech.PIRATE_UWU, Speech.of(setOf(Speech.UWU, Speech.PIRATE)))
        assertEquals(Speech.UWU, Speech.of(setOf(Speech.UWU)))
        assertNull(Speech.of(emptySet()))
    }

    private val messages = listOf(
        "Hello my friend, where are you going tomorrow?", "i really love the new game", "Thanks for your help yesterday. See you later!",
        "the captain is looking for his money and the treasure!! come quick", "Look at https://example.com/the.html", "can you give me the book, @the_friend",
        "no", "First line of the text\nand the second line of it 😀", "Mr. Jones has three little cats at home (really)",
    )

    @Test fun `a whole text gets endings, and is only said once`() {
        for (speech in Speech.entries) for (text in messages) {
            val said = speech.say(text)
            assertEquals(said, speech.say(said))
            assertEquals(text.count { it == '\n' }, said.count { it == '\n' })
            Regex("\\S*[@/]\\S*").findAll(text).forEach { assertTrue(it.value in said) }
        }
    }

    @Test fun `an ending stays while the sentence grows`() {
        val words = "my friend wants to see the little dog again".split(' ')
        for (speech in Speech.entries) for (first in listOf("now", "so", "well", "then", "maybe")) {
            val endings = (3..words.size).map { count ->
                val text = (listOf(first) + words.take(count - 1)).joinToString(" ")
                speech.say(text).removePrefix(change(speech, text))
            }
            assertEquals(1, endings.distinct().size, "$speech $endings")
        }
    }

    @Test fun `the same sentence always ends the same way`() {
        val endings = (1..200).map { Speech.PIRATE.endingFor("word $it", isQuestion = it % 2 == 0) }
        assertEquals(endings, (1..200).map { Speech.PIRATE.endingFor("word $it", isQuestion = it % 2 == 0) })
        assertTrue(endings.count { it == null } in 50..150)
        assertNotNull(endings.find { it == ", savvy" })
        assertFalse(Speech.PIRATE.endingFor("hello", isQuestion = false) != null)
    }

    @Test fun `they use English and mix with nothing`() {
        for (language in Language.entries.filter { it.speech != null }) {
            assertEquals(Language.ENGLISH, language.base)
            assertEquals(listOf(language), Language.entries.filter { it.sharesLettersWith(language) })
        }
    }
}
