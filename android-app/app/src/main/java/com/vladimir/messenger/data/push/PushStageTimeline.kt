package com.vladimir.messenger.data.push

/** Bounded, process-local breadcrumbs. No payloads, routes or installation identifiers. */
internal object PushStageTimeline {
    enum class Stage {
        HTTP_ACCEPTED, HTTP_THROTTLED, HTTP_REJECTED, HTTP_503, HTTP_5XX,
        HTTP_UNEXPECTED, HTTP_TRANSPORT_ERROR,
        FCM_CALLBACK, FCM_DISABLED, FCM_HIGH_PRIORITY, FCM_PRIORITY_LOWERED, FCM_GAP,
        INBOX_QUEUED, INBOX_NO_SCHEDULER, INBOX_IGNORED, INBOX_UNAVAILABLE, INBOX_ERROR,
        CORE_SERVICE_REQUESTED, CORE_SERVICE_REFUSED, CORE_NUDGED, RELAY_ENQUEUE_REQUESTED, RELAY_ENQUEUE_FAILED,
        MAILBOX_STARTED, MAILBOX_DISABLED, MAILBOX_NOT_READY, MAILBOX_COMPLETED,
        MAILBOX_RETRY, MAILBOX_UNAVAILABLE, MAILBOX_ERROR, MAILBOX_MESSAGE_COMMITTED,
        RELAY_STARTED, RELAY_IDENTITY_BLOCKED, RELAY_YIELDED, RELAY_GOSSIP_TRIGGERED,
        RELAY_NO_GOSSIP, RELAY_FAILED,
    }

    private data class Event(val sequence: Long, val at: Long, val stage: Stage)
    private val outgoing = ArrayDeque<Event>()
    private val incoming = ArrayDeque<Event>()
    private var sequence = 0L

    @Synchronized fun note(stage: Stage) {
        val isOutgoing = stage.name.startsWith("HTTP_")
        val lane = if (isOutgoing) outgoing else incoming
        val limit = if (isOutgoing) 16 else 32
        if (lane.size == limit) lane.removeFirst()
        lane.addLast(Event(++sequence, System.currentTimeMillis(), stage))
    }

    @Synchronized fun snapshot(): List<Pair<Long, String>> =
        (outgoing + incoming).sortedBy { it.sequence }.map { it.at to it.stage.name }
}
