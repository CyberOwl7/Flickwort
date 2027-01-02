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
    private val afrikaans: String,
) {
    GAMING(
        "gaming", R.string.pack_gaming,
        "respawn, nerf, gg, speedrun", "looten, gespawnt, generft, gg", "looten, gespawnd, eindbaas, gg",
        "respawn, farmear, nerfear, gg", "респавн, нерф, лут, читер", "respawn, geloot, noob, gg",
    ),
    TWITCH(
        "twitch", R.string.pack_twitch,
        "KEKW, monkaS, Sadge, subathon", "KEKW, monkaS, Sadge, Giftsub", "KEKW, monkaS, Sadge, giftsub",
        "KEKW, monkaS, Sadge, sub", "стример, субатон, эмоут, задонатить", "KEKW, monkaS, Sadge, subathon",
    ),
    INTERNET(
        "internet", R.string.pack_internet,
        "rizz, finna, ngl, wdym", "Digga, hdgdl, Sprachi, verpeilt", "mattie, sws, fissa, wappie",
        "tqm, bro, cringe, funar", "рофл, кринж, имхо, чилить", "aweh, howzit, rizz, ngl",
    ),
    ANIME(
        "anime", R.string.pack_anime,
        "isekai, waifu, shonen, senpai", "Isekai, Waifu, Fansub, Senpai", "isekai, waifu, cosplayen, senpai",
        "isekai, waifu, shonen, senpai", "исекай, вайфу, няшный, сенпай", "isekai, waifu, shonen, senpai",
    ),
    TECH(
        "tech", R.string.pack_tech,
        "async, kubectl, Proxmox, homelab", "deployen, kubectl, Proxmox, Homelab", "deployen, kubectl, Proxmox, homelab",
        "deployar, kubectl, Proxmox, commitear", "деплой, кубер, докер, бэкенд", "gedeploy, kubectl, Proxmox, homelab",
    );

    /** The asset with its words in [language], made by tools/build_packs.py. */
    fun file(language: Language) = "pack_${code}_${language.base.code}.txt"

    /** A few of its words in [language]. */
    fun examples(language: Language) = when (language.base) {
        Language.ENGLISH -> english
        Language.GERMAN -> german
        Language.DUTCH -> dutch
        Language.SPANISH -> spanish
        Language.RUSSIAN -> russian
        Language.AFRIKAANS -> afrikaans
        else -> error("$language has no words of its own")
    }
}
