package com.vladimir.messenger.data.maintenance

import java.io.File

/** APK copies are reproducible from the installed app; keep a week after last sharing. */
internal object ShareApkCache {
    val lock = Any()
    private val name = Regex("^APU-v[A-Za-z0-9._-]{1,64}\\.apk(?:\\.tmp)?$")

    fun sweep(root: File, nowMs: Long): TemporaryFileSweep.Result = synchronized(lock) {
        TemporaryFileSweep.sweep(root, nowMs, depthLimit = 0, acceptName = { name.matches(it) })
    }
}
