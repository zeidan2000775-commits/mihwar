package com.mihwar.browser

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

enum class AiProviderSlot(val keyName: String, val labelAr: String, val roleAr: String) {
    PRIMARY_1_GEMINI("ai_key_gemini", "Gemini 2.5 Flash", "أساسي 1"),
    PRIMARY_2_GROQ("ai_key_groq", "Groq Llama 3.3 70B", "أساسي 2"),
    BACKUP_3_OPENAI("ai_key_openai", "OpenAI GPT-4o mini", "احتياطي 3"),
    LOCAL_FALLBACK("local", "محرك مِحْوَر المحلي", "احتياطي محلي")
}

enum class AiExecutionMode(val labelAr: String) {
    SMART_AUTO("تلقائي ذكي"),
    COUNCIL_CONSENSUS("مجلس العقول"),
    BROWSER_AGENT("الوكيل التنفيذي")
}

data class AiChatMessage(
    val isUser: Boolean,
    val text: String,
    val providerLabel: String = ""
)

data class AiDiagnosticResult(
    val slot: AiProviderSlot,
    val configured: Boolean,
    val reachable: Boolean,
    val latencyMs: Long,
    val statusAr: String
)

data class TripleAiResponse(
    val text: String,
    val answeredBy: AiProviderSlot,
    val usedFailover: Boolean = false,
    val note: String = "",
    val latencyMs: Long = 0L,
    val mode: AiExecutionMode = AiExecutionMode.SMART_AUTO,
    val actions: List<AiBrowserAction> = emptyList()
)

/**
 * Pure-Kotlin JSON request/response builder & parser (with Multi-Turn conversation history)
 * + Smart Task Router + Council Parallel Consensus + Automatic 3-AI Failover Orchestrator.
 * All API keys are stored encrypted at rest using Android Keystore AES-256-GCM.
 */
object TripleAiCodec {

    fun escapeJson(s: String): String = buildString(s.length + 16) {
        for (ch in s) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code >= 0x20) append(ch)
            }
        }
    }

    fun buildGeminiBody(
        systemPrompt: String,
        userPrompt: String,
        history: List<AiChatMessage> = emptyList()
    ): String {
        val sp = escapeJson(systemPrompt)
        val contents = StringBuilder()
        history.takeLast(8).forEach { msg ->
            val role = if (msg.isUser) "user" else "model"
            contents.append("""{"role":"$role","parts":[{"text":"${escapeJson(msg.text.take(2000))}"}]},""")
        }
        contents.append("""{"role":"user","parts":[{"text":"${escapeJson(userPrompt)}"}]}""")
        return """{"systemInstruction":{"parts":[{"text":"$sp"}]},"contents":[$contents],"generationConfig":{"temperature":0.4,"maxOutputTokens":1400}}"""
    }

    fun buildOpenAiCompatBody(
        model: String,
        systemPrompt: String,
        userPrompt: String,
        history: List<AiChatMessage> = emptyList()
    ): String {
        val m = escapeJson(model)
        val sp = escapeJson(systemPrompt)
        val msgs = StringBuilder()
        msgs.append("""{"role":"system","content":"$sp"},""")
        history.takeLast(8).forEach { msg ->
            val role = if (msg.isUser) "user" else "assistant"
            msgs.append("""{"role":"$role","content":"${escapeJson(msg.text.take(2000))}"},""")
        }
        msgs.append("""{"role":"user","content":"${escapeJson(userPrompt)}"}""")
        return """{"model":"$m","temperature":0.4,"max_tokens":1400,"messages":[$msgs]}"""
    }

    fun extractGeminiText(json: String): String? {
        val m = Regex("\"text\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").find(json) ?: return null
        return unescapeJson(m.groupValues[1]).trim().takeIf { it.isNotEmpty() }
    }

    fun extractOpenAiCompatText(json: String): String? {
        val m = Regex("\"content\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").find(json) ?: return null
        return unescapeJson(m.groupValues[1]).trim().takeIf { it.isNotEmpty() }
    }

    private fun unescapeJson(s: String): String = buildString(s.length) {
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (val nxt = s[i + 1]) {
                    '\\' -> append('\\')
                    '"' -> append('"')
                    'n' -> append('\n')
                    'r' -> append('\r')
                    't' -> append('\t')
                    '/' -> append('/')
                    'u' -> {
                        if (i + 5 < s.length) {
                            val hex = s.substring(i + 2, i + 6)
                            hex.toIntOrNull(16)?.let { append(it.toChar()) }
                            i += 4
                        }
                    }
                    else -> append(nxt)
                }
                i += 2
            } else {
                append(ch)
                i++
            }
        }
    }
}

class MihwarTripleAiEngine(
    private val secureStore: SecureSettingsStore,
    private val skillsManager: MihwarAiSkillsManager,
    private val evolutionEngine: MihwarAiEvolutionEngine? = null,
    private val transport: (AiProviderSlot, String, String, String, List<AiChatMessage>) -> String? = ::defaultHttpTransport
) {
    private val history = ArrayList<AiChatMessage>()

    companion object {
        private val executor = Executors.newFixedThreadPool(4)
        private const val GEMINI_ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent"
        private const val GROQ_ENDPOINT = "https://api.groq.com/openai/v1/chat/completions"
        private const val OPENAI_ENDPOINT = "https://api.openai.com/v1/chat/completions"

        fun defaultHttpTransport(
            slot: AiProviderSlot,
            apiKey: String,
            systemPrompt: String,
            userPrompt: String,
            chatHistory: List<AiChatMessage>
        ): String? = runCatching {
            val (endpointUrl, body, headers) = when (slot) {
                AiProviderSlot.PRIMARY_1_GEMINI -> Triple(
                    "$GEMINI_ENDPOINT?key=$apiKey",
                    TripleAiCodec.buildGeminiBody(systemPrompt, userPrompt, chatHistory),
                    mapOf("Content-Type" to "application/json")
                )
                AiProviderSlot.PRIMARY_2_GROQ -> Triple(
                    GROQ_ENDPOINT,
                    TripleAiCodec.buildOpenAiCompatBody("llama-3.3-70b-versatile", systemPrompt, userPrompt, chatHistory),
                    mapOf("Content-Type" to "application/json", "Authorization" to "Bearer $apiKey")
                )
                AiProviderSlot.BACKUP_3_OPENAI -> Triple(
                    OPENAI_ENDPOINT,
                    TripleAiCodec.buildOpenAiCompatBody("gpt-4o-mini", systemPrompt, userPrompt, chatHistory),
                    mapOf(
                        "Content-Type" to "application/json",
                        "Authorization" to "Bearer $apiKey"
                    )
                )
                AiProviderSlot.LOCAL_FALLBACK -> return null
            }

            val conn = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 28_000
                doOutput = true
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
            val code = conn.responseCode
            if (code !in 200..299) return null
            val raw = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            if (slot == AiProviderSlot.PRIMARY_1_GEMINI) {
                TripleAiCodec.extractGeminiText(raw)
            } else {
                TripleAiCodec.extractOpenAiCompatText(raw)
            }
        }.getOrNull()
    }

    fun getConversationHistory(): List<AiChatMessage> = synchronized(history) { history.toList() }

    fun clearConversation() {
        synchronized(history) { history.clear() }
    }

    private fun recordTurn(userMsg: String, aiReply: String, providerLabel: String) {
        synchronized(history) {
            if (userMsg.isNotBlank()) history.add(AiChatMessage(isUser = true, text = userMsg.take(1500)))
            history.add(AiChatMessage(isUser = false, text = aiReply.take(2500), providerLabel = providerLabel))
            while (history.size > 12) history.removeAt(0)
        }
    }

    fun saveApiKey(slot: AiProviderSlot, key: String) {
        val clean = key.trim()
        if (clean.isEmpty()) secureStore.removeSecureKey(slot.keyName)
        else secureStore.saveSecureString(slot.keyName, clean)
    }

    fun hasApiKey(slot: AiProviderSlot): Boolean =
        !secureStore.loadSecureString(slot.keyName).isNullOrBlank()

    fun configuredCount(): Int = listOf(
        AiProviderSlot.PRIMARY_1_GEMINI,
        AiProviderSlot.PRIMARY_2_GROQ,
        AiProviderSlot.BACKUP_3_OPENAI
    ).count { hasApiKey(it) }

    fun testProviderSync(slot: AiProviderSlot): AiDiagnosticResult {
        val key = secureStore.loadSecureString(slot.keyName)?.trim().orEmpty()
        if (key.isEmpty()) {
            return AiDiagnosticResult(slot, configured = false, reachable = false, latencyMs = 0L, statusAr = "غير مُضاف")
        }
        val start = System.currentTimeMillis()
        val reply = transport(slot, key, "أجب بكلمة واحدة فقط: جاهز", "اختبار اتصال", emptyList())
        val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
        return if (!reply.isNullOrBlank()) {
            AiDiagnosticResult(slot, configured = true, reachable = true, latencyMs = elapsed, statusAr = "متصل ✓ (${elapsed}ms)")
        } else {
            AiDiagnosticResult(slot, configured = true, reachable = false, latencyMs = elapsed, statusAr = "تعذّر الاتصال")
        }
    }

    fun testAllProvidersAsync(onDone: (List<AiDiagnosticResult>) -> Unit) {
        executor.execute {
            val slots = listOf(
                AiProviderSlot.PRIMARY_1_GEMINI,
                AiProviderSlot.PRIMARY_2_GROQ,
                AiProviderSlot.BACKUP_3_OPENAI
            )
            val results = slots.map { testProviderSync(it) }
            onDone(results)
        }
    }

    fun askSync(
        question: String,
        pageContext: String,
        skill: MihwarAiSkill?,
        isSecretTab: Boolean,
        preferredSlot: AiProviderSlot? = null,
        mode: AiExecutionMode = AiExecutionMode.SMART_AUTO
    ): TripleAiResponse {
        val started = System.currentTimeMillis()

        // Strict Privacy Guard: NEVER send Secret Tab content to external cloud AI APIs in ANY mode
        if (isSecretTab) {
            val local = LocalSummarizer.extractKeyPoints(pageContext.ifBlank { question })
            return TripleAiResponse(
                text = "الوضع السري مفعّل: لحماية خصوصيتك تم التحليل محلياً على جهازك فقط بدون إرسال أي بيانات للسحابة.\n\n${local.formattedText}",
                answeredBy = AiProviderSlot.LOCAL_FALLBACK,
                usedFailover = false,
                note = "عزل سري محلي",
                latencyMs = System.currentTimeMillis() - started,
                mode = mode
            )
        }

        val routing = MihwarAiTaskRouter.route(question, pageContext, skill, skillsManager.listAllSkills())
        val effectiveSkill = routing.autoSkill
        val includeAgent = mode == AiExecutionMode.BROWSER_AGENT || effectiveSkill?.id == "action_agent"
        val systemPrompt = skillsManager.buildSystemPrompt(effectiveSkill, includeAgentProtocol = includeAgent)

        val combinedUserPrompt = buildString {
            if (question.isNotBlank()) append("طلب المستخدم: ").append(question.trim()).append("\n\n")
            if (pageContext.isNotBlank()) {
                append("محتوى الصفحة الحالية:\n").append(pageContext.take(12_000))
            }
        }.trim().ifBlank { "طبّق المهارة المحددة بدقة." }

        val snapshotHistory = getConversationHistory()

        // Council Consensus Mode: Query Primary #1 (Gemini) AND Primary #2 (Groq) in parallel!
        if (mode == AiExecutionMode.COUNCIL_CONSENSUS) {
            val councilResp = runCouncilSync(question, systemPrompt, combinedUserPrompt, snapshotHistory, started)
            if (councilResp != null) {
                recordTurn(question.ifBlank { effectiveSkill?.title.orEmpty() }, councilResp.text, councilResp.answeredBy.labelAr)
                return councilResp
            }
        }

        val defaultOrder = if (routing.leadPrimary == AiProviderSlot.PRIMARY_2_GROQ) {
            listOf(AiProviderSlot.PRIMARY_2_GROQ, AiProviderSlot.PRIMARY_1_GEMINI, AiProviderSlot.BACKUP_3_OPENAI)
        } else {
            listOf(AiProviderSlot.PRIMARY_1_GEMINI, AiProviderSlot.PRIMARY_2_GROQ, AiProviderSlot.BACKUP_3_OPENAI)
        }
        val order = if (preferredSlot != null && preferredSlot != AiProviderSlot.LOCAL_FALLBACK) {
            listOf(preferredSlot) + defaultOrder.filter { it != preferredSlot }
        } else defaultOrder

        var attempts = 0
        for (slot in order) {
            val key = secureStore.loadSecureString(slot.keyName)?.trim().orEmpty()
            if (key.isEmpty()) continue
            val slotEvolution = evolutionEngine?.buildPeerPlaybookPromptFor(slot).orEmpty()
            val slotSystemPrompt = if (slotEvolution.isNotBlank()) "$systemPrompt\n$slotEvolution" else systemPrompt
            val reply = transport(slot, key, slotSystemPrompt, combinedUserPrompt, snapshotHistory)
            if (!reply.isNullOrBlank()) {
                val parsed = if (includeAgent) MihwarAiBrowserAgent.parseResponse(reply) else AgentParsedReply(reply, emptyList())
                val elapsed = System.currentTimeMillis() - started
                recordTurn(question.ifBlank { effectiveSkill?.title.orEmpty() }, parsed.cleanText, slot.labelAr)
                return TripleAiResponse(
                    text = parsed.cleanText,
                    answeredBy = slot,
                    usedFailover = attempts > 0,
                    note = if (attempts > 0) "تحويل تلقائي ذكي بعد تعذّر المحرك السابق" else routing.reasonAr,
                    latencyMs = elapsed,
                    mode = mode,
                    actions = parsed.actions
                )
            }
            attempts++
        }

        // Guaranteed Local Offline Fallback
        val localSummary = LocalSummarizer.extractKeyPoints(pageContext.ifBlank { question })
        val hint = if (configuredCount() == 0) {
            "للتشغيل السحابي الكامل أضف مفاتيحك المجانية (Gemini / Groq / OpenAI) من زر «مفاتيح الـ 3 AI» — حالياً أعمل بالمحرك المحلي الذكي:\n\n"
        } else {
            "تعذّر الوصول للمحركات السحابية حالياً فتم التحويل تلقائياً للمحرك المحلي:\n\n"
        }
        return TripleAiResponse(
            text = hint + localSummary.formattedText,
            answeredBy = AiProviderSlot.LOCAL_FALLBACK,
            usedFailover = attempts > 0,
            latencyMs = System.currentTimeMillis() - started,
            mode = mode
        )
    }

    private fun runCouncilSync(
        question: String,
        systemPrompt: String,
        combinedUserPrompt: String,
        snapshotHistory: List<AiChatMessage>,
        startedMs: Long
    ): TripleAiResponse? {
        val key1 = secureStore.loadSecureString(AiProviderSlot.PRIMARY_1_GEMINI.keyName)?.trim().orEmpty()
        val key2 = secureStore.loadSecureString(AiProviderSlot.PRIMARY_2_GROQ.keyName)?.trim().orEmpty()
        val key3 = secureStore.loadSecureString(AiProviderSlot.BACKUP_3_OPENAI.keyName)?.trim().orEmpty()
        if (key1.isEmpty() || key2.isEmpty()) return null

        val f1 = executor.submit(Callable {
            transport(AiProviderSlot.PRIMARY_1_GEMINI, key1, systemPrompt, combinedUserPrompt, snapshotHistory)
        })
        val f2 = executor.submit(Callable {
            transport(AiProviderSlot.PRIMARY_2_GROQ, key2, systemPrompt, combinedUserPrompt, snapshotHistory)
        })

        val r1 = runCatching { f1.get(30, TimeUnit.SECONDS) }.getOrNull()
        val r2 = runCatching { f2.get(30, TimeUnit.SECONDS) }.getOrNull()

        if (r1.isNullOrBlank() && r2.isNullOrBlank()) return null
        if (r1.isNullOrBlank() || r2.isNullOrBlank()) {
            val winner = if (!r1.isNullOrBlank()) AiProviderSlot.PRIMARY_1_GEMINI else AiProviderSlot.PRIMARY_2_GROQ
            val text = r1 ?: r2.orEmpty()
            return TripleAiResponse(
                text = text,
                answeredBy = winner,
                usedFailover = true,
                note = "مجلس العقول (أجاب أحد المحركين الأساسيين)",
                latencyMs = System.currentTimeMillis() - startedMs,
                mode = AiExecutionMode.COUNCIL_CONSENSUS
            )
        }

        val synthPrompt = """
لديك إجابتان من محركي ذكاء اصطناعي على نفس السؤال. ادمج أقوى وأدق ما فيهما في إجابة عربية واحدة منظمة وخالية من التكرار:
[السؤال]: ${question.take(500)}
[رأي Gemini 2.5]:
${r1.take(2500)}
[رأي Groq Llama 3.3]:
${r2.take(2500)}
        """.trimIndent()

        val synthesized = when {
            key3.isNotEmpty() -> transport(AiProviderSlot.BACKUP_3_OPENAI, key3, "أنت رئيس مجلس العقول في متصفح مِحْوَر. اصنع أفضل إجابة موحدة ومختصرة.", synthPrompt, emptyList())
            else -> transport(AiProviderSlot.PRIMARY_1_GEMINI, key1, "أنت رئيس مجلس العقول في متصفح مِحْوَر. اصنع أفضل إجابة موحدة ومختصرة.", synthPrompt, emptyList())
        }

        val finalText = if (!synthesized.isNullOrBlank()) {
            "إجماع مجلس العقول (Gemini + Groq${if (key3.isNotEmpty()) " + OpenAI" else ""}):\n\n$synthesized"
        } else {
            "رأي Gemini 2.5 (أساسي 1):\n$r1\n\n— — —\nرأي Groq Llama 3.3 (أساسي 2):\n$r2"
        }
        val judgeSlot = if (key3.isNotEmpty() && !synthesized.isNullOrBlank()) AiProviderSlot.BACKUP_3_OPENAI else AiProviderSlot.PRIMARY_1_GEMINI
        return TripleAiResponse(
            text = finalText,
            answeredBy = judgeSlot,
            usedFailover = false,
            note = "مجلس العقول الثلاثة (إجماع متوازٍ)",
            latencyMs = System.currentTimeMillis() - startedMs,
            mode = AiExecutionMode.COUNCIL_CONSENSUS
        )
    }

    fun askAsync(
        question: String,
        pageContext: String,
        skill: MihwarAiSkill?,
        isSecretTab: Boolean,
        preferredSlot: AiProviderSlot? = null,
        mode: AiExecutionMode = AiExecutionMode.SMART_AUTO,
        onResult: (TripleAiResponse) -> Unit
    ) {
        executor.execute {
            onResult(askSync(question, pageContext, skill, isSecretTab, preferredSlot, mode))
        }
    }

    fun runPeerEvolutionSync(isSecretTab: Boolean, nowMs: Long = System.currentTimeMillis()): EvolutionCycleReport {
        val evo = evolutionEngine ?: return EvolutionCycleReport(false, "محرك التطوير غير مفعّل", emptyList())
        return evo.runBoundedPeerCycleSync(
            recentHistory = getConversationHistory(),
            isSecretTab = isSecretTab,
            hasKey = { hasApiKey(it) },
            callModel = { slot, sys, user ->
                val k = secureStore.loadSecureString(slot.keyName)?.trim().orEmpty()
                if (k.isEmpty()) null else transport(slot, k, sys, user, emptyList())
            },
            nowMs = nowMs
        )
    }

    fun runPeerEvolutionAsync(isSecretTab: Boolean, onDone: (EvolutionCycleReport) -> Unit) {
        executor.execute {
            onDone(runPeerEvolutionSync(isSecretTab))
        }
    }
}
