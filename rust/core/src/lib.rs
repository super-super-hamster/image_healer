//! Pure Rust business logic for Image Healer.
//!
//! Keep this crate free of FFI/JNI dependencies so it can be tested with
//! plain `cargo test`.

#![forbid(unsafe_code)]

mod read;

/// Adds two integers.
///
/// Placeholder for now; replace it with the real business logic.
pub fn add(a: i32, b: i32) -> i32 {
    a + b
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn add_works() {
        assert_eq!(add(2, 3), 5);
    }
}
