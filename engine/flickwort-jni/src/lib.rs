// SPDX-License-Identifier: GPL-3.0-only
//! The functions behind `NativeEngine.kt`. They only convert between Java and Rust.
//!
//! A handle is a pointer to an [`Engine`] made by `create`. The Kotlin side makes sure that it is used by one thread
//! at a time and never after `destroy`.

use std::cell::RefCell;
use std::panic::{AssertUnwindSafe, catch_unwind};
#[cfg(unix)]
use std::{fs::File, mem::ManuallyDrop, os::fd::FromRawFd};

use flickwort_engine::{
    Capitals, Commas, Context, Data, Engine, Finished, Fix, FixKind, Grammar, Habits, Input, Keyboard, Languages,
    Marks, Net, Point, Reader, Touch, Translator, Verdict, Words, check, language_of, mend, prefer, proofread,
};
use jni::JNIEnv;
use jni::errors::Result;
use jni::objects::{JByteArray, JClass, JFloatArray, JIntArray, JLongArray, JObject, JObjectArray, JString};
use jni::sys::{jboolean, jfloat, jint, jintArray, jlong, jobjectArray, jstring};

/// Runs `body` without ever letting a panic reach Java. A failed call throws an exception instead.
fn guard<T>(env: &mut JNIEnv, fallback: T, body: impl FnOnce(&mut JNIEnv) -> Result<T>) -> T {
    let message = match catch_unwind(AssertUnwindSafe(|| body(env))) {
        Ok(Ok(value)) => return value,
        Ok(Err(jni::errors::Error::JavaException)) => return fallback, // already thrown
        Ok(Err(error)) => error.to_string(),
        Err(_) => "the engine panicked".to_owned(),
    };
    let _ = env.throw_new("java/lang/IllegalStateException", message);
    fallback
}

/// Makes an engine from parts of open files: the words, the context and the network. The last two can be [`NO_FILE`].
/// Returns zero if there are no words in the first one.
///
/// # Safety
/// The files must be open, and nobody may change them as long as the engine exists.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_create<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    files: JIntArray<'a>,
    starts: JLongArray<'a>,
    lengths: JLongArray<'a>,
) -> jlong {
    guard(&mut env, 0, |env| {
        let mut descriptors = [NO_FILE; 3];
        env.get_int_array_region(&files, 0, &mut descriptors)?;
        let (starts, lengths) = (longs(env, &starts)?, longs(env, &lengths)?);
        let file = |index: usize| unsafe { map(descriptors[index], starts[index], lengths[index]) };
        let Some(words) = file(0).and_then(Words::read) else { return Ok(0) };
        // without a context, or with one from another version, words are judged on their own
        let (context, net) = (file(1).and_then(Context::read), file(2).and_then(Net::read));
        Ok(Box::into_raw(Box::new(Engine::new(words, context, net))) as jlong)
    })
}

/// # Safety
/// `handle` must come from `create` and must not be used after this.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_destroy<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
) {
    drop(unsafe { Box::from_raw(handle as *mut Engine) });
}

/// # Safety
/// `handle` must come from `create`, and no other thread may be using it.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_setKeyboard<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    letters: JString<'a>,
    xs: JFloatArray<'a>,
    ys: JFloatArray<'a>,
    key_width: jfloat,
    key_height: jfloat,
) {
    let engine = unsafe { &mut *(handle as *mut Engine) };
    guard(&mut env, (), |env| {
        let letters: String = env.get_string(&letters)?.into();
        let (xs, ys) = (floats(env, &xs)?, floats(env, &ys)?);
        let keys = letters.chars().zip(xs).zip(ys).map(|((letter, x), y)| (letter, x, y)).collect();
        engine.set_keyboard(Keyboard { keys, key_width, key_height });
        Ok(())
    })
}

/// Takes the user's own words, one per line.
///
/// # Safety
/// `handle` must come from `create`, and no other thread may be using it.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_setLearned<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    words: JString<'a>,
) {
    let engine = unsafe { &mut *(handle as *mut Engine) };
    guard(&mut env, (), |env| {
        let words: String = env.get_string(&words)?.into();
        engine.set_learned(words.lines());
        Ok(())
    })
}

/// Takes the words of the packs that the user turned on, as in `pack_gaming_en.txt`.
///
/// # Safety
/// `handle` must come from `create`, and no other thread may be using it.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_setPacks<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    words: JString<'a>,
) {
    let engine = unsafe { &mut *(handle as *mut Engine) };
    guard(&mut env, (), |env| {
        let words: String = env.get_string(&words)?.into();
        engine.set_packs(&words);
        Ok(())
    })
}

/// Takes the words that the user does not want to see, one per line.
///
/// # Safety
/// `handle` must come from `create`, and no other thread may be using it.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_setHidden<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    words: JString<'a>,
) {
    let engine = unsafe { &mut *(handle as *mut Engine) };
    guard(&mut env, (), |env| {
        let words: String = env.get_string(&words)?.into();
        engine.set_hidden(words.lines());
        Ok(())
    })
}

/// Says whether to treat rude words like all others.
///
/// # Safety
/// `handle` must come from `create`, and no other thread may be using it.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_allowRude<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    allowed: jboolean,
) {
    let engine = unsafe { &mut *(handle as *mut Engine) };
    engine.allow_rude(allowed != 0);
}

/// Says how many other languages the user would rather write in.
///
/// # Safety
/// `handle` must come from `create`, and no other thread may be using it.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_setRank<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    rank: jint,
) {
    let engine = unsafe { &mut *(handle as *mut Engine) };
    engine.set_rank(rank.clamp(0, u8::MAX.into()) as u8);
}

/// Returns the correction, or null if there is none, and then the words to offer. `habits` can be zero.
///
/// # Safety
/// All `handles` must come from `create` and `habits` from `read`, and no other thread may be changing them.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_suggest<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handles: JLongArray<'a>,
    habits: jlong,
    typed: JString<'a>,
    xs: JFloatArray<'a>,
    ys: JFloatArray<'a>,
    times: JLongArray<'a>,
    before: JString<'a>,
    limit: jint,
) -> jobjectArray {
    guard(&mut env, std::ptr::null_mut(), |env| {
        let engines = unsafe { engines(env, &handles)? };
        let languages = unsafe { languages(&engines, habits) };
        let touches = touches(env, &typed, &xs, &ys, &times)?;
        let before: String = env.get_string(&before)?.into();
        let suggestions = languages.suggest(&touches, &before, limit.max(0) as usize);
        let length = suggestions.words.len() as i32 + 1;
        let result: JObjectArray = env.new_object_array(length, "java/lang/String", JObject::null())?;
        if let Some(correction) = &suggestions.correction {
            let word = env.new_string(correction)?;
            env.set_object_array_element(&result, 0, word)?;
        }
        for (index, word) in suggestions.words.iter().enumerate() {
            let word = env.new_string(word)?;
            env.set_object_array_element(&result, index as i32 + 1, word)?;
        }
        Ok(result.into_raw())
    })
}

/// Returns what the last two words should be if the space between them was a slip, or null if it was not. The space is the
/// tap after those of the first word, and the rest are those of the second one.
///
/// # Safety
/// All `handles` must come from `create`, and no other thread may be changing them.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_rejoin<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handles: JLongArray<'a>,
    first_length: jint,
    typed: JString<'a>,
    xs: JFloatArray<'a>,
    ys: JFloatArray<'a>,
    times: JLongArray<'a>,
    before: JString<'a>,
) -> jstring {
    guard(&mut env, std::ptr::null_mut(), |env| {
        let engines = unsafe { engines(env, &handles)? };
        let languages = Languages::new(&engines);
        let touches = touches(env, &typed, &xs, &ys, &times)?;
        let before: String = env.get_string(&before)?.into();
        let Some((first, rest)) = touches.split_at_checked(first_length.max(0) as usize) else {
            return Ok(std::ptr::null_mut());
        };
        let joined = rest.split_first().and_then(|(space, second)| languages.rejoin(first, space, second, &before));
        joined.map_or(Ok(std::ptr::null_mut()), |text| Ok(env.new_string(text)?.into_raw()))
    })
}

/// Returns for each finished word what it should be, or null if it can stay as it is.
///
/// Each word has a part of the points: first as many as `tap_counts` says, then as many as `path_counts` says.
///
/// # Safety
/// All `handles` must come from `create`, and no other thread may be changing them.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_revise<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handles: JLongArray<'a>,
    shown: JObjectArray<'a>,
    typed: JString<'a>,
    tap_counts: JIntArray<'a>,
    path_counts: JIntArray<'a>,
    xs: JFloatArray<'a>,
    ys: JFloatArray<'a>,
    times: JLongArray<'a>,
    before: JString<'a>,
    ends: jboolean,
) -> jobjectArray {
    guard(&mut env, std::ptr::null_mut(), |env| {
        let engines = unsafe { engines(env, &handles)? };
        let languages = Languages::new(&engines);
        let typed: String = env.get_string(&typed)?.into();
        let (tap_counts, path_counts) = (counts(env, &tap_counts)?, counts(env, &path_counts)?);
        let mut typed = typed.chars();
        let mut points = points(env, &xs, &ys, &times)?.into_iter();
        let mut inputs = Vec::new();
        for (index, (taps, path)) in tap_counts.into_iter().zip(path_counts).enumerate() {
            let word = JString::from(env.get_object_array_element(&shown, index as i32)?);
            let word: String = env.get_string(&word)?.into();
            let touch = |(Point { x, y, time_ms }, typed)| Touch { x, y, time_ms, typed };
            let touches: Vec<Touch> = points.by_ref().take(taps).zip(typed.by_ref()).map(touch).collect();
            inputs.push((word, touches, points.by_ref().take(path).collect::<Vec<Point>>()));
        }
        let words: Vec<Finished> = inputs
            .iter()
            .map(|(shown, touches, path)| {
                let input = match (touches.is_empty(), path.is_empty()) {
                    (false, _) => Input::Taps(touches),
                    (true, false) => Input::Glide(path),
                    (true, true) => Input::Decided,
                };
                Finished { input, shown }
            })
            .collect();
        let before: String = env.get_string(&before)?.into();
        let changes = languages.revise(&words, &before, ends != 0);
        let result: JObjectArray = env.new_object_array(changes.len() as i32, "java/lang/String", JObject::null())?;
        for (index, change) in changes.iter().enumerate() {
            if let Some(change) = change {
                let change = env.new_string(change)?;
                env.set_object_array_element(&result, index as i32, change)?;
            }
        }
        Ok(result.into_raw())
    })
}

/// Returns the words that a glide can mean, best first.
///
/// # Safety
/// All `handles` must come from `create`, and no other thread may be changing them.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_glide<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handles: JLongArray<'a>,
    xs: JFloatArray<'a>,
    ys: JFloatArray<'a>,
    times: JLongArray<'a>,
    capitals: jint,
    before: JString<'a>,
    limit: jint,
) -> jobjectArray {
    guard(&mut env, std::ptr::null_mut(), |env| {
        let engines = unsafe { engines(env, &handles)? };
        let languages = Languages::new(&engines);
        let path = points(env, &xs, &ys, &times)?;
        let before: String = env.get_string(&before)?.into();
        let words = languages.glide(&path, capitals_of(capitals), &before, limit.max(0) as usize);
        let result: JObjectArray = env.new_object_array(words.len() as i32, "java/lang/String", JObject::null())?;
        for (index, word) in words.iter().enumerate() {
            let word = env.new_string(word)?;
            env.set_object_array_element(&result, index as i32, word)?;
        }
        Ok(result.into_raw())
    })
}

/// Returns the words of a stroke, and an array of numbers: how many of the words are certain, and then the first and the
/// last point of each.
///
/// # Safety
/// All `handles` must come from `create`, and no other thread may be changing them.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_glideSentence<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handles: JLongArray<'a>,
    xs: JFloatArray<'a>,
    ys: JFloatArray<'a>,
    times: JLongArray<'a>,
    capitals: jint,
    before: JString<'a>,
) -> jobjectArray {
    guard(&mut env, std::ptr::null_mut(), |env| {
        let engines = unsafe { engines(env, &handles)? };
        let languages = Languages::new(&engines);
        let path = points(env, &xs, &ys, &times)?;
        let before: String = env.get_string(&before)?.into();
        let sentence = languages.glide_sentence(&path, capitals_of(capitals), &before);
        let words: JObjectArray =
            env.new_object_array(sentence.words.len() as i32, "java/lang/String", JObject::null())?;
        let mut numbers = vec![sentence.settled as jint];
        for (index, word) in sentence.words.iter().enumerate() {
            let text = env.new_string(&word.text)?;
            env.set_object_array_element(&words, index as i32, text)?;
            numbers.extend([word.first as jint, word.last as jint]);
        }
        let places = env.new_int_array(numbers.len() as i32)?;
        env.set_int_array_region(&places, 0, &numbers)?;
        let result: JObjectArray = env.new_object_array(2, "java/lang/Object", JObject::null())?;
        env.set_object_array_element(&result, 0, words)?;
        env.set_object_array_element(&result, 1, places)?;
        Ok(result.into_raw())
    })
}

/// # Safety
/// All `handles` must come from `create`, and no other thread may be changing them.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_knows<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handles: JLongArray<'a>,
    word: JString<'a>,
) -> jboolean {
    guard(&mut env, 0, |env| {
        let engines = unsafe { engines(env, &handles)? };
        let languages = Languages::new(&engines);
        let word: String = env.get_string(&word)?.into();
        Ok(languages.knows(&word).into())
    })
}

/// The place in `handles` of the language that `text` is certainly in, or -1.
///
/// # Safety
/// All `handles` must come from `create`, and no other thread may be changing them.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_settled<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handles: JLongArray<'a>,
    text: JString<'a>,
) -> jint {
    guard(&mut env, -1, |env| {
        let engines = unsafe { engines(env, &handles)? };
        let text: String = env.get_string(&text)?.into();
        Ok(Languages::new(&engines).settled(&text).map_or(-1, |index| index as jint))
    })
}

/// The place in `handles`, which can't be empty, of the language that `text` is most likely in.
///
/// # Safety
/// All `handles` must come from `create`, and no other thread may be changing them.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_guessed<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handles: JLongArray<'a>,
    text: JString<'a>,
) -> jint {
    guard(&mut env, 0, |env| {
        let engines = unsafe { engines(env, &handles)? };
        let text: String = env.get_string(&text)?.into();
        Ok(Languages::new(&engines).guessed(&text) as jint)
    })
}

/// The place in `handles` of the language that the last sentence of `text` is in, or -1 if no networks for grammar, marks
/// and commas have learned that.
///
/// # Safety
/// All `handles` must come from `create`, and no other thread may be changing them.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_languageOf<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handles: JLongArray<'a>,
    text: JString<'a>,
) -> jint {
    guard(&mut env, -1, |env| {
        let engines = unsafe { engines(env, &handles)? };
        let text: String = env.get_string(&text)?.into();
        Ok(language_of(&engines, &text).map_or(-1, |index| index as jint))
    })
}

/// Whether an unknown word is probably a mistake for a common one.
///
/// # Safety
/// All `handles` must come from `create`, and no other thread may be changing them.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_isSlip<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handles: JLongArray<'a>,
    word: JString<'a>,
    before: JString<'a>,
) -> jboolean {
    guard(&mut env, 0, |env| {
        let engines = unsafe { engines(env, &handles)? };
        let (word, before): (String, String) = (env.get_string(&word)?.into(), env.get_string(&before)?.into());
        Ok(Languages::new(&engines).is_slip(&word, &before).into())
    })
}

/// Returns the words that may come next, best first. `habits` can be zero.
///
/// # Safety
/// All `handles` must come from `create` and `habits` from `read`, and no other thread may be changing them.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_next<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handles: JLongArray<'a>,
    habits: jlong,
    before: JString<'a>,
    capitals: jint,
    limit: jint,
) -> jobjectArray {
    guard(&mut env, std::ptr::null_mut(), |env| {
        let engines = unsafe { engines(env, &handles)? };
        let languages = unsafe { languages(&engines, habits) };
        let before: String = env.get_string(&before)?.into();
        let words = languages.next(&before, capitals_of(capitals), limit.max(0) as usize);
        let result: JObjectArray = env.new_object_array(words.len() as i32, "java/lang/String", JObject::null())?;
        for (index, word) in words.iter().enumerate() {
            let word = env.new_string(word)?;
            env.set_object_array_element(&result, index as i32, word)?;
        }
        Ok(result.into_raw())
    })
}

/// Makes habits from what `storeHabits` returned, or empty ones.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_cyberowl7_flickwort_NativeHabits_read<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    stored: JString<'a>,
) -> jlong {
    guard(&mut env, 0, |env| {
        let stored: String = env.get_string(&stored)?.into();
        Ok(Box::into_raw(Box::new(Habits::read(&stored))) as jlong)
    })
}

/// # Safety
/// `handle` must come from `read`, and no other thread may be changing it.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeHabits_store<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
) -> jstring {
    let habits = unsafe { &*(handle as *const Habits) };
    guard(&mut env, std::ptr::null_mut(), |env| Ok(env.new_string(habits.store())?.into_raw()))
}

/// Learns from a text, but only the words that were `typed`, one per line.
///
/// # Safety
/// `handle` must come from `read`, and no other thread may be using it. All `engines` must come from
/// `NativeEngine.create`, and no other thread may be changing them.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeHabits_study<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    handles: JLongArray<'a>,
    text: JString<'a>,
    typed: JString<'a>,
) {
    let habits = unsafe { &mut *(handle as *mut Habits) };
    guard(&mut env, (), |env| {
        let engines = unsafe { engines(env, &handles)? };
        let (text, typed): (String, String) = (env.get_string(&text)?.into(), env.get_string(&typed)?.into());
        let typed: Vec<&str> = typed.lines().collect();
        habits.study(&text, &typed, |word| engines.iter().any(|engine| engine.knows(word)));
        Ok(())
    })
}

/// Forgets everything about `words`, one per line.
///
/// # Safety
/// `handle` must come from `read`, and no other thread may be using it.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeHabits_forget<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    words: JString<'a>,
) {
    let habits = unsafe { &mut *(handle as *mut Habits) };
    guard(&mut env, (), |env| {
        let words: String = env.get_string(&words)?.into();
        habits.forget(words.lines());
        Ok(())
    })
}

/// Returns zero if that part of `file` is not for this version.
///
/// # Safety
/// The file must be open, and nobody may change it as long as the result exists.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeMarks_create<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    file: jint,
    start: jlong,
    length: jlong,
) -> jlong {
    guard(&mut env, 0, |_| {
        let marks = unsafe { map(file, start, length) }.and_then(Marks::read);
        Ok(marks.map_or(0, |marks| Box::into_raw(Box::new(marks)) as jlong))
    })
}

/// # Safety
/// `handle` must come from `NativeMarks.create` and must not be used after this.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeMarks_destroy<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
) {
    drop(unsafe { Box::from_raw(handle as *mut Marks) });
}

/// Whether the last sentence of `text` is certainly a question.
///
/// # Safety
/// `handle` must come from `NativeMarks.create`.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeMarks_isQuestion<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    text: JString<'a>,
) -> jboolean {
    let marks = unsafe { &*(handle as *const Marks) };
    guard(&mut env, 0, |env| {
        let text: String = env.get_string(&text)?.into();
        Ok(marks.is_question(&text).into())
    })
}

/// Stands for a file that there is none of.
const NO_FILE: jint = -1;

/// Maps a part of an open file, which can be closed after that.
///
/// # Safety
/// `file` must be open or [`NO_FILE`], and nobody may change it as long as the result is used.
#[cfg(unix)]
unsafe fn map(file: jint, start: jlong, length: jlong) -> Option<Data> {
    if file == NO_FILE {
        return None;
    }
    // borrowed without closing it, because it belongs to Java
    let file = ManuallyDrop::new(unsafe { File::from_raw_fd(file) });
    // a file that can't be mapped is as good as none
    unsafe { Data::map(&file, start.max(0) as u64, length.max(0) as usize) }.ok()
}

/// Android is a Unix. This is only here so that everything can be compiled for the tests on Windows.
#[cfg(not(unix))]
unsafe fn map(_file: jint, _start: jlong, _length: jlong) -> Option<Data> {
    None
}

fn capitals_of(number: jint) -> Capitals {
    match number {
        0 => Capitals::None,
        1 => Capitals::First,
        _ => Capitals::All,
    }
}

/// The languages of `engines`, for the person with these `habits`, which can be zero.
///
/// # Safety
/// `habits` must come from `read`, and no other thread may be changing it.
unsafe fn languages<'a>(engines: &[&'a Engine], habits: jlong) -> Languages<'a> {
    let languages = Languages::new(engines);
    match unsafe { (habits as *const Habits).as_ref() } {
        Some(habits) => languages.with_habits(habits),
        None => languages,
    }
}

/// The engines of all languages that someone types in, the one to expect first at the start.
///
/// # Safety
/// All `handles` must come from `create` and must not be destroyed as long as the result is used.
unsafe fn engines<'e>(env: &JNIEnv, handles: &JLongArray) -> Result<Vec<&'e Engine>> {
    Ok(longs(env, handles)?.into_iter().map(|handle| unsafe { &*(handle as *const Engine) }).collect())
}

/// Checks `text` with several engines, the likeliest language first. Returns an int array and an array of strings: for
/// each word its start, its end, its verdict (0 right, 1 misspelled, 2 wrong word), whether the first suggestion is
/// certain, and how many of the strings are its suggestions.
///
/// # Safety
/// `handles` must come from `create`, and no other thread may be changing them.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeEngine_check<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handles: JLongArray<'a>,
    text: JString<'a>,
    limit: jint,
) -> jobjectArray {
    guard(&mut env, std::ptr::null_mut(), |env| {
        let engines = unsafe { engines(env, &handles) }?;
        let text: String = env.get_string(&text)?.into();
        let (mut numbers, mut suggestions): (Vec<jint>, Vec<String>) = (Vec::new(), Vec::new());
        let mut position = utf16_positions(&text);
        for word in check(&engines, &text, limit.max(0) as usize) {
            let verdict = match word.verdict {
                Verdict::Right => 0,
                Verdict::Misspelled => 1,
                Verdict::WrongWord => 2,
            };
            let (start, end) = (position(word.range.start), position(word.range.end));
            numbers.extend([start, end, verdict, word.is_certain.into(), word.suggestions.len() as jint]);
            suggestions.extend(word.suggestions);
        }
        numbers_and_strings(env, &numbers, &suggestions)
    })
}

/// Puts the taps together from what they typed and where and when they were.
fn touches(
    env: &mut JNIEnv,
    typed: &JString,
    xs: &JFloatArray,
    ys: &JFloatArray,
    times: &JLongArray,
) -> Result<Vec<Touch>> {
    let typed: String = env.get_string(typed)?.into();
    let (xs, ys) = (floats(env, xs)?, floats(env, ys)?);
    let taps = typed.chars().zip(xs).zip(ys).zip(longs(env, times)?);
    Ok(taps.map(|(((typed, x), y), time_ms)| Touch { x, y, time_ms, typed }).collect())
}

fn points(env: &JNIEnv, xs: &JFloatArray, ys: &JFloatArray, times: &JLongArray) -> Result<Vec<Point>> {
    let points = floats(env, xs)?.into_iter().zip(floats(env, ys)?).zip(longs(env, times)?);
    Ok(points.map(|((x, y), time_ms)| Point { x, y, time_ms }).collect())
}

fn counts(env: &JNIEnv, array: &JIntArray) -> Result<Vec<usize>> {
    let mut values = vec![0; env.get_array_length(array)? as usize];
    env.get_int_array_region(array, 0, &mut values)?;
    Ok(values.into_iter().map(|value| value.max(0) as usize).collect())
}

fn floats(env: &JNIEnv, array: &JFloatArray) -> Result<Vec<f32>> {
    let mut values = vec![0.0; env.get_array_length(array)? as usize];
    env.get_float_array_region(array, 0, &mut values)?;
    Ok(values)
}

fn longs(env: &JNIEnv, array: &JLongArray) -> Result<Vec<i64>> {
    let mut values = vec![0; env.get_array_length(array)? as usize];
    env.get_long_array_region(array, 0, &mut values)?;
    Ok(values)
}

/// Returns zero if that part of `file` is not for this version.
///
/// # Safety
/// The file must be open, and nobody may change it as long as the result exists.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeCommas_create<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    file: jint,
    start: jlong,
    length: jlong,
) -> jlong {
    guard(&mut env, 0, |_| {
        let commas = unsafe { map(file, start, length) }.and_then(Commas::read);
        Ok(commas.map_or(0, |commas| Box::into_raw(Box::new(commas)) as jlong))
    })
}

/// # Safety
/// `handle` must come from `NativeCommas.create` and must not be used after this.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeCommas_destroy<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
) {
    drop(unsafe { Box::from_raw(handle as *mut Commas) });
}

/// Where commas are certainly missing in `text`, which ends with a finished word: the places of the spaces that they
/// belong before, as Java counts them.
///
/// # Safety
/// `handle` must come from `NativeCommas.create`.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeCommas_missing<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    text: JString<'a>,
) -> jintArray {
    let commas = unsafe { &*(handle as *const Commas) };
    guard(&mut env, std::ptr::null_mut(), |env| {
        let text: String = env.get_string(&text)?.into();
        let places: Vec<jint> =
            commas.missing(&text).into_iter().map(|at| text[..at].encode_utf16().count() as jint).collect();
        let result = env.new_int_array(places.len() as jint)?;
        env.set_int_array_region(&result, 0, &places)?;
        Ok(result.into_raw())
    })
}

/// Returns zero if that part of `file` is not for this version.
///
/// # Safety
/// The file must be open, and nobody may change it as long as the result exists.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeGrammar_create<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    file: jint,
    start: jlong,
    length: jlong,
) -> jlong {
    guard(&mut env, 0, |_| {
        let grammar = unsafe { map(file, start, length) }.and_then(Grammar::read);
        Ok(grammar.map_or(0, |grammar| Box::into_raw(Box::new(grammar)) as jlong))
    })
}

/// # Safety
/// `handle` must come from `NativeGrammar.create` and must not be used after this.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeGrammar_destroy<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
) {
    drop(unsafe { Box::from_raw(handle as *mut Grammar) });
}

/// The languages that a text can be in. Each has an engine, and at the same place a grammar or zero.
///
/// # Safety
/// `grammars` must come from `NativeGrammar.create` and `engines` from `NativeEngine.create`, and none of them must be
/// destroyed as long as the result is used.
unsafe fn readers<'e>(env: &JNIEnv, grammars: &JLongArray, engines: &JLongArray) -> Result<Vec<Reader<'e>>> {
    let grammars = longs(env, grammars)?.into_iter().map(|handle| unsafe { (handle as *const Grammar).as_ref() });
    let engines = unsafe { self::engines(env, engines) }?;
    Ok(engines.into_iter().zip(grammars).map(|(engine, grammar)| Reader { engine, grammar }).collect())
}

/// Finds what to fix in the whole `text`, with several `engines`, the likeliest language first. For the result see
/// [`fixes`].
///
/// # Safety
/// `grammars` must be zero or come from `NativeGrammar.create`. `engines` must come from `NativeEngine.create`, and no other thread may
/// be changing them.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeGrammar_proofread<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    grammars: JLongArray<'a>,
    engines: JLongArray<'a>,
    text: JString<'a>,
) -> jobjectArray {
    guard(&mut env, std::ptr::null_mut(), |env| {
        let readers = unsafe { readers(env, &grammars, &engines) }?;
        let text: String = env.get_string(&text)?.into();
        fixes(env, &text, proofread(&readers, &text))
    })
}

/// Finds the words of the last sentence of `text` that are certainly wrong. For the result see [`fixes`].
///
/// # Safety
/// The same as for `proofread`.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeGrammar_mend<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    grammars: JLongArray<'a>,
    engines: JLongArray<'a>,
    text: JString<'a>,
    ends: jboolean,
) -> jobjectArray {
    guard(&mut env, std::ptr::null_mut(), |env| {
        let readers = unsafe { readers(env, &grammars, &engines) }?;
        let text: String = env.get_string(&text)?.into();
        fixes(env, &text, mend(&readers, &text, ends != 0))
    })
}

/// Returns the `words` that are offered for the one being typed after `before`, with the form first that fits the sentence.
///
/// # Safety
/// The same as for `proofread`.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeGrammar_prefer<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    grammars: JLongArray<'a>,
    engines: JLongArray<'a>,
    before: JString<'a>,
    words: JObjectArray<'a>,
) -> jobjectArray {
    guard(&mut env, std::ptr::null_mut(), |env| {
        let readers = unsafe { readers(env, &grammars, &engines) }?;
        let before: String = env.get_string(&before)?.into();
        let mut offered: Vec<String> = Vec::new();
        for index in 0..env.get_array_length(&words)? {
            let word = JString::from(env.get_object_array_element(&words, index)?);
            offered.push(env.get_string(&word)?.into());
        }
        prefer(&readers, &before, &mut offered);
        let result = env.new_object_array(offered.len() as i32, "java/lang/String", JObject::null())?;
        for (index, word) in offered.iter().enumerate() {
            let word = env.new_string(word)?;
            env.set_object_array_element(&result, index as i32, word)?;
        }
        Ok(result.into_raw())
    })
}

/// Returns an int array and an array of strings: for each fix of `text` its start, its end, its kind (in the order of
/// [`FixKind`]), whether it is certain, and how many of the strings are what to put there, best first.
fn fixes(env: &mut JNIEnv, text: &str, fixes: Vec<Fix>) -> Result<jobjectArray> {
    let (mut numbers, mut strings): (Vec<jint>, Vec<String>) = (Vec::new(), Vec::new());
    let mut position = utf16_positions(text);
    for fix in fixes {
        let kind = match fix.kind {
            FixKind::Spelling => 0,
            FixKind::Grammar => 1,
            FixKind::Order => 2,
            FixKind::Marks => 3,
        };
        let (start, end) = (position(fix.range.start), position(fix.range.end));
        numbers.extend([start, end, kind, fix.is_certain.into(), 1 + fix.others.len() as jint]);
        strings.push(fix.text);
        strings.extend(fix.others);
    }
    numbers_and_strings(env, &numbers, &strings)
}

/// Turns places in `text` into the ones that Java counts, which has UTF-16. They must be asked for in order.
fn utf16_positions(text: &str) -> impl FnMut(usize) -> jint {
    let (mut bytes, mut units) = (0, 0);
    move |byte| {
        units += text[bytes..byte].encode_utf16().count();
        bytes = byte;
        units as jint
    }
}

fn numbers_and_strings(env: &mut JNIEnv, numbers: &[jint], strings: &[String]) -> Result<jobjectArray> {
    let number_array = env.new_int_array(numbers.len() as i32)?;
    env.set_int_array_region(&number_array, 0, numbers)?;
    let string_array: JObjectArray = env.new_object_array(strings.len() as i32, "java/lang/String", JObject::null())?;
    for (index, string) in strings.iter().enumerate() {
        let string = env.new_string(string)?;
        env.set_object_array_element(&string_array, index as i32, &string)?;
        env.delete_local_ref(string)?; // a long text has more of them than there is room for
    }
    let result: JObjectArray = env.new_object_array(2, "java/lang/Object", JObject::null())?;
    env.set_object_array_element(&result, 0, number_array)?;
    env.set_object_array_element(&result, 1, string_array)?;
    Ok(result.into_raw())
}

/// Reads all that is left in `stream`, an `InputStream`.
fn read_all(env: &mut JNIEnv, stream: &JObject) -> Result<Vec<u8>> {
    const AT_ONCE: usize = 1 << 18;
    let buffer = env.new_byte_array(AT_ONCE as jint)?;
    let mut bytes = Vec::new();
    loop {
        let count = env.call_method(stream, "read", "([B)I", &[(&buffer).into()])?.i()?;
        if count < 0 {
            return Ok(bytes);
        }
        let start = bytes.len();
        bytes.resize(start + (count as usize).min(AT_ONCE), 0);
        // the same bytes, which Java calls signed
        let part = &mut bytes[start..];
        let part = unsafe { std::slice::from_raw_parts_mut(part.as_mut_ptr().cast::<i8>(), part.len()) };
        env.get_byte_array_region(&buffer, 0, part)?;
    }
}

/// Returns zero if `network`, an `InputStream`, or `vocabulary` are not for this version.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_cyberowl7_flickwort_NativeTranslator_create<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    network: JObject<'a>,
    vocabulary: JByteArray<'a>,
) -> jlong {
    guard(&mut env, 0, |env| {
        let vocabulary = env.convert_byte_array(&vocabulary)?;
        let network = read_all(env, &network)?;
        let translator = Translator::read(network, &vocabulary);
        Ok(translator.map_or(0, |translator| Box::into_raw(Box::new(translator)) as jlong))
    })
}

/// # Safety
/// `handle` must come from `NativeTranslator.create` and must not be used again.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeTranslator_destroy(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    drop(unsafe { Box::from_raw(handle as *mut Translator) });
}

/// Returns null once `cancelled`, an `AtomicBoolean`, is true.
///
/// # Safety
/// `handle` must come from `NativeTranslator.create`.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_flickwort_NativeTranslator_translate<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    text: JString<'a>,
    cancelled: JObject<'a>,
) -> jstring {
    let translator = unsafe { &*(handle as *const Translator) };
    guard(&mut env, std::ptr::null_mut(), |env| {
        let text: String = env.get_string(&text)?.into();
        let env = RefCell::new(env);
        // stops as well if Java can't answer
        let goes_on = || {
            let answer = env.borrow_mut().call_method(&cancelled, "get", "()Z", &[]).and_then(|value| value.z());
            matches!(answer, Ok(false))
        };
        let translation = translator.translate(&text, &goes_on);
        match translation {
            Some(translation) => Ok(env.into_inner().new_string(translation)?.into_raw()),
            None => Ok(std::ptr::null_mut()),
        }
    })
}
