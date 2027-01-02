// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/**
 * A way to talk that English is turned into, just for fun.
 *
 * @param words what becomes of single words, all in lowercase
 * @param rule what becomes of all others
 * @param endings what can be added to the end of a sentence
 * @param questionEndings the same for a question
 * @param parts the ones that this mixes, or nothing if it is not a mix
 */
enum class Speech(
    private val words: Map<String, String>,
    private val rule: (String) -> String,
    private val endings: List<String>,
    private val questionEndings: List<String>,
    val parts: List<Speech> = emptyList(),
) {
    PIRATE(
        wordsOf(
            """
            you ye, your yer, yours yers, yourself yerself, yourselves yerselves, my me, mine me own, myself meself,
            you're ye be, you've ye've, you'll ye'll, you'd ye'd, i'm I be, we're we be, they're they be,
            am be, is be, are be, isn't ain't, aren't ain't, hasn't ain't, haven't ain't, it's 'tis,
            the th', of o', and an', for fer, old ol', to t', there thar, where whar, never ne'er, ever e'er, over o'er,
            before afore, between betwixt, yes aye, yeah aye, yep aye, yup aye, ok aye, okay aye, nope nay,
            hello ahoy, hi ahoy, hey ahoy, stop avast, wow shiver me timbers, omg shiver me timbers, damn blimey,
            friend matey, friends mateys, buddy matey, bro matey, dude matey, mate matey, guys mateys, folks mateys,
            boy lad, boys lads, girl lass, girls lasses, kid sprog, kids sprogs, boss cap'n, captain cap'n, sir cap'n,
            team crew, group crew, idiot landlubber, idiots landlubbers, fool scallywag, fools scallywags, enemy scurvy dog,
            money doubloons, cash doubloons, beer grog, beers grog, food grub, drunk three sheets t' th' wind,
            floor deck, toilet head, bathroom head, bed hammock, knife cutlass, song shanty, songs shanties,
            talk parley, talking parleyin', steal plunder, stole plundered, stolen plundered,
            """,
        ),
        { word -> if (word.endsWith("ing") && word.dropLast(3).any { it in "aeiouy" }) word.dropLast(1) + "'" else word },
        listOf(", arr", ", matey", ", me hearties", ", yo ho ho", ", by Davy Jones"),
        listOf(", savvy", ", matey", ", arr"),
    ),
    UWU(
        wordsOf(
            """
            you yuw, my mwy, is iz, the da, this dis, that dat, these dese,
            those dose, them dem, they dey, there dere, then den, with wif, what w-wat, but b-but, please pwease,
            sorry s-sowwy, thing fing, things fings, think fink, thank fank, thanks fankies, nothing nyuffin,
            something sumfing, hi hai, hey haii, bye bai bai, yes yesh, yeah yesh, okay okie, ok okie, good gud, small smol,
            little smol, cute kawaii, friend fwen, friends fwens, dog doggo, dogs doggos, cat kitty, cats kitties,
            food nom noms, eat nom, hug huggies, hugs huggies, tired sweepy, sleepy eepy, omg owo, lol hehe, haha hehe,
            """,
        ).mapValues { (_, value) -> value.replace('r', 'w') },
        { word ->
            word.replace("love", "wuv").replace(BEFORE_VOWEL, "ny").replace('r', 'w').replace('l', 'w')
        },
        listOf(" uwu", " owo", " >w<", " ^w^", " nya~", " :3", " *nuzzles*"),
        listOf(" owo", " uwu", " >w<"),
    ),

    /** A pirate says it, but how it sounds is UwU. */
    PIRATE_UWU(PIRATE, UWU, "the da, hello ahoyy, hi ahoyy, hey ahoyy, yes aye aye, please pwease matey, treasure shiny tweasuwe, enemy scuwvy doggo, wow wow, pwning pwnin'");

    /**
     * Mixes two others: the [first] one chooses the words, and the [second] one how they sound.
     *
     * @param words what becomes of single words instead. "Wow" stays, because "low" sounds like that too.
     */
    constructor(first: Speech, second: Speech, words: String) : this(
        wordsOf(words), { first.thenIn(second, it) }, mixed(first.endings, second.endings), mixed(first.questionEndings, second.questionEndings),
        listOf(first, second),
    )

    private val known: Set<String> = parts.flatMapTo(words.keys.toHashSet()) { it.words.keys }

    /** All words that this makes of others or adds, so they are fine already. */
    private val own: Set<String> = known.map(::said).flatMapTo(HashSet()) { value -> value.split(' ').filter { it == value || it !in known } } +
        (endings + questionEndings).flatMap { ending -> WORD.findAll(ending.lowercase()).map { it.value } }.filter { it !in known }

    private val allEndings = (parts + this).flatMap { it.endings + it.questionEndings }.map { it.trim(' ', ',') }

    private fun said(plain: String) = words[plain] ?: rule(plain)

    /** Short words stay as this one says them, because nobody would recognize "ye" or "arr" with other letters. */
    private fun thenIn(second: Speech, word: String): String {
        val first = said(word)
        if (first == word) return second.said(word)
        return first.split(' ').joinToString(" ") { if (it.count(Char::isLetter) <= MOST_KEPT) it else second.said(it) }
    }

    /** The ones that are no mixes, which make this one up. */
    val basics: Set<Speech> get() = parts.toSet().ifEmpty { setOf(this) }

    /** What becomes of [word], with the same capitals. Names like "iPhone" and whatever is not only letters stay. */
    fun speak(word: String): String {
        if (word.length < 2 || word.any { !it.isLetter() && it != '\'' && it != '’' }) return word
        val letters = word.filter { it.isLetter() }
        val isLoud = letters.length > 1 && letters.all { it.isUpperCase() }
        if (!isLoud && word.drop(1).any { it.isUpperCase() }) return word
        val plain = word.lowercase().replace('’', '\'')
        if (plain in own) return word
        val spoken = said(plain)
        return when {
            spoken == plain -> word
            isLoud -> spoken.uppercase()
            word.first { it.isLetter() }.isUpperCase() -> {
                val first = spoken.indexOfFirst { it.isLetter() }
                spoken.replaceRange(first, first + 1, spoken[first].uppercase())
            }
            else -> spoken
        }
    }

    /** What to add to the end of [sentence], or null for about every other one. The same sentence always gets the same. */
    internal fun endingFor(sentence: String, isQuestion: Boolean): String? {
        val said = sentence.trim().lowercase()
        return if (said.count { it == ' ' } == 0) null else endingFor(said, isQuestion, seed = said)
    }

    /** @param seed the same one always gets the same ending */
    private fun endingFor(said: String, isQuestion: Boolean, seed: String): String? {
        val number = seed.hashCode().mod(1000)
        val some = if (isQuestion) questionEndings else endings
        return some[number / 2 % some.size].takeIf { number % 2 == 0 && allEndings.none(said::endsWith) }
    }

    /**
     * All of [text] in this speech, with endings for some sentences. A sentence that grows keeps its ending, so that this
     * can be shown while it is typed. A text that is in this speech already stays as it is.
     */
    fun say(text: String): String {
        val changes = changesIn(text)
        if (changes.isEmpty() && WORD.findAll(text).any { it.value.lowercase() in own }) return text
        val added = SENTENCE.findAll(text).mapNotNull { found ->
            val sentence = found.value
            val said = sentence.trimEnd { !it.isLetterOrDigit() && it != '\'' }
            val words = said.trim().lowercase().split(WHITESPACE)
            // what ends in an address or a name would become another one
            if (words.size < LEAST_WORDS || words.last().any { it in JOINS }) return@mapNotNull null
            val isQuestion = '?' in sentence.drop(said.length)
            val place = found.range.first + said.length
            val seed = words.take(SEED_WORDS).joinToString(" ")
            endingFor(words.joinToString(" "), isQuestion, seed)?.takeIf { words.last() !in it }?.let { TextChange(place, place, it) }
        }
        // the word before an ending comes first
        return (changes + added).sortedBy { it.end }.reversed().fold(StringBuilder(text)) { said, it -> said.replace(it.start, it.end, it.text) }.toString()
    }

    /** What to change in all of [text]. Leaves alone what belongs to web addresses and the like. */
    fun changesIn(text: String): List<TextChange> = WORD.findAll(text).mapNotNull { found ->
        val (start, end) = found.range.first to found.range.last + 1
        val isPart = text.getOrNull(start - 1)?.let { it in JOINS || it.isDigit() } == true ||
            text.getOrNull(end)?.let { it in JOINS && text.getOrNull(end + 1)?.isLetterOrDigit() == true || it.isDigit() || it == '@' } == true
        speak(found.value).takeIf { !isPart && it != found.value }?.let { TextChange(start, end, it) }
    }.toList()

    companion object {
        /** What mixes all of [parts], or the only one of them. Null if there is nothing like that. */
        fun of(parts: Set<Speech>) = entries.find { it.basics == parts }

        private const val MOST_KEPT = 3

        /** Shorter sentences get no ending. */
        private const val LEAST_WORDS = 3

        /** How many words at the start of a sentence choose its ending. */
        private const val SEED_WORDS = 2
        private val WHITESPACE = Regex("\\s+")

        /** Up to the marks at its end. A period in the middle of an address is not one. */
        private val SENTENCE = Regex("""\S.*?(?:[.!?…]+(?=\s|$)|$)""", RegexOption.MULTILINE)

        /** What is in the middle of web addresses, names of files and stuttered words. */
        private const val JOINS = "@#./_\\-:"
    }
}

/** Here because the speeches need it while they are made. */
private val WORD = Regex("""\p{L}[\p{L}'’]*""")

/** An "n" that sounds like the one in "nya". Not in "one", where the "e" is silent. */
private val BEFORE_VOWEL = Regex("n(?=[aou]|[ei].)")

/** Each of [first] with each of [second], in an order that doesn't repeat itself soon. */
private fun mixed(first: List<String>, second: List<String>) =
    second.indices.flatMap { shift -> first.indices.map { first[it] + second[(it + shift) % second.size] } }

private fun wordsOf(text: String) = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    .associate { it.substringBefore(' ') to it.substringAfter(' ') }

/**
 * Lets [engine] find out what was meant, and turns that into [speech]. The [engine] only knows English, so it is told what
 * the words before were in that.
 */
class SpeakingEngine(private val engine: SuggestionEngine, val speech: Speech) : SuggestionEngine by engine {
    /** The English for what was said lately, in lowercase. Several threads can ask. */
    private val meanings = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, String>) = size > MOST_MEANINGS
    }

    override val teaches get() = false

    override fun suggest(touches: List<Touch>, before: String, limit: Int): Suggestions {
        val typed = textOf(touches)
        val found = engine.suggest(touches, meaningOf(before), limit)
        val correction = speak(found.correction ?: typed).takeIf { it != typed }
        return Suggestions((listOfNotNull(correction) + found.words.map(::speak)).distinct().take(limit), correction)
    }

    override fun rejoin(first: List<Touch>, space: Touch, second: List<Touch>, before: String) =
        engine.rejoin(first, space, second, meaningOf(before))?.let(::speak)

    override fun revise(words: List<FinishedWord>, before: String, ends: Boolean): List<String?> {
        val meant = words.map { word ->
            val typed = textOf(word.touches)
            word.copy(shown = if (typed.isNotEmpty() && speech.speak(typed) == word.shown) typed else meaningOf(word.shown))
        }
        val revised = engine.revise(meant, meaningOf(before), ends)
        return words.indices.map { index ->
            val isDecided = words[index].touches.isEmpty() && words[index].path.isEmpty()
            speak(revised.getOrNull(index) ?: meant[index].shown).takeIf { !isDecided && it != words[index].shown }
        }
    }

    /** Only says something at the end of a sentence. What the engine calls wrong is the whole point of this. */
    override fun mend(text: String, ends: Boolean): List<TextChange> {
        if (!ends) return emptyList()
        val said = text.trimEnd { !it.isLetterOrDigit() && it != '\'' }
        // behind anything else, it would be part of that
        if (text.drop(said.length).any { it !in ENDS }) return emptyList()
        val sentence = said.substring(said.indexOfLast { it in ENDS } + 1)
        val ending = speech.endingFor(meaningOf(sentence), isQuestion = '?' in text.drop(said.length)) ?: return emptyList()
        if (ending.trim(' ', ',') in sentence.lowercase()) return emptyList() // no "me matey, matey"
        val start = said.indexOfLast { it.isWhitespace() } + 1
        return listOf(TextChange(start, said.length, said.substring(start) + ending))
    }

    override fun glide(path: List<PathPoint>, capitals: Capitals, before: String, limit: Int): List<String> {
        val found = engine.glide(path, capitals, meaningOf(before), limit)
        // the plain word comes second, because backspace removes a glided word instead of bringing it back
        return (found.take(1).flatMap { listOf(speak(it), it) } + found.drop(1).map(::speak)).distinct().take(limit)
    }

    override fun glideSentence(path: List<PathPoint>, capitals: Capitals, before: String) =
        engine.glideSentence(path, capitals, meaningOf(before)).let { found ->
            found.copy(words = found.words.map { it.copy(text = speak(it.text)) })
        }

    override fun next(before: String, capitals: Capitals, limit: Int) =
        engine.next(meaningOf(before), capitals, limit).map(::speak).distinct()

    /** Nothing that is said for fun is worth learning. */
    override fun knows(word: String) = true

    override fun isSlip(word: String, before: String) = false

    /** [text] in English, as far as this has said it lately. */
    fun meaningOf(text: String): String = synchronized(meanings) {
        SAID.replace(text) {
            val meaning = meanings[it.value.lowercase()]
            if (meaning != null && it.value.any(Char::isUpperCase)) meaning.replaceFirstChar(Char::uppercaseChar) else meaning ?: it.value
        }
    }

    private fun speak(text: String): String = text.split(' ').joinToString(" ") { word ->
        speech.speak(word).also { if (it != word) synchronized(meanings) { meanings[it.lowercase()] = word.lowercase() } }
    }

    private fun textOf(touches: List<Touch>) = touches.joinToString("") { it.typed.toString() }

    private companion object {
        const val MOST_MEANINGS = 500
        const val ENDS = ".!?…\n"
        val SAID = Regex("""['\p{L}][\p{L}'’-]*""")
    }
}
