package com.vladimir.messenger.ui.screens.groups

/** A newer message always supersedes the previous result, even when its text is identical. */
internal fun GroupAdminUiState.withError(text: String): GroupAdminUiState =
    copy(error = text, notice = null, messageVersion = messageVersion + 1)

internal fun GroupAdminUiState.withNotice(text: String): GroupAdminUiState =
    copy(error = null, notice = text, messageVersion = messageVersion + 1)

internal fun GroupAdminUiState.dismissMessage(expectedVersion: Long): GroupAdminUiState =
    if (messageVersion == expectedVersion) copy(error = null, notice = null) else this
