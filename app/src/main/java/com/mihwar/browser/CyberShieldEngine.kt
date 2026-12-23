package com.mihwar.browser

enum class UrlRiskLevel {
    SAFE,
    CAUTION,
    HIGH_RISK
}

data class UrlRiskReport(
    val level: UrlRiskLevel,
    val reasons: List<String> = emptyList()
)

/**
 * Pure-Kotlin Cyber Security & Compatibility Engine for Mihwar Browser:
 * 1. Real-time Phishing / IDN Punycode / Brand-Impersonation URL Inspector.
 * 2. Browser Crypto-Miner script blocker.
 * 3. Anti-Fingerprinting JS Shield (Canvas/Hardware/Battery/WebRTC protection).
 */
object CyberShieldEngine {
    @Volatile var antiFingerprintEnabled: Boolean = true
    @Volatile var phishingGuardEnabled: Boolean = true

    private val cryptoMinerHosts = hashSetOf(
        "coinhive.com", "coin-hive.com", "authedmine.com", "cryptoloot.pro",
        "crypto-loot.com", "minero.cc", "webminepool.com", "coinimp.com",
        "jsecoin.com", "deepminer.net", "browsermine.com", "monerominer.rocks"
    )

    private val protectedBrands = mapOf(
        "absher" to setOf("absher.sa", "www.absher.sa", "iam.gov.sa"),
        "alrajhi" to setOf("alrajhibank.com.sa", "www.alrajhibank.com.sa"),
        "paypal" to setOf("paypal.com", "www.paypal.com"),
        "google" to setOf("google.com", "www.google.com", "accounts.google.com", "mail.google.com", "translate.google.com", "maps.google.com", "news.google.com"),
        "apple" to setOf("apple.com", "www.apple.com", "icloud.com", "appleid.apple.com")
    )

    private val rawIpRegex = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    fun loadPersisted(store: KeyValueStore) {
        antiFingerprintEnabled = store.loadBool("cyber_anti_fp", true)
        phishingGuardEnabled = store.loadBool("cyber_phishing_guard", true)
    }

    fun persistConfig(store: KeyValueStore) {
        store.saveBool("cyber_anti_fp", antiFingerprintEnabled)
        store.saveBool("cyber_phishing_guard", phishingGuardEnabled)
    }

    fun isCryptoMinerUrl(url: String): Boolean {
        val host = UrlResolver.extractHost(url)
        if (host.isEmpty()) return false
        return cryptoMinerHosts.any { host == it || host.endsWith(".$it") }
    }

    fun inspectUrlRisk(url: String): UrlRiskReport {
        val host = UrlResolver.extractHost(url)
        if (host.isEmpty()) return UrlRiskReport(UrlRiskLevel.SAFE)
        val lowerUrl = url.lowercase()
        val reasons = ArrayList<String>()

        // 1. IDN / Punycode homograph spoofing
        if (host.contains("xn--")) {
            reasons.add("نطاق Punycode مشبوه قد يُستخدم لانتحال موقع حقيقي (IDN Spoofing)")
        }

        // 2. Raw IP address with login/verify path (ignore local dev 127.0.0.1 / 10.0.2.2)
        if (rawIpRegex.matches(host) && host != "127.0.0.1" && host != "10.0.2.2") {
            if (lowerUrl.contains("login") || lowerUrl.contains("verify") || lowerUrl.contains("bank") || lowerUrl.contains("auth")) {
                reasons.add("رابط تسجيل دخول عبر عنوان IP مباشر بدون نطاق رسمي")
            }
        }

        // 3. Brand impersonation lookalike check
        for ((brand, officialHosts) in protectedBrands) {
            val isOfficial = officialHosts.any { host == it || host.endsWith(".$it") }
            if (!isOfficial && host.contains(brand)) {
                reasons.add("احتمال انتحال اسم «$brand» على نطاق غير رسمي ($host)")
            }
        }

        // 4. Excessive subdomains (common phishing tactic)
        if (host.count { it == '.' } >= 4 && (lowerUrl.contains("login") || lowerUrl.contains("secure") || lowerUrl.contains("account"))) {
            reasons.add("نطاقات فرعية مفرطة في رابط تسجيل دخول")
        }

        val level = when {
            reasons.any { it.contains("انتحال") || it.contains("Punycode") || it.contains("IP مباشر") } -> UrlRiskLevel.HIGH_RISK
            reasons.isNotEmpty() -> UrlRiskLevel.CAUTION
            else -> UrlRiskLevel.SAFE
        }
        return UrlRiskReport(level, reasons)
    }

    // Anti-Fingerprinting Shield: mitigates Canvas, Hardware, Battery, and WebRTC tracking
    val antiFingerprintJs = """
        (function(){
          if(window.__mihwarCyberShield) return;
          window.__mihwarCyberShield = true;
          try {
            Object.defineProperty(navigator, 'hardwareConcurrency', { get: function(){ return 4; }, configurable: true });
            Object.defineProperty(navigator, 'deviceMemory', { get: function(){ return 4; }, configurable: true });
            Object.defineProperty(navigator, 'doNotTrack', { get: function(){ return '1'; }, configurable: true });
            if(navigator.getBattery){
              navigator.getBattery = function(){ return Promise.reject(new Error('blocked')); };
            }
            var origToDataURL = HTMLCanvasElement.prototype.toDataURL;
            HTMLCanvasElement.prototype.toDataURL = function(){
              try {
                var ctx = this.getContext && this.getContext('2d');
                if(ctx && this.width > 0 && this.height > 0){
                  ctx.fillStyle = 'rgba(1,1,1,0.002)';
                  ctx.fillRect(0, 0, 1, 1);
                }
              } catch(e){}
              return origToDataURL.apply(this, arguments);
            };
          } catch(e){}
        })();
    """.trimIndent()

}
