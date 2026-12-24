// SPDX-License-Identifier: GPL-3.0-only
//! The functions behind `NativeEngine.kt`. They only convert between Java and Rust.
//!
//! A handle is a pointer to an [`Engine`] made by `create`. The Kotlin side makes sure that it is used by one thread
//! at a time and never after `destroy`.

use std::panic::{AssertUnwindSafe, catch_unwind};

use jni::JNIEnv;
use jni::errors::Result;
use jni::objects::{JByteArray, JClass, JFloatArray, JLongArray, JObject, JObjectArray, JString};
use jni::sys::{jboolean, jfloat, jint, jlong, jobjectArray, jstring};
use tapling_engine::{Capitals, Context, Engine, Keyboard, Point, Touch, Words};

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

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_cyberowl7_tapling_NativeEngine_create<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    words: JString<'a>,
    context: JByteArray<'a>,
) -> jlong {
    guard(&mut env, 0, |env| {
        let words: String = env.get_string(&words)?.into();
        // without a context, or with one from another version, words are judged on their own
        let context = if context.is_null() { None } else { Context::read(env.convert_byte_array(&context)?) };
        Ok(Box::into_raw(Box::new(Engine::new(Words::parse(&words), context))) as jlong)
    })
}

/// # Safety
/// `handle` must come from `create` and must not be used after this.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_tapling_NativeEngine_destroy<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
) {
    drop(unsafe { Box::from_raw(handle as *mut Engine) });
}

/// # Safety
/// `handle` must come from `create`, and no other thread may be using it.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_tapling_NativeEngine_setKeyboard<'a>(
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
pub unsafe extern "system" fn Java_io_github_cyberowl7_tapling_NativeEngine_setLearned<'a>(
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

/// Returns the correction, or null if there is none, and then the words to offer.
///
/// # Safety
/// `handle` must come from `create`, and no other thread may be changing it.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_tapling_NativeEngine_suggest<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    typed: JString<'a>,
    xs: JFloatArray<'a>,
    ys: JFloatArray<'a>,
    times: JLongArray<'a>,
    before: JString<'a>,
    limit: jint,
) -> jobjectArray {
    let engine = unsafe { &*(handle as *const Engine) };
    guard(&mut env, std::ptr::null_mut(), |env| {
        let touches = touches(env, &typed, &xs, &ys, &times)?;
        let before: String = env.get_string(&before)?.into();
        let suggestions = engine.suggest(&touches, &before, limit.max(0) as usize);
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

/// Returns what the word should be now that `after` follows it, or null if it is fine.
///
/// # Safety
/// `handle` must come from `create`, and no other thread may be changing it.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_tapling_NativeEngine_reconsider<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    typed: JString<'a>,
    xs: JFloatArray<'a>,
    ys: JFloatArray<'a>,
    times: JLongArray<'a>,
    before: JString<'a>,
    after: JString<'a>,
) -> jstring {
    let engine = unsafe { &*(handle as *const Engine) };
    guard(&mut env, std::ptr::null_mut(), |env| {
        let touches = touches(env, &typed, &xs, &ys, &times)?;
        let before: String = env.get_string(&before)?.into();
        let after: String = env.get_string(&after)?.into();
        match engine.reconsider(&touches, &before, &after) {
            Some(word) => Ok(env.new_string(word)?.into_raw()),
            None => Ok(std::ptr::null_mut()),
        }
    })
}

/// Returns the words that a glide can mean, best first.
///
/// # Safety
/// `handle` must come from `create`, and no other thread may be changing it.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_tapling_NativeEngine_glide<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    xs: JFloatArray<'a>,
    ys: JFloatArray<'a>,
    times: JLongArray<'a>,
    capitals: jint,
    before: JString<'a>,
    limit: jint,
) -> jobjectArray {
    let engine = unsafe { &*(handle as *const Engine) };
    guard(&mut env, std::ptr::null_mut(), |env| {
        let (xs, ys, times) = (floats(env, &xs)?, floats(env, &ys)?, longs(env, &times)?);
        let path: Vec<Point> =
            xs.into_iter().zip(ys).zip(times).map(|((x, y), time_ms)| Point { x, y, time_ms }).collect();
        let capitals = match capitals {
            0 => Capitals::None,
            1 => Capitals::First,
            _ => Capitals::All,
        };
        let before: String = env.get_string(&before)?.into();
        let words = engine.glide(&path, capitals, &before, limit.max(0) as usize);
        let result: JObjectArray = env.new_object_array(words.len() as i32, "java/lang/String", JObject::null())?;
        for (index, word) in words.iter().enumerate() {
            let word = env.new_string(word)?;
            env.set_object_array_element(&result, index as i32, word)?;
        }
        Ok(result.into_raw())
    })
}

/// # Safety
/// `handle` must come from `create`, and no other thread may be changing it.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_cyberowl7_tapling_NativeEngine_knows<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    word: JString<'a>,
) -> jboolean {
    let engine = unsafe { &*(handle as *const Engine) };
    guard(&mut env, 0, |env| {
        let word: String = env.get_string(&word)?.into();
        Ok(engine.knows(&word).into())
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
