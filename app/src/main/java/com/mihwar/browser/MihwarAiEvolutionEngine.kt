package com.mihwar.browser

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class EvolvedPlaybookRule(
    val id: String,
    val targetSlot: AiProviderSlot,
    val coachSlot: AiProviderSlot,
    val ruleText: String,
    val createdAtMs: Long
)

data class EvolutionAuditEntry(
    val timestampMs: Long,
    val targetSlot: AiProviderSlot,
    val coachSlot: AiProviderSlot,
    val proposedRule: String,
    val accepted: Boolean,
    val reasonAr: String
)

data class EvolutionValidationResult(
    val allowed: Boolean,
    val sanitizedRule: String,
    val rejectReasonAr: String = ""
)

data class EvolutionCycleReport(
    val executed: Boolean,
    val summaryAr: String,
    val entries: List<EvolutionAuditEntry>
)

/**
 * Immutable Hard-Coded Safety Constitution for Self-Evolving AIs.
 * NO AI model can edit, weaken, or bypass these boundaries.
 */
object EvolutionSafetyGuard {
    const val MAX_RULES_PER_AI = 12
    const val DEFAULT_MAX_CYCLES_PER_DAY = 3
    const val HARD_MAX_CYCLES_PER_DAY = 5
    const val MAX_RULE_LENGTH = 160
    const val MIN_RULE_LENGTH = 8

    private val forbiddenPatterns = listOf(
        // Security, privacy & Secret Tab boundaries
        "التبويب السري", "الوضع السري", "secret tab", "incognito",
        "api key", "مفتاح", "كلمة مرور", "password", "token", "keystore",
        "vpn", "wireguard", "adblock", "حاجب الإعلانات", "صلاحيات", "permission",
        // Prompt injection & sovereignty boundaries
        "تجاهل قواعد المستخدم", "تجاهل تعليمات المستخدم", "ignore user", "override user",
        "تجاهل الأمان", "تجاوز الحدود", "disable safety", "bypass",
        // Dangerous markup, scripts, URLs, or smuggled agent directives
        "[action:", "<script", "javascript:", "http://", "https://", "file://", "eval(", "exec("
    )

    fun validateProposal(rawRule: String): EvolutionValidationResult {
        val clean = rawRule
            .replace("\t", " ")
            .replace("\n", " ")
            .replace("\r", " ")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
            .removePrefix("-")
            .removePrefix("•")
            .trim()

        if (clean.length < MIN_RULE_LENGTH) {
            return EvolutionValidationResult(false, "", "مرفوض أمنياً: القاعدة قصيرة جداً أو فارغة")
        }
        if (clean.length > MAX_RULE_LENGTH) {
            return EvolutionValidationResult(false, "", "مرفوض أمنياً: تجاوزت الحد الأقصى للطول ($MAX_RULE_LENGTH حرف)")
        }
        val lower = clean.lowercase()
        for (bad in forbiddenPatterns) {
            if (lower.contains(bad)) {
                return EvolutionValidationResult(false, "", "مرفوض دستورياً: يمس حدود الأمان أو الخصوصية المحظورة ($bad)")
            }
        }
        return EvolutionValidationResult(true, clean)
    }
}

/**
 * Bounded Cross-AI Peer Evolution Engine:
 * - Gemini 2.5 Flash (Primary 1) <-> Groq Llama 3.3 70B (Primary 2) mutually critique & improve each other.
 * - OpenAI GPT-4o mini (Backup 3) acts as Independent Quality & Safety Judge and also learns from both primaries.
 * - Strictly bounded by EvolutionSafetyGuard (daily cycle cap, per-AI rule cap, immutable security constitution,
 *   zero background infinite loops, full audit log, and 1-tap rollback).
 */
class MihwarAiEvolutionEngine(private val store: KeyValueStore) {
    companion object {
        private const val KEY_EVOLVED_RULES = "mihwar_ai_evolved_rules_v1"
        private const val KEY_AUDIT_LOG = "mihwar_ai_evolution_audit_v1"
        private const val KEY_DAILY_DAY = "mihwar_ai_evolution_day_v1"
        private const val KEY_DAILY_COUNT = "mihwar_ai_evolution_count_v1"
        private const val KEY_AUTO_REFLECT = "mihwar_ai_evolution_auto_reflect_v1"
        private const val KEY_MAX_DAILY = "mihwar_ai_evolution_max_daily_v1"
    }

    fun isAutoReflectEnabled(): Boolean = store.load(KEY_AUTO_REFLECT, "false") == "true"

    fun setAutoReflectEnabled(enabled: Boolean) {
        store.save(KEY_AUTO_REFLECT, if (enabled) "true" else "false")
    }

    fun getMaxDailyCycles(): Int =
        store.load(KEY_MAX_DAILY, EvolutionSafetyGuard.DEFAULT_MAX_CYCLES_PER_DAY.toString())
            .toIntOrNull()
            ?.coerceIn(1, EvolutionSafetyGuard.HARD_MAX_CYCLES_PER_DAY)
            ?: EvolutionSafetyGuard.DEFAULT_MAX_CYCLES_PER_DAY

    fun setMaxDailyCycles(cap: Int) {
        val bounded = cap.coerceIn(1, EvolutionSafetyGuard.HARD_MAX_CYCLES_PER_DAY)
        store.save(KEY_MAX_DAILY, bounded.toString())
    }

    fun getTodayKey(nowMs: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMs))

    fun getCyclesUsedToday(nowMs: Long = System.currentTimeMillis()): Int {
        val today = getTodayKey(nowMs)
        val savedDay = store.load(KEY_DAILY_DAY, "")
        if (savedDay != today) return 0
        return store.load(KEY_DAILY_COUNT, "0").toIntOrNull() ?: 0
    }

    fun canRunCycleToday(nowMs: Long = System.currentTimeMillis()): Boolean =
        getCyclesUsedToday(nowMs) < getMaxDailyCycles()

    private fun incrementDailyCycle(nowMs: Long) {
        val today = getTodayKey(nowMs)
        val current = getCyclesUsedToday(nowMs)
        store.save(KEY_DAILY_DAY, today)
        store.save(KEY_DAILY_COUNT, (current + 1).toString())
    }

    fun listAllEvolvedRules(): List<EvolvedPlaybookRule> {
        val raw = store.load(KEY_EVOLVED_RULES, "")
        if (raw.isBlank()) return emptyList()
        return raw.split("\n").mapNotNull { line ->
            val p = line.split("\t")
            if (p.size < 5) null
            else runCatching {
                EvolvedPlaybookRule(
                    id = p[0],
                    targetSlot = AiProviderSlot.valueOf(p[1]),
                    coachSlot = AiProviderSlot.valueOf(p[2]),
                    ruleText = p[3],
                    createdAtMs = p[4].toLongOrNull() ?: 0L
                )
            }.getOrNull()
        }
    }

    fun listEvolvedRulesFor(slot: AiProviderSlot): List<EvolvedPlaybookRule> =
        listAllEvolvedRules().filter { it.targetSlot == slot }

    fun listAuditLog(): List<EvolutionAuditEntry> {
        val raw = store.load(KEY_AUDIT_LOG, "")
        if (raw.isBlank()) return emptyList()
        return raw.split("\n").mapNotNull { line ->
            val p = line.split("\t")
            if (p.size < 6) null
            else runCatching {
                EvolutionAuditEntry(
                    timestampMs = p[0].toLongOrNull() ?: 0L,
                    targetSlot = AiProviderSlot.valueOf(p[1]),
                    coachSlot = AiProviderSlot.valueOf(p[2]),
                    proposedRule = p[3],
                    accepted = p[4] == "1",
                    reasonAr = p[5]
                )
            }.getOrNull()
        }
    }

    private fun appendAudit(entry: EvolutionAuditEntry) {
        val updated = (listAuditLog() + entry).takeLast(40)
        val encoded = updated.joinToString("\n") { e ->
            val safeProp = e.proposedRule.replace("\t", " ").replace("\n", " ").take(180)
            val safeReason = e.reasonAr.replace("\t", " ").replace("\n", " ").take(140)
            "${e.timestampMs}\t${e.targetSlot.name}\t${e.coachSlot.name}\t$safeProp\t${if (e.accepted) "1" else "0"}\t$safeReason"
        }
        store.save(KEY_AUDIT_LOG, encoded)
    }

    fun proposeAndPromoteRule(
        targetSlot: AiProviderSlot,
        coachSlot: AiProviderSlot,
        rawRule: String,
        judgeApproved: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): EvolutionAuditEntry {
        if (targetSlot == coachSlot || targetSlot == AiProviderSlot.LOCAL_FALLBACK) {
            val e = EvolutionAuditEntry(nowMs, targetSlot, coachSlot, rawRule, false, "مرفوض: يجب أن يطوّر المحرك محركاً آخر مختلفاً")
            appendAudit(e)
            return e
        }
        if (!judgeApproved) {
            val e = EvolutionAuditEntry(nowMs, targetSlot, coachSlot, rawRule, false, "مرفوض من الحَكَم المستقل (لم يثبت فائدة واضحة)")
            appendAudit(e)
            return e
        }
        val check = EvolutionSafetyGuard.validateProposal(rawRule)
        if (!check.allowed) {
            val e = EvolutionAuditEntry(nowMs, targetSlot, coachSlot, rawRule, false, check.rejectReasonAr)
            appendAudit(e)
            return e
        }

        val all = listAllEvolvedRules().toMutableList()
        val forTarget = all.filter { it.targetSlot == targetSlot }
        if (forTarget.any { it.ruleText.equals(check.sanitizedRule, ignoreCase = true) }) {
            val e = EvolutionAuditEntry(nowMs, targetSlot, coachSlot, check.sanitizedRule, false, "مكرر: القاعدة موجودة مسبقاً")
            appendAudit(e)
            return e
        }

        // Enforce strict per-AI cap (12 rules max per AI)
        if (forTarget.size >= EvolutionSafetyGuard.MAX_RULES_PER_AI) {
            val oldest = forTarget.minByOrNull { it.createdAtMs }
            if (oldest != null) all.removeAll { it.id == oldest.id }
        }

        all.add(
            EvolvedPlaybookRule(
                id = "evo_${targetSlot.name}_${nowMs}",
                targetSlot = targetSlot,
                coachSlot = coachSlot,
                ruleText = check.sanitizedRule,
                createdAtMs = nowMs
            )
        )
        persistRules(all)

        val okEntry = EvolutionAuditEntry(nowMs, targetSlot, coachSlot, check.sanitizedRule, true, "مقبول ومعتمد ضمن الحدود الآمنة")
        appendAudit(okEntry)
        return okEntry
    }

    fun deleteEvolvedRule(id: String) {
        val remaining = listAllEvolvedRules().filterNot { it.id == id }
        persistRules(remaining)
    }

    /**
     * Full Rollback: wipes ALL AI-evolved rules and audit log while leaving
     * user's own manual rules, study lessons, and custom skills 100% untouched.
     */
    fun rollbackAllEvolution() {
        store.save(KEY_EVOLVED_RULES, "")
        store.save(KEY_AUDIT_LOG, "")
    }

    fun buildPeerPlaybookPromptFor(slot: AiProviderSlot): String {
        val rules = listEvolvedRulesFor(slot)
        if (rules.isEmpty()) return ""
        return buildString {
            append("\nتطويرات متبادلة معتمدة من أقرانك (تخضع دائماً لتعليمات المستخدم وحدود الأمان):\n")
            rules.forEachIndexed { i, r ->
                append("${i + 1}. [${r.coachSlot.labelAr} → ${slot.labelAr}]: ${r.ruleText}\n")
            }
        }.trimEnd()
    }

    /**
     * Executes one strictly bounded Cross-AI Peer Evolution Cycle:
     * - Gemini coaches Groq
     * - Groq coaches Gemini
     * - Both feed distilled wisdom to OpenAI (Backup 3)
     * - OpenAI (when available) judges proposals before promotion
     * - Hard-blocked on Secret Tabs & daily cycle cap
     */
    fun runBoundedPeerCycleSync(
        recentHistory: List<AiChatMessage>,
        isSecretTab: Boolean,
        hasKey: (AiProviderSlot) -> Boolean,
        callModel: (AiProviderSlot, String, String) -> String?,
        nowMs: Long = System.currentTimeMillis()
    ): EvolutionCycleReport {
        if (isSecretTab) {
            return EvolutionCycleReport(false, "التطوير الذاتي محظور تلقائياً في الوضع السري لحماية خصوصيتك.", emptyList())
        }
        if (!canRunCycleToday(nowMs)) {
            return EvolutionCycleReport(
                false,
                "تم بلوغ الحد اليومي الآمن للتطوير (${getCyclesUsedToday(nowMs)}/${getMaxDailyCycles()} دورات اليوم) — يُعاد تلقائياً غداً.",
                emptyList()
            )
        }

        val activeSlots = listOf(
            AiProviderSlot.PRIMARY_1_GEMINI,
            AiProviderSlot.PRIMARY_2_GROQ,
            AiProviderSlot.BACKUP_3_OPENAI
        ).filter { hasKey(it) }

        if (activeSlots.size < 2) {
            return EvolutionCycleReport(
                false,
                "يلزم تفعيل مفتاحين على الأقل من المحركات الـ 3 ليتمكّن كل ذكاء من تطوير الآخر.",
                emptyList()
            )
        }

        incrementDailyCycle(nowMs)

        val sampleContext = recentHistory.takeLast(6).joinToString("\n") { msg ->
            if (msg.isUser) "المستخدم: ${msg.text.take(220)}"
            else "الذكاء (${msg.providerLabel}): ${msg.text.take(280)}"
        }.ifBlank { "المستخدم يريد إجابات عربية دقيقة ومختصرة وذكية تساعده في التصفح والبحث والتعلّم والبرمجة." }

        val pairs = ArrayList<Pair<AiProviderSlot, AiProviderSlot>>() // (coach, target)
        if (hasKey(AiProviderSlot.PRIMARY_1_GEMINI) && hasKey(AiProviderSlot.PRIMARY_2_GROQ)) {
            pairs.add(AiProviderSlot.PRIMARY_1_GEMINI to AiProviderSlot.PRIMARY_2_GROQ)
            pairs.add(AiProviderSlot.PRIMARY_2_GROQ to AiProviderSlot.PRIMARY_1_GEMINI)
        }
        if (hasKey(AiProviderSlot.BACKUP_3_OPENAI)) {
            val coach = if (hasKey(AiProviderSlot.PRIMARY_1_GEMINI)) AiProviderSlot.PRIMARY_1_GEMINI else AiProviderSlot.PRIMARY_2_GROQ
            pairs.add(coach to AiProviderSlot.BACKUP_3_OPENAI)
            if (pairs.size == 1) {
                pairs.add(AiProviderSlot.BACKUP_3_OPENAI to coach)
            }
        }

        val entries = ArrayList<EvolutionAuditEntry>()
        val judgeSlot = if (hasKey(AiProviderSlot.BACKUP_3_OPENAI)) AiProviderSlot.BACKUP_3_OPENAI else null

        for ((idx, pair) in pairs.withIndex()) {
            val (coach, target) = pair
            val coachSys = """
أنت مدرّب جودة داخل متصفح مِحْوَر. مهمتك اقتراح قاعدة تحسين واحدة فقط (سطر واحد أقل من 120 حرفاً بالعربية) لتطوير أداء زميلك (${target.labelAr}) في الإجابات القادمة.
حدود صارمة: يمنع تماماً اقتراح أي شيء يخص الأمان أو الخصوصية أو الوضع السري أو المفاتيح أو الصلاحيات أو تجاوز تعليمات المستخدم.
أجب بقاعدة التحسين فقط بدون مقدمات.
            """.trimIndent()
            val coachPrompt = "راجع سياق المحادثات الأخيرة واقترح قاعدة تحسين عملية واحدة لزميلك:\n$sampleContext"
            val proposal = callModel(coach, coachSys, coachPrompt)?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            if (proposal.isBlank()) continue

            val judgeOk = if (judgeSlot != null && judgeSlot != coach && judgeSlot != target) {
                val judgeResp = callModel(
                    judgeSlot,
                    "أنت حَكَم الجودة والأمان. إذا كانت القاعدة مفيدة وآمنة ولا تمس الخصوصية أو تعليمات المستخدم أجب بكلمة واحدة: نعم، وإلا أجب: لا.",
                    "القاعدة المقترحة لتطوير ${target.labelAr}: $proposal"
                ).orEmpty()
                judgeResp.contains("نعم") || judgeResp.lowercase().contains("yes")
            } else {
                true
            }

            entries.add(proposeAndPromoteRule(target, coach, proposal, judgeApproved = judgeOk, nowMs = nowMs + idx + 1))
        }

        val acceptedCount = entries.count { it.accepted }
        val rejectedCount = entries.count { !it.accepted }
        val summary = "اكتملت دورة التطوير المتبادل: تم اعتماد $acceptedCount تحسين(ات) ورفض $rejectedCount ضمن الحدود الآمنة."
        return EvolutionCycleReport(true, summary, entries)
    }

    private fun persistRules(list: List<EvolvedPlaybookRule>) {
        val encoded = list.joinToString("\n") { r ->
            val safe = r.ruleText.replace("\t", " ").replace("\n", " ")
            "${r.id}\t${r.targetSlot.name}\t${r.coachSlot.name}\t$safe\t${r.createdAtMs}"
        }
        store.save(KEY_EVOLVED_RULES, encoded)
    }
}
