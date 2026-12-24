// SPDX-License-Identifier: GPL-3.0-only
//! The functions behind `NativeEngine.kt`. They only convert between Java and Rust.
//!
//! A handle is a pointer to an [`Engine`] made by `create`. The Kotlin side makes sure that it is used by one thread
//! at a time and never after `destroy`.

use std::panic::{AssertUnwindSafe, catch_unwind};

use jni::JNIEnv;
use jni::errors::Result;
use jni::objects::{JClass, JFloatArray, JLongArray, JObject, JObjectArray, JString};
use jni::sys::{jfloat, jint, jlong, jobjectArray};
use tapling_engine::{Engine, Keyboard, Touch, Words};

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
) -> jlong {
    guard(&mut env, 0, |env| {
        let words: String = env.get_string(&words)?.into();
        Ok(Box::into_raw(Box::new(Engine::new(Words::parse(&words)))) as jlong)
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
        let typed: String = env.get_string(&typed)?.into();
        let before: String = env.get_string(&before)?.into();
        let (xs, ys) = (floats(env, &xs)?, floats(env, &ys)?);
        let mut times_ms = vec![0; env.get_array_length(&times)? as usize];
        env.get_long_array_region(&times, 0, &mut times_ms)?;
        let touches: Vec<Touch> = typed
            .chars()
            .zip(xs)
            .zip(ys)
            .zip(times_ms)
            .map(|(((typed, x), y), time_ms)| Touch { x, y, time_ms, typed })
            .collect();
        let candidates = engine.suggest(&touches, &before, limit.max(0) as usize);
        let result: JObjectArray =
            env.new_object_array(candidates.len() as i32, "java/lang/String", JObject::null())?;
        for (index, candidate) in candidates.iter().enumerate() {
            let word = env.new_string(&candidate.word)?;
            env.set_object_array_element(&result, index as i32, word)?;
        }
        Ok(result.into_raw())
    })
}

fn floats(env: &JNIEnv, array: &JFloatArray) -> Result<Vec<f32>> {
    let mut values = vec![0.0; env.get_array_length(array)? as usize];
    env.get_float_array_region(array, 0, &mut values)?;
    Ok(values)
}
