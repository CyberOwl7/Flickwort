<div align="center">

<img src="docs/images/logo.svg" width="120" alt="Flickwort's logo: a dark green key with an F drawn in one stroke">

# Flickwort

**A clean Android keyboard that fixes your typos and keeps what you type on your phone.**

English · German · Dutch · Spanish · Russian · Afrikaans · [more as requested](https://github.com/CyberOwl7/Flickwort/issues)

[**Download**](https://github.com/CyberOwl7/Flickwort/releases/latest) · [Which one should I get?](#which-one-should-i-get) · [How to install it](#how-to-install-it) · [What it can do](#what-it-can-do)

</div>

| Fixes typos | Checks the whole text | Finds emojis | Looks the way you like |
| :---: | :---: | :---: | :---: |
| <img src="docs/images/suggestions.png" width="200" alt="Someone typed 'I see teh', and the keyboard offers 'the'"> | <img src="docs/images/text-check.png" width="200" alt="A list of three corrections for a sentence, with a button to fix all of them"> | <img src="docs/images/emojis.png" width="200" alt="Emojis in place of the letters"> | <img src="docs/images/appearance.png" width="200" alt="The settings for themes and key designs"> |

<div align="center">

**Draw a line through the letters, and the word is there**

<img src="docs/images/gliding.gif" width="320" alt="A finger glides over the keys without lifting inside a word, and writes 'See you tomorrow evening'">

</div>

Flickwort is free, has no ads and needs no account. It works on phones and tablets with Android 10 or later, but not on iPhones.

## Which one should I get?

There are two versions: **Flickwort**, and **Flickwort (AIO)**, which is short for "all in one". **Both type, correct and glide in exactly the same way.** They only differ in how they get languages and updates.

> [!TIP]
> **Not sure? Take Flickwort.** It is the smaller download and keeps itself up to date.

| | **Flickwort** | **Flickwort (AIO)** |
| --- | --- | --- |
| **In short** | Small, and gets what it needs from the internet | Everything in one big app that can never go online |
| **Take it if** | you want to install it once and not think about it again | you want no internet access at all, or have no connection later |
| **New versions** | Come by themselves, once you have allowed it | You download and install each one yourself |
| **Languages** | English is there from the start. Tap another one to download it. More as requested | All six are there from the start. More as requested |
| **Translating a text** | Works after a download for each language. You can also connect a service such as DeepL | Works right away, without any download |
| **Can it go online?** | Yes, to download languages and new versions. What you type is not sent along, unless you connect a translation service | No. Android itself blocks it |
| **Download size** | About 47 MB, plus 17 to 33 MB for each language you add | About 455 MB |
| **The file to download** | `Flickwort-….apk`, without "AIO" in the name | `Flickwort-…-AIO.apk` |

**Can I change my mind later?** Yes, but they are two separate apps. You can even have both. The words that one has learned and the settings you made do not move to the other.

**What is a preview?** A [preview](https://github.com/CyberOwl7/Flickwort/releases/tag/preview) is the newest state of Flickwort, before it becomes a proper version. It is for people who like to try things early: it can have mistakes, and it never updates itself. If you just want a keyboard, skip it.

## How to install it

1. On your phone, open the [download page](https://github.com/CyberOwl7/Flickwort/releases/latest). Scroll to **Assets** and tap the list if it is closed.
2. Tap the file [you chose](#which-one-should-i-get). The one that ends in `-AIO.apk` is Flickwort (AIO), the other one that ends in `.apk` is Flickwort. You don't need any of the other files.
3. Open the file when it has arrived. Flickwort is not from the Play Store, so Android may ask whether your browser may install apps. Allow it, go back and tap **Install**.
4. Open Flickwort. It shows you two steps: turn it on, and switch to it. Android warns there that a keyboard can read what you type. It says that about every keyboard you add. [What Flickwort does with it](#your-privacy) is below.

To go back to your old keyboard, hold the space bar and pick it.

**If you took Flickwort:** open its settings, then Languages, and tap the ones you write in to download them. To let new versions install themselves, tap **Allow updates** under About. Before Android 12, Flickwort downloads them, and its first page offers to install them.

**If you took Flickwort (AIO):** look at the [download page](https://github.com/CyberOwl7/Flickwort/releases/latest) now and then. Install a new version right over the old one. Your words and settings stay.

**To underline mistakes in other apps too:** open Typing in Flickwort's settings, tap Spell checker and choose Flickwort. If that opens another page, search your phone's settings for "spell checker". Android only asks for it while the phone's language is one that Flickwort knows.

## What it can do

- **Fixes typos** when it is certain, and brings your word back with backspace.
- **Understands the sentence**, so it also finds right words in the wrong place, missing commas and missing question marks.
- **Lets you glide** from letter to letter instead of tapping.
- **Notices which language you write in**, and corrects in that one. Only Russian needs a tap on the globe key, because it has keys of its own.
- **Translates** your text before you send it.
- **Works without internet**, including the correction and the translation, once the languages are on your phone.

Tap a heading for all the details. They describe the newest preview, so a few things may only reach the download page with the next version.

<details>
<summary><b>Typing and correcting</b></summary>

- **Fixes typos, not you.** Flickwort weighs where your taps landed, how common a word is and what the sentence says. It changes a finished word only when one other word clearly wins. The next words can also show that an earlier one was a slip, as in "a god job". A space that landed inside a word or a letter too early is put right too, as in "ti me" and "th ecat". Backspace once deletes the space, so you can add a period, and twice brings yours back. You can change that under Typing. It learns the words that only you use, but not the slips you keep making.
- **Reads the sentence while you type.** Every new word can show that an earlier one is wrong, however far back it is: "an" becomes "a" before "feature", "Phones ringing" becomes "Phone's ringing", and "das" becomes "dass" before "er kommt". This only happens when Flickwort is certain, only to what you just typed, and the undo arrow brings your word back. You can turn this off under Typing.
- **Checks the whole text.** Tap the lines with the check mark above the keys, and Flickwort lists what to fix in the text field: spelling, wrong forms, missing and extra words, word order, commas, quotation marks and capitals. For a misspelled word it only offers what fits the sentence. Tap a line to fix it, or fix all at once. One tap on the arrow takes all of that back. A small neural network on your phone does this for English, German, Spanish, Russian and Afrikaans, so your text goes nowhere. In Spanish, it also puts in the "¿" and "¡" that are missing. In Dutch, it only finds misspelled words so far.
- **Puts the question mark for you.** Type "how are you" and tap the period key, and it becomes "how are you?". Two quick spaces do the same. Flickwort only does it when it is certain, and backspace right after brings the period back. You can turn this off under Typing.
- **Adds the commas you skip.** Type "ich glaube dass" and a space, and it becomes "ich glaube, dass". The comma comes with the word that needs it or a few words later, and only when Flickwort is certain. It is strongest in German and Russian, where the rules are clear, and does nothing in Dutch yet. The undo arrow removes it for good. You can turn this off under Typing.
- **Knows what comes next.** After a word, Flickwort offers three words that may follow, and from the first letter on it offers the ones that fit what you typed. It learns from what you write which ones you use. It only keeps words that it knows, never numbers or codes, and nothing from passwords or private tabs. You can turn this off or start over under Typing.
- **Checks spelling everywhere.** Flickwort is also a spell checker for Android. It underlines misspelled words in the text fields of other apps, and right words in the wrong place, as in "a god job". It reads each sentence in the language it is in, and works with any keyboard. For apps that never underline anything, the keyboard itself can count the mistakes while you write.
- **Accents where you expect them.** Hold a letter and slide to é, ñ, ø and others. Flickwort knows words like "café" and leaves names like "Zoë" as you wrote them. In Afrikaans, "ê" and "ë" come first, and "'n" gets its apostrophe by itself when you type "n". In Spanish, "¿" and "¡" are on the keys with "?" and "!", and in Russian, "ё" is on "е" and "ъ" is on "ь". Whether you write "ё" is up to you.
- **Your own shortcuts.** Set "mfg" to become "Mit freundlichen Grüßen", or a few letters to become your address. Type them and a space, and the whole text is there. Backspace twice brings the letters back. Add them under Typing.
- **Never see a word again.** Hold a suggestion to hide it for good. To see it again, open your learned words under Typing.
- **Swears if you do.** Rude words can be glided, suggested and corrected like any other. You can turn that off under Typing. Slurs against groups of people are never offered, only left alone when you type them.
- **A report only you can see.** Turn on the typing report under Typing, and Flickwort notes which corrections you undo and which words you fix by hand, so you can see what it gets wrong for you. It is off until you turn it on, only has single words, stays on your phone, and is never in backups. You can remove single words, share the rest, or delete it all.

</details>

<details>
<summary><b>Gliding and gestures</b></summary>

- **Tap or glide.** Draw a line through the letters of a word without lifting your finger. Words that are made of two, like "changelog", work even if no list has them. The sentence helps to pick the right word, and spaces come by themselves. To replace a word, tap inside it and glide the new one.
- **Keep gliding (experimental).** Turn on "Glide without lifting" under Gestures to write a whole sentence in one stroke. Just glide on from word to word: Flickwort finds out by itself where each one ends. What it reads shows live above the keys, with the grammar put right, and is written when you lift your finger.
- **Gestures instead of extra buttons.** Slide along the space bar to move the cursor, slide left from backspace to delete whole words (or keep holding it, which goes on by words after a moment), flick down on a letter for the symbol in its corner, flick up on the ?123 key for a number pad, and tap an earlier word to see what else it could be. With shift on, a slide along the space bar selects text. Each can be turned off.

</details>

<details>
<summary><b>Languages and translation</b></summary>

- **Knows your language.** Turn on two or all of English, German, Dutch, Spanish, Russian and Afrikaans ([more as requested](https://github.com/CyberOwl7/Flickwort/issues)), and just write. After a few words Flickwort knows which one it is, and from then on it only suggests and corrects words of that language, until the keyboard closes. The space bar shows which one, and the globe key next to it changes it. If you mix languages within a sentence, choose Mix under Languages, and every word can be in any of them. Or let only the globe key decide. If you write in one of them most of the time, put it at the top of the order there, and Flickwort settles on it sooner, or prefers its words if you mix. Russian has letters of its own, so the globe key switches to its keys, and it never mixes with the others. The settings are in all six languages too.
- **One layout for all of them.** Used to QWERTY? Turn on "Same keys in every language" under Languages, and the letters stay where they are when you write German. Just type the plain letter: "fur" becomes "für" and "strase" becomes "Straße". Where both are words, as with "schon" and "schön", the sentence decides. This works for typing and gliding.
- **Translates what you wrote.** Hold the lines with the check mark above the keys, and the text field shows up in another language, or only what is selected. Tap the translation to put it in place of your text, and tap undo to go back. In an empty field, you can translate what you copied. Your phone does it by itself, with the neural networks that Mozilla made for Firefox: English, German, Dutch, Spanish, Russian and Afrikaans, each to the others. In the regular Flickwort, but not in [Flickwort (AIO)](#which-one-should-i-get), you can also use DeepL, Microsoft, Google or your own LibreTranslate server, with a key of your own.
- **Speaks your slang.** Turn on word packs under Languages, for each language on its own: Gaming, Twitch, Internet slang, Anime and manga, and Programming and tech. Flickwort then suggests these words, glides them, fixes typos in them, and no longer turns "gespawnt" into "gespannt". Emotes get the capitals they need to work, so "monkas" becomes "monkaS".
- **Shows what it becomes while you type.** Tap the speech bubble among the tools above the keys, and write as always. Your text shows up above the keys in the language you pick, so you can read it before you send it. Tap "Use" to put it in place of your text. If the enter key sends your message, its first press does that, and the second one sends. The magic wand next to the speech bubble changes a text that is already there at once, or only what is selected. If you use a service such as DeepL, it only gets your text when you tap the preview or the wand, unless you allow more under Translation.
- **Talks like a pirate.** Just for fun, there are Pirate and UwU, and you can mix them. "Hello my friend, are you looking for the treasure?" becomes something like "Ahoy me matey, be ye lookin' fer th' treasure, savvy?", "Hewwo mwy fwen, awe yuw wooking fow da tweasuwe owo?" or, with both, "Ahoyy me matey, be ye wookin' fer da shiny tweasuwe, arr uwu?". Pick them in the same preview, or turn them on under Languages to get there with the globe key. You write normal English, or another of your languages that your phone can translate first. If you would rather see every word change as you type it, turn off "Show it before it goes in" under Languages.

</details>

<details>
<summary><b>Copy, paste, undo, emojis and logins</b></summary>

- **Undo.** The arrow above the keys takes back the last word, correction or deletion, and then the ones before.
- **Paste with one tap.** A text you just copied shows up above the keys until you start to type. Passwords stay hidden there, and number fields only offer numbers. You can turn it off.
- **Select, cut, copy and paste without long presses.** Tap the small arrow next to the suggestions, or just select text, and tools take their place. Select picks the word at the cursor, then the sentence, the paragraph and everything with each further tap. The arrows move word by word, and make a selection larger or smaller. Hold copy to add to what you copied last, and hold paste for everything you copied lately. Undo brings back what you cut. The text cursor among the tools opens Text editing: large keys in place of the letters, which move the cursor by a character, a word or a line, and go on while you hold them. After a tap on Select in their middle, they select on the way. If you use the tools a lot, give them a bar of their own above the suggestions, choose which ones you want, or turn them off, all under Copy and paste.
- **Emojis and what you copied.** All emojis of your phone, with the ones you use at the front. Tap the magnifier to find one by what it is called, in any of your languages, also with typos. Next to them is what you copied in the last hour, and the texts you pinned. Hold the smiley to get there right away. Only pinned texts are stored, passwords that an app marks as secret are never remembered, and nothing shows while the phone is locked. You can turn the history off.
- **Your logins above the keys.** In a login field, the logins from your password manager take the place of the suggestions, and one tap fills them in. This needs Android 11 or later and a password manager that is turned on in your phone's settings. Android draws the logins itself, so Flickwort never sees them.

</details>

<details>
<summary><b>Look, size and accessibility</b></summary>

- **Settings you can find.** Type what you are looking for on the first page, such as "vibrate" or "number", and go right to that setting. The small keyboard at the top of each page opens a place to type, so you feel every change right away.
- **Looks the way you like.** 13 themes, one of them made from your wallpaper and one with high contrast, and 6 key designs. Each has a light and a dark side, following the system or fixed. The dark side is pure black, which suits OLED screens, or a dark shade of the theme if you prefer. The two themes with a gradient keep it. With gesture navigation on Android 15 or later, you can also hide the bar that Android puts below the keys.
- **For every pair of eyes and hands.** The letters on the keys and the words above them follow the font size of your phone, or a size that you choose under Appearance. If your fingers need longer to leave a key, make the hold time longer under Sound and touch. With a screen reader such as TalkBack, every key, suggestion and button is read aloud, and accents and what a key does when you hold it are in the list of actions. On low screens, the keyboard leaves about a third to the app.
- **Within reach of one thumb.** Hold the enter key, and the keyboard shrinks to one side of the screen. The buttons next to it move it to the other side or make it wide again.
- **Keys where your fingers want them.** Under Appearance, Size and spacing, you set how high the keys are, how much space is between them and between the rows, how far they stay away from the sides of the screen, and how far up they are. Start from a quick choice such as "Roomy" and see every change right away. A tap between two keys counts for the closest one, and a palm that rests in the space around the keys types nothing.
- **Split for both thumbs.** On a tablet, an unfolded phone or a phone held sideways, a button above the keys puts them into two halves. Letters in the middle, such as G and V, are on both, and you can glide from one half to the other. Upright, sideways, folded and unfolded, each remembers what you chose.
- **Numbers within reach.** A number pad is one flick away, and comes by itself where an app asks for a number, a phone number or a date. It always has a period and a comma, and ABC takes you to the letters. If you type many, turn on a number row that always stays above the letters.

</details>

## Your privacy

- **What you type stays on your phone.** Correcting, suggesting and translating all happen there.
- **There is one exception, and only you can turn it on.** In the regular Flickwort, you can choose a translation service such as DeepL, Microsoft, Google or your own LibreTranslate server, and enter your key for it. From then on, Flickwort sends it the text each time you open the translation, or tap the preview or the magic wand. Only if you also allow it under Translation, it gets what you write in the preview while you type. The keyboard shows the name of the service, and lets you switch back to your phone.
- **Passwords are not learned**, and neither is what you write in private tabs.
- **Backups are up to you.** Android only copies your learned and hidden words, your shortcuts and your settings into backups or to a new phone if you allow it. What the next words are learned from, your typing report and your keys for translation services are never copied.

<details>
<summary><b>For those who want to know exactly</b></summary>

**Flickwort (AIO)** asks for no permission at all, so Android refuses it any connection. The build stops if that ever changes.

**Flickwort** has the internet permission, and everything that uses it goes through [one short file](app/src/online/kotlin/io/github/cyberowl7/flickwort/Network.kt). It fetches languages and new versions from this repository's releases, and sends nothing about you or your phone along. GitHub sees your IP address, as any website does.

- Languages are downloaded when you tap them. Only two downloads start by themselves, and both wait for Wi-Fi: new versions, which Flickwort looks for once a day and which you can turn off under About, and languages that are turned on but missing, for example on a new phone.
- A language is only used if it is exactly the file that the app was built with. Android only installs an update that is signed with the same key.
- To translate on the phone, each language takes another 47 MB or so. Languages and translations can be deleted again.
- Texts go to a translation service straight from your phone, over an encrypted connection. Your key for it is stored where only Flickwort can read it.

They are separate apps so that an update can never bring the internet permission to Flickwort (AIO).

**Previews** are `flickwort-preview.apk` and `flickwort-preview-AIO.apk`. They are signed with a key that is public in this repository, so only install ones you got from here or built yourself. They install next to the proper version, not over it, and share no words or settings with it.

</details>

## Build it yourself

Flickwort is written from scratch in Kotlin and Rust. [How Flickwort is built](docs/development.md) explains the folders, the scripts, the tests, releases and where the word data comes from.

## License

Flickwort is free software under the [GNU General Public License v3.0](LICENSE). The word data, the networks that translate and the libraries in the app have [their own sources and terms](app/src/main/assets/licenses).
