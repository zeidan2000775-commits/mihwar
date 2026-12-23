package com.mihwar.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TripleAiEngineTest {

    private class FakeSecureStore : SecureSettingsStore {
        private val map = HashMap<String, String>()
        private val bools = HashMap<String, Boolean>()
        override fun saveSecureBool(key: String, value: Boolean) { bools[key] = value }
        override fun loadSecureBool(key: String, defaultVal: Boolean): Boolean = bools[key] ?: defaultVal
        override fun saveSecureString(key: String, value: String) { map[key] = value }
        override fun loadSecureString(key: String): String? = map[key]
        override fun removeSecureKey(key: String) { map.remove(key) }
    }

    private class FakeKv : KeyValueStore {
        private val map = HashMap<String, String>()
        private val sets = HashMap<String, Set<String>>()
        override fun save(key: String, value: String) { map[key] = value }
        override fun load(key: String, default: String): String = map[key] ?: default
        override fun saveInt(key: String, value: Int) { map[key] = value.toString() }
        override fun loadInt(key: String, defaultVal: Int): Int = map[key]?.toIntOrNull() ?: defaultVal
        override fun saveBool(key: String, value: Boolean) { map[key] = value.toString() }
        override fun loadBool(key: String, defaultVal: Boolean): Boolean = map[key]?.toBooleanStrictOrNull() ?: defaultVal
        override fun saveStringSet(key: String, values: Set<String>) { sets[key] = values.toSet() }
        override fun loadStringSet(key: String): Set<String> = sets[key].orEmpty()
        override fun remove(key: String) {
            map.remove(key)
            sets.remove(key)
        }
        override fun contains(key: String): Boolean = key in map || key in sets
    }

    @Test
    fun automaticFailoverReachesBackup3WhenBothPrimariesFail() {
        val sec = FakeSecureStore()
        val skills = MihwarAiSkillsManager(FakeKv())
        val calls = ArrayList<AiProviderSlot>()

        val engine = MihwarTripleAiEngine(sec, skills) { slot, _, _, _, _ ->
            calls.add(slot)
            if (slot == AiProviderSlot.BACKUP_3_OPENAI) "إجابة من الاحتياطي الثالث" else null
        }
        engine.saveApiKey(AiProviderSlot.PRIMARY_1_GEMINI, "k1")
        engine.saveApiKey(AiProviderSlot.PRIMARY_2_GROQ, "k2")
        engine.saveApiKey(AiProviderSlot.BACKUP_3_OPENAI, "k3")

        val res = engine.askSync("لخّص الصفحة", "محتوى تجريبي طويل", skills.listAllSkills().first(), isSecretTab = false)
        assertEquals(AiProviderSlot.BACKUP_3_OPENAI, res.answeredBy)
        assertTrue(res.usedFailover)
        assertEquals(3, calls.size)
        assertEquals(AiProviderSlot.BACKUP_3_OPENAI, calls.last())
    }

    @Test
    fun secretTabNeverContactsCloudApisInAnyMode() {
        val sec = FakeSecureStore()
        val skills = MihwarAiSkillsManager(FakeKv())
        var cloudCalled = false
        val engine = MihwarTripleAiEngine(sec, skills) { _, _, _, _, _ ->
            cloudCalled = true
            "cloud"
        }
        engine.saveApiKey(AiProviderSlot.PRIMARY_1_GEMINI, "k1")
        engine.saveApiKey(AiProviderSlot.PRIMARY_2_GROQ, "k2")

        for (mode in AiExecutionMode.values()) {
            val res = engine.askSync("اختبار", "نص سري خاص", null, isSecretTab = true, mode = mode)
            assertFalse(cloudCalled)
            assertEquals(AiProviderSlot.LOCAL_FALLBACK, res.answeredBy)
        }
    }

    @Test
    fun codecBuildsMultiTurnJsonAndExtractsReplies() {
        val hist = listOf(
            AiChatMessage(isUser = true, text = "مرحباً"),
            AiChatMessage(isUser = false, text = "أهلاً بك")
        )
        val gemBody = TripleAiCodec.buildGeminiBody("نظام", "سؤال", hist)
        assertTrue(gemBody.contains("\"role\":\"model\""))
        val oaiBody = TripleAiCodec.buildOpenAiCompatBody("llama-3.3-70b-versatile", "نظام", "سؤال", hist)
        assertTrue(oaiBody.contains("\"role\":\"assistant\""))

        val gemJson = """{"candidates":[{"content":{"parts":[{"text":"مرحباً من جيميناي"}]}}]}"""
        val oaiJson = """{"choices":[{"message":{"content":"مرحباً من جروك"}}]}"""
        assertEquals("مرحباً من جيميناي", TripleAiCodec.extractGeminiText(gemJson))
        assertEquals("مرحباً من جروك", TripleAiCodec.extractOpenAiCompatText(oaiJson))
    }
}
