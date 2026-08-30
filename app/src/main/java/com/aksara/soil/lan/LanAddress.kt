package com.aksara.soil.lan

import java.net.Inet4Address
import java.net.NetworkInterface

/** Best-effort primary LAN IPv4 address of the device. */
object LanAddress {
    fun ipv4(): String? = try {
        NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.asSequence() }
            .firstOrNull {
                !it.isLoopbackAddress && it is Inet4Address &&
                    it.hostAddress?.startsWith("169.254") != true
            }
            ?.hostAddress
    } catch (_: Exception) {
        null
    }
}
