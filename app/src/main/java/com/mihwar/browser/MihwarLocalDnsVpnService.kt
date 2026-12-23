package com.mihwar.browser

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import kotlin.concurrent.thread

enum class LocalDnsProvider(val code: String, val labelAr: String, val primaryDns: String, val secondaryDns: String) {
    ADGUARD("adguard", "AdGuard DNS (حجب إعلانات وتتبع مجاني)", "94.140.14.14", "94.140.15.15"),
    CLOUDFLARE("cloudflare", "Cloudflare 1.1.1.1 (سرعة وخصوصية)", "1.1.1.1", "1.0.0.1"),
    QUAD9("quad9", "Quad9 9.9.9.9 (حماية سيبرانية ضد التصيد)", "9.9.9.9", "149.112.112.112");

    companion object {
        fun fromCode(code: String?): LocalDnsProvider =
            values().firstOrNull { it.code.equals(code, ignoreCase = true) } ?: ADGUARD
    }
}

/**
 * Pure-Kotlin helper & WebView ProxyController bridge for:
 * - Free local Private DNS VPN (on-device TUN DNS resolver, zero paid VPN server).
 * - Optional local proxy routing (e.g. Orbot/Tor 127.0.0.1:8118) for IP-level privacy.
 */
object MihwarPrivacyTunnel {
    const val ORBOT_LOCAL_PROXY = "http://127.0.0.1:8118"

    @Volatile var localDnsVpnActive: Boolean = false
    @Volatile var activeDnsProvider: LocalDnsProvider = LocalDnsProvider.ADGUARD
    @Volatile var localProxyEnabled: Boolean = false

    fun applyWebViewProxy(proxyUrl: String?, onDone: (Boolean) -> Unit = {}) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            onDone(false)
            return
        }
        runCatching {
            val controller = ProxyController.getInstance()
            if (proxyUrl.isNullOrBlank()) {
                localProxyEnabled = false
                controller.clearProxyOverride({ it.run() }) { onDone(true) }
            } else {
                val config = ProxyConfig.Builder()
                    .addProxyRule(proxyUrl)
                    .addDirect()
                    .build()
                localProxyEnabled = true
                controller.setProxyOverride(config, { it.run() }) { onDone(true) }
            }
        }.onFailure { onDone(false) }
    }
}

/**
 * 100% Free Local Android VpnService for On-Device Private DNS Filtering.
 * Does NOT require any paid server or account: routes DNS queries through
 * the selected privacy/adblock/cyber-security DNS resolver cleanly on-device.
 */
class MihwarLocalDnsVpnService : VpnService() {
    companion object {
        const val ACTION_START = "com.mihwar.browser.action.START_LOCAL_DNS_VPN"
        const val ACTION_STOP = "com.mihwar.browser.action.STOP_LOCAL_DNS_VPN"
        const val EXTRA_DNS_CODE = "extra_dns_code"
        private const val TAG = "MihwarDnsVpn"
        private const val DNS_PORT = 53
        private const val DNS_TIMEOUT_MS = 3_000
        private const val MAX_DNS_RESPONSE_BYTES = 4096

        fun start(context: Context, provider: LocalDnsProvider) {
            val i = Intent(context, MihwarLocalDnsVpnService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_DNS_CODE, provider.code)
            }
            context.startService(i)
        }

        fun stop(context: Context) {
            val i = Intent(context, MihwarLocalDnsVpnService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(i)
        }
    }

    private var vpnInterface: ParcelFileDescriptor? = null
    @Volatile private var packetThread: Thread? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            teardown()
            stopSelf()
            return START_NOT_STICKY
        }
        val provider = LocalDnsProvider.fromCode(intent?.getStringExtra(EXTRA_DNS_CODE))
        establishLocalDnsTunnel(provider)
        return START_STICKY
    }

    private fun establishLocalDnsTunnel(provider: LocalDnsProvider) {
        teardown()
        try {
            val builder = Builder()
                .setSession("Mihwar Local DNS Shield (${provider.labelAr})")
                .addAddress("10.111.222.1", 32)
                .addDnsServer(provider.primaryDns)
                .addDnsServer(provider.secondaryDns)
                .addRoute(provider.primaryDns, 32)
                .addRoute(provider.secondaryDns, 32)
                .setMtu(1500)
            val established = builder.establish()
                ?: error("Android رفض إنشاء واجهة VPN")
            vpnInterface = established
            MihwarPrivacyTunnel.activeDnsProvider = provider
            MihwarPrivacyTunnel.localDnsVpnActive = true
            packetThread = thread(name = "MihwarDnsVpn") {
                forwardDnsPackets(established, provider)
            }
        } catch (error: Exception) {
            MihwarPrivacyTunnel.localDnsVpnActive = false
            Log.e(TAG, "Failed to establish local DNS VPN", error)
            stopSelf()
        }
    }

    private fun forwardDnsPackets(
        vpn: ParcelFileDescriptor,
        provider: LocalDnsProvider
    ) {
        val packet = ByteArray(32767)
        try {
            FileInputStream(vpn.fileDescriptor).use { input ->
                FileOutputStream(vpn.fileDescriptor).use { output ->
                    while (!Thread.currentThread().isInterrupted) {
                        val size = input.read(packet)
                        if (size <= 0) continue
                        val query = DnsIpv4PacketCodec.parseQuery(packet, size) ?: continue
                        val response = resolveDns(query, provider) ?: continue
                        output.write(DnsIpv4PacketCodec.buildResponse(query, response))
                    }
                }
            }
        } catch (error: Exception) {
            if (MihwarPrivacyTunnel.localDnsVpnActive) {
                Log.e(TAG, "Local DNS packet forwarding stopped", error)
                MihwarPrivacyTunnel.localDnsVpnActive = false
                stopSelf()
            }
        }
    }

    private fun resolveDns(query: DnsIpv4Query, provider: LocalDnsProvider): ByteArray? {
        val servers = listOf(provider.primaryDns, provider.secondaryDns)
        for (serverAddress in servers) {
            try {
                DatagramSocket().use { socket ->
                    if (!protect(socket)) return null
                    socket.soTimeout = DNS_TIMEOUT_MS
                    val server = InetAddress.getByName(serverAddress)
                    val request = DatagramPacket(query.payload, query.payload.size, server, DNS_PORT)
                    socket.send(request)
                    val responseBuffer = ByteArray(MAX_DNS_RESPONSE_BYTES)
                    val response = DatagramPacket(responseBuffer, responseBuffer.size)
                    socket.receive(response)
                    if (response.port == DNS_PORT && response.address == server) {
                        return response.data.copyOf(response.length)
                    }
                }
            } catch (_: SocketTimeoutException) {
                continue
            } catch (error: Exception) {
                Log.w(TAG, "DNS resolver request failed for $serverAddress", error)
            }
        }
        return null
    }

    private fun teardown() {
        packetThread?.interrupt()
        packetThread = null
        runCatching { vpnInterface?.close() }
        vpnInterface = null
        MihwarPrivacyTunnel.localDnsVpnActive = false
    }

    override fun onRevoke() {
        teardown()
        super.onRevoke()
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }

}

data class DnsIpv4Query(
    val sourceAddress: ByteArray,
    val destinationAddress: ByteArray,
    val sourcePort: Int,
    val identification: Int,
    val payload: ByteArray
)

object DnsIpv4PacketCodec {
    fun parseQuery(packet: ByteArray, size: Int): DnsIpv4Query? {
        if (size < IPV4_HEADER_BYTES + UDP_HEADER_BYTES) return null
        if ((packet[0].toInt() ushr 4) != 4) return null
        val headerLength = (packet[0].toInt() and 0x0F) * 4
        if (headerLength < IPV4_HEADER_BYTES || size < headerLength + UDP_HEADER_BYTES) return null
        if (packet[9].toInt() and 0xFF != UDP_PROTOCOL) return null
        val flagsAndOffset = readUnsignedShort(packet, 6)
        if (flagsAndOffset and FRAGMENT_OFFSET_MASK != 0 || flagsAndOffset and MORE_FRAGMENTS != 0) return null

        val totalLength = readUnsignedShort(packet, 2)
        if (totalLength > size || totalLength < headerLength + UDP_HEADER_BYTES) return null
        val sourcePort = readUnsignedShort(packet, headerLength)
        val destinationPort = readUnsignedShort(packet, headerLength + 2)
        val udpLength = readUnsignedShort(packet, headerLength + 4)
        if (destinationPort != DNS_PORT || udpLength < UDP_HEADER_BYTES + DNS_HEADER_BYTES || headerLength + udpLength > totalLength) return null

        val payloadStart = headerLength + UDP_HEADER_BYTES
        val payloadEnd = headerLength + udpLength
        return DnsIpv4Query(
            sourceAddress = packet.copyOfRange(12, 16),
            destinationAddress = packet.copyOfRange(16, 20),
            sourcePort = sourcePort,
            identification = readUnsignedShort(packet, 4),
            payload = packet.copyOfRange(payloadStart, payloadEnd)
        )
    }

    fun buildResponse(query: DnsIpv4Query, dnsPayload: ByteArray): ByteArray {
        require(query.sourceAddress.size == IPV4_ADDRESS_BYTES && query.destinationAddress.size == IPV4_ADDRESS_BYTES)
        require(dnsPayload.size <= MAX_UDP_PAYLOAD_BYTES)
        val result = ByteArray(IPV4_HEADER_BYTES + UDP_HEADER_BYTES + dnsPayload.size)
        result[0] = 0x45
        writeUnsignedShort(result, 2, result.size)
        writeUnsignedShort(result, 4, query.identification)
        writeUnsignedShort(result, 6, DONT_FRAGMENT)
        result[8] = DEFAULT_TTL
        result[9] = UDP_PROTOCOL.toByte()
        query.destinationAddress.copyInto(result, 12)
        query.sourceAddress.copyInto(result, 16)

        val udpOffset = IPV4_HEADER_BYTES
        writeUnsignedShort(result, udpOffset, DNS_PORT)
        writeUnsignedShort(result, udpOffset + 2, query.sourcePort)
        writeUnsignedShort(result, udpOffset + 4, UDP_HEADER_BYTES + dnsPayload.size)
        dnsPayload.copyInto(result, IPV4_HEADER_BYTES + UDP_HEADER_BYTES)

        writeUnsignedShort(result, 10, checksum(result, 0, IPV4_HEADER_BYTES))
        return result
    }

    private fun readUnsignedShort(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    private fun writeUnsignedShort(data: ByteArray, offset: Int, value: Int) {
        data[offset] = (value ushr 8).toByte()
        data[offset + 1] = value.toByte()
    }

    private fun checksum(data: ByteArray, offset: Int, length: Int): Int {
        var sum = 0L
        var index = offset
        while (index < offset + length) {
            sum += (((data[index].toInt() and 0xFF) shl 8) or (data[index + 1].toInt() and 0xFF)).toLong()
            index += 2
        }
        while (sum ushr 16 != 0L) sum = (sum and 0xFFFF) + (sum ushr 16)
        return sum.inv().toInt() and 0xFFFF
    }

    private const val IPV4_HEADER_BYTES = 20
    private const val IPV4_ADDRESS_BYTES = 4
    private const val UDP_HEADER_BYTES = 8
    private const val DNS_HEADER_BYTES = 12
    private const val UDP_PROTOCOL = 17
    private const val DNS_PORT = 53
    private const val DEFAULT_TTL: Byte = 64
    private const val DONT_FRAGMENT = 0x4000
    private const val FRAGMENT_OFFSET_MASK = 0x1FFF
    private const val MORE_FRAGMENTS = 0x2000
    private const val MAX_UDP_PAYLOAD_BYTES = 65_507
}
