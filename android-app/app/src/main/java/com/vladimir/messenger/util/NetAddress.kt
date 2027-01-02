package com.vladimir.messenger.util

import java.net.NetworkInterface

/** Первый локальный IPv4 (site-local) активного не-loopback интерфейса, либо `null`. */
fun lanIpv4Address(): String? = runCatching {
    NetworkInterface.getNetworkInterfaces().asSequence()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.asSequence() }
        .filter { it.isSiteLocalAddress }
        .mapNotNull { it.hostAddress }
        .firstOrNull { !it.contains(':') }
}.getOrNull()
