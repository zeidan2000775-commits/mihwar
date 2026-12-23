package com.mihwar.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TripleAiAgentsTest {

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
    fun smartRouterAssignsCodingToGroqAndArabicSynthesisToGemini() {
        val skills = MihwarAiSkillsManager(FakeKv())
        val codeRoute = MihwarAiTaskRouter.route("اكتب كود kotlin لحل المشكلة", "", null, skills.listAllSkills())
        assertEquals(AiProviderSlot.PRIMARY_2_GROQ, codeRoute.leadPrimary)
        assertEquals("coder", codeRoute.autoSkill?.id)

        val sumRoute = MihwarAiTaskRouter.route("", "مقال طويل بالعربية ".repeat(300), null, skills.listAllSkills())
        assertEquals(AiProviderSlot.PRIMARY_1_GEMINI, sumRoute.leadPrimary)
        assertEquals("summarize", sumRoute.autoSkill?.id)
    }

    @Test
    fun councilConsensusRunsBothPrimariesAndSynthesizesViaBackup() {
        val sec = FakeSecureStore()
        val skills = MihwarAiSkillsManager(FakeKv())
        val called = ArrayList<AiProviderSlot>()

        val engine = MihwarTripleAiEngine(sec, skills) { slot, _, _, _, _ ->
            synchronized(called) { called.add(slot) }
            when (slot) {
                AiProviderSlot.PRIMARY_1_GEMINI -> "تحليل جيميناي"
                AiProviderSlot.PRIMARY_2_GROQ -> "تحليل جروك"
                AiProviderSlot.BACKUP_3_OPENAI -> "إجماع موحّد دقيق"
                else -> null
            }
        }
        engine.saveApiKey(AiProviderSlot.PRIMARY_1_GEMINI, "k1")
        engine.saveApiKey(AiProviderSlot.PRIMARY_2_GROQ, "k2")
        engine.saveApiKey(AiProviderSlot.BACKUP_3_OPENAI, "k3")

        val res = engine.askSync("ما أفضل قرار؟", "", null, isSecretTab = false, mode = AiExecutionMode.COUNCIL_CONSENSUS)
        assertTrue(res.text.contains("إجماع موحّد دقيق"))
        assertTrue(called.contains(AiProviderSlot.PRIMARY_1_GEMINI))
        assertTrue(called.contains(AiProviderSlot.PRIMARY_2_GROQ))
        assertTrue(called.contains(AiProviderSlot.BACKUP_3_OPENAI))
    }

    @Test
    fun browserAgentParserWhitelistsHttpsAndBlocksDangerousSchemes() {
        val raw = """
            تم تنفيذ طلبك بنجاح!
            [ACTION:OPEN_URL|https://ar.wikipedia.org/wiki/AI]
            [ACTION:OPEN_URL|javascript:alert(1)]
            [ACTION:OPEN_URL|file:///etc/passwd]
            [ACTION:REMEMBER|اختصر الإجابات دائماً]
            [ACTION:TOGGLE_READER]
        """.trimIndent()
        val parsed = MihwarAiBrowserAgent.parseResponse(raw)
        assertEquals("تم تنفيذ طلبك بنجاح!", parsed.cleanText)
        assertEquals(3, parsed.actions.size)
        assertEquals(AiActionType.OPEN_URL, parsed.actions[0].type)
        assertEquals("https://ar.wikipedia.org/wiki/AI", parsed.actions[0].argument)
        assertEquals(AiActionType.REMEMBER, parsed.actions[1].type)
        assertEquals(AiActionType.TOGGLE_READER, parsed.actions[2].type)
        assertFalse(MihwarAiBrowserAgent.isSafeHttpsUrl("http://insecure.example"))
    }

    @Test
    fun studyLessonsAndRulesInjectIntoSystemPromptAndPersist12BuiltInSkills() {
        val skills = MihwarAiSkillsManager(FakeKv())
        assertEquals(12, skills.listAllSkills().size)
        skills.addTrainingRule("استخدم نقاطاً مرقمة دائماً")
        skills.addStudyLesson("تخصصي", "أدرس هندسة البرمجيات وأحب الأمثلة العملية")
        val prompt = skills.buildSystemPrompt(skills.listAllSkills().last(), includeAgentProtocol = true)
        assertTrue(prompt.contains("استخدم نقاطاً مرقمة دائماً"))
        assertTrue(prompt.contains("تخصصي"))
        assertTrue(prompt.contains("[ACTION:REMEMBER"))
    }
}
