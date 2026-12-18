//! Alal core: pure, on-device logic shared with the Android app through JNI.
//!
//! Nothing in this crate performs I/O, opens sockets or logs. Every function is a pure
//! transformation of its arguments.

pub mod text;
pub mod util;
pub mod context;
pub mod index;
pub mod prompt;
pub mod summary;
pub mod toolcall;
pub mod jni_api;
