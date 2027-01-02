package com.vladimir.messenger.util

import java.nio.charset.StandardCharsets
import java.util.Base64

/** Base64 URL-варианта в UTF-8 строку; `null`, если значение не Base64. */
fun decodeBase64UrlUtf8(value: String): String? = try {
    String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8)
} catch (_: IllegalArgumentException) {
    null
}
