// SPDX-License-Identifier: GPL-3.0-only
//! More patterns of English mistakes, in the same way as in `rules.rs`: what people say because their own language does, such
//! as "explain me this", and words that are written together or apart, such as "I drink coffee everyday".

use crate::rules::{English, Hit, SUBJECTS, Sentence, hit, is_in, is_number, is_since_time, paired};

pub(crate) const RULES: &[English] = &[
    there_are,
    where_are_my,
    was_went,
    perfect_with_date,
    progressive_since,
    state_verb,
    explain_to,
    too_at_end,
    lacks_article,
    extra_article,
    not_nobody,
    very_much,
    every_day,
    already,
    sometimes,
    may_be,
    apart,
    every_one,
    soon,
    bought,
    what_means,
    years_old,
    if_would,
    since_here,
    bored,
    self_apart,
    tonight,
    make_homework,
    make_question,
];

const ASKING: &str = "what where when why how who which whose whom";
const TWO_OR_MORE: &str = "two three four five six seven eight nine ten eleven twelve twenty thirty fifty several many";

/// "There's two people outside."
fn there_are(s: &Sentence, at: usize) -> Option<Hit> {
    const REASON: &str = "There is more than one of them.";
    // "there is two percent", "there is five minutes left"
    const AS_ONE: &str = "percent per hundred thousand million minutes hours dollars euros pounds miles way ways";
    let (is_short, number) = match (s.key(at), s.next(at, 1)) {
        ("there's", _) => (true, 1),
        ("there", "is" | "was") => (false, 2),
        _ => return None,
    };
    let word = s.next(at, number + 1);
    if !is_in(s.next(at, number), TWO_OR_MORE) || !word.ends_with(['s', 'n', 'e']) || is_in(word, AS_ONE) {
        return None;
    }
    let is_plural = word.ends_with('s') && !word.ends_with("ss") || is_in(word, "people children men women");
    match is_plural {
        false => None,
        true if is_short => hit(at, at, "there are", REASON),
        true => hit(at + 1, at + 1, if s.key(at + 1) == "is" { "are" } else { "were" }, REASON),
    }
}

/// "Where is my keys?"
fn where_are_my(s: &Sentence, at: usize) -> Option<Hit> {
    const PAIRS: &str = "keys glasses shoes socks kids children parents friends pants clothes books things boots gloves headphones \
         people boys girls others cats dogs";
    let (verb, noun) = match s.key(at) {
        "where's" => (0, 2),
        "where" if s.next(at, 1) == "is" => (1, 3),
        _ => return None,
    };
    let is_wrong = is_in(s.next(at, noun - 1), "my your the his her our their all")
        && is_in(s.next(at, noun), PAIRS)
        && s.ends_clause(at + noun);
    if !is_wrong {
        return None;
    }
    let right = if verb == 0 { "where are" } else { "are" };
    hit(at + verb, at + verb, right, "There is more than one of them.")
}

/// "I was went to the shop."
fn was_went(s: &Sentence, at: usize) -> Option<Hit> {
    let is_wrong = is_in(s.key(at), "was were am is are")
        && is_in(s.before(at), SUBJECTS)
        && is_in(s.next(at, 1), "went saw ate gave took came knew drank wrote");
    if is_wrong {
        hit(at, at + 1, s.next(at, 1), "The verb is in the past already, so it needs no \"be\".")
    } else {
        None
    }
}

/// "We have been there last summer."
fn perfect_with_date(s: &Sentence, at: usize) -> Option<Hit> {
    const PAST: &str = "seen=saw gone=went done=did eaten=ate come=came met=met bought=bought had=had made=made got=got \
         gotten=got taken=took given=gave written=wrote spoken=spoke found=found lost=lost left=left told=told sent=sent \
         heard=heard read=read won=won watched=watched visited=visited played=played called=called talked=talked \
         worked=worked finished=finished started=started arrived=arrived moved=moved";
    const UNITS: &str = "week month year night summer winter weekend spring autumn monday tuesday wednesday thursday friday \
         saturday sunday";
    const OPEN: &str = "since for in the until till over during from of by than before after";
    let (subject, have) = match s.key(at) {
        "i've" => ("I", 0),
        "we've" => ("we", 0),
        "they've" => ("they", 0),
        "you've" => ("you", 0),
        "have" | "has" if is_in(s.before(at), SUBJECTS) => (s.key(at - 1), 1),
        _ => return None,
    };
    let start = at - have;
    // "the man I have seen", "had I", "if"
    if !s.before(start).is_empty() && !is_in(s.before(start), "and but so because that think") {
        return None;
    }
    let done = s.next(at, 1);
    let past = match done {
        "been" if is_in(&subject.to_lowercase(), "i he she it") => "was",
        "been" => "were",
        _ => paired(PAST, done)?,
    };
    // "I have been working"
    if done == "been" && s.next(at, 2).ends_with("ing") {
        return None;
    }
    let is_date = |ahead: usize| {
        !is_in(s.next(at, ahead - 1), OPEN)
            && (s.next(at, ahead) == "yesterday"
                || s.next(at, ahead) == "last" && is_in(s.next(at, ahead + 1), UNITS)
                || s.next(at, ahead) == "ago")
    };
    let date = (2..=7).find(|&ahead| is_date(ahead))?;
    let end = at + date + usize::from(s.next(at, date) == "last");
    if !s.ends_clause(end)
        || (2..date).any(|ahead| is_in(s.next(at, ahead), "since that who which what i you he she we they"))
    {
        return None;
    }
    hit(start, at + 1, format!("{} {past}", s.pronoun(subject)), "It is over, so it needs the simple past.")
}

/// "I am working here since 2019."
fn progressive_since(s: &Sentence, at: usize) -> Option<Hit> {
    let (have, doing) = match s.key(at) {
        "i'm" => ("I've been", 1),
        "we're" => ("we've been", 1),
        "they're" => ("they've been", 1),
        "you're" => ("you've been", 1),
        "he's" => ("he's been", 1),
        "she's" => ("she's been", 1),
        "am" if s.before(at) == "i" => ("have been", 1),
        "are" if is_in(s.before(at), "we they you") => ("have been", 1),
        "is" if is_in(s.before(at), "he she it") => ("has been", 1),
        _ => return None,
    };
    let verb = s.next(at, doing);
    if !verb.ends_with("ing") || is_in(verb, "going being thing nothing something anything everything") {
        return None;
    }
    let since = (2..=5).find(|ahead| s.next(at, *ahead) == "since")?;
    if !is_since_time(s, at + since) {
        return None;
    }
    hit(at, at, have, "It started in the past and still goes on.")
}

/// "She is knowing the answer."
fn state_verb(s: &Sentence, at: usize) -> Option<Hit> {
    const VERBS: &str = "knowing=know wanting=want needing=need owning=own";
    let (subject, from, verb) = match s.key(at) {
        "i'm" => ("I", at, 1),
        "he's" => ("he", at, 1),
        "she's" => ("she", at, 1),
        "we're" => ("we", at, 1),
        "they're" => ("they", at, 1),
        "you're" => ("you", at, 1),
        "am" | "is" | "are" if is_in(s.before(at), "i he she we they you") => (s.key(at - 1), at - 1, 1),
        _ => return None,
    };
    let plain = paired(VERBS, s.next(at, verb))?;
    if s.ends_clause(at + verb) || is_in(s.next(at, verb + 1), "in to out") || is_in(s.before(from), ASKING) {
        return None;
    }
    let ending = if is_in(subject, "he she") { "s" } else { "" };
    let right = format!("{} {plain}{ending}", s.pronoun(subject));
    hit(from, at + verb, right, "This is how things are, so it needs the simple form.")
}

/// "Can you explain me this?"
fn explain_to(s: &Sentence, at: usize) -> Option<Hit> {
    const REASON: &str = "You explain something \"to\" somebody.";
    let person = s.next(at, 1);
    if !is_in(s.key(at), "explain explained explains describe described") || !is_in(person, "me us him them her") {
        return None;
    }
    let what = s.next(at, 2);
    if is_in(what, "how why what where when who") {
        return hit(at + 1, at + 1, format!("to {person}"), REASON);
    }
    // "explain her behavior"
    if person == "her" && !is_in(what, "the this that it everything") {
        return None;
    }
    let last = match what {
        "this" | "that" | "it" | "something" | "everything" if s.ends_clause(at + 2) => 2,
        "the" | "a" | "an" | "my" | "your" | "this" | "that" | "these" | "those" | "his" | "their" | "our" => {
            (3..=4).find(|ahead| !s.next(at, *ahead).is_empty() && s.ends_clause(at + ahead))?
        }
        _ => return None,
    };
    let thing = s.between(at + 2, at + last);
    hit(at + 1, at + last, format!("{thing} to {person}"), REASON)
}

/// "I want to come to.", "You to!"
fn too_at_end(s: &Sentence, at: usize) -> Option<Hit> {
    const VERBS: &str = "come join eat play help";
    if s.key(at) != "to" || !s.ends_clause(at) || at == 0 || s.before(at).is_empty() {
        return None;
    }
    let start = (0..at).rev().take_while(|&word| !s.before(word + 1).is_empty()).last()?;
    let asks = (start..at).any(|word| is_in(s.key(word), ASKING) || is_in(s.key(word), "that place places"));
    let is_answer = is_in(s.before(at), "you me") && at - start == 1 && s.starts_sentence(start);
    let is_verb = is_in(s.before(at), VERBS) && at >= 2 && s.before(at - 1) == "to";
    if (is_answer || is_verb) && !asks {
        return hit(at, at, "too", "\"Too\" means \"also\".");
    }
    None
}

/// "Can I ask you question?"
fn lacks_article(s: &Sentence, at: usize) -> Option<Hit> {
    const REASON: &str = "It is a single thing, so it needs an article.";
    let noun = at + 1 + usize::from(is_in(s.next(at, 1), "me you him her us them"));
    let is_it = match s.key(at) {
        "ask" | "asked" | "asking" => s.key(noun) == "question" && noun == at + 2,
        "give" | "gave" | "lend" => is_in(s.key(noun), "hand ride call hug break chance lift") && noun == at + 2,
        "have" | "had" | "has" => is_in(s.key(noun), "headache fever question") && noun == at + 1,
        _ => false,
    };
    let is_end = s.ends_clause(noun) || is_in(s.next(noun, 1), "and about for but today now since because so");
    // "her hug"
    if !is_it || !is_end || s.next(at, noun - at).is_empty() || s.key(at + 1) == "her" {
        return None;
    }
    hit(noun, noun, format!("a {}", s.written(noun)), REASON)
}

/// "I have a good news."
fn extra_article(s: &Sentence, at: usize) -> Option<Hit> {
    const UNCOUNTED: &str =
        "news advice information furniture luggage homework fun weather progress traffic work equipment";
    const LIKE: &str =
        "good bad great nice new big some terrible beautiful useful important awful little lovely wonderful";
    if !is_in(s.key(at), "a an") {
        return None;
    }
    let noun = at + 1 + usize::from(is_in(s.next(at, 1), LIKE));
    let word = s.next(at, noun - at);
    // "a little fun", "a fun day", "a work of art"
    let is_wrong = is_in(word, UNCOUNTED)
        && !(noun == at + 1 && is_in(word, "fun work progress"))
        && !(word == "work")
        && s.key(at + 1) != "little"
        && (s.ends_clause(noun) || is_in(s.next(noun, 1), "for about from today and that because but at with"));
    if !is_wrong {
        return None;
    }
    hit(at, at + 1, s.written(at + 1), "You can't count it, so it goes without \"a\".")
}

/// "I didn't see nobody."
fn not_nobody(s: &Sentence, at: usize) -> Option<Hit> {
    const NOT: &str = "don't didn't doesn't can't couldn't won't wouldn't haven't hasn't hadn't isn't wasn't never";
    const PAIRS: &str = "nobody=anybody nothing=anything nowhere=anywhere noone=anyone";
    if !is_in(s.key(at), NOT) {
        return None;
    }
    let other = (2..=4).find(|ahead| paired(PAIRS, s.next(at, *ahead)).is_some())?;
    let is_end = s.ends_clause(at + other) || is_in(s.next(at, other + 1), "here there in at for about");
    // "I can't just do nothing" is meant like that
    let is_meant = (1..other).any(|ahead| {
        is_in(
            s.next(at, ahead),
            "just for from think and or if that but with be is mean say \
         surprised sure why how who what when where because doesn't know",
        )
    });
    if !is_end || is_meant || s.ends_clause(at + other) && s.key(at) == "can't" && s.next(at, other) == "nothing" {
        return None;
    }
    let right = paired(PAIRS, s.next(at, other))?;
    hit(at + other, at + other, right, "There is a \"not\" already.")
}

/// "I like very much this song."
fn very_much(s: &Sentence, at: usize) -> Option<Hit> {
    const VERBS: &str = "like likes liked love loves loved enjoy enjoys enjoyed hate hates miss appreciate";
    if !is_in(s.key(at), VERBS) || s.next(at, 1) != "very" || s.next(at, 2) != "much" {
        return None;
    }
    let last = (3..=6).find(|ahead| !s.next(at, *ahead).is_empty() && s.ends_clause(at + ahead))?;
    let is_clause =
        |ahead: usize| is_in(s.next(at, ahead), "to for if when how what because and but in as indeed so by");
    if (3..=last).any(is_clause) || is_in(s.before(at), "sound sounds sounded look looks feel feels seem was is were") {
        return None;
    }
    hit(at + 1, at + last, format!("{} very much", s.between(at + 3, at + last)), "\"Very much\" comes at the end.")
}

/// "I go there everyday."
fn every_day(s: &Sentence, at: usize) -> Option<Hit> {
    const BEHIND: &str = "at in on for to and i because after before since when with but he she we they you from until";
    let is_wrong = s.key(at) == "everyday"
        && at > 0
        && !is_in(s.before(at), "an the my your his her our their most of for these those in about is are")
        && (s.ends_clause(at) || is_in(s.next(at, 1), BEHIND));
    if is_wrong { hit(at, at, "every day", "\"Everyday\" means \"ordinary\".") } else { None }
}

/// "He is all ready there."
fn already(s: &Sentence, at: usize) -> Option<Hit> {
    const DONE: &str =
        "done gone finished started seen eaten left told heard paid been had know knew have has did said got";
    let next = s.next(at, 2);
    let is_one = is_in(s.before(at), "is was he's she's it's i'm i has");
    let is_wrong = s.key(at) == "all"
        && s.next(at, 1) == "ready"
        && (is_in(next, DONE) || is_one && is_in(next, "there here home") || is_in(s.before(at), "have has had i've"));
    if is_wrong { hit(at, at + 1, "already", "\"All ready\" means that all are ready.") } else { None }
}

/// "Some times I can't sleep."
fn sometimes(s: &Sentence, at: usize) -> Option<Hit> {
    let is_wrong = s.key(at) == "some"
        && s.next(at, 1) == "times"
        && (is_in(s.next(at, 2), SUBJECTS) || s.ends_clause(at + 1) && at > 0);
    if is_wrong { hit(at, at + 1, "sometimes", "\"Sometimes\" means \"now and then\".") } else { None }
}

/// "He maybe right."
fn may_be(s: &Sentence, at: usize) -> Option<Hit> {
    const STATES: &str = "right wrong too a an the late able true possible better hard difficult sick tired busy good bad worth \
         hungry angry sad happy lost broken";
    // "was it maybe a dream?"
    let is_start = |at: usize| s.before(at).is_empty() || is_in(s.before(at), "and but so because that think if");
    let is_wrong = s.key(at) == "maybe"
        && at > 0
        && is_in(s.before(at), SUBJECTS)
        && is_start(at - 1)
        && is_in(s.next(at, 1), STATES);
    if is_wrong { hit(at, at, "may be", "\"Maybe\" means \"perhaps\", and the sentence needs a verb.") } else { None }
}

/// "I want to workout later."
fn apart(s: &Sentence, at: usize) -> Option<Hit> {
    const VERBS: &str = "workout=work_out login=log_in pickup=pick_up cleanup=clean_up logout=log_out breakup=break_up \
         takeoff=take_off setup=set_up hangout=hang_out signup=sign_up";
    const BEFORE_TO: &str = "want wants wanted need needs needed have has had going like love try trying tried able how time \
         forgot forget remember decided plan supposed me you him her us them";
    let verb = paired(VERBS, s.key(at))?;
    let before = s.before(at);
    let is_verb = match before {
        "to" => at > 1 && is_in(s.before(at - 1), BEFORE_TO),
        _ => is_in(
            before,
            "can can't cannot could couldn't will won't should shouldn't must please didn't don't i'll we'll \
             you'll let's",
        ),
    };
    if !is_verb {
        return None;
    }
    hit(at, at, verb.replace('_', " "), "The verb is two words, only the noun is one.")
}

/// "Every one is here."
fn every_one(s: &Sentence, at: usize) -> Option<Hit> {
    let is_wrong = s.key(at) == "every"
        && s.next(at, 1) == "one"
        && is_in(s.next(at, 2), "is was has knows wants loves likes else");
    if is_wrong { hit(at, at + 1, "everyone", "This is one word.") } else { None }
}

/// "See you son.", "I'll be home son."
fn soon(s: &Sentence, at: usize) -> Option<Hit> {
    let (before, first) = (s.before(at), if at >= 2 { s.before(at - 1) } else { "" });
    let is_wrong = s.key(at) == "son"
        && s.ends_clause(at)
        && !s.written(at).starts_with(char::is_uppercase)
        && (before == "you" && is_in(first, "see meet call visit") || before == "very")
        || s.key(at) == "son" && s.ends_clause(at) && is_in(before, "home back there here") && is_in(first, "be come");
    if is_wrong { hit(at, at, "soon", "\"Soon\" is what comes in a short time.") } else { None }
}

/// "I brought it at the store for five dollars."
fn bought(s: &Sentence, at: usize) -> Option<Hit> {
    if s.key(at) != "brought" || !is_in(s.before(at), "i he she we they you have has") {
        return None;
    }
    let is_paid = |ahead: usize| {
        let (one, two, three) = (s.next(at, ahead), s.next(at, ahead + 1), s.next(at, ahead + 2));
        one == "for" && is_number(two) && is_in(three, "dollars euros pounds bucks cents dollar euro")
            || one == "online"
            || one == "on" && is_in(two, "amazon ebay sale")
            || one == "at" && two == "the" && is_in(three, "store supermarket shop mall bakery")
    };
    let is_wrong = (2..=5).any(is_paid);
    if is_wrong { hit(at, at, "bought", "What you paid for is \"bought\", not \"brought\".") } else { None }
}

/// "What means this word?"
fn what_means(s: &Sentence, at: usize) -> Option<Hit> {
    if s.key(at) != "what" || !s.starts_sentence(at) || s.next(at, 1) != "means" {
        return None;
    }
    let last = (2..=5).find(|ahead| !s.next(at, *ahead).is_empty() && s.ends_clause(at + ahead))?;
    if !is_in(s.next(at, 2), "this that it the your") || (2..=last).any(|ahead| is_in(s.next(at, ahead), "is was most"))
    {
        return None;
    }
    let right = format!("what does {} mean", s.between(at + 2, at + last));
    hit(at, at + last, right, "A question with \"what\" needs \"do\" or \"does\".")
}

/// "I have 20 years."
fn years_old(s: &Sentence, at: usize) -> Option<Hit> {
    let be = match (s.before(at), s.key(at)) {
        ("i", "have") => "am",
        ("he" | "she", "has") => "is",
        _ => return None,
    };
    let number: u16 = s.next(at, 1).parse().ok().filter(|number| (3..=110).contains(number))?;
    if s.next(at, 2) != "years" || !s.ends_clause(at + 2) || !s.starts_sentence(at - 1) {
        return None;
    }
    hit(at, at + 2, format!("{be} {number} years old"), "In English, you \"are\" as old as that.")
}

/// "If I would have time, I would come."
fn if_would(s: &Sentence, at: usize) -> Option<Hit> {
    const PAST: &str = "have=had be=were know=knew win=won go=went get=got find=found lose=lost see=saw live=lived";
    let is_if =
        s.key(at) == "if" && s.starts_sentence(at) && is_in(s.next(at, 1), SUBJECTS) && s.next(at, 2) == "would";
    let past = paired(PAST, s.next(at, 3)).filter(|_| is_if)?;
    // "if I would have known" is for another rule
    let behind = s.next(at, 4);
    if behind.is_empty()
        || behind.ends_with("ed")
        || behind.ends_with('n') && behind.len() > 3
        || is_in(behind, "to done")
    {
        return None;
    }
    // what would happen then
    let has_result = (at + 4..s.words.len()).any(|word| is_in(s.key(word), "would i'd he'd she'd we'd they'd could"));
    if !has_result {
        return None;
    }
    hit(at + 2, at + 3, past, "After \"if\", what is not so goes with the past tense.")
}

/// "I am since two hours here."
fn since_here(s: &Sentence, at: usize) -> Option<Hit> {
    let have = match (s.before(at), s.key(at)) {
        ("i", "am") | ("we" | "they", "are") => "have been",
        ("he" | "she", "is") => "has been",
        _ => return None,
    };
    if s.next(at, 1) != "since" || !is_since_time(s, at + 1) {
        return None;
    }
    let here = (3..=5).find(|ahead| is_in(s.next(at, *ahead), "here there") && s.ends_clause(at + ahead))?;
    let word = if s.next(at, 3).ends_with('s') || here == 5 { "for" } else { "since" };
    let time = s.between(at + 2, at + here - 1);
    hit(
        at,
        at + here,
        format!("{have} {} {word} {time}", s.key(at + here)),
        "It started in the past and still goes on.",
    )
}

/// "I'm boring, let's do something."
fn bored(s: &Sentence, at: usize) -> Option<Hit> {
    let is_wrong = s.key(at) == "boring"
        && s.ends_clause(at)
        && (is_in(s.before(at), "feel feeling felt") || at >= 2 && s.before(at) == "so" && s.before(at - 1) == "i'm");
    if is_wrong {
        hit(at, at, "bored", "Who has nothing to do is \"bored\". What makes it so is \"boring\".")
    } else {
        None
    }
}

/// "He did it him self."
fn self_apart(s: &Sentence, at: usize) -> Option<Hit> {
    const PAIRS: &str = "my=myself your=yourself him=himself her=herself it=itself";
    if s.next(at, 1) != "self" || !s.ends_clause(at + 1) && !is_in(s.next(at, 2), "and to in at for with because but") {
        return None;
    }
    hit(at, at + 1, paired(PAIRS, s.key(at))?, "This is one word.")
}

/// "See you to night."
fn tonight(s: &Sentence, at: usize) -> Option<Hit> {
    let is_wrong = s.key(at) == "to"
        && s.next(at, 1) == "night"
        && s.ends_clause(at + 1)
        && !(1..=4).any(|back| at >= back && is_in(s.key(at - back), "from day morning dusk dawn noon night next"));
    if is_wrong { hit(at, at + 1, "tonight", "This is one word.") } else { None }
}

const BEHIND: &str = "yesterday today now and before after for with at in on tomorrow later because but first";

/// "I made my homework."
fn make_homework(s: &Sentence, at: usize) -> Option<Hit> {
    let right = paired("make=do made=did making=doing makes=does", s.key(at))?;
    let noun = 1 + usize::from(is_in(s.next(at, 1), "my your his her our their the some any"));
    let is_wrong = is_in(s.next(at, noun), "homework homeworks housework sports")
        && (s.ends_clause(at + noun) || is_in(s.next(at, noun + 1), BEHIND));
    if is_wrong { hit(at, at, right, "You \"do\" it.") } else { None }
}

/// "She made me a question."
fn make_question(s: &Sentence, at: usize) -> Option<Hit> {
    let right = paired("make=ask made=asked making=asking makes=asks", s.key(at))?;
    let noun = 2 + usize::from(is_in(s.next(at, 1), "me you him her us them"));
    let is_wrong = s.next(at, noun - 1) == "a"
        && s.next(at, noun) == "question"
        && (s.ends_clause(at + noun) || is_in(s.next(at, noun + 1), "about to and because"));
    if is_wrong { hit(at, at, right, "You \"ask\" a question.") } else { None }
}
