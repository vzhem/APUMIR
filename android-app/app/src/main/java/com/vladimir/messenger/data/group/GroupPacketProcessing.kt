package com.vladimir.messenger.data.group

/** Only remember successful handling. A failed packet must remain eligible for retry. */
internal suspend fun groupPacketProcessed(
    handle: suspend () -> Unit,
    remember: () -> Unit,
) {
    handle()
    remember()
}
