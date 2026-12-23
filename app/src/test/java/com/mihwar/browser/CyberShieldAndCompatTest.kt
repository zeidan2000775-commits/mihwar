package com.mihwar.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CyberShieldAndCompatTest {

    @Test
    fun phishingInspector_flagsPunycodeBrandImpersonationAndAllowsOfficialSites() {
        val official = CyberShieldEngine.inspectUrlRisk("https://www.absher.sa/portal/landing.html")
        assertEquals(UrlRiskLevel.SAFE, official.level)

        val google = CyberShieldEngine.inspectUrlRisk("https://accounts.google.com/signin")
        assertEquals(UrlRiskLevel.SAFE, google.level)

        val spoof = CyberShieldEngine.inspectUrlRisk("https://absher-verify-login.evil.xyz/auth")
        assertEquals(UrlRiskLevel.HIGH_RISK, spoof.level)
        assertTrue(spoof.reasons.isNotEmpty())

        val puny = CyberShieldEngine.inspectUrlRisk("https://xn--pple-43d.com/login")
        assertEquals(UrlRiskLevel.HIGH_RISK, puny.level)

        val rawIpLogin = CyberShieldEngine.inspectUrlRisk("https://185.22.10.5/bank/login")
        assertEquals(UrlRiskLevel.HIGH_RISK, rawIpLogin.level)
    }

    @Test
    fun cryptoMinerBlocker_blocksMinersAndAllowsNormalSites() {
        assertTrue(CyberShieldEngine.isCryptoMinerUrl("https://coinhive.com/lib/coinhive.min.js"))
        assertTrue(CyberShieldEngine.isCryptoMinerUrl("https://cdn.cryptoloot.pro/miner.js"))
        assertFalse(CyberShieldEngine.isCryptoMinerUrl("https://ar.wikipedia.org/wiki/Android"))
    }

    @Test
    fun privacyShieldAndLocalDnsProviders_configuredCleanly() {
        assertTrue(CyberShieldEngine.antiFingerprintJs.contains("hardwareConcurrency"))
        assertEquals(LocalDnsProvider.ADGUARD, LocalDnsProvider.fromCode("adguard"))
        assertEquals("94.140.14.14", LocalDnsProvider.ADGUARD.primaryDns)
        assertEquals("1.1.1.1", LocalDnsProvider.CLOUDFLARE.primaryDns)
        assertEquals("9.9.9.9", LocalDnsProvider.QUAD9.primaryDns)
    }

    @Test
    fun dnsPacketCodec_parsesQueriesAndReturnsReverseAddressResponse() {
        val queryPacket = ByteArray(40)
        queryPacket[0] = 0x45
        queryPacket[2] = 0
        queryPacket[3] = 40
        queryPacket[4] = 0x12
        queryPacket[5] = 0x34
        queryPacket[8] = 64.toByte()
        queryPacket[9] = 17.toByte()
        byteArrayOf(10, 111, 222, 2).copyInto(queryPacket, 12)
        byteArrayOf(94, 140, 14, 14).copyInto(queryPacket, 16)
        queryPacket[20] = 0xCF.toByte()
        queryPacket[21] = 0x08
        queryPacket[22] = 0
        queryPacket[23] = 53
        queryPacket[24] = 0
        queryPacket[25] = 20
        queryPacket[28] = 0x12
        queryPacket[29] = 0x34
        queryPacket[30] = 1
        queryPacket[31] = 0
        queryPacket[32] = 0
        queryPacket[33] = 1

        val query = DnsIpv4PacketCodec.parseQuery(queryPacket, queryPacket.size)
        assertTrue(query != null)
        assertEquals(12, query?.payload?.size)

        val dnsResponse = ByteArray(12).apply {
            this[0] = 0x12
            this[1] = 0x34
            this[2] = 0x81.toByte()
            this[3] = 0x80.toByte()
        }
        val responsePacket = DnsIpv4PacketCodec.buildResponse(query!!, dnsResponse)
        assertEquals(40, responsePacket.size)
        assertEquals(0x45, responsePacket[0].toInt())
        assertEquals(53, ((responsePacket[20].toInt() and 0xFF) shl 8) or (responsePacket[21].toInt() and 0xFF))
        assertEquals(10, responsePacket[16].toInt() and 0xFF)
        assertEquals(0x1234, ((responsePacket[4].toInt() and 0xFF) shl 8) or (responsePacket[5].toInt() and 0xFF))
    }

    @Test
    fun dnsPacketCodec_rejectsNonDnsAndFragmentedPackets() {
        val packet = ByteArray(40)
        packet[0] = 0x45
        packet[2] = 0
        packet[3] = 40
        packet[9] = 17
        packet[22] = 0
        packet[23] = 54
        assertEquals(null, DnsIpv4PacketCodec.parseQuery(packet, packet.size))
        packet[23] = 53
        packet[6] = 0x20
        assertEquals(null, DnsIpv4PacketCodec.parseQuery(packet, packet.size))
    }
}
