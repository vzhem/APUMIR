package com.vladimir.messenger.service

/**
 * A transport sender field is only a claim. Protected control handlers may use
 * it only when a sealed envelope was successfully opened and its signed binding
 * names that same expected sender.
 */
internal fun hasVerifiedSenderBinding(
    sealed: Boolean,
    openedByExpectedSender: Boolean,
): Boolean = sealed && openedByExpectedSender
