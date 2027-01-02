// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.cyberowl7.flickwort.typing.ClipHistory
import io.github.cyberowl7.flickwort.typing.ClipOffer

/**
 * What the user copied lately. Only pinned texts are stored, and never in backups, the others are gone after an hour or when the keyboard
 * ends. What another app marks as secret, like a password manager, is never remembered.
 *
 * @param remembers whether the user wants more than the latest text
 * @param offers whether the user wants a text above the keys right after copying it
 * @param onChange called when [choices] may be different
 */
class Clipboard(context: Context, private val remembers: () -> Boolean, private val offers: () -> Boolean, private val onChange: () -> Unit) {
    private val system = context.getSystemService(ClipboardManager::class.java)
    private val stored = StoredText(context, "pinned_clips.txt")
    private var isLoaded = false
    private val history = ClipHistory()
    private val offer = ClipOffer()
    private val handler = Handler(Looper.getMainLooper())
    private val expire = Runnable { expire() }
    private val listener = ClipboardManager.OnPrimaryClipChangedListener {
        rememberCurrent()
        onChange()
    }

    fun start() {
        system.addPrimaryClipChangedListener(listener)
        update()
    }

    fun stop() {
        system.removePrimaryClipChangedListener(listener)
        handler.removeCallbacks(expire)
    }

    /** Catches up with what has happened, such as a change of the settings or that the phone was unlocked. */
    fun update() {
        if (!isLoaded) {
            stored.read()?.let {
                isLoaded = true
                history.restorePinned(it)
            }
        }
        if (remembers()) rememberCurrent() else history.removeUnpinned()
        expire()
    }

    /** What can be pasted: what a paste in any app would give, the pinned texts and then the others. */
    fun choices(): List<PasteChoice> {
        expire()
        val clips = history.clips.map { PasteChoice(it.text, it.isPinned) }
        val current = current() ?: return clips
        return listOf(clips.find { it.text == current.text && !current.isSecret } ?: current) + clips.filter { it.text != current.text }
    }

    /** Whether anything was copied, also if that is no text. */
    val hasAny get() = system.hasPrimaryClip()

    /** What a paste in any app would give, or null if that is no text. */
    fun latest() = current()

    /** Copies [text] for all apps. If it [adds], it goes into a new line below what was copied last. */
    fun copy(text: CharSequence, adds: Boolean) {
        val before = if (adds) current()?.takeIf { !it.isSecret } else null
        // Android has no room for a very long text
        runCatching { system.setPrimaryClip(ClipData.newPlainText(null, if (before == null) text else "${before.text}\n$text")) }
    }

    /** What was copied so lately that the user probably wants to paste it now, or null. */
    fun offered(): PasteChoice? {
        if (!offers()) return null
        val copied = described()?.timestamp ?: return null
        return if (offer.isOpen(copied, System.currentTimeMillis())) current() else null
    }

    /** How long [offered] can stay. */
    fun offerTimeLeft() = described()?.let { offer.timeLeft(it.timestamp, System.currentTimeMillis()) } ?: 0

    /** Never offers the current text again, because the user has pasted it or doesn't want it. */
    fun closeOffer() {
        offer.close(described()?.timestamp ?: return)
    }

    fun setPinned(choice: PasteChoice, isPinned: Boolean) {
        history.setPinned(choice.text, isPinned, SystemClock.elapsedRealtime())
        if (!remembers()) history.removeUnpinned()
        store()
        expire()
    }

    fun forget(choice: PasteChoice) {
        history.remove(choice.text)
        if (choice.isPinned) store()
        // or it would be right back
        if (current()?.text == choice.text) clear()
    }

    fun forgetUnpinned() {
        history.removeUnpinned()
        val current = current() ?: return
        if (history.clips.none { it.text == current.text }) clear()
    }

    private fun rememberCurrent() {
        if (!remembers()) return
        val copied = described()?.timestamp ?: return
        val age = (System.currentTimeMillis() - copied).coerceAtLeast(0)
        val current = current()?.takeIf { !it.isSecret } ?: return
        if (age < ClipHistory.LIFETIME_MS) history.add(current.text, SystemClock.elapsedRealtime() - age)
        expire()
    }

    /** What kind of thing was copied and when, without the thing itself. */
    private fun described() = runCatching { system.primaryClipDescription }.getOrNull()

    private fun clear() {
        runCatching { system.clearPrimaryClip() }
    }

    private fun current(): PasteChoice? {
        // some phones throw an exception if the app that a picture was copied from is gone
        val clip = runCatching { system.primaryClip }.getOrNull() ?: return null
        val texts = List(clip.itemCount) { clip.getItemAt(it).text }.filterNotNull()
        if (texts.all { it.isBlank() }) return null // a picture, for example
        val isSecret = clip.description.extras?.getBoolean(IS_SECRET) == true
        return PasteChoice(texts.joinToString("\n"), isSecret = isSecret)
    }

    private fun store() {
        // without the ones from before, those would be lost
        if (isLoaded) stored.write(history.storedPinned)
    }

    private fun expire() {
        val now = SystemClock.elapsedRealtime()
        history.expire(now)
        handler.removeCallbacks(expire)
        history.nextExpiryMs?.let { handler.postDelayed(expire, it - now) }
    }

    private companion object {
        /** [ClipDescription.EXTRA_IS_SENSITIVE], which apps also set before Android 13 had it. */
        const val IS_SECRET = "android.content.extra.IS_SENSITIVE"
    }
}
