package io.github.miuzarte.scrcpyforandroid.nativecore

import io.github.miuzarte.scrcpyforandroid.models.ConnectionTarget
import io.github.miuzarte.scrcpyforandroid.models.DeviceShortcut
import java.net.NetworkInterface

internal object LocalDeviceFilter {
    private val LOOPBACK_HOSTS = setOf("127.0.0.1", "localhost", "::1", "0:0:0:0:0:0:0:1")

    fun localIpAddresses(): Set<String> {
        val result = HashSet<String>(LOOPBACK_HOSTS)
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (interfaces.hasMoreElements()) {
                val intf = interfaces.nextElement()
                val addrs = intf.inetAddresses
                while (addrs.hasMoreElements()) {
                    val raw = addrs.nextElement().hostAddress ?: continue
                    val clean = normalizeHost(raw)
                    if (clean.isNotEmpty()) result.add(clean)
                }
            }
        }
        return result
    }

    fun normalizeHost(raw: String): String =
        raw.trim()
            .removePrefix("[")
            .removeSuffix("]")
            .substringBefore('%')
            .lowercase()

    fun isLocalDeviceHost(
        host: String,
        localIps: Set<String> = localIpAddresses(),
    ): Boolean {
        val normalized = normalizeHost(host)
        if (normalized.isEmpty()) return false
        return normalized in LOOPBACK_HOSTS || normalized in localIps
    }

    fun isSelfDeviceShortcut(
        device: DeviceShortcut,
        localIps: Set<String> = localIpAddresses(),
        currentDeviceModel: String = "",
    ): Boolean {
        if (device.isSshTunnelEnabled) return false
        val model = currentDeviceModel.trim()
        val name = device.name.trim()
        if (model.isNotEmpty() && (name.equals(model, ignoreCase = true) || name.startsWith("$model (", ignoreCase = true))) {
            return true
        }
        val parsedHosts = device.addresses
            .mapNotNull { ConnectionTarget.unmarshalFrom(it)?.host }
            .filter { it.isNotBlank() }
        if (parsedHosts.isEmpty()) return false
        return parsedHosts.all { isLocalDeviceHost(it, localIps) }
    }
}
