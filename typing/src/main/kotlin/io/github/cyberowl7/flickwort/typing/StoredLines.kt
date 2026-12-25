// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

private val ESCAPED = Regex("""\\\\|\\n""")

/** Turns this text into a single line, which [fromStoredLine] reads. */
internal fun String.toStoredLine() = replace("\\", "\\\\").replace("\n", "\\n")

internal fun String.fromStoredLine() = ESCAPED.replace(this) { if (it.value == "\\n") "\n" else "\\" }
