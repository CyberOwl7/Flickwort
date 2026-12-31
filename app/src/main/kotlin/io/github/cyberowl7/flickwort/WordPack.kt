// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import androidx.annotation.StringRes
import io.github.cyberowl7.flickwort.typing.Language

/** Words that only some people write. They can be turned on for each language, because the same people talk differently in it. */
enum class WordPack(
    private val code: String,
    @StringRes val title: Int,
    private val english: String,
    private val german: String,
    private val dutch: String,
    private val spanish: String,
    private val russian: String,
) {
    GAMING(
        "gaming", R.string.pack_gaming,
        "respawn, nerf, gg, speedrun", "looten, gespawnt, generft, gg", "looten, gespawnd, eindbaas, gg",
        "respawn, farmear, nerfear, gg", "респавн, нерф, лут, читер",
    ),
    TWITCH(
        "twitch", R.string.pack_twitch,
        "KEKW, monkaS, Sadge, subathon", "KEKW, monkaS, Sadge, Giftsub", "KEKW, monkaS, Sadge, giftsub",
        "KEKW, monkaS, Sadge, sub", "стример, субатон, эмоут, задонатить",
    ),
    INTERNET(
        "internet", R.string.pack_internet,
        "rizz, finna, ngl, wdym", "Digga, hdgdl, Sprachi, verpeilt", "mattie, sws, fissa, wappie",
        "tqm, bro, cringe, funar", "рофл, кринж, имхо, чилить",
    ),
    ANIME(
        "anime", R.string.pack_anime,
        "isekai, waifu, shonen, senpai", "Isekai, Waifu, Fansub, Senpai", "isekai, waifu, cosplayen, senpai",
        "isekai, waifu, shonen, senpai", "исекай, вайфу, няшный, сенпай",
    ),
    TECH(
        "tech", R.string.pack_tech,
        "async, kubectl, Proxmox, homelab", "deployen, kubectl, Proxmox, Homelab", "deployen, kubectl, Proxmox, homelab",
        "deployar, kubectl, Proxmox, commitear", "деплой, кубер, докер, бэкенд",
    );

    /** The asset with its words in [language], made by tools/build_packs.py. */
    fun file(language: Language) = "pack_${code}_${language.base.code}.txt"

    /** A few of its words in [language]. */
    fun examples(language: Language) = when (language) {
        Language.ENGLISH, Language.PIRATE, Language.UWU -> english
        Language.GERMAN -> german
        Language.DUTCH -> dutch
        Language.SPANISH -> spanish
        Language.RUSSIAN -> russian
    }
}
