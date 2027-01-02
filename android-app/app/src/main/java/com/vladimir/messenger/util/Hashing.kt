package com.vladimir.messenger.util

import java.io.File
import java.security.MessageDigest

/** SHA-256 файла в нижнем регистре hex: сверка пакетов, APK и обновлений. */
fun sha256OfFile(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
