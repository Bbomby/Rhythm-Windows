//! JNI entry points for `chromahub.rhythm.desktop.audio.NativeAudio` (all static).
//! Handles are boxed Rust objects passed to Kotlin as `long`; 0 means failure (see `lastError`).

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::PathBuf;
use std::sync::Mutex;

use jni::objects::{JByteArray, JClass, JFloatArray, JString};
use jni::sys::{jboolean, jbyteArray, jfloat, jint, jlong, jlongArray, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

use crate::{Decoder, Output};

pub(crate) fn guard<T>(fallback: T, f: impl FnOnce() -> T) -> T {
    catch_unwind(AssertUnwindSafe(f)).unwrap_or_else(|_| {
        crate::set_error("native panic");
        fallback
    })
}

fn jstr(env: &mut JNIEnv, s: &str) -> jstring {
    env.new_string(s).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

unsafe fn dec<'a>(h: jlong) -> Option<&'a Mutex<Decoder>> {
    (h as *const Mutex<Decoder>).as_ref()
}
unsafe fn out<'a>(h: jlong) -> Option<&'a Output> {
    (h as *const Output).as_ref()
}

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_lastError(mut env: JNIEnv, _c: JClass) -> jstring {
    let e = crate::last_error();
    jstr(&mut env, &e)
}

// ------------------------------------------------------------------ decoder

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_decoderOpen(mut env: JNIEnv, _c: JClass, path: JString) -> jlong {
    let path: String = env.get_string(&path).map(|s| s.into()).unwrap_or_default();
    guard(0, || match Decoder::open(&PathBuf::from(path)) {
        Ok(d) => Box::into_raw(Box::new(Mutex::new(d))) as jlong,
        Err(e) => {
            crate::set_error(e);
            0
        }
    })
}

/// [sampleRate, channels, totalFrames, bitsPerSample]
#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_decoderInfo(env: JNIEnv, _c: JClass, h: jlong) -> jlongArray {
    let v: [i64; 4] = match unsafe { dec(h) }.and_then(|d| d.lock().ok()) {
        Some(d) => [d.sample_rate as i64, d.channels as i64, d.total_frames as i64, d.bits_per_sample as i64],
        None => [0; 4],
    };
    match env.new_long_array(4) {
        Ok(a) => {
            let _ = env.set_long_array_region(&a, 0, &v);
            a.into_raw()
        }
        Err(_) => std::ptr::null_mut(),
    }
}

/// Fills `buf` with interleaved samples; returns samples written, or -1 at end of stream.
#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_decoderRead(env: JNIEnv, _c: JClass, h: jlong, buf: JFloatArray) -> jint {
    let len = env.get_array_length(&buf).unwrap_or(0).max(0) as usize;
    let mut tmp = vec![0f32; len];
    let n = guard(None, || unsafe { dec(h) }.and_then(|d| d.lock().ok()).and_then(|mut d| d.read(&mut tmp)));
    match n {
        Some(n) => {
            let _ = env.set_float_array_region(&buf, 0, &tmp[..n]);
            n as jint
        }
        None => -1,
    }
}

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_decoderSeek(_env: JNIEnv, _c: JClass, h: jlong, frame: jlong) -> jboolean {
    let ok = guard(false, || unsafe { dec(h) }.and_then(|d| d.lock().ok()).map(|mut d| d.seek(frame.max(0) as u64)).unwrap_or(false));
    if ok {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_decoderClose(_env: JNIEnv, _c: JClass, h: jlong) {
    if h != 0 {
        drop(unsafe { Box::from_raw(h as *mut Mutex<Decoder>) });
    }
}

// ------------------------------------------------------------------ output

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_outputOpen(
    _env: JNIEnv,
    _c: JClass,
    rate: jint,
    channels: jint,
    exclusive: jboolean,
    buffer_ms: jint,
) -> jlong {
    guard(0, || match Output::open(rate.max(1) as u32, channels.clamp(1, 8) as usize, exclusive != JNI_FALSE, buffer_ms.max(50) as u32) {
        Ok(o) => Box::into_raw(Box::new(o)) as jlong,
        Err(e) => {
            crate::set_error(e);
            0
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_outputDescription(mut env: JNIEnv, _c: JClass, h: jlong) -> jstring {
    let d = unsafe { out(h) }.map(|o| o.desc.clone()).unwrap_or_default();
    jstr(&mut env, &d)
}

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_outputIsExclusive(_env: JNIEnv, _c: JClass, h: jlong) -> jboolean {
    if unsafe { out(h) }.map(|o| o.exclusive).unwrap_or(false) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

/// Queue `samples` interleaved samples from `buf[offset..]`; blocks up to `timeoutMs`. Returns samples taken.
#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_outputWrite(
    env: JNIEnv,
    _c: JClass,
    h: jlong,
    buf: JFloatArray,
    offset: jint,
    samples: jint,
    timeout_ms: jint,
) -> jint {
    let Some(o) = (unsafe { out(h) }) else { return 0 };
    let n = samples.max(0) as usize;
    let mut tmp = vec![0f32; n];
    if env.get_float_array_region(&buf, offset.max(0), &mut tmp).is_err() {
        return 0;
    }
    guard(0, || o.write(&tmp, timeout_ms.max(0) as u64) as jint)
}

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_outputPlayedFrames(_env: JNIEnv, _c: JClass, h: jlong) -> jlong {
    unsafe { out(h) }.map(|o| o.played_frames() as jlong).unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_outputBufferedFrames(_env: JNIEnv, _c: JClass, h: jlong) -> jint {
    unsafe { out(h) }.map(|o| o.buffered_frames() as jint).unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_outputUnderruns(_env: JNIEnv, _c: JClass, h: jlong) -> jlong {
    unsafe { out(h) }.map(|o| o.underruns() as jlong).unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_outputSetPaused(_env: JNIEnv, _c: JClass, h: jlong, p: jboolean) {
    if let Some(o) = unsafe { out(h) } {
        o.set_paused(p != JNI_FALSE);
    }
}

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_outputSetVolume(_env: JNIEnv, _c: JClass, h: jlong, v: jfloat) {
    if let Some(o) = unsafe { out(h) } {
        o.set_volume(v);
    }
}

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_outputFlush(_env: JNIEnv, _c: JClass, h: jlong, frame: jlong) {
    if let Some(o) = unsafe { out(h) } {
        o.flush(frame.max(0) as u64);
    }
}

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_outputClose(_env: JNIEnv, _c: JClass, h: jlong) {
    if h != 0 {
        drop(unsafe { Box::from_raw(h as *mut Output) });
    }
}

// ------------------------------------------------------------------ DPAPI

fn bytes_in(env: &JNIEnv, a: &JByteArray) -> Vec<u8> {
    env.convert_byte_array(a).unwrap_or_default()
}

fn bytes_out(env: &JNIEnv, r: Result<Vec<u8>, String>) -> jbyteArray {
    match r {
        Ok(v) => env.byte_array_from_slice(&v).map(|a| a.into_raw()).unwrap_or(std::ptr::null_mut()),
        Err(e) => {
            crate::set_error(e);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_protect(env: JNIEnv, _c: JClass, data: JByteArray) -> jbyteArray {
    let v = bytes_in(&env, &data);
    bytes_out(&env, crate::dpapi::protect(&v))
}

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_unprotect(env: JNIEnv, _c: JClass, data: JByteArray) -> jbyteArray {
    let v = bytes_in(&env, &data);
    bytes_out(&env, crate::dpapi::unprotect(&v))
}

// ------------------------------------------------------------------ media controls (SMTC)

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_smtcInit(_env: JNIEnv, _c: JClass, hwnd: jlong) -> jboolean {
    match guard(Err("panic".into()), || crate::smtc::init(hwnd as isize)) {
        Ok(()) => JNI_TRUE,
        Err(e) => {
            crate::set_error(e);
            JNI_FALSE
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_smtcPoll(_env: JNIEnv, _c: JClass) -> jint {
    crate::smtc::poll()
}

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_smtcUpdate(
    mut env: JNIEnv,
    _c: JClass,
    title: JString,
    artist: JString,
    album: JString,
    playing: jboolean,
) {
    let mut s = |j: &JString| -> String { env.get_string(j).map(|s| s.into()).unwrap_or_default() };
    let (t, a, al) = (s(&title), s(&artist), s(&album));
    let _ = guard(Ok(()), || crate::smtc::update(&t, &a, &al, playing != JNI_FALSE));
}

// ------------------------------------------------------------------ offline song analysis (Auto DJ)
// Same as the phone's NativeVisualizer.nativeOffline*: one SongAnalyzer per song, fed the whole
// song, then its map as JSON. Here the samples come in as floats from the desktop decoder.

struct Offline {
    an: rhythm_analysis::SongAnalyzer,
    mono: Vec<f32>,
    pushed: u64,
}

#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_analysisBegin(_env: JNIEnv, _c: JClass, sample_rate: jint) -> jlong {
    guard(0, || {
        let sr = sample_rate.max(8000) as u32;
        let mut an = rhythm_analysis::SongAnalyzer::new(sr);
        an.begin(0);
        Box::into_raw(Box::new(Offline { an, mono: Vec::new(), pushed: 0 })) as jlong
    })
}

/// [buf] holds [frames] interleaved frames of [channels] floats (-1..1).
#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_analysisPush(
    env: JNIEnv,
    _c: JClass,
    h: jlong,
    buf: JFloatArray,
    frames: jint,
    channels: jint,
) {
    let Some(o) = (unsafe { (h as *mut Offline).as_mut() }) else { return };
    let ch = channels.max(1) as usize;
    let n = frames.max(0) as usize;
    let mut tmp = vec![0f32; n * ch];
    if env.get_float_array_region(&buf, 0, &mut tmp).is_err() {
        return;
    }
    guard((), || {
        let use_ch = ch.min(2);
        o.mono.clear();
        o.mono.extend((0..n).map(|f| {
            let s: f32 = (0..use_ch).map(|c| tmp[f * ch + c]).sum();
            s / use_ch as f32
        }));
        let pts = (o.pushed as f64 * 1e6 / o.an.sample_rate as f64) as i64;
        o.an.push(&o.mono, pts);
        o.an.events.clear();
        o.pushed += n as u64;
    })
}

/// Frees the analyser; with [analyse] returns the song map as JSON, else "".
#[no_mangle]
pub extern "system" fn Java_chromahub_rhythm_desktop_audio_NativeAudio_analysisFinish(mut env: JNIEnv, _c: JClass, h: jlong, analyse: jboolean) -> jstring {
    if h == 0 {
        return jstr(&mut env, "");
    }
    let o = unsafe { Box::from_raw(h as *mut Offline) };
    let json = if analyse != JNI_FALSE { guard(String::new(), || o.an.finish().to_json()) } else { String::new() };
    jstr(&mut env, &json)
}
