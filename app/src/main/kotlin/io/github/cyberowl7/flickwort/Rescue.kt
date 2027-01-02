// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.util.Log

/**
 * Asks the engine, and goes on with [instead] if it fails at something that nobody thought of. A missing suggestion is
 * better than a keyboard that closes in the middle of a word. The engine never says which text it was, so the log doesn't
 * either.
 */
internal inline fun <T> rescued(instead: T, ask: () -> T): T = try {
    ask()
} catch (error: IllegalStateException) {
    Log.e("Flickwort", "the engine failed", error)
    instead
}
