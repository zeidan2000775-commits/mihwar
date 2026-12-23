package com.mihwar.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WireGuardVpnTest {

    private class FakeKvStore : KeyValueStore {
        private val map = HashMap<String, String>()
        private val sets = HashMap<String, Set<String>>()
        override fun save(key: String, value: String) { map[key] = value }
        override fun load(key: String, defaultValue: String): String = map[key] ?: defaultValue
        override fun saveBool(key: String, value: Boolean) { map[key] = value.toString() }
        override fun loadBool(key: String, defaultValue: Boolean): Boolean = map[key]?.toBooleanStrictOrNull() ?: defaultValue
        override fun saveInt(key: String, value: Int) { map[key] = value.toString() }
        override fun loadInt(key: String, defaultValue: Int): Int = map[key]?.toIntOrNull() ?: defaultValue
        override fun saveStringSet(key: String, values: Set<String>) { sets[key] = values.toSet() }
        override fun loadStringSet(key: String): Set<String> = sets[key].orEmpty()
        override fun remove(key: String) {
            map.remove(key)
            sets.remove(key)
        }
        override fun contains(key: String): Boolean = key in map || key in sets
    }

    private class FakeSecureStore : SecureSettingsStore {
        private val bools = HashMap<String, Boolean>()
        private val strings = HashMap<String, String>()
        override fun saveSecureBool(key: String, value: Boolean) { bools[key] = value }
        override fun loadSecureBool(key: String, defaultVal: Boolean): Boolean = bools[key] ?: defaultVal
        override fun saveSecureString(key: String, value: String) { strings[key] = value }
        override fun loadSecureString(key: String): String? = strings[key]
        override fun removeSecureKey(key: String) { strings.remove(key) }
    }

    private val sampleValidConf = """
        [Interface]
        PrivateKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=
        Address = 10.2.0.2/32
        DNS = 10.2.0.1

        [Peer]
        PublicKey = BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=
        AllowedIPs = 0.0.0.0/0
        Endpoint = nl-free-01.protonvpn.net:51820
    """.trimIndent()

    @Test
    fun configValidator_acceptsValidConfAndRejectsMalformedOrOversized() {
        val (ok, _) = WireGuardConfigValidator.validate(sampleValidConf)
        assertTrue(ok)

        val (missingKey, _) = WireGuardConfigValidator.validate("[Interface]\nAddress = 10.0.0.2/32\n[Peer]\nPublicKey = X\nEndpoint = a.com:51820")
        assertFalse(missingKey)

        val (oversized, _) = WireGuardConfigValidator.validate(sampleValidConf + "\n" + "x".repeat(20_000))
        assertFalse(oversized)
    }

    @Test
    fun tunnelNameSanitizer_producesStrictAsciiNameUnder15Chars() {
        val name = WireGuardConfigValidator.sanitizeTunnelName("هولندا-123456789012345")
        assertTrue(name.length in 1..15)
        assertTrue(Regex("^[a-zA-Z0-9_=+.-]{1,15}$").matches(name))
    }

    @Test
    fun profileStore_encryptsListsExtractsEndpointAndDeletesCleanly() {
        val kv = FakeKvStore()
        val sec = FakeSecureStore()
        val store = WireGuardProfileStore(kv, sec)

        val res = store.importProfile("هولندا — Proton", sampleValidConf, nowMs = 1_700_000_001L)
        assertTrue(res.isSuccess)
        val profile = res.getOrThrow()
        assertEquals("هولندا — Proton", profile.countryLabel)
        assertEquals("nl-free-01.protonvpn.net", profile.endpointHost)

        // PrivateKey must NOT appear in plain metadata store
        assertFalse(kv.load("mihwar_wg_profiles_idx_v1", "").contains("PrivateKey"))
        assertTrue(store.loadDecryptedConfig(profile.id)?.contains("PrivateKey") == true)

        store.deleteProfile(profile.id)
        assertTrue(store.listProfiles().isEmpty())
        assertNull(store.loadDecryptedConfig(profile.id))
    }
}
