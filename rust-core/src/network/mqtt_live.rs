//! Live-only publish for ephemeral control frames (network audit 2026-12-26).
//!
//! `send_message` publishes retained=true: the broker keeps the last frame on
//! `p2pm2/msg/<peer>` and hands it to every later subscriber. That is wanted
//! for the legacy peer-online queue drain (after dequeue it is the only copy
//! left), but wrong for gossip queue summaries — an ephemeral sync hint. A
//! retained summary is re-delivered stale on every late subscribe and stored
//! on BOTH brokers (dual-broker fanout), wasting Worker storage and provoking
//! resend rounds against an outdated digest.

use super::*;

impl MqttTransport {
    /// QoS1, retain=false: reliable to current subscribers, never stored by
    /// the broker.
    pub async fn send_message_live(
        &self,
        to_node_id: &str,
        payload: &str,
    ) -> Result<(), String> {
        let topic = format!("p2pm2/msg/{}", to_node_id);
        self.enqueue_publish(
            "message publish",
            &topic,
            QoS::AtLeastOnce,
            false,
            payload.as_bytes().to_vec(),
        )
        .await
    }
}
