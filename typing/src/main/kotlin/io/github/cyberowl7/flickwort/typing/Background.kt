// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import java.util.Optional
import java.util.concurrent.FutureTask

/** Lets the engine work in another thread, so that the keys never have to wait for it. */
interface Background {
    /** Runs [work] in the other thread, one after the other, and [then] in the one of the keys. Never runs them right away. */
    fun run(work: Runnable, then: () -> Unit)

    /** There are new suggestions. */
    fun onSuggestions()

    /** The stroke that is being drawn means something else now. */
    fun onDraft() = Unit

    /** A key that had to wait for the engine has changed the text. */
    fun onTyped()
}

/**
 * What a [TypingSession] has asked the engine and does not know yet. Only for the thread of the keys.
 *
 * There are two kinds of questions. The answer to one that was [ask]ed only changes what is offered, so it is dropped
 * when the next key comes first. But a key that waits with [prepare] has to take effect before the next one does, which
 * [settle] makes sure of. So the text is always the same as if the engine took no time.
 *
 * @param background null to wait for each answer
 */
internal class Questions(private val background: Background?) {
    private class Asked(val task: FutureTask<*>, val use: () -> Unit)

    private class Waiting(val task: FutureTask<SuggestionEngine>, val key: () -> Unit)

    private var asked: Asked? = null
    private var waiting: Waiting? = null

    /** Knows the answers that were prepared for the key that takes effect right now. */
    var prepared: SuggestionEngine? = null
        private set

    val isWaiting get() = waiting != null

    /** Passes what [find] returns to [use], unless something else is asked before that. */
    fun <T> ask(find: () -> T, use: (T) -> Unit) {
        drop()
        if (background == null) return use(find())
        val task = FutureTask(find)
        val own = Asked(task) { use(task.get()) }
        asked = own
        background.run(task) {
            if (asked === own) {
                answer()
                background.onSuggestions()
            }
        }
    }

    /** Waits for the answer to the last question, if it is still missing. */
    fun answer() {
        val own = asked ?: return
        asked = null
        own.task.run() // does nothing if the other thread has begun with it
        own.use()
    }

    fun drop() {
        asked?.task?.cancel(false)
        asked = null
    }

    /**
     * Lets [key] take effect after [rehearse] has asked everything that it will ask. If it asks something else as well,
     * the keys have to wait for that.
     */
    fun prepare(engine: SuggestionEngine, rehearse: (SuggestionEngine) -> Unit, key: () -> Unit) {
        if (background == null) return key()
        val task = FutureTask<SuggestionEngine> { RememberingEngine(engine).also(rehearse) }
        val own = Waiting(task, key)
        waiting = own
        background.run(task) { if (waiting === own) settle() }
    }

    /** Lets the key that waits take effect now. */
    fun settle() {
        val own = waiting ?: return
        waiting = null
        own.task.run()
        prepared = own.task.get()
        try {
            own.key()
        } finally {
            prepared = null
        }
        background?.onTyped()
    }

    /** Forgets everything, also the key that waits. */
    fun cancel() {
        drop()
        waiting?.task?.cancel(false)
        waiting = null
    }
}

/** Asks [engine] everything only once. */
private class RememberingEngine(private val engine: SuggestionEngine) : SuggestionEngine by engine {
    private val suggestions = HashMap<Any, Suggestions>()
    private val revisions = HashMap<Any, List<String?>>()
    private val glides = HashMap<Any, List<String>>()
    private val slips = HashMap<Any, Boolean>()
    private val joined = HashMap<Any, Optional<String>>()
    private val mended = HashMap<Any, List<TextChange>>()

    override fun suggest(touches: List<Touch>, before: String, limit: Int) =
        suggestions.getOrPut(Triple(touches.toList(), before, limit)) { engine.suggest(touches, before, limit) }

    override fun rejoin(first: List<Touch>, space: Touch, second: List<Touch>, before: String): String? = joined
        .getOrPut(listOf(first, space, second, before)) { Optional.ofNullable(engine.rejoin(first, space, second, before)) }
        .orElse(null)

    override fun revise(words: List<FinishedWord>, before: String, ends: Boolean) =
        revisions.getOrPut(Triple(words, before, ends)) { engine.revise(words, before, ends) }

    override fun mend(text: String, ends: Boolean) = mended.getOrPut(text to ends) { engine.mend(text, ends) }

    // the words are kept by who asks
    override fun glideSentence(path: List<PathPoint>, capitals: Capitals, before: String) =
        engine.glideSentence(path, capitals, before)

    override fun glide(path: List<PathPoint>, capitals: Capitals, before: String, limit: Int) =
        glides.getOrPut(listOf(path, capitals, before, limit)) { engine.glide(path, capitals, before, limit) }

    override fun isSlip(word: String, before: String) = slips.getOrPut(word to before) { engine.isSlip(word, before) }
}
