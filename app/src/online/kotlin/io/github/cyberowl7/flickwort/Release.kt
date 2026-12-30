// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

fun releaseTag(version: String) = "v$version"

/** What the names of all files of a release begin with. */
fun releasePrefix(version: String) = "Flickwort-$version-"

/** Whether [tag] is a finished release that is newer than [version]. Betas and release candidates are only for who gets them. */
fun isNewer(tag: String, version: String): Boolean {
    val offered = Regex("""v(\d+)\.(\d+)\.(\d+)""").matchEntire(tag) ?: return false
    val own = Regex("""(\d+)\.(\d+)\.(\d+)(-.+)?""").matchEntire(version) ?: return false
    for (part in 1..3) {
        val difference = offered.groupValues[part].toInt() - own.groupValues[part].toInt()
        if (difference != 0) return difference > 0
    }
    return own.groupValues[4].isNotEmpty() // the release that this was a beta of
}
