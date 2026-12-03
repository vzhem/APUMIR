package com.vladimir.messenger.data.maintenance

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class ShareApkCacheTest {
    @Test fun onlyOldKnownTopLevelApkCopiesAreRemoved() {
        val root = Files.createTempDirectory("share-apk").toFile()
        try {
            val now = System.currentTimeMillis()
            val week = 7L * 24 * 60 * 60 * 1000
            fun make(name: String, time: Long) = root.resolve(name).apply {
                parentFile!!.mkdirs(); writeText("copy"); assertTrue(setLastModified(time))
            }
            val old = make("APU-v11.74.579.apk", now - week - 1000)
            val tmp = make("APU-v11.74.579.apk.tmp", now - week - 1000)
            val fresh = make("APU-v11.74.580.apk", now - 1000)
            val future = make("APU-v11.74.581.apk", now + week)
            val unknown = make("document.apk", now - week - 1000)
            val nested = make("nested/APU-v1.2.apk", now - week - 1000)
            val result = ShareApkCache.sweep(root, now)
            assertEquals(2, result.deleted)
            assertFalse(old.exists()); assertFalse(tmp.exists())
            assertTrue(fresh.exists()); assertTrue(future.exists()); assertTrue(unknown.exists()); assertTrue(nested.exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun sizeReportIsBoundedAndDoesNotFollowLinks() {
        val root = Files.createTempDirectory("storage-size").toFile()
        val outside = Files.createTempDirectory("storage-outside").toFile()
        try {
            root.resolve("data").writeBytes(ByteArray(12))
            outside.resolve("private").writeBytes(ByteArray(500))
            Files.createSymbolicLink(root.resolve("link").toPath(), outside.toPath())
            val result = StorageSizeReport.measure(root)
            assertEquals(12L, result.bytes); assertTrue(result.partial)
            assertTrue(StorageSizeReport.measure(root, maxEntries = 0).partial)
            Files.delete(root.resolve("link").toPath())
        } finally { root.deleteRecursively(); outside.deleteRecursively() }
    }
}
