//! Thin FFI layer for Image Healer.
//!
//! This crate is the only place where `unsafe` is allowed. It converts types
//! and maps errors between `image-healer-core` and the JVM boundary
//! (UniFFI / JNI will be wired up here later).

pub use image_healer_core::add;
