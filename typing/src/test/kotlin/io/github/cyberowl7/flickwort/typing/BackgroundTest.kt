// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Changes words by simple rules, so that many of them change, also after the next one is there. */
private class RuleEngine : SuggestionEngine {
    private val keys = Thread.currentThread()

    /** How often the thread of the keys had to work. */
    var interruptions = 0
        private set

    private fun count() {
        if (Thread.currentThread() === keys) interruptions++
    }

    override fun setKeyboard(keys: List<Key>, keyWidth: Float, keyHeight: Float) = Unit

    override fun suggest(touches: List<Touch>, before: String, limit: Int): Suggestions {
        count()
        val typed = touches.joinToString("") { it.typed.toString() }
        val correction = "${typed}x".takeIf { typed.length % 3 == 2 }
        return Suggestions(listOfNotNull(correction, "$typed-${before.length}", "${typed}s"), correction)
    }

    override fun rejoin(first: List<Touch>, space: Touch, second: List<Touch>, before: String): String? {
        count()
        val all = (first + second).joinToString("") { it.typed.toString() }
        return when ((all.length + before.length) % 5) {
            0 -> all
            1 -> "${all.take(1)} ${all.drop(1)}"
            else -> null
        }
    }

    override fun revise(words: List<FinishedWord>, before: String, ends: Boolean): List<String?> {
        count()
        return words.mapIndexed { index, word ->
            val isOpen = (ends || index < words.lastIndex) && word.touches.size + word.path.size > 0
            "${word.shown}y".takeIf { isOpen && (before.length + word.shown.length) % 4 == 1 }
        }
    }

    override fun mend(text: String, ends: Boolean): List<TextChange> {
        count()
        val words = Regex("\\w+(?= )").findAll(text).filter { (it.value.length + it.range.first) % 7 == 3 }
        return words.map { TextChange(it.range.first, it.range.last + 1, "${it.value}z") }.toList()
    }

    override fun glide(path: List<PathPoint>, capitals: Capitals, before: String, limit: Int): List<String> {
        count()
        return if (path.size == 1) emptyList() else listOf("glided${path.size}", "other${before.length}")
    }

    override fun next(before: String, capitals: Capitals, limit: Int): List<String> {
        count()
        return listOf("next${before.length}", "$capitals")
    }

    override fun knows(word: String) = word.length % 2 == 0

    override fun isSlip(word: String, before: String): Boolean {
        count()
        return word.length % 3 == 0
    }
}

/** Works in another thread. What follows from that only happens in [deliver], like in the app's main thread. */
private class RealBackground : Background {
    val worker = Executors.newSingleThreadExecutor()
    val finished = ConcurrentLinkedQueue<() -> Unit>()
    var newSuggestions = 0
    var typed = 0

    override fun run(work: Runnable, then: () -> Unit) = worker.execute {
        work.run()
        finished += then
    }

    override fun onSuggestions() {
        newSuggestions++
    }

    override fun onTyped() {
        typed++
    }

    fun deliver() {
        while (true) finished.poll()?.invoke() ?: return
    }

    /** Waits until nothing is left to do. */
    fun finish() = repeat(3) { // a key that waited can ask something new
        worker.submit {}.get()
        deliver()
    }
}

class BackgroundTest {
    private val background = RealBackground()
    private val field = CursorField("")
    private val engine = RuleEngine()
    private val session = session(field, background)

    private fun session(
        field: TextTarget,
        background: Background?,
        shortcuts: Map<String, String> = emptyMap(),
        reporter: Reporter? = null,
        commas: (String) -> List<Int> = { emptyList() },
        mends: Boolean = false,
    ) = TypingSession(
        field, engine, suggests = true, corrects = { true }, offersNext = { true },
        wantsCapital = { it.isEmpty() || it.endsWith(". ") }, background = background,
        shortcuts = shortcuts::get, expands = { true }, reporter = reporter,
        missingCommas = commas, mends = { mends },
    )

    @AfterTest fun stop() {
        background.worker.shutdown()
        assertTrue(background.worker.awaitTermination(10, TimeUnit.SECONDS))
    }

    private fun touch(char: Char) = Touch(0f, 0f, 0, char)

    /** Keeps the engine busy until the result is called. */
    private fun block(): () -> Unit {
        val lock = java.util.concurrent.CountDownLatch(1)
        background.worker.execute { lock.await() }
        return lock::countDown
    }

    @Test fun `letters never wait for the engine`() {
        val go = block()
        "abcde".forEach { session.type(touch(it)) }
        assertEquals("abcde", field.text)
        assertFalse(session.isWaiting)
        go()
        background.finish()
        assertEquals("abcdex", session.correction)
        assertEquals(1, background.newSuggestions) // nobody needs the ones in between
        assertEquals(0, background.typed)
    }

    @Test fun `a key that finishes a word waits, and the next one makes it hurry`() {
        "ab".forEach { session.type(touch(it)) }
        val go = block()
        session.space(1000)
        assertTrue(session.isWaiting)
        assertEquals("ab", field.text)
        session.type(touch('c')) // the engine has not even begun, so this thread does it
        assertFalse(session.isWaiting)
        assertEquals("abx c", field.text)
        assertEquals(1, background.typed)
        go()
        background.finish()
        assertEquals("abx c", field.text)
        assertEquals(1, background.typed)
    }

    @Test fun `the thread of the keys never works if there is a little time between them`() {
        val path = List(3) { PathPoint(0f, 0f, 0) }
        for (key in "ab cde, abcde fg. a bc ** de? *** ab\ncd") {
            when (key) {
                ' ' -> session.space(0)
                '*' -> session.glide(path, Capitals.NONE)
                '\n' -> session.newLine()
                else -> session.type(touch(key))
            }
            background.finish()
        }
        session.undo()
        background.finish()
        assertEquals("abcde, abcdex fgx. a bcx glided3 glided3 dex? glided3y glided3y glided3y abxy\n", field.text)
        session.finish()
        field.select(2, 2) // inside the first word
        session.revisit()
        background.finish()
        session.glide(path, Capitals.NONE)
        background.finish()
        assertEquals("glided3, abcdex ", field.text.take(16))
        assertEquals(0, engine.interruptions)
    }

    @Test fun `a shortcut needs no engine`() {
        val session = session(field, background, mapOf("ab" to "a b"))
        val go = block()
        "ab".forEach { session.type(touch(it)) }
        session.space(1000)
        assertFalse(session.isWaiting)
        assertEquals("a b ", field.text)
        go()
        background.finish()
        assertEquals(0, engine.interruptions)
    }

    @Test fun `a key that waits is not for another text field`() {
        "ab".forEach { session.type(touch(it)) }
        session.space(1000)
        session.leave()
        background.finish()
        assertEquals("ab", field.text)
        assertEquals(0, background.typed)
    }

    @Test fun `the text is the same as if the engine took no time`() {
        val shortcuts = mapOf("ab" to "a big b", "c" to "C", "dd" to "D\nd")
        repeat(300) { seed ->
            val random = Random(seed)
            val (waitingField, field) = CursorField("") to CursorField("")
            val (waitingReport, report) = TypingReport() to TypingReport()
            val commas = { text: String -> text.indices.filter { text[it] == ' ' && (it + text.drop(it).length) % 5 == 0 } }
            val waiting = session(waitingField, null, shortcuts, waitingReport, commas, mends = true)
            val session = session(field, background, shortcuts, report, commas, mends = true)
            val keys = StringBuilder()
            var now = 0L
            repeat(60) {
                now += random.nextLong(50, 1500)
                val key = random.nextInt(100)
                val (time, letter) = now to 'a' + random.nextInt(4)
                val (path, before) = List(random.nextInt(1, 5)) { PathPoint(0f, 0f, 0) } to random.nextInt(waitingField.text.length + 1)
                val pick = random.nextInt(3)
                if (key in 85..88) { // the user sees what is offered first
                    background.finish()
                    assertEquals(waiting.suggestions, session.suggestions, "seed $seed after $keys")
                    assertEquals(waiting.correction, session.correction, "seed $seed after $keys")
                }
                val press: (TypingSession) -> Unit = when (key) {
                    in 0..49 -> { it -> it.type(touch(letter)) }
                    in 50..66 -> { it -> it.space(time) }
                    in 67..71 -> { it -> it.type(touch(".,?!"[pick])) }
                    in 72..78 -> { it -> it.backspace() }
                    in 79..84 -> { it -> it.glide(path, Capitals.NONE) }
                    in 85..88 -> { it -> it.suggestions.getOrNull(pick)?.let(it::pick) }
                    in 89..92 -> { it -> it.undo() }
                    in 93..94 -> { it -> it.newLine() }
                    in 95..96 -> { it -> it.insert("🙂") }
                    else -> { it ->
                        it.finish()
                        val field = if (it === waiting) waitingField else field
                        field.select(before.coerceAtMost(field.text.length), before.coerceAtMost(field.text.length))
                        it.revisit()
                    }
                }
                press(waiting)
                press(session)
                keys.append(" $key:$letter$pick")
                if (random.nextInt(3) == 0) background.deliver()
            }
            background.finish()
            assertEquals(waitingField.text, field.text, "seed $seed after $keys")
            assertEquals(waiting.suggestions, session.suggestions, "seed $seed after $keys")
            assertEquals(waiting.canUndo, session.canUndo)
            assertEquals(waitingReport.toString(), report.toString(), "seed $seed after $keys")
        }
    }
}
