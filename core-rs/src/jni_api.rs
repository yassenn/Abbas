//! JNI surface for `ai.alal.app.core.NativeCore`.
//!
//! Rules of this boundary:
//! - arguments and results are primitives, strings and flat arrays; no Java objects are
//!   built here and Java is never called back;
//! - every entry point catches panics and JNI errors and returns `null` (or -1), which the
//!   Kotlin wrapper treats as "use the Kotlin implementation";
//! - nothing is logged and no state is kept between calls.

use crate::{context, index, prompt, summary, text, toolcall};
use jni::objects::{JClass, JDoubleArray, JLongArray, JObject, JObjectArray, JString};
use jni::sys::{jboolean, jdouble, jdoubleArray, jint, jlong, jobjectArray, jstring};
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::ptr::null_mut;

/// Bumped whenever a signature or result layout changes; checked by Kotlin at load.
const ABI_VERSION: jint = 1;

type J<T> = Result<T, jni::errors::Error>;

fn guard<T>(default: T, f: impl FnOnce() -> J<T>) -> T {
    match catch_unwind(AssertUnwindSafe(f)) {
        Ok(Ok(v)) => v,
        _ => default,
    }
}

fn string(env: &mut JNIEnv, s: &JString) -> J<String> {
    // SAFETY: the Kotlin declarations type these parameters as String.
    Ok(unsafe { env.get_string_unchecked(s)? }.into())
}

fn opt_string(env: &mut JNIEnv, s: &JString) -> J<Option<String>> {
    if s.is_null() {
        Ok(None)
    } else {
        string(env, s).map(Some)
    }
}

fn string_array(env: &mut JNIEnv, arr: &JObjectArray) -> J<Vec<String>> {
    let len = env.get_array_length(arr)?;
    let mut out = Vec::with_capacity(len as usize);
    for i in 0..len {
        let item = JString::from(env.get_object_array_element(arr, i)?);
        out.push(if item.is_null() { String::new() } else { string(env, &item)? });
        env.delete_local_ref(item)?;
    }
    Ok(out)
}

fn long_array(env: &mut JNIEnv, arr: &JLongArray) -> J<Vec<i64>> {
    let len = env.get_array_length(arr)? as usize;
    let mut out = vec![0i64; len];
    env.get_long_array_region(arr, 0, &mut out)?;
    Ok(out)
}

fn double_array(env: &mut JNIEnv, arr: &JDoubleArray) -> J<Vec<f64>> {
    let len = env.get_array_length(arr)? as usize;
    let mut out = vec![0f64; len];
    env.get_double_array_region(arr, 0, &mut out)?;
    Ok(out)
}

fn new_string(env: &mut JNIEnv, s: &str) -> J<jstring> {
    Ok(env.new_string(s)?.into_raw())
}

fn new_string_array<S: AsRef<str>>(env: &mut JNIEnv, items: &[S]) -> J<jobjectArray> {
    let arr = env.new_object_array(items.len() as i32, "java/lang/String", JObject::null())?;
    for (i, s) in items.iter().enumerate() {
        let js = env.new_string(s.as_ref())?;
        env.set_object_array_element(&arr, i as i32, &js)?;
        env.delete_local_ref(js)?;
    }
    Ok(arr.into_raw())
}

fn new_double_array(env: &mut JNIEnv, values: &[f64]) -> J<jdoubleArray> {
    let arr = env.new_double_array(values.len() as i32)?;
    env.set_double_array_region(&arr, 0, values)?;
    Ok(arr.into_raw())
}

#[no_mangle]
pub extern "system" fn Java_ai_alal_app_core_NativeCore_abiVersion(_env: JNIEnv, _cls: JClass) -> jint {
    ABI_VERSION
}

#[no_mangle]
pub extern "system" fn Java_ai_alal_app_core_NativeCore_chunk<'l>(
    mut env: JNIEnv<'l>,
    _cls: JClass<'l>,
    text: JString<'l>,
    target_words: jint,
    overlap_words: jint,
) -> jobjectArray {
    guard(null_mut(), || {
        let text = string(&mut env, &text)?;
        let chunks = text::chunk(&text, target_words.max(1) as usize, overlap_words.max(0) as usize);
        new_string_array(&mut env, &chunks)
    })
}

#[no_mangle]
pub extern "system" fn Java_ai_alal_app_core_NativeCore_terms<'l>(mut env: JNIEnv<'l>, _cls: JClass<'l>, text: JString<'l>) -> jobjectArray {
    guard(null_mut(), || {
        let text = string(&mut env, &text)?;
        new_string_array(&mut env, &text::terms(&text))
    })
}

/// Result layout: `[index0, score0, index1, score1, ...]`.
#[no_mangle]
pub extern "system" fn Java_ai_alal_app_core_NativeCore_bm25Rank<'l>(
    mut env: JNIEnv<'l>,
    _cls: JClass<'l>,
    query: JString<'l>,
    texts: JObjectArray<'l>,
    titles: JObjectArray<'l>,
    k: jint,
    relative_floor: jdouble,
) -> jdoubleArray {
    guard(null_mut(), || {
        let query = string(&mut env, &query)?;
        let texts = string_array(&mut env, &texts)?;
        let titles = if titles.is_null() { None } else { Some(string_array(&mut env, &titles)?) };
        let hits = text::rank(&query, &texts, titles.as_deref(), k.max(0) as usize, relative_floor);
        let flat: Vec<f64> = hits.iter().flat_map(|(i, s)| [*i as f64, *s]).collect();
        new_double_array(&mut env, &flat)
    })
}

/// Result layout: `[index0, score0, bm25_0, index1, score1, bm25_1, ...]`.
#[no_mangle]
pub extern "system" fn Java_ai_alal_app_core_NativeCore_personalRank<'l>(
    mut env: JNIEnv<'l>,
    _cls: JClass<'l>,
    query: JString<'l>,
    texts: JObjectArray<'l>,
    timestamps: JLongArray<'l>,
    k: jint,
    now: jlong,
    recency_weight: jdouble,
    half_life_days: jdouble,
    relative_floor: jdouble,
) -> jdoubleArray {
    guard(null_mut(), || {
        let query = string(&mut env, &query)?;
        let texts = string_array(&mut env, &texts)?;
        let timestamps = long_array(&mut env, &timestamps)?;
        let hits = index::rank(&query, &texts, &timestamps, k.max(0) as usize, now, recency_weight, half_life_days, relative_floor);
        let flat: Vec<f64> = hits.iter().flat_map(|(i, s, raw)| [*i as f64, *s, *raw]).collect();
        new_double_array(&mut env, &flat)
    })
}

#[no_mangle]
pub extern "system" fn Java_ai_alal_app_core_NativeCore_indexText<'l>(
    mut env: JNIEnv<'l>,
    _cls: JClass<'l>,
    label: JString<'l>,
    timestamp: jlong,
    utc_offset_ms: jint,
    sender: JString<'l>,
    title: JString<'l>,
    app: JString<'l>,
    body: JString<'l>,
) -> jstring {
    guard(null_mut(), || {
        let label = string(&mut env, &label)?;
        let sender = opt_string(&mut env, &sender)?;
        let title = opt_string(&mut env, &title)?;
        let app = opt_string(&mut env, &app)?;
        let body = string(&mut env, &body)?;
        let out = index::build(&label, timestamp, utc_offset_ms as i64, sender.as_deref(), title.as_deref(), app.as_deref(), &body);
        new_string(&mut env, &out)
    })
}

/// `mode`: 0 = SMART, 1 = ALWAYS, 2 = OFF. `top_bm25`: NaN when the index was not searched.
/// Result: `"<inject 0|1>;<hardSkip 0|1>;<score>;<reason>"`.
#[no_mangle]
pub extern "system" fn Java_ai_alal_app_core_NativeCore_contextDecide<'l>(
    mut env: JNIEnv<'l>,
    _cls: JClass<'l>,
    message: JString<'l>,
    mode: jint,
    known_contact: jboolean,
    top_bm25: jdouble,
) -> jstring {
    guard(null_mut(), || {
        let message = string(&mut env, &message)?;
        let mode = match mode {
            1 => context::Mode::Always,
            2 => context::Mode::Off,
            _ => context::Mode::Smart,
        };
        let top = if top_bm25.is_nan() { None } else { Some(top_bm25) };
        let d = context::decide(&message, mode, known_contact != 0, top);
        let out = format!("{};{};{};{}", d.inject as u8, d.hard_skip as u8, d.score, d.reason);
        new_string(&mut env, &out)
    })
}

/// Source name ("SMS", "CALL", ...) or "" when the text names none.
#[no_mangle]
pub extern "system" fn Java_ai_alal_app_core_NativeCore_sourceHint<'l>(mut env: JNIEnv<'l>, _cls: JClass<'l>, text: JString<'l>) -> jstring {
    guard(null_mut(), || {
        let text = string(&mut env, &text)?;
        new_string(&mut env, context::source_hint(&text).unwrap_or(""))
    })
}

/// Result: first line is the kept ids, comma separated; the rest is the body.
#[no_mangle]
pub extern "system" fn Java_ai_alal_app_core_NativeCore_contextPack<'l>(
    mut env: JNIEnv<'l>,
    _cls: JClass<'l>,
    inventory: JString<'l>,
    ids: JLongArray<'l>,
    lines: JObjectArray<'l>,
    scores: JDoubleArray<'l>,
    budget: jint,
) -> jstring {
    guard(null_mut(), || {
        let inventory = string(&mut env, &inventory)?;
        let ids = long_array(&mut env, &ids)?;
        let lines = string_array(&mut env, &lines)?;
        let scores = double_array(&mut env, &scores)?;
        let refs: Vec<&str> = lines.iter().map(String::as_str).collect();
        let (body, kept) = context::pack(&inventory, &ids, &refs, &scores, budget.max(0) as usize);
        let mut out = kept.iter().map(i64::to_string).collect::<Vec<_>>().join(",");
        out.push('\n');
        out.push_str(&body);
        new_string(&mut env, &out)
    })
}

#[no_mangle]
pub extern "system" fn Java_ai_alal_app_core_NativeCore_contextWrap<'l>(mut env: JNIEnv<'l>, _cls: JClass<'l>, body: JString<'l>) -> jstring {
    guard(null_mut(), || {
        let body = string(&mut env, &body)?;
        new_string(&mut env, &context::wrap(&body))
    })
}

/// Result: `"N"` (no call), `"M<reason>"` (malformed) or `"C<name>\n<arguments json>"`.
#[no_mangle]
pub extern "system" fn Java_ai_alal_app_core_NativeCore_toolParse<'l>(mut env: JNIEnv<'l>, _cls: JClass<'l>, reply: JString<'l>) -> jstring {
    guard(null_mut(), || {
        let reply = string(&mut env, &reply)?;
        let out = match toolcall::parse(&reply) {
            toolcall::ToolParse::None => "N".to_string(),
            toolcall::ToolParse::Malformed(reason) => format!("M{reason}"),
            toolcall::ToolParse::Call { name, arguments_json } => format!("C{name}\n{arguments_json}"),
        };
        new_string(&mut env, &out)
    })
}

#[no_mangle]
pub extern "system" fn Java_ai_alal_app_core_NativeCore_toolStrip<'l>(mut env: JNIEnv<'l>, _cls: JClass<'l>, reply: JString<'l>) -> jstring {
    guard(null_mut(), || {
        let reply = string(&mut env, &reply)?;
        new_string(&mut env, &toolcall::strip_calls(&reply))
    })
}

/// Result: `[summaryCount, summary..., task0, due0, task1, due1, ...]`; an empty due means none.
#[no_mangle]
pub extern "system" fn Java_ai_alal_app_core_NativeCore_digestParse<'l>(mut env: JNIEnv<'l>, _cls: JClass<'l>, raw: JString<'l>) -> jobjectArray {
    guard(null_mut(), || {
        let raw = string(&mut env, &raw)?;
        let d = summary::parse_digest(&raw);
        let mut flat: Vec<String> = Vec::with_capacity(1 + d.summary.len() + d.todos.len() * 2);
        flat.push(d.summary.len().to_string());
        flat.extend(d.summary);
        for (task, due) in d.todos {
            flat.push(task);
            flat.push(due);
        }
        new_string_array(&mut env, &flat)
    })
}

/// 1 = noise, 0 = not noise, -1 = failed.
#[no_mangle]
pub extern "system" fn Java_ai_alal_app_core_NativeCore_isNoise<'l>(mut env: JNIEnv<'l>, _cls: JClass<'l>, body: JString<'l>) -> jint {
    guard(-1, || {
        let body = string(&mut env, &body)?;
        Ok(summary::is_noise(&body) as jint)
    })
}

#[no_mangle]
pub extern "system" fn Java_ai_alal_app_core_NativeCore_todoNormalize<'l>(mut env: JNIEnv<'l>, _cls: JClass<'l>, text: JString<'l>) -> jstring {
    guard(null_mut(), || {
        let text = string(&mut env, &text)?;
        new_string(&mut env, &summary::normalize_todo(&text))
    })
}

#[no_mangle]
pub extern "system" fn Java_ai_alal_app_core_NativeCore_summaryChunk<'l>(
    mut env: JNIEnv<'l>,
    _cls: JClass<'l>,
    sections: JObjectArray<'l>,
    budget: jint,
) -> jobjectArray {
    guard(null_mut(), || {
        let sections = string_array(&mut env, &sections)?;
        new_string_array(&mut env, &summary::chunk_sections(&sections, budget.max(1) as usize))
    })
}

/// `categories` and `instructions` describe the selected blocks, de-duplicated and in catalogue order.
#[no_mangle]
pub extern "system" fn Java_ai_alal_app_core_NativeCore_buildPrompt<'l>(
    mut env: JNIEnv<'l>,
    _cls: JClass<'l>,
    draft: JString<'l>,
    categories: JObjectArray<'l>,
    instructions: JObjectArray<'l>,
) -> jstring {
    guard(null_mut(), || {
        let draft = string(&mut env, &draft)?;
        let categories = string_array(&mut env, &categories)?;
        let instructions = string_array(&mut env, &instructions)?;
        let c: Vec<&str> = categories.iter().map(String::as_str).collect();
        let i: Vec<&str> = instructions.iter().map(String::as_str).collect();
        new_string(&mut env, &prompt::build(&draft, &c, &i))
    })
}
