//! QUIC send-stream completion checks shared by legacy and file transfers.

use quinn::{SendStream, VarInt};

/// Finish a send stream and wait until the peer acknowledges its data or resets it.
///
/// `Ok(None)` from `stopped()` means only that the FIN and all stream data were
/// acknowledged; it is not an application-level delivery receipt. `Ok(Some(code))`
/// means the peer reset the stream and must be reported as a send failure instead
/// of being silently discarded by the caller.
pub(crate) async fn finish_and_await_stopped(send: &mut SendStream) -> Result<(), String> {
    send.finish().map_err(|error| error.to_string())?;
    let stopped = send
        .stopped()
        .await
        .map_err(|error| error.to_string())?;
    stopped_result(stopped)
}

/// Convert quinn's stop result without losing the peer's reset code.
pub(crate) fn stopped_result(stopped: Option<VarInt>) -> Result<(), String> {
    match stopped {
        Some(code) => Err(format!("peer stopped stream with error code {code}")),
        None => Ok(()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn peer_reset_is_a_failure_and_normal_ack_is_success() {
        let error = stopped_result(Some(7u32.into())).unwrap_err();
        assert!(error.contains("peer stopped stream"));
        assert!(error.contains('7'));
        assert_eq!(stopped_result(None), Ok(()));
    }
}
