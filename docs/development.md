# How Flickwort is built

This page is for people who want to build or change Flickwort. To just use it, see [the front page](../README.md).

## Folders

| Folder | What it does |
| --- | --- |
| `app` | The keyboard, its setup and its settings. Kotlin, with a custom view for the keys and Jetpack Compose for the rest |
| `typing` | What key presses do to the text. Kotlin without Android, so its tests run anywhere |
| `engine` | Turns taps and glides into ranked words. Rust, called through a thin JNI layer |

What only one edition does is in `app/src/online` for the regular Flickwort and in `app/src/offline` for Flickwort (AIO), everything else in `app/src/main`. The build stops if Flickwort (AIO) asks for any permission, also if a library brings it.

## Scripts

The scripts in `scripts/` do the usual jobs with one click. Double-click the `.cmd` files on Windows. On Linux and macOS run the `.sh` files, which need PowerShell 7.

| Script | What it does |
| --- | --- |
| `Build Flickwort` | Gets the latest commits and builds the APKs of both editions into `apk/` |
| `Test Flickwort` | Runs the tests of the word engine and the app |
| `Rebuild Flickwort (all)` | Deletes all build outputs, builds the APK and runs the tests |
| `Make signing key` | Makes the private key for signed releases. It never replaces one |
| `Make signed release` | Gets the latest commits, suggests the next version and makes the APKs of both editions for others, signed with your private key, and publishes them on GitHub with the languages and translations that Flickwort downloads |
| `Send APK to phone` | Installs Flickwort (AIO) over USB or shares it over Wi-Fi, and builds it first if needed. Add `online` for the regular Flickwort |

They need [Rust](https://rustup.rs), JDK 21 or newer and the Android SDK. The scripts get Rust's Android targets and the NDK, and on Windows also Java and the SDK if they are missing.

## Releases

Phones only install an update that is signed with the same key as the app they have. `Make signing key` makes that key once, and `Make signed release` also offers to if there is none. It stays on your computer, as `flickwort-release.jks` in the folder `.android` of your user folder, with its password in `flickwort-release.password.txt` next to it. Copy both to a safe place. If they are lost, the app can never be updated again, and whoever else has them can make fake updates. Never put them in this repository.

The key is valid for 100 years. The scripts never replace a key. If you want a new one, and have not given anyone a release signed with the old one yet, rename both files and run `Make signing key` again. A phone that has a release with the old key has to uninstall it first, which deletes its words and settings.

`Make signed release` suggests the next version. Press Enter to take it, or type another one, such as `0.2.0` or `0.2.0-beta.1`, or the kind of step: `patch`, `minor`, `major`, `beta`, `rc` or `release`. It refuses a version that exists or that phones would not take as an update. Once the APKs are made, it commits the version to `main`, pushes it with a tag, such as `v0.2.0`, and publishes a release on GitHub with both APKs and the languages and translations that Flickwort downloads. If the APKs can't be made, nothing changes. If the push or the upload fails, run it again and press Enter: it finishes the same version with the same files.

The regular Flickwort takes the newest release that is not a prerelease as its update, within about a day. So whatever is published there reaches those phones by itself, and whoever has the signing key and access to the repository decides what runs on them. It needs the [GitHub CLI](https://cli.github.com), signed in with `gh auth login`.

### On GitHub

GitHub can make the release too, signed with the same key, when no computer with the key is at hand. The [Release workflow](../.github/workflows/release.yml) does the same as `Make signed release`, and the two can take turns. Open [Actions > Release](https://github.com/CyberOwl7/Flickwort/actions/workflows/release.yml), choose **Run workflow**, keep the branch `main`, and type a version or leave it empty for the next one. If `main` changes before it is published, it stops without publishing anything, and has to be started again. If it stops later, **Re-run failed jobs** finishes the same version.

It needs the key once, as two secrets of an environment:

1. Open **Settings > Environments > New environment** in the repository and name it `release`.
2. Under **Deployment branches and tags**, choose **Selected branches and tags** and add a rule for the branch `main`, so that no other branch can use the key. With **Required reviewers**, every release also waits for an approval.
3. Under **Environment secrets**, add `FLICKWORT_KEYSTORE_BASE64`. This copies its value in PowerShell on Windows:
   ```powershell
   [Convert]::ToBase64String([IO.File]::ReadAllBytes("$env:USERPROFILE\.android\flickwort-release.jks")) | Set-Clipboard
   ```
4. Add `FLICKWORT_KEYSTORE_PASSWORD` in the same place. This copies its value:
   ```powershell
   (Get-Content "$env:USERPROFILE\.android\flickwort-release.password.txt" -Raw).Trim() | Set-Clipboard
   ```

GitHub never shows a secret again, so it is no replacement for a copy of the two files. The APKs are built in a job that can't see the key, and signed in a second one. It refuses any key but the one of the earlier releases, whose certificate is in the workflow. A fork with its own key has to change `CERTIFICATE_SHA256` there.

### Versions

The version is in `version.properties`, and Android's `versionCode` follows from it. Releases are made from the newest `main`. To make signed APKs without a new version, from any branch, run `Make signed release` with `current` in a console.

A release is a separate app from a preview, so both can be installed at once. It starts without the preview's learned words, shortcuts and settings, and they stay in the preview.

To sign without the script, set `FLICKWORT_KEYSTORE_FILE` and `FLICKWORT_KEYSTORE_PASSWORD` and run `./gradlew assembleRelease`. The key's alias has to be `flickwort`.

## By hand

To run the steps yourself you need Rust with the targets `aarch64-linux-android`, `armv7-linux-androideabi` and `x86_64-linux-android`, JDK 21 or newer, and the Android SDK with the NDK version from `app/build.gradle.kts`.

```
./gradlew assemblePreview           # app/build/outputs/apk/<edition>/preview
./gradlew :typing:test              # needs only the JDK
cd engine && cargo test             # needs only Rust
tools/smoke_test.py <apk> <folder>  # types on a running emulator and saves screenshots
tools/app_test.py <apk> <folder>    # tries the same in websites, an address bar and other apps
```

## What the tests measure

`cargo test --release --test replay -- --nocapture` types whole messages with simulated mistakes and prints how many are fixed and how many words are changed wrongly. The tests fail if fewer than 80% of the typos are fixed or 3% of the changes are wrong.

`cargo test --release --test both -- --nocapture` types English, German and sentences that mix them while both languages are on, and compares that with an engine that was told the language, and with one that settles on a language like the keyboard.

`cargo test --release --test plain -- --nocapture` types German on English keys, without umlauts, and prints how many words get them back.

`cargo test --release --test gliding -- --nocapture` types with glides, with simulated paths and with 1,000 real ones from [FUTO's open collection](https://huggingface.co/datasets/futo-org/swipe.futo.org). The tests fail if the right word is the first choice in fewer than 95 of 100 real English glides or 9 of 10 German ones. `tools/swipes.py` prepares more of that collection for `FLICKWORT_SWIPES`.

`cargo test --release --test strokes -- --nocapture` does the same for whole sentences in one stroke. Nobody has recorded such strokes yet, so `tools/strokes.py` joins them from the glides of single words.

`cargo test --release --test next -- --nocapture` counts how often the next word of a message is among the three that are offered. To see how much learning helps, name files with what several people wrote in `FLICKWORT_PEOPLE_EN` and `FLICKWORT_PEOPLE_DE`, as described in the test. `cargo test --release --test offers -- --nocapture` does the same for the word that is being typed: how often it is offered after each letter, and how many taps that saves.

`cargo test --release --test packs -- --nocapture` types and glides the words of the word packs, with and without the pack. That all packs together do no harm to normal messages is a part of `replay`.

`cargo test --release --test marks -- --nocapture` ends messages with a period and counts how many questions get their question mark, and how many other sentences get one by mistake. To try it with more text, name files with one marked sentence per line in `FLICKWORT_MARKED`.

`cargo test --release --test commas -- --nocapture` types messages without their commas and counts how many come back, and how many are added where none belongs. The test fails if there is one of those. To try it with more text, name files with one sentence per line in `FLICKWORT_COMMAS`.

`cargo test --release --test grammar -- --nocapture` checks that right sentences stay as they are. To measure how many mistakes are fixed and how many fixes are wrong, name files with a wrong sentence, a tab and the right one in each line in `FLICKWORT_GRAMMAR`. `FLICKWORT_MISSPELLED` takes the same kind of files with one misspelled word per sentence, and counts how often the right word is offered.

## Where the data comes from

The data in `app/src/main/assets` and `engine/words` comes from scripts in `tools`, which need Python and the packages named in them:

- `words_en.txt` is made by `build_words.py` from [SCOWL](http://wordlist.aspell.net/) and [wordfreq](https://github.com/rspeer/wordfreq).
- `context_en.bin` says which words follow each other. It is made by `build_context.py`, which counts words in sentences from [Tatoeba](https://tatoeba.org), in the transcripts of openly licensed videos in the [Common Pile](https://huggingface.co/datasets/common-pile/youtube_filtered), and in chat messages that `chat.py` takes from the public domain [logs of Ubuntu's chat channels](https://huggingface.co/datasets/common-pile/ubuntu_irc_filtered).
- `net_en.bin` is a small neural network that sees up to eight words before a word and three behind it, and says how well the word fits there. It is made by `build_net.py` from the same texts, on the processor, in about an hour.

The word packs, `pack_<pack>_<code>.txt`, are lists in `tools/packs` that were chosen by hand. To add a word, put it there. `tools/build_packs.py` adds how common each one is, from wordfreq and from [messages in Twitch's chat](https://huggingface.co/datasets/lparkourer10/twitch_chat), and `tools/build_packs.py --emotes` shows which popular emotes are missing. A new pack also needs an entry in `WordPack.kt`.

The networks that translate, `translate_<from>_<to>.model`, are not in this repository. `app/translations.txt` says where each one is on [Mozilla's server](https://github.com/mozilla/translations) and what its SHA-256 is, and the build downloads them once and keeps them in Gradle's own folder. There is a pair for each language, to English and back, and all other translations go by way of English. To add a language, add its lines there and its code to `translatedLanguages` in `app/build.gradle.kts`. The engine can read all of Mozilla's networks of the kind "base-memory". Flickwort's own code in `translate.rs` runs them. They are compressed in the APK, because they are only in memory while someone translates.

`marks.bin` is another small network, for English and German at once, that tells questions from other sentences. It is made by `tools/build_marks.py` from texts of the same sources, on the processor, in about 20 minutes. `commas.bin` is of the same kind and finds missing commas. It is made by `tools/build_commas.py`, which also learns from speeches and from the minutes of the Bundestag, in about half an hour.

`grammar.bin` is a larger network, also for English and German, that reads a whole sentence and says what to change in it. It is made by `tools/build_grammar.py`, on a graphics card, in about seven hours. A network four times as large, which stays on the computer, learns first and then teaches it. It learns from right sentences that the script puts mistakes into, as often as people make them, and in English also typical ones like "I look forward to meet you" (`tools/grammar/typical.py`). The sentences come from Tatoeba, from questions, news and videos in the Common Pile, and from speeches, minutes, travel guides and news in German Commons. More wrong sentences and their corrections, and how often people make which mistake, come from [C4_200M](https://github.com/google-research-datasets/C4_200M-synthetic-dataset-for-grammatical-error-correction) and [Falko-MERLIN](https://github.com/adrianeboyd/boyd-wnut2018). Which forms a word has comes from [LemmInflect](https://github.com/bjascob/LemmInflect) and LanguageTool's [German dictionary](https://github.com/languagetool-org/german-pos-dict). Spanish, Russian and Afrikaans have such files of their own, `marks_es.bin`, `commas_ru.bin` and so on, so that the regular Flickwort only downloads them with the language. The scripts say at the top what those are made from.

`engine/mistakes/mistakes_<code>.tsv` lists mistakes that are known word by word, such as "bare with me", for what the networks miss. The lists are made by `tools/build_mistakes.py` from `tools/known_mistakes_<code>.tsv` and the rules of [LanguageTool](https://github.com/languagetool-org/languagetool), without the ones that find something in right sentences. To add a mistake, put it in `tools/known_mistakes_<code>.tsv` and run the script. [Oopskey](https://github.com/CyberOwl7/Oopskey), the checker for Windows, uses the same lists and the same engine, so it gets everything that is added here.

`engine/flickwort-engine/src/glide.bin` is another one, which says which keys a gliding finger meant. It only sees how the finger moves, so it works for every language and layout. It is made by `tools/build_glide.py` from about a million glides of [FUTO's open collection](https://huggingface.co/datasets/futo-org/swipe.futo.org), on the processor, in about 35 minutes. The people whose glides tune and test the engine are left out. `strokes.bin` next to it is the same network after it has also learned from strokes of several words.

The German word list, `words_de.txt`, is made by `tools/build_words_de.py` from [wordfreq](https://github.com/rspeer/wordfreq) and [igerman98](https://www.j3e.de/ispell/igerman98/). `context_de.bin` and `net_de.bin` are made by `tools/build_context.py` and `tools/build_net.py` as well, from the German sentences of Tatoeba and the speech in [German Commons](https://huggingface.co/datasets/coral-nlp/german-commons). They also show which words are written with a capital, and where. The Dutch word list, `words_nl.txt`, is made by `tools/build_words_nl.py` from wordfreq and the list of [OpenTaal](https://github.com/OpenTaal/opentaal-wordlist), and `context_nl.bin` and `net_nl.bin` are made from the Dutch sentences of Tatoeba and the speech in [MOSEL](https://huggingface.co/datasets/FBK-MT/mosel). No network for whole sentences has learned Dutch, which `no-grammar` in the line with "@" at the end of its word list says, so nothing uses one for Dutch sentences. `words_es.txt` and `words_ru.txt` are made by `tools/build_words_es_ru.py` from wordfreq and the spelling dictionaries of [RLA-ES](https://github.com/sbosio/rla-es) and Alexander Lebedev, and their contexts and networks from Tatoeba, from Wikipedia and from captions in [YODAS](https://huggingface.co/datasets/espnet/yodas), which `tools/open_texts.py` reads. `words_af.txt` is made by `tools/build_words_af.py` from LibreOffice's [spelling dictionary](https://github.com/LibreOffice/dictionaries/tree/master/af_ZA). How common each word is comes from Afrikaans pages in [FineWeb-2](https://huggingface.co/datasets/HuggingFaceFW/fineweb-2), from subtitles in [FrequencyWords](https://github.com/hermitdave/FrequencyWords), and from Tatoeba and Wikipedia, because wordfreq has no Afrikaans. Its context and networks are made from the same texts without the subtitles. `emojis.txt` is made by `tools/build_emojis.py` from the list of the Unicode Consortium, and the `emoji_words_<code>.txt`, which the emoji search uses, by `tools/build_emoji_words.py` from its [CLDR](https://github.com/unicode-org/cldr) data. To add a language, give it a word list, emoji words and an entry in `Language.kt`. The texts of the app are separate: `values/strings.xml` and one `values-<code>/strings.xml` per language, which also has to be named in `locales_config.xml` and `app/build.gradle.kts`. A missing translation makes `lintOfflinePreview` or `lintOnlinePreview` fail. To let the online edition download the language instead of bringing it along, add it to `downloadedLanguages` in `app/build.gradle.kts`. A `context_<code>.bin` and a `net_<code>.bin` are optional. The same goes for its `marks`, `commas` and `grammar` files, but without them, its word list needs `no-grammar` in the line with "@". `Words::parse` in `words.rs` says what else that line can have.

## How it stays fast

The build turns the word lists into `words_en.bin` and so on. The engine uses these and the other `.bin` files right from the APK, which is why they are not compressed there. So the languages are ready at once, and Android can drop their data from memory at any time and read it again.

The engine works in a thread of its own. Letters appear without waiting for it, and only a key that finishes a word waits until the engine knows what that changes. If the next key is faster, it makes the one before take effect first, so the text never depends on how fast the phone is.
