#[derive(Debug, thiserror::Error, uniffi::Error)]
#[uniffi(flat_error)]
pub enum CoreError {
    /// Bad input from the UI (invalid path, malformed JSON, bad URL…)
    #[error("{0}")]
    Invalid(String),
    /// Discord answered with an error status
    #[error("{0}")]
    Discord(String),
    /// Network / TLS failure
    #[error("{0}")]
    Network(String),
    /// Local file system failure
    #[error("{0}")]
    Io(String),
}

impl From<serde_json::Error> for CoreError {
    fn from(e: serde_json::Error) -> Self {
        CoreError::Invalid(format!("JSON invalide : {e}"))
    }
}

impl From<std::io::Error> for CoreError {
    fn from(e: std::io::Error) -> Self {
        CoreError::Io(e.to_string())
    }
}

pub type Result<T> = std::result::Result<T, CoreError>;
