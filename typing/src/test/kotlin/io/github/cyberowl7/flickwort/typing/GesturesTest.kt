// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StrokeTest {
    private val layout = KeyboardLayout(Page.LETTERS, 1000f, 580f)
    private val all = Gestures(glides = true, flicks = true, movesCursor = true, deletesWords = true)

    private fun key(letter: Char) = layout.keys.first { it.letter == letter }

    /** Draws a straight line from the center of [from], in the given time. */
    private fun stroke(from: Char, dx: Float, dy: Float, ms: Long, gestures: Gestures = all): Stroke.Kind {
        val key = key(from)
        val stroke = Stroke(layout, key, gestures, PathPoint(key.centerX, key.centerY, 0))
        for (step in 1..10) stroke.moveTo(PathPoint(key.centerX + dx * step / 10, key.centerY + dy * step / 10, ms * step / 10))
        return stroke.kindAt(ms)
    }

    private fun strokeTo(from: Char, to: Char, ms: Long) =
        stroke(from, key(to).centerX - key(from).centerX, key(to).centerY - key(from).centerY, ms)

    @Test fun `a glide goes to another key`() {
        assertEquals(Stroke.Kind.GLIDE, strokeTo('w', 'e', 150))
        assertEquals(Stroke.Kind.GLIDE, strokeTo('i', 'n', 250))
        assertEquals(Stroke.Kind.GLIDE, strokeTo('o', 'k', 250))
        assertEquals(Stroke.Kind.TAP, stroke('w', 300f, 0f, 150, Gestures(flicks = true)))
    }

    @Test fun `a flick is short, quick and straight down`() {
        assertEquals(Stroke.Kind.FLICK, stroke('e', 10f, 100f, 100))
        assertEquals(Stroke.Kind.GLIDE, stroke('e', 10f, 400f, 100))
        assertEquals(Stroke.Kind.GLIDE, stroke('e', 0f, 145f, 400))
        assertEquals(Stroke.Kind.TAP, stroke('e', 0f, 50f, 100))
        assertEquals(Stroke.Kind.TAP, stroke('e', 0f, -100f, 100))
        assertEquals(Stroke.Kind.TAP, stroke('e', 0f, 100f, 100, Gestures(glides = true)))
    }

    @Test fun `resting after moving down is no flick`() {
        val key = key('o')
        val stroke = Stroke(layout, key, all, PathPoint(key.centerX, key.centerY, 0))
        stroke.moveTo(PathPoint(key('k').centerX, key('k').centerY, 120))
        assertEquals(Stroke.Kind.FLICK, stroke.kindAt(120))
        assertEquals(Stroke.Kind.GLIDE, stroke.kindAt(300))
    }

    @Test fun `fewer than 1 in 100 sloppy taps are taken for something else`() {
        val random = Random(3)
        val taps = 20_000
        val misread = (1..taps).count {
            val key = layout.keys.filter { key -> key.letter != null }.random(random)
            val ms = 40 + random.nextInt(140).toLong()
            // 8 dp on a key of 36 by 54: every third tap moves further than what Android itself still counts as a tap
            stroke(key.letter!!, random.nextGaussian().toFloat() * 22, random.nextGaussian().toFloat() * 21, ms) != Stroke.Kind.TAP
        }
        assertTrue(misread < taps / 100, "$misread of $taps")
    }

    private fun <T> List<T>.random(random: Random) = this[random.nextInt(size)]

    @Test fun `every letter key can be flicked`() {
        for (language in Language.entries) {
            val letters = KeyboardLayout(Page.LETTERS, 1000f, 580f, language = language).keys.filter { it.letter != null }
            assertTrue(letters.all { it.held != null }, "$language")
            assertEquals(letters.size, letters.map { it.held }.toSet().size, "$language")
        }
    }
}

/** Glides on a keyboard with keys of 100 by 145, where the row of the space bar begins at 435. */
class GlidingOnTest {
    private val layout = KeyboardLayout(Page.LETTERS, 1000f, 580f)
    private val all = Gestures(glides = true, glidesOn = true, flicks = true)
    private val space = 500f to 510f

    private fun at(letter: Char) = layout.keys.first { it.letter == letter }.let { it.centerX to it.centerY }

    /** Goes to all [places] one after the other, and returns the words after each and when the finger lifts. */
    private fun words(vararg places: Pair<Float, Float>, gestures: Gestures = all, msPerWay: Long = 200): List<List<List<PathPoint>>> {
        val (x, y) = places.first()
        val stroke = Stroke(layout, layout.keyAt(x, y), gestures, PathPoint(x, y, 0))
        var now = 0L
        val found = places.toList().zipWithNext { from, to ->
            (1..10).flatMap { step ->
                now += msPerWay / 10
                val share = step / 10f
                val point = PathPoint(from.first + (to.first - from.first) * share, from.second + (to.second - from.second) * share, now)
                stroke.moveTo(point)
                stroke.takeWords(now)
            }
        }
        return found + listOf(stroke.takeWords(now, isLifted = true))
    }

    private fun List<PathPoint>.ends() = listOf(first(), last()).map { it.x to it.y }

    @Test fun `each way to the space bar ends a word`() {
        val words = words(at('i'), space, at('a'), at('m'), space, at('h'), at('e'))
        // as soon as the finger turns there
        assertEquals(listOf(0, 0, 1, 0, 0, 1, 0, 1), listOf(0) + words.map { it.size })
        assertEquals(
            listOf(listOf(at('i'), space), listOf(space, space), listOf(space, at('e'))),
            words.flatten().map { it.ends() },
        )
    }

    @Test fun `without the setting there is only one word`() {
        val words = words(at('i'), space, at('a'), at('m'), gestures = all.copy(glidesOn = false))
        assertEquals(listOf(listOf(at('i'), at('m'))), words.flatten().map { it.ends() })
        assertEquals(emptyList(), words(at('i'), space, at('a'), gestures = all.copy(glides = false)).flatten())
    }

    @Test fun `lifting on the space bar only ends the word before`() {
        assertEquals(listOf(listOf(at('t'), space)), words(at('t'), at('o'), space).flatten().map { it.ends() })
        val (right, up) = (700f to 510f) to (700f to 445f)
        assertEquals(listOf(listOf(at('t'), space)), words(at('t'), space, right, up).flatten().map { it.ends() })
    }

    @Test fun `sliding along the space bar belongs to no word`() {
        val right = 700f to 510f
        val words = words(at('t'), space, right, at('o'), at('n')).flatten().map { it.ends() }
        assertEquals(listOf(listOf(at('t'), space), listOf(right, at('n'))), words)
    }

    @Test fun `other keys in the row of the space bar end a word too`() {
        val corner = 50f to 510f
        assertEquals(2, words(at('t'), at('a'), corner, at('a'), at('t')).flatten().size)
    }

    @Test fun `the lowest letters can be missed a little`() {
        val below = at('n').let { it.first to 460f }
        assertEquals(listOf(listOf(at('o'), at('e'))), words(at('o'), below, at('e')).flatten().map { it.ends() })
    }

    @Test fun `a quick flick to the space bar stays a flick`() {
        val n = at('n')
        assertEquals(emptyList(), words(n, n.first to 500f, msPerWay = 100).flatten())
        assertEquals(1, words(n, n.first to 500f, msPerWay = 400).flatten().size)
    }
}

class SlidesTest {
    @Test fun `a longer slide moves the cursor faster`() {
        assertEquals(0, Slides.characters(20f))
        assertEquals(1, Slides.characters(28f))
        assertEquals(-1, Slides.characters(-28f))
        val steps = (0..200 step 10).map { Slides.characters(it.toFloat()) }
        assertEquals(steps.sorted(), steps)
        assertTrue(Slides.characters(180f) > 3 * Slides.characters(90f))
    }

    @Test fun `words are selected one by one`() {
        assertEquals(listOf(0, 1, 1, 2, 3), listOf(10f, 25f, 50f, 60f, 90f).map(Slides::words))
    }
}

internal typealias CursorField = OwnField

/** Finds the words in [glides] one after the other, and [found] for every tapped one. */
internal class GlideEngine(
    private vararg val glides: List<String>,
    private val found: Suggestions = Suggestions(),
    private val revised: Map<String, String> = emptyMap(),
    private val unlisted: Set<String> = emptySet(),
) : SuggestionEngine {
    val calls = mutableListOf<Pair<String, Capitals>>()

    override fun setKeyboard(keys: List<Key>, keyWidth: Float, keyHeight: Float) = Unit
    override fun suggest(touches: List<Touch>, before: String, limit: Int) = found
    override fun revise(words: List<FinishedWord>, before: String, ends: Boolean) =
        words.dropLast(1).map { word -> revised[word.shown].takeIf { word.path.isNotEmpty() } } + null
    override fun glide(path: List<PathPoint>, capitals: Capitals, before: String, limit: Int): List<String> {
        calls += before to capitals
        return glides.getOrElse(calls.size - 1) { emptyList() }
    }

    override fun knows(word: String) = word !in unlisted
}

class GlidingTest {
    private val field = CursorField("")
    private val engine = GlideEngine(listOf("hello", "hells"), listOf("there", "three"))
    private var now = 0L

    private fun session(engine: SuggestionEngine = this.engine, corrects: Boolean = false) = TypingSession(
        field, engine, suggests = true, corrects = { corrects }, wantsCapital = { it.endsWith(". ") },
    )

    private fun TypingSession.enter(text: String) = text.forEach {
        now += 1000
        if (it == ' ') space(now) else type(Touch(0f, 0f, now, it))
    }

    private fun TypingSession.glide() = glides()

    @Test fun `a glided word can change with the next one`() {
        val session = session(GlideEngine(listOf("god", "good"), listOf("job"), revised = mapOf("god" to "good")), corrects = true)
        session.glide(listOf(PathPoint(0f, 0f, 0)), Capitals.NONE)
        assertEquals("god", field.text)
        session.glide(listOf(PathPoint(0f, 0f, 0)), Capitals.NONE)
        assertEquals("good job", field.text)
        session.enter(" ")
        assertEquals("good job ", field.text)
        session.enter("a")
        assertEquals("good job a", field.text)
    }

    @Test fun `a field can answer in the middle of finishing a glided word`() {
        lateinit var session: TypingSession
        val answering = object : TextTarget by field {
            override fun finishComposing() {
                field.finishComposing()
                session.finish() // as the keyboard does when the cursor is somewhere else
            }
        }
        session = TypingSession(answering, engine, suggests = true)
        session.glide(listOf(PathPoint(0f, 0f, 0)), Capitals.NONE)
        session.finish()
        assertEquals("hello", field.text)
    }

    @Test fun `a glided word that was swapped stays`() {
        val session = session(GlideEngine(listOf("good", "god"), listOf("job"), revised = mapOf("god" to "good")), corrects = true)
        session.glide(listOf(PathPoint(0f, 0f, 0)), Capitals.NONE)
        session.pick("god")
        session.glide(listOf(PathPoint(0f, 0f, 0)), Capitals.NONE)
        assertEquals("god job", field.text)
        session.backspace()
        assertEquals("god ", field.text)
    }

    @Test fun `glided words get spaces between them`() {
        val session = session()
        assertTrue(session.glide())
        assertEquals("hello", field.text)
        assertEquals(listOf("hello", "hells"), session.suggestions)
        assertTrue(session.glide())
        assertEquals("hello there", field.text)
        assertEquals("hello ", engine.calls.last().first)
        session.enter(". ")
        assertEquals("hello there. ", field.text)
    }

    /** What is learned when [use] writes something with glides of "Changelog" at the start of the text. */
    private fun learned(use: TypingSession.() -> Unit): List<String> {
        val calls = mutableListOf<String>()
        val learner = object : Learner {
            override fun learn(word: String) { calls += "learn $word" }
            override fun notice(word: String) { calls += "notice $word" }
            override fun unnotice(word: String) { calls += "unnotice $word" }
            override fun study(text: String, words: List<String>) = Unit
        }
        val engine = GlideEngine(listOf("Changelog", "Change log", "Homelab", "Hello"), unlisted = setOf("Changelog", "changelog", "Homelab", "homelab"))
        TypingSession(CursorField(""), engine, suggests = true, learner = learner).use()
        return calls
    }

    @Test fun `words that no list has are noticed when they are left as they are`() {
        assertEquals(listOf("notice changelog"), learned { glide(); enter(" ") })
        assertEquals(emptyList(), learned { glide(); backspace() })
        assertEquals(emptyList(), learned { glide(); undo() })
    }

    @Test fun `a word that no list has is learned when it is picked`() {
        assertEquals(listOf("learn homelab"), learned { glide(); pick("Homelab"); enter("a ") }.take(1))
        assertEquals(emptyList(), learned { glide(); pick("Change log") })
        assertEquals(emptyList(), learned { glide(); pick("Hello") })
    }

    @Test fun `a glide without a word changes nothing`() {
        val session = session(GlideEngine())
        session.enter("ab")
        assertFalse(session.glide())
        session.enter("c")
        assertEquals("abc", field.text)
        assertEquals(1, engineCallsAfterPassword())
    }

    /** Fields without suggestions never ask the engine. */
    private fun engineCallsAfterPassword(): Int {
        val engine = GlideEngine(listOf("secret"))
        assertFalse(TypingSession(CursorField(""), engine, suggests = false).glide())
        return 1 + engine.calls.size
    }

    @Test fun `another choice replaces the glided word`() {
        val session = session()
        session.glide()
        session.pick("hells")
        assertEquals("hells ", field.text)
        session.enter("!")
        assertEquals("hells! ", field.text)
    }

    @Test fun `backspace deletes the glided word, then letters`() {
        val session = session()
        session.enter("oh ")
        session.glide()
        session.backspace()
        assertEquals("oh ", field.text)
        assertTrue(session.suggestions.isEmpty())
        session.backspace()
        assertEquals("oh", field.text)
    }

    @Test fun `a letter after a glided word starts the next one`() {
        val session = session()
        session.glide()
        session.enter("i am")
        assertEquals("hello i am", field.text)
    }

    @Test fun `an emoji after a glided word gets a space`() {
        val field = CursorField("")
        val session = TypingSession(field, GlideEngine(listOf("hello")), suggests = true)
        session.glide()
        session.insert("😀")
        assertEquals("hello 😀", field.text)
    }

    @Test fun `a glide finishes and corrects the word that was tapped`() {
        val engine = GlideEngine(listOf("cat"), found = Suggestions(listOf("the"), correction = "the"))
        val session = session(engine, corrects = true)
        session.enter("teh")
        session.glide()
        assertEquals("the cat", field.text)
        assertEquals("the ", engine.calls.single().first)
        session.backspace() // only takes back the glide
        assertEquals("the ", field.text)
    }

    @Test fun `gets a capital after the sentence that it ends`() {
        val session = session()
        session.enter("ok.")
        session.glide()
        assertEquals("ok. " to Capitals.FIRST, engine.calls.single())
        session.enter(" ")
        session.glide()
        assertEquals("ok. hello " to Capitals.NONE, engine.calls.last())
    }

    @Test fun `knows when a space is missing`() {
        val expected = mapOf(
            "" to "", "a" to "a ", "a " to "a ", "a\n" to "a\n", "(" to "(", "a-" to "a-", "@" to "@", "5" to "5 ",
            "say \"" to "say \"", "say \"a\"" to "say \"a\" ", "😀" to "😀 ", "ok," to "ok, ",
        )
        for ((text, context) in expected) {
            val engine = GlideEngine(listOf("x"))
            TypingSession(CursorField(text), engine, suggests = true).glide(emptyList(), Capitals.NONE)
            assertEquals(context, engine.calls.single().first)
        }
    }
}

/** Gliding with the cursor in or at a word that is already there. */
class GlideOverWordTest {
    /** Glides "new" and then "one" where the | is in [text]. Returns the text after the first one, also with a |. */
    private fun glide(text: String, spacing: Spacing = Spacing.SENTENCES, then: TypingSession.(CursorField) -> Unit = {}): String {
        val field = CursorField(text.replace("|", ""), text.indexOf('|'))
        val session = TypingSession(
            field, GlideEngine(listOf("new", "now"), listOf("one")), suggests = true, corrects = { true }, spacing = spacing,
        )
        session.revisit()
        assertTrue(session.glides())
        val result = marked(field)
        session.then(field)
        return result
    }

    private fun marked(field: CursorField) = field.text.replaceRange(field.start, field.end, "|")

    @Test fun `replaces the word that the cursor is in`() {
        assertEquals("a new| b", glide("a he|lp b"))
        assertEquals("a new|", glide("a hel|p"))
        assertEquals("new|, b", glide("d|on't, b"))
        assertEquals("well-new| b", glide("well-kn|own b"))
        assertEquals("see www.new|.com", glide("see www.exa|mple.com"))
        assertEquals("new|@b.c", glide("jo|hn@b.c", Spacing.NONE))
    }

    @Test fun `replaces a word right after the cursor if there is no gap before it`() {
        assertEquals("new| b", glide("|help b"))
        assertEquals("a\nnew| b", glide("a\n|help b"))
        assertEquals("(new|)", glide("(|help)"))
    }

    @Test fun `adds a word between two others`() {
        assertEquals("a help new| b", glide("a help| b"))
        assertEquals("a new| help b", glide("a |help b"))
        assertEquals("a - new| help", glide("a - |help"))
        assertEquals("a help new|", glide("a help|"))
    }

    @Test fun `goes on behind the new word`() {
        glide("a he|lp b") { field ->
            glides()
            assertEquals("a new one| b", marked(field))
        }
    }

    @Test fun `undo brings the old word back`() {
        for (text in listOf("a he|lp b", "|help", "a new|ly b")) {
            glide(text) { field ->
                undo()
                assertEquals(text, marked(field))
            }
        }
    }

    @Test fun `backspace takes the new word away to try again`() {
        glide("a he|lp b") { field ->
            backspace()
            assertEquals("a | b", marked(field))
            glides()
            assertEquals("a one| b", marked(field))
        }
    }

    @Test fun `offers other words for the glide, and the old one later`() {
        glide("a he|lp b") { field ->
            assertEquals(listOf("new", "now"), suggestions)
            finish()
            field.select(3, 3)
            revisit()
            assertEquals("help", suggestions.first())
        }
        glide("a he|lp b") { field ->
            pick("now")
            assertTrue(field.text.startsWith("a now "))
        }
    }

    @Test fun `gets the capital of the word at the start of a sentence`() {
        val engine = GlideEngine(listOf("New"))
        val session = TypingSession(CursorField("Ok. Help me", 6), engine, suggests = true, wantsCapital = { it.endsWith(". ") })
        session.glides()
        assertEquals("Ok. " to Capitals.FIRST, engine.calls.single())
    }

    @Test fun `leaves text alone that is too long for a word`() {
        val long = "x".repeat(60)
        assertTrue(long in glide("$long|$long").replace("|", ""))
    }

    @Test fun `replaces a selection`() {
        val field = CursorField("a help b", 2, 6)
        TypingSession(field, GlideEngine(listOf("new")), suggests = true).glides()
        assertEquals("a new b", field.text)
    }
}

/** Text where Flickwort should not add every space that a sentence would get. */
class SpacingTest {
    private val field = CursorField("")
    private val engine = GlideEngine(listOf("hello", "hells"), listOf("there"), found = Suggestions(listOf("github")))

    private fun session(spacing: Spacing) = TypingSession(field, engine, suggests = true, spacing = spacing)

    private fun TypingSession.enter(text: String) = text.forEach { type(Touch(0f, 0f, 0, it)) }

    private fun TypingSession.glide() = assertTrue(glides())

    @Test fun `an address bar takes words as well as addresses`() {
        val session = session(Spacing.WORDS)
        session.glide()
        session.glide()
        assertEquals("hello there", field.text)
        session.enter(".c")
        assertEquals("hello there.c", field.text)
    }

    @Test fun `a glide after the period of an address belongs to it`() {
        val session = session(Spacing.WORDS)
        session.enter("www.")
        session.glide()
        assertEquals("www.hello", field.text)
    }

    @Test fun `a picked word can become an address`() {
        val session = session(Spacing.WORDS)
        session.enter("gith")
        session.pick("github")
        session.enter(".com")
        assertEquals("github.com", field.text)
        session.pick("com")
        session.enter("a")
        assertEquals("github.com a", field.text)
    }

    @Test fun `an email address never gets a space`() {
        val session = session(Spacing.NONE)
        session.enter("jo")
        session.glide()
        session.enter("n")
        session.pick("n")
        session.enter("a")
        session.glide()
        assertEquals("johellonathere", field.text)
    }
}

class KeyTargetTest {
    /** What a terminal shows. */
    private var shown = ""
    private var arrows = ""
    private val target = KeyTarget({ shown += it }, { shown = shown.dropLast(1) }, { arrows += if (it) "<" else ">" })
    private val engine = GlideEngine(listOf("commit", "comment"), listOf("all"))
    private val session = TypingSession(
        target, engine, suggests = false, remembersSteps = false, glides = true, spacing = Spacing.WORDS,
    )

    private fun enter(text: String) = text.forEach { if (it == ' ') session.space(0) else session.type(Touch(0f, 0f, 0, it)) }

    private fun glide() = assertTrue(session.glides())

    @Test fun `glides next to what was tapped`() {
        enter("git")
        assertTrue(session.suggestions.isEmpty())
        glide()
        glide()
        enter("x -a")
        assertEquals("git commit all x -a", shown)
    }

    @Test fun `replaces and deletes a glided word`() {
        enter("git ")
        glide()
        session.pick("comment")
        assertEquals("git comment", shown)
        glide()
        assertEquals("git comment all", shown)
        session.backspace()
        assertEquals("git comment ", shown)
        session.backspace()
        assertEquals("git comment", shown)
    }

    @Test fun `deletes whole words that were typed, and single characters otherwise`() {
        shown = "$ "
        enter("rm old new")
        assertTrue(session.startSlide(deletes = true))
        session.slideWords(2)
        session.endSlide()
        assertEquals("$ rm ", shown)
        target.forget()
        assertFalse(session.startSlide(deletes = true))
        session.backspace()
        assertEquals("$ rm", shown)
    }

    @Test fun `moves with arrow keys`() {
        session.startSlide()
        session.slideCursor(-2)
        session.slideCursor(1)
        session.endSlide()
        assertEquals("<<>>>", arrows)
    }
}

class SlidingTest {
    private val field = CursorField("one two, three")
    private val session = TypingSession(field, null, suggests = true)

    @Test fun `the cursor stays inside the text and passes an emoji in one step`() {
        field.text = "a👨‍👩‍👧b"
        field.select(field.text.length, field.text.length)
        assertTrue(session.startSlide())
        session.slideCursor(-2)
        assertEquals(1, field.start)
        session.slideCursor(-50)
        assertEquals(0, field.start)
        session.slideCursor(50)
        assertEquals(field.text.length, field.start)
        session.slideCursor(-1)
        session.endSlide()
        assertEquals(field.text.length - 1, field.end)
        assertEquals("a👨‍👩‍👧b", field.text)
    }

    @Test fun `deletes whole words, and nothing when sliding back`() {
        session.startSlide(deletes = true)
        session.slideWords(2)
        assertEquals("two, three", field.text.substring(field.start, field.end))
        session.slideWords(1)
        session.endSlide()
        assertEquals("one two, ", field.text)
        session.startSlide(deletes = true)
        session.slideWords(1)
        session.slideWords(0)
        session.endSlide()
        assertEquals("one two, ", field.text)
        session.startSlide(deletes = true)
        session.slideWords(3)
        session.cancelSlide()
        assertEquals("one two, ", field.text)
        assertEquals(9, field.start)
        assertEquals(9, field.end)
    }

    private val selected get() = field.text.substring(field.start, field.end)

    /** Slides once and lets go. */
    private fun select(vararg steps: Int) {
        assertTrue(session.startSlide(selects = true))
        steps.forEach(session::slideCursor)
        session.endSlide()
    }

    @Test fun `selects to both sides of the cursor`() {
        field.select(4, 4)
        select(2, 3)
        assertEquals("two", selected)
        field.select(4, 4)
        select(3, -4)
        assertEquals("one ", selected)
        field.select(4, 4)
        select(3, 0)
        assertEquals("", selected)
        assertEquals(4, field.start)
    }

    @Test fun `another slide changes the end that moved last`() {
        field.select(4, 4)
        select(3)
        select(7)
        assertEquals("two, three", selected)
        select(-7)
        assertEquals("two", selected)
        select(-5)
        assertEquals("ne ", field.text.substring(1, 4))
        assertEquals(2, field.start)
        assertEquals(4, field.end)
        select(-1)
        assertEquals("ne ", selected)
        select(4)
        assertEquals("t", selected)
    }

    @Test fun `goes on from what was selected in another way`() {
        field.select(4, 7)
        select(1)
        assertEquals("two,", selected)
    }

    @Test fun `a cancelled slide brings the selection back`() {
        field.select(4, 7)
        session.startSlide(selects = true)
        session.slideCursor(5)
        session.cancelSlide()
        assertEquals("two", selected)
    }

    @Test fun `typing replaces what was selected`() {
        field.select(4, 4)
        select(3)
        session.type(Touch(0f, 0f, 0, 'x'))
        assertEquals("one x, three", field.text)
    }

    @Test fun `deletes the words even if the app has not told yet that they are selected`() {
        val late = object : TextTarget by field {
            var isLate = false
            override fun hasSelection() = !isLate && field.hasSelection()
            override fun select(start: Int, end: Int) {
                isLate = false
                field.select(start, end)
            }
        }
        val session = TypingSession(late, null, suggests = true)
        session.startSlide(deletes = true)
        session.slideWords(1)
        late.isLate = true
        session.endSlide()
        assertEquals("one two, ", field.text)
    }

    @Test fun `a line break counts as a word`() {
        assertEquals(1, TypingSession.lengthOfLastWords(1, "one\n"))
        assertEquals(4, TypingSession.lengthOfLastWords(2, "one\n"))
        assertEquals(4, TypingSession.lengthOfLastWords(9, "one\n"))
        assertEquals(5, TypingSession.lengthOfLastWords(1, "a two  "))
    }

    /** The same text field, in an app that doesn't say where the cursor is. */
    private val hidden = object : TextTarget by field {
        override fun cursorPosition(): Int? = null
        override fun select(start: Int, end: Int) = error("nobody knows where that is")
    }

    @Test fun `uses arrow keys where the app doesn't say where the cursor is`() {
        val session = TypingSession(hidden, null, suggests = true)
        field.select(5, 5)
        assertTrue(session.startSlide())
        session.slideCursor(-2)
        session.slideCursor(-3)
        assertEquals(2, field.start)
        session.slideCursor(1)
        session.endSlide()
        assertEquals(6, field.start)
        assertEquals("one two, three", field.text)
    }

    @Test fun `deletes words at the end of the slide where the app doesn't say where the cursor is`() {
        val session = TypingSession(hidden, null, suggests = true)
        field.select(field.text.length, field.text.length)
        assertTrue(session.startSlide(deletes = true))
        session.slideWords(2)
        session.slideWords(1)
        assertEquals("one two, three", field.text)
        session.endSlide()
        assertEquals("one two, ", field.text)
        session.startSlide(deletes = true)
        session.slideWords(2)
        session.cancelSlide()
        assertEquals("one two, ", field.text)
        field.select(0, 0)
        assertFalse(session.startSlide(deletes = true)) // nothing there to delete
    }
}

class RevisitingTest {
    private val field = CursorField("")

    private fun TypingSession.enter(text: String) = text.forEach {
        if (it == ' ') space(0) else type(Touch(0f, 0f, 0, it))
    }

    private fun TypingSession.tapAt(position: Int) {
        finish()
        field.select(position, position)
        revisit()
    }

    @Test fun `offers the original of a corrected word first, and puts it back`() {
        val engine = GlideEngine(found = Suggestions(listOf("the", "tech"), correction = "the"))
        val session = TypingSession(field, engine, suggests = true, corrects = { true })
        session.enter("teh ")
        assertEquals("the ", field.text)
        session.tapAt(1)
        assertEquals(listOf("teh", "tech"), session.suggestions)
        assertNull(session.correction)
        session.pick("teh")
        assertEquals("teh ", field.text)
        assertEquals(3, field.start)
        session.tapAt(2)
        assertEquals("the", session.suggestions.first())
    }

    @Test fun `offers what else a glide could have been`() {
        val session = TypingSession(field, GlideEngine(listOf("hello", "hells"), listOf("there")), suggests = true)
        session.glide(emptyList(), Capitals.NONE)
        session.glide(emptyList(), Capitals.NONE)
        session.tapAt(5)
        assertEquals(listOf("hells"), session.suggestions)
        session.pick("hells")
        assertEquals("hells there", field.text)
    }

    @Test fun `leaves everything that is not a word alone, and forgets the word when typing goes on`() {
        val session = TypingSession(field, GlideEngine(found = Suggestions(listOf("x"))), suggests = true)
        field.text = "word a1 @me  "
        for (position in listOf(6, 10, 12)) {
            session.tapAt(position)
            assertTrue(session.suggestions.isEmpty(), "$position")
        }
        session.tapAt(4)
        assertEquals(listOf("x"), session.suggestions)
        session.enter(" ")
        assertTrue(session.suggestions.isEmpty())
        assertEquals("word  a1 @me  ", field.text)
    }
}

/** Glides anywhere and returns whether that made a word. */
internal fun TypingSession.glides(): Boolean {
    var isWord = false
    glide(emptyList(), Capitals.NONE) { isWord = true }
    return isWord
}
