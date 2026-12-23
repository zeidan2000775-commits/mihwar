package com.mihwar.browser

import android.content.Context
import android.content.Intent
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import java.util.concurrent.Executors

data class WireGuardCountryProfile(
    val id: String,
    val countryLabel: String,
    val endpointHost: String,
    val addedAt: Long
)

/**
 * Pure-Kotlin WireGuard .conf validator & ASCII tunnel-name sanitizer.
 * Never logs or exposes PrivateKey values.
 */
object WireGuardConfigValidator {
    const val MAX_CONFIG_BYTES = 16_384

    fun validate(rawConf: String): Pair<Boolean, String> {
        val trimmed = rawConf.trim()
        if (trimmed.isEmpty()) return false to "ملف الإعداد فارغ"
        if (trimmed.toByteArray(Charsets.UTF_8).size > MAX_CONFIG_BYTES) {
            return false to "حجم ملف الإعداد أكبر من الحد الآمن (16 KB)"
        }
        val lower = trimmed.lowercase()
        if (!lower.contains("[interface]")) return false to "ينقص قسم [Interface]"
        if (!lower.contains("[peer]")) return false to "ينقص قسم [Peer]"
        if (!Regex("(?im)^\\s*privatekey\\s*=\\s*\\S+").containsMatchIn(trimmed)) {
            return false to "ينقص المفتاح الخاص PrivateKey"
        }
        if (!Regex("(?im)^\\s*address\\s*=\\s*\\S+").containsMatchIn(trimmed)) {
            return false to "ينقص عنوان الواجهة Address"
        }
        if (!Regex("(?im)^\\s*publickey\\s*=\\s*\\S+").containsMatchIn(trimmed)) {
            return false to "ينقص المفتاح العام للخادم PublicKey"
        }
        if (!Regex("(?im)^\\s*endpoint\\s*=\\s*\\S+:\\d+").containsMatchIn(trimmed)) {
            return false to "ينقص عنوان الخادم Endpoint (host:port)"
        }
        return true to "OK"
    }

    fun extractEndpointHost(rawConf: String): String {
        val m = Regex("(?im)^\\s*endpoint\\s*=\\s*([^\\s:]+)").find(rawConf)
        return m?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    /**
     * WireGuard Android Tunnel.getName() strictly requires ASCII [a-zA-Z0-9_=+.-]{1,15}.
     */
    fun sanitizeTunnelName(id: String): String {
        val clean = id.replace(Regex("[^a-zA-Z0-9_=+.-]"), "")
        return ("wg" + clean).take(15)
    }
}

/**
 * Stores WireGuard country profiles with every .conf (containing PrivateKey)
 * encrypted at rest using Android Keystore AES-256-GCM via SecureSettingsStore.
 */
class WireGuardProfileStore(
    private val metaStore: KeyValueStore,
    private val secureStore: SecureSettingsStore
) {
    companion object {
        private const val KEY_PROFILES_INDEX = "mihwar_wg_profiles_idx_v1"
        private const val KEY_CONF_PREFIX = "wg_conf_"
    }

    fun listProfiles(): List<WireGuardCountryProfile> {
        val raw = metaStore.load(KEY_PROFILES_INDEX, "")
        if (raw.isBlank()) return emptyList()
        val out = ArrayList<WireGuardCountryProfile>()
        for (line in raw.split("\n")) {
            val parts = line.split("\t")
            if (parts.size < 4) continue
            val id = parts[0]
            val label = parts[1]
            val endpoint = parts[2]
            val addedAt = parts[3].toLongOrNull() ?: 0L
            if (id.isNotBlank() && label.isNotBlank()) {
                out.add(WireGuardCountryProfile(id, label, endpoint, addedAt))
            }
        }
        return out.sortedByDescending { it.addedAt }
    }

    fun importProfile(
        countryLabel: String,
        rawConf: String,
        nowMs: Long = System.currentTimeMillis()
    ): Result<WireGuardCountryProfile> {
        val (valid, err) = WireGuardConfigValidator.validate(rawConf)
        if (!valid) return Result.failure(IllegalArgumentException(err))

        val id = WireGuardConfigValidator.sanitizeTunnelName(nowMs.toString().takeLast(10))
        val safeLabel = countryLabel.replace("\t", " ").replace("\n", " ").trim().ifBlank { "خادم WireGuard" }
        val endpoint = WireGuardConfigValidator.extractEndpointHost(rawConf).ifBlank { "encrypted-peer" }

        secureStore.saveSecureString(KEY_CONF_PREFIX + id, rawConf.trim())
        val updated = listProfiles().filterNot { it.id == id }.toMutableList()
        val profile = WireGuardCountryProfile(id, safeLabel, endpoint, nowMs)
        updated.add(0, profile)
        persistIndex(updated)
        return Result.success(profile)
    }

    fun loadDecryptedConfig(id: String): String? = secureStore.loadSecureString(KEY_CONF_PREFIX + id)

    fun deleteProfile(id: String) {
        secureStore.removeSecureKey(KEY_CONF_PREFIX + id)
        val remaining = listProfiles().filterNot { it.id == id }
        persistIndex(remaining)
    }

    private fun persistIndex(list: List<WireGuardCountryProfile>) {
        val encoded = list.joinToString("\n") { "${it.id}\t${it.countryLabel}\t${it.endpointHost}\t${it.addedAt}" }
        metaStore.save(KEY_PROFILES_INDEX, encoded)
    }
}

/**
 * Real WireGuard GoBackend VPN Controller for Mihwar Browser.
 * Runs all tunnel state transitions off the UI thread and isolates private keys inside Android Keystore.
 */
object MihwarWireGuardController {
    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var backend: GoBackend? = null
    @Volatile private var activeTunnel: MihwarWgTunnel? = null
    @Volatile var activeProfile: WireGuardCountryProfile? = null
        private set
    @Volatile var isConnected: Boolean = false
        private set

    private class MihwarWgTunnel(
        private val tunnelName: String,
        private val onChanged: (Tunnel.State) -> Unit
    ) : Tunnel {
        override fun getName(): String = tunnelName
        override fun onStateChange(newState: Tunnel.State) = onChanged(newState)
    }

    private fun ensureBackend(context: Context): GoBackend {
        backend?.let { return it }
        return synchronized(this) {
            backend ?: GoBackend(context.applicationContext).also { backend = it }
        }
    }

    fun prepareVpnIntent(context: Context): Intent? = runCatching {
        android.net.VpnService.prepare(context)
    }.getOrNull()

    fun connect(
        context: Context,
        profile: WireGuardCountryProfile,
        profileStore: WireGuardProfileStore,
        onResult: (Boolean, String) -> Unit
    ) {
        executor.execute {
            runCatching {
                // Stop local DNS-only VPN if running so the two Android VpnServices never conflict
                if (MihwarPrivacyTunnel.localDnsVpnActive) {
                    MihwarLocalDnsVpnService.stop(context)
                }
                val rawConf = profileStore.loadDecryptedConfig(profile.id)
                    ?: error("تعذّر فك تشفير ملف الإعداد من مخزن المفاتيح")
                val parsedConfig = Config.parse(rawConf.byteInputStream(Charsets.UTF_8))
                val bg = ensureBackend(context)
                activeTunnel?.let { prev ->
                    runCatching { bg.setState(prev, Tunnel.State.DOWN, null) }
                }
                val tunnel = MihwarWgTunnel(WireGuardConfigValidator.sanitizeTunnelName(profile.id)) { state ->
                    isConnected = (state == Tunnel.State.UP)
                    if (!isConnected) activeProfile = null
                }
                val finalState = bg.setState(tunnel, Tunnel.State.UP, parsedConfig)
                activeTunnel = tunnel
                isConnected = (finalState == Tunnel.State.UP)
                activeProfile = if (isConnected) profile else null
                if (isConnected) {
                    onResult(true, "تم الاتصال المشفّر عبر WireGuard (${profile.countryLabel})")
                } else {
                    onResult(false, "لم يكتمل تفعيل نفق WireGuard")
                }
            }.onFailure { err ->
                isConnected = false
                activeProfile = null
                onResult(false, "فشل اتصال WireGuard: ${err.message ?: "تحقق من ملف .conf"}")
            }
        }
    }

    fun disconnect(context: Context, onResult: (Boolean) -> Unit = {}) {
        executor.execute {
            runCatching {
                val bg = ensureBackend(context)
                activeTunnel?.let { bg.setState(it, Tunnel.State.DOWN, null) }
                activeTunnel = null
                activeProfile = null
                isConnected = false
                onResult(true)
            }.onFailure {
                isConnected = false
                activeProfile = null
                onResult(false)
            }
        }
    }
}
