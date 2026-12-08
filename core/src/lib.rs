//! Dishooks core (formerly DiscoAppHooks).
//!
//! Everything that is not pixels lives here: the message document (Discohook
//! `d2` format: multiple messages, embeds, Components V2, threads & forum
//! posts), undo/redo, validation against Discord limits, the Discord markdown
//! parser, share links / JSON import-export, local persistence and the
//! webhook HTTP client. The Android UI only renders snapshots and dispatches
//! edit operations through the UniFFI interface exported by [`engine`].

uniffi::setup_scaffolding!();

pub mod account;
pub mod attach;
pub mod bot;
pub mod codehl;
pub mod color;
pub mod convert;
pub mod editor;
pub mod emoji;
pub mod engine;
pub mod gateway;
pub mod history;
pub mod library;
pub mod error;
pub mod markdown;
pub mod share;
pub mod storage;
pub mod theme;
pub mod time;
pub mod update;
pub mod util;
pub mod validate;
pub mod webhook;

pub use engine::*;
pub use error::CoreError;
