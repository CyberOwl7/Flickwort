// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import androidx.annotation.StringRes
import io.github.cyberowl7.flickwort.typing.Language

/** Words that only some people write. They can be turned on for each language, because the same people talk differently in it. */
enum class WordPack(private val code: String, @StringRes val title: Int, private val english: String, private val german: String) {
    GAMING("gaming", R.string.pack_gaming, "respawn, nerf, gg, speedrun", "looten, gespawnt, generft, gg"),
    TWITCH("twitch", R.string.pack_twitch, "KEKW, monkaS, Sadge, subathon", "KEKW, monkaS, Sadge, Giftsub"),
    INTERNET("internet", R.string.pack_internet, "rizz, finna, ngl, wdym", "Digga, hdgdl, Sprachi, verpeilt"),
    ANIME("anime", R.string.pack_anime, "isekai, waifu, shonen, senpai", "Isekai, Waifu, Fansub, Senpai"),
    TECH("tech", R.string.pack_tech, "async, kubectl, Proxmox, homelab", "deployen, kubectl, Proxmox, Homelab");

    /** The asset with its words in [language], made by tools/build_packs.py. */
    fun file(language: Language) = "pack_${code}_${language.code}.txt"

    /** A few of its words in [language]. */
    fun examples(language: Language) = when (language) {
        Language.ENGLISH -> english
        Language.GERMAN -> german
    }
}
