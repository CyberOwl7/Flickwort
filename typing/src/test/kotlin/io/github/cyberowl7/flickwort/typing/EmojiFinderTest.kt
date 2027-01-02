// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EmojiFinderTest {
    private val assets = File("../app/src/main/assets")
    private val groups = readEmojis(File(assets, "emojis.txt").readLines().asSequence()) { true }
    private val all = Language.entries.filter { it.speech == null }
    private val finder = EmojiFinder(groups, all.associateWith { File(assets, "emoji_words_${it.code}.txt").readLines() })

    private fun find(query: String, languages: List<Language> = all) = finder.find(query, languages).map { it.inTone(0) }

    /** [expected] has lines with a query and emojis. One of these has to be among the first ones that are on the screen. */
    private fun check(languages: List<Language>, expected: String) {
        val missed = expected.trimIndent().lines().mapNotNull { line ->
            val (query, emojis) = line.split(" = ")
            val found = find(query, languages).take(7)
            "$query: ${found.joinToString(" ")}, not $emojis".takeIf { emojis.split(' ').none(found::contains) }
        }
        assertTrue(missed.isEmpty(), missed.joinToString("\n", prefix = "${missed.size} missed\n"))
    }

    private val english = """
        heart = ❤️
        love = ❤️ 😍 🥰
        laugh = 😂 🤣
        lol = 😂 🤣
        cry = 😭 😢
        sad = 😢 😔 ☹️
        angry = 😡 😠
        happy = 😊 😀 😄 😁
        kiss = 😘 💋
        wink = 😉
        thumbs up = 👍
        thumbs down = 👎
        ok = 👌 🆗
        clap = 👏
        pray = 🙏
        thanks = 🙏
        please = 🙏 🥺
        shrug = 🤷
        facepalm = 🤦
        think = 🤔
        cool = 😎
        party = 🎉 🥳
        birthday = 🎂
        happy birthday = 🎂 🎉
        cake = 🎂 🍰
        gift = 🎁
        fire = 🔥
        100 = 💯
        star = ⭐ 🌟
        sun = ☀️ 🌞
        moon = 🌙
        rain = 🌧️
        snow = ❄️ ⛄
        dog = 🐶 🐕
        cat = 🐱 🐈
        bird = 🐦
        flower = 🌸 🌹 🌺
        tree = 🌳 🌲
        coffee = ☕
        beer = 🍺 🍻
        wine = 🍷
        pizza = 🍕
        burger = 🍔
        car = 🚗
        bike = 🚲
        train = 🚆 🚂
        plane = ✈️
        house = 🏠
        money = 💰 💵
        phone = 📱 📞
        computer = 💻
        book = 📚 📖
        music = 🎵 🎶
        football = ⚽ 🏈
        christmas = 🎄 🎅
        sleep = 😴 💤
        tired = 😴 😫 🥱
        sick = 🤒 🤢 😷
        vomit = 🤮
        poop = 💩
        ghost = 👻
        skull = 💀
        eyes = 👀
        muscle = 💪
        strong = 💪
        wave = 👋
        bye = 👋
        hello = 👋
        hug = 🤗 🫂
        fingers crossed = 🤞
        good luck = 🍀 🤞
        rocket = 🚀
        check = ✅ ✔️
        warning = ⚠️
        germany = 🇩🇪
        german flag = 🇩🇪
        flag france = 🇫🇷
        usa = 🇺🇸
        pride = 🏳️‍🌈
        beach = 🏖️
        idea = 💡
        baby = 👶
        eggplant = 🍆
        hot = 🥵 🔥
        cold = 🥶
        shit = 💩
    """

    private val german = """
        herz = ❤️
        liebe = ❤️ 😍 🥰
        lachen = 😂 🤣
        weinen = 😭 😢
        traurig = 😢 😔 ☹️
        wütend = 😡 😠
        wutend = 😡 😠
        glücklich = 😊 😀 😄
        kuss = 😘 💋
        zwinkern = 😉
        daumen hoch = 👍
        daumen runter = 👎
        klatschen = 👏
        beten = 🙏
        danke = 🙏
        bitte = 🙏 🥺
        keine ahnung = 🤷
        denken = 🤔
        nachdenken = 🤔
        cool = 😎
        party = 🎉 🥳
        feiern = 🎉 🥳
        geburtstag = 🎂
        alles gute = 🎂 🎉 🍀
        kuchen = 🎂 🍰
        geschenk = 🎁
        feuer = 🔥
        stern = ⭐ 🌟
        sonne = ☀️ 🌞
        mond = 🌙
        regen = 🌧️ ☔
        schnee = ❄️ ⛄
        hund = 🐶 🐕
        katze = 🐱 🐈
        vogel = 🐦
        blume = 🌸 🌹 🌺
        baum = 🌳 🌲
        kaffee = ☕
        bier = 🍺 🍻
        wein = 🍷
        pizza = 🍕
        auto = 🚗
        fahrrad = 🚲
        zug = 🚆 🚂
        bahn = 🚆 🚂
        flugzeug = ✈️
        haus = 🏠
        geld = 💰 💵
        handy = 📱
        computer = 💻
        buch = 📚 📖
        musik = 🎵 🎶
        fußball = ⚽
        fussball = ⚽
        weihnachten = 🎄 🎅
        schlafen = 😴 💤
        gute nacht = 😴 🌙 💤
        müde = 😴 😫 🥱
        muede = 😴 😫 🥱
        krank = 🤒 🤢 😷
        kotzen = 🤮
        kacke = 💩
        scheiße = 💩
        geist = 👻
        totenkopf = 💀
        augen = 👀
        stark = 💪
        muskel = 💪
        winken = 👋
        hallo = 👋
        tschüss = 👋
        umarmung = 🤗 🫂
        daumen drücken = 🤞
        viel glück = 🍀 🤞
        rakete = 🚀
        haken = ✅ ✔️
        warnung = ⚠️
        deutschland = 🇩🇪
        flagge österreich = 🇦🇹
        strand = 🏖️
        idee = 💡
        baby = 👶
        aubergine = 🍆
        heiß = 🥵 🔥
        kalt = 🥶
        essen = 🍽️ 😋
        arbeit = 💼 👷 🧑‍💻
        prost = 🍻 🥂
        affe = 🐵 🐒 🙈
        hände = 👐 🙌 🙏 👏
    """

    private val dutch = """
        hart = ❤️
        liefde = ❤️ 😍 🥰
        lachen = 😂 🤣
        huilen = 😭 😢
        verdrietig = 😢 😔 ☹️
        boos = 😡 😠
        kus = 😘 💋
        knipoog = 😉
        duim omhoog = 👍
        duim omlaag = 👎
        klappen = 👏
        bedankt = 🙏
        geen idee = 🤷
        denken = 🤔
        feest = 🎉 🥳
        verjaardag = 🎂
        gefeliciteerd = 🎂 🎉
        taart = 🎂 🍰
        cadeau = 🎁
        vuur = 🔥
        ster = ⭐ 🌟
        zon = ☀️ 🌞
        maan = 🌙
        regen = 🌧️ ☔
        sneeuw = ❄️ ⛄
        hond = 🐶 🐕
        kat = 🐱 🐈
        koffie = ☕
        bier = 🍺 🍻
        proost = 🍻 🥂
        auto = 🚗
        fiets = 🚲
        trein = 🚆 🚂
        vliegtuig = ✈️
        huis = 🏠
        geld = 💰 💵
        muziek = 🎵 🎶
        voetbal = ⚽
        kerst = 🎄 🎅
        welterusten = 😴 🌙 💤
        ziek = 🤒 🤢 😷
        poep = 💩
        succes = 🍀 🤞
        nederland = 🇳🇱
        strand = 🏖️
        eten = 🍽️ 😋
    """

    private val spanish = """
        corazón = ❤️
        amor = ❤️ 😍 🥰
        risa = 😂 🤣
        jaja = 😂 🤣
        llorar = 😭 😢
        triste = 😢 😔 ☹️
        enfadado = 😡 😠
        feliz = 😊 😀 😄 😁
        beso = 😘 💋
        guiño = 😉
        gracias = 🙏
        por favor = 🙏 🥺
        aplauso = 👏
        pensar = 🤔
        gafas de sol = 😎
        fiesta = 🎉 🥳
        cumpleaños = 🎂
        tarta = 🎂 🍰
        regalo = 🎁
        fuego = 🔥
        estrella = ⭐ 🌟
        sol = ☀️ 🌞
        luna = 🌙
        lluvia = 🌧️ ☔
        nieve = ❄️ ⛄
        perro = 🐶 🐕
        gato = 🐱 🐈
        café = ☕
        cerveza = 🍺 🍻
        salud = 🍻 🥂
        coche = 🚗
        bici = 🚲
        tren = 🚆 🚂
        avión = ✈️
        casa = 🏠
        dinero = 💰 💵
        música = 🎵 🎶
        fútbol = ⚽
        navidad = 🎄 🎅
        buenas noches = 😴 🌙 💤
        enfermo = 🤒 🤢 😷
        caca = 💩
        suerte = 🍀 🤞
        españa = 🇪🇸
        méxico = 🇲🇽
        playa = 🏖️
        comida = 🍽️ 😋
    """

    private val russian = """
        сердце = ❤️
        любовь = ❤️ 😍 🥰
        смех = 😂 🤣
        ахаха = 😂 🤣
        плачу = 😭 😢
        грустный = 😢 😔 ☹️
        злой = 😡 😠
        радость = 😊 😀 😄 😁 😂
        поцелуй = 😘 💋
        подмигивает = 😉
        спасибо = 🙏
        пожалуйста = 🙏 🥺
        аплодисменты = 👏
        думаю = 🤔
        круто = 😎
        праздник = 🎉 🥳
        день рождения = 🎂 🎉
        торт = 🎂 🍰
        подарок = 🎁
        огонь = 🔥
        звезда = ⭐ 🌟
        солнце = ☀️ 🌞
        луна = 🌙
        дождь = 🌧️ ☔
        снег = ❄️ ⛄
        собака = 🐶 🐕
        кот = 🐱 🐈
        кофе = ☕
        пиво = 🍺 🍻
        машина = 🚗
        велосипед = 🚲
        поезд = 🚆 🚂
        самолёт = ✈️
        самолет = ✈️
        дом = 🏠
        деньги = 💰 💵
        музыка = 🎵 🎶
        футбол = ⚽
        ёлка = 🎄
        спокойной ночи = 😴 🌙 💤
        болею = 🤒 🤢 😷
        какашка = 💩
        удача = 🍀 🤞
        россия = 🇷🇺
        пляж = 🏖️
        еда = 🍽️ 😋
    """

    private val afrikaans = """
        hart = ❤️
        liefde = ❤️ 😍 🥰
        lag = 😂 🤣
        huil = 😭 😢
        hartseer = 😢 😭 😔 ☹️
        kwaad = 😡 😠
        soen = 😘 💋
        soentjie = 😘 💋
        knipoog = 😉
        duim op = 👍
        duim af = 👎
        handeklap = 👏
        dankie = 🙏
        asseblief = 🙏 🥺
        weet nie = 🤷
        dink = 🤔
        partytjie = 🎉 🥳
        verjaarsdag = 🎂
        veels geluk = 🎂 🎉
        koek = 🎂 🍰
        geskenk = 🎁
        vuur = 🔥
        braai = 🔥 🥩 🍖
        ster = ⭐ 🌟
        son = ☀️ 🌞
        maan = 🌙
        reën = 🌧️ ☔
        reen = 🌧️ ☔
        sneeu = ❄️ ⛄
        hond = 🐶 🐕
        hondjie = 🐶 🐕
        kat = 🐱 🐈
        koffie = ☕
        bier = 🍺 🍻
        biertjie = 🍺 🍻
        gesondheid = 🍻 🥂
        motor = 🚗
        bakkie = 🛻
        fiets = 🚲
        trein = 🚆 🚂
        vliegtuig = ✈️
        huis = 🏠
        geld = 💰 💵
        musiek = 🎵 🎶
        sokker = ⚽
        rugby = 🏉
        kersfees = 🎄 🎅
        goeienag = 😴 🌙 💤
        siek = 🤒 🤢 😷
        kak = 💩
        suid-afrika = 🇿🇦
        strand = 🏖️
        kos = 🍽️ 😋
    """

    @Test fun `finds what people look for in English`() = check(listOf(Language.ENGLISH), english)

    @Test fun `finds what people look for in German`() = check(listOf(Language.GERMAN), german)

    @Test fun `finds what people look for in Dutch`() = check(listOf(Language.DUTCH), dutch)

    @Test fun `finds what people look for in Spanish`() = check(listOf(Language.SPANISH), spanish)

    @Test fun `finds what people look for in Russian`() = check(listOf(Language.RUSSIAN), russian)

    @Test fun `finds what people look for in Afrikaans`() = check(listOf(Language.AFRIKAANS), afrikaans)

    @Test fun `finds the same with several languages on`() {
        val both = listOf(Language.ENGLISH, Language.GERMAN)
        check(both, english)
        check(both, german)
        // not with German, where "mond" is the moon and not a mouth
        check(listOf(Language.ENGLISH, Language.DUTCH), dutch)
        check(listOf(Language.ENGLISH, Language.AFRIKAANS), afrikaans)
        check(listOf(Language.ENGLISH, Language.RUSSIAN), english)
        check(listOf(Language.ENGLISH, Language.RUSSIAN), russian)
    }

    @Test fun `an unfinished word is enough`() {
        assertEquals("🎂", find("gebur").first())
        assertEquals("🎂", find("Birthd").first())
        assertTrue("💙" in find("blue h"))
    }

    @Test fun `typos are fine`() {
        assertEquals("☕", find("cofee").first())
        assertEquals("🎂", find("gebrutstag").first())
        assertEquals("👍", find("tumbs up").first())
        assertTrue("🎄" in find("cristmas").take(3))
        assertEquals(emptyList(), find("qwrtzpqq"))
    }

    @Test fun `other forms of a word and parts of long ones are found`() {
        assertTrue("🐱" in find("Katzen").take(5))
        assertTrue("🏃" in find("running").take(3))
        assertTrue("🍳" in find("pfanne")) // Bratpfanne
    }

    @Test fun `umlauts and capitals can be typed in any way`() {
        val expected = find("grün")
        assertTrue("💚" in expected)
        for (query in listOf("GRÜN", "grun", "gru\u0308n", " grün ")) assertEquals(expected, find(query), query)
        assertEquals("⚽", find("fussball").first())
        assertEquals("🦔", find("igel").first())
    }

    @Test fun `only languages that are on are searched, and they can be mixed`() {
        assertTrue("🐶" in find("hund", listOf(Language.GERMAN)).take(3))
        assertTrue(find("hund", listOf(Language.ENGLISH)).none { it in listOf("🐶", "🐕") })
        assertEquals("💙", find("blaues heart").first())
    }

    @Test fun `recent emojis come first among equals, in any skin tone`() {
        val before = finder.find("heart", all)
        val last = before.last { it.inTone(0) in listOf("🤎", "💟", "🩶") }.inTone(0)
        assertEquals(last, finder.find("heart", all, listOf(last)).first().inTone(0))
        val wave = finder.find("hand", all, listOf("🤚🏽")).first()
        assertEquals("🤚", wave.inTone(0))
        assertTrue(wave.hasTones)
    }

    @Test fun `a search without words finds nothing`() {
        for (query in listOf("", "  ", "?")) assertEquals(emptyList(), find(query), query)
    }

    @Test fun `what the phone can't show is not found`() {
        val some = EmojiFinder(listOf(EmojiGroup(listOf(Emoji(listOf("🐕"))))), mapOf(Language.ENGLISH to listOf("🐶\tdog face\tpet", "🐕\tdog\tpet")))
        assertEquals(listOf("🐕"), some.find("pet", all).map { it.inTone(0) })
    }
}
