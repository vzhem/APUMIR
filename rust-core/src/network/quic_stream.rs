//! QUIC send-stream completion checks shared by legacy and file transfers.

use quinn::{RecvStream, SendStream, VarInt};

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

/// Consume through FIN before dropping a receive stream.
///
/// Quinn turns an unread receive stream into `stop(0)` when it is dropped. A
/// length-prefixed frame or a close record is complete before that FIN, so a
/// normal receiver must consume the EOF explicitly; otherwise a healthy sender
/// can observe a spurious reset. Bytes beyond the expected record are rejected
/// instead of being silently accepted.
pub(crate) async fn consume_to_fin(recv: &mut RecvStream) -> Result<(), String> {
    let mut trailing = [0u8; 1];
    match recv.read(&mut trailing).await.map_err(|error| error.to_string())? {
        None => Ok(()),
        Some(_) => Err("peer sent trailing data after the expected record".into()),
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
