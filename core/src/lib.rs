//! JNI surface for `dev.islandcrab.Core`.
//! Every call is made from the Android main thread; the mutex is only a safety net.

pub mod engine;
pub mod spring;

use std::sync::{LazyLock, Mutex};

use engine::Engine;
use jni::objects::{JClass, JFloatArray};
use jni::sys::{jboolean, jfloat, jint, jlong, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

static ENGINE: LazyLock<Mutex<Engine>> = LazyLock::new(|| Mutex::new(Engine::new()));

fn with<R>(f: impl FnOnce(&mut Engine) -> R) -> R {
    let mut e = ENGINE.lock().unwrap_or_else(|p| p.into_inner());
    f(&mut e)
}

fn b(v: jboolean) -> bool {
    v != JNI_FALSE
}

#[no_mangle]
pub extern "system" fn Java_dev_islandcrab_Core_setMedia(
    _env: JNIEnv, _c: JClass, present: jboolean, pos: jlong, dur: jlong, playing: jboolean, at: jlong, speed: jfloat,
) {
    with(|e| e.set_media(b(present), pos, dur, b(playing), at, speed));
}

#[no_mangle]
pub extern "system" fn Java_dev_islandcrab_Core_setPlaying(_env: JNIEnv, _c: JClass, playing: jboolean, now: jlong) {
    with(|e| e.set_playing(b(playing), now));
}

#[no_mangle]
pub extern "system" fn Java_dev_islandcrab_Core_setTimer(_env: JNIEnv, _c: JClass, end: jlong, now: jlong) {
    with(|e| e.set_timer(end, now));
}

#[no_mangle]
pub extern "system" fn Java_dev_islandcrab_Core_chargePlugged(_env: JNIEnv, _c: JClass, level: jfloat, now: jlong) {
    with(|e| e.charge_plugged(level, now));
}

#[no_mangle]
pub extern "system" fn Java_dev_islandcrab_Core_chargeUnplugged(_env: JNIEnv, _c: JClass) {
    with(|e| e.charge_unplugged());
}

#[no_mangle]
pub extern "system" fn Java_dev_islandcrab_Core_showNotif(_env: JNIEnv, _c: JClass, id: jint, now: jlong) {
    with(|e| e.show_notif(id, now));
}

#[no_mangle]
pub extern "system" fn Java_dev_islandcrab_Core_showCall(_env: JNIEnv, _c: JClass, id: jint) {
    with(|e| e.show_call(id));
}

#[no_mangle]
pub extern "system" fn Java_dev_islandcrab_Core_endCall(_env: JNIEnv, _c: JClass, id: jint) {
    with(|e| e.end_call(id));
}

#[no_mangle]
pub extern "system" fn Java_dev_islandcrab_Core_dismissDrop(_env: JNIEnv, _c: JClass) {
    with(|e| e.dismiss_drop());
}

#[no_mangle]
pub extern "system" fn Java_dev_islandcrab_Core_tapLens(_env: JNIEnv, _c: JClass) -> jint {
    with(|e| e.tap_lens())
}

#[no_mangle]
pub extern "system" fn Java_dev_islandcrab_Core_closeDial(_env: JNIEnv, _c: JClass) {
    with(|e| e.close_dial());
}

#[no_mangle]
pub extern "system" fn Java_dev_islandcrab_Core_dialIsOpen(_env: JNIEnv, _c: JClass) -> jboolean {
    if with(|e| e.dial_is_open()) { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_dev_islandcrab_Core_scrub(_env: JNIEnv, _c: JClass, frac: jfloat) -> jlong {
    with(|e| e.scrub(frac))
}

#[no_mangle]
pub extern "system" fn Java_dev_islandcrab_Core_scrubEnd(_env: JNIEnv, _c: JClass, now: jlong) -> jlong {
    with(|e| e.scrub_end(now))
}

#[no_mangle]
pub extern "system" fn Java_dev_islandcrab_Core_setScreen(_env: JNIEnv, _c: JClass, on: jboolean) {
    with(|e| e.set_screen(b(on)));
}

#[no_mangle]
pub extern "system" fn Java_dev_islandcrab_Core_frame(env: JNIEnv, _c: JClass, now: jlong, out: JFloatArray) -> jboolean {
    let (animating, snap) = with(|e| {
        let a = e.frame(now);
        (a, e.out)
    });
    let _ = env.set_float_array_region(&out, 0, &snap);
    if animating { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_dev_islandcrab_Core_nextWake(_env: JNIEnv, _c: JClass, now: jlong) -> jlong {
    with(|e| e.next_wake(now))
}

#[no_mangle]
pub extern "system" fn Java_dev_islandcrab_Core_snapLen(_env: JNIEnv, _c: JClass) -> jint {
    engine::snap::LEN as jint
}
