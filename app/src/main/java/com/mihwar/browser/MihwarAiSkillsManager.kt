package com.mihwar.browser

data class MihwarAiSkill(
    val id: String,
    val title: String,
    val instruction: String,
    val isBuiltIn: Boolean = true
)

data class MihwarStudyLesson(
    val id: String,
    val topic: String,
    val content: String
)

data class SmartRoutingDecision(
    val leadPrimary: AiProviderSlot,
    val autoSkill: MihwarAiSkill?,
    val reasonAr: String
)

/**
 * Intelligent Task Router:
 * Automatically chooses between Primary #1 (Gemini 2.5 Flash) and Primary #2 (Groq Llama 3.3 70B)
 * based on task type, and auto-detects the most relevant skill when none is manually locked.
 */
object MihwarAiTaskRouter {
    private val codeKeywords = listOf(
        "كود", "برمج", "خطأ", "بايثون", "كوتلن", "جافا", "html", "css", "sql", "api",
        "code", "bug", "error", "kotlin", "python", "javascript", "regex", "json", "debug"
    )
    private val translateKeywords = listOf("ترجم", "ترجمة", "translate", "بالعربي", "للإنجليزي", "إنجليزي")
    private val quizKeywords = listOf("اختبرني", "اختبار", "أسئلة", "امتحان", "quiz", "راجع لي", "درّسني")
    private val cyberKeywords = listOf("أمان", "احتيال", "نصب", "فيروس", "تصيد", "آمن", "phishing", "scam", "security")
    private val compareKeywords = listOf("قارن", "مقارنة", "أفضل", "أيهما", "vs", "compare", "سعر", "بديل")
    private val writeKeywords = listOf("اكتب رد", "رسالة", "إيميل", "صياغة", "بريد", "reply", "email", "draft")
    private val videoKeywords = listOf("فيديو", "يوتيوب", "youtube", "الحلقة", "مقطع", "الشرح المرئي")
    private val factKeywords = listOf("صحيح", "مصداقية", "حقيقة", "إشاعة", "تأكد", "fact", "verify")
    private val promptKeywords = listOf("برومبت", "أتمتة", "مهارة جديدة", "prompt", "workflow")

    fun route(
        question: String,
        pageContext: String,
        manualSkill: MihwarAiSkill?,
        allSkills: List<MihwarAiSkill>
    ): SmartRoutingDecision {
        val qLower = question.lowercase()
        val pLower = pageContext.take(600).lowercase()

        val resolvedSkill = manualSkill ?: detectSkill(qLower, pLower, allSkills)

        val isCodeOrLogic = resolvedSkill?.id == "coder" ||
            resolvedSkill?.id == "prompt_architect" ||
            codeKeywords.any { qLower.contains(it) }

        val isLongArabicSynthesis = pageContext.length > 3500 ||
            resolvedSkill?.id in setOf("summarize", "tutor", "factcheck", "translate", "video_analyst")

        return when {
            isCodeOrLogic -> SmartRoutingDecision(
                leadPrimary = AiProviderSlot.PRIMARY_2_GROQ,
                autoSkill = resolvedSkill,
                reasonAr = "توجيه ذكي لـ Groq (برمجة وتحليل فوري)"
            )
            isLongArabicSynthesis -> SmartRoutingDecision(
                leadPrimary = AiProviderSlot.PRIMARY_1_GEMINI,
                autoSkill = resolvedSkill,
                reasonAr = "توجيه ذكي لـ Gemini (تلخيص وفهم عميق)"
            )
            else -> SmartRoutingDecision(
                leadPrimary = AiProviderSlot.PRIMARY_1_GEMINI,
                autoSkill = resolvedSkill,
                reasonAr = "توجيه متوازن (الأساسي 1 ← الأساسي 2 ← الاحتياطي 3)"
            )
        }
    }

    private fun detectSkill(qLower: String, pLower: String, allSkills: List<MihwarAiSkill>): MihwarAiSkill? {
        fun byId(id: String) = allSkills.firstOrNull { it.id == id }
        return when {
            codeKeywords.any { qLower.contains(it) } -> byId("coder")
            translateKeywords.any { qLower.contains(it) } -> byId("translate")
            quizKeywords.any { qLower.contains(it) } -> byId("quiz_master")
            cyberKeywords.any { qLower.contains(it) } -> byId("cyber_analyst")
            compareKeywords.any { qLower.contains(it) } -> byId("compare")
            writeKeywords.any { qLower.contains(it) } -> byId("writer")
            factKeywords.any { qLower.contains(it) } -> byId("factcheck")
            promptKeywords.any { qLower.contains(it) } -> byId("prompt_architect")
            videoKeywords.any { qLower.contains(it) || pLower.contains("youtube.com") } -> byId("video_analyst")
            qLower.isBlank() && pLower.isNotBlank() -> byId("summarize")
            else -> null
        }
    }
}

/**
 * Manages 12 built-in pro browser AI skills, user-authored custom skills,
 * persistent study lessons / knowledge cards, and permanent training rules ("علّم ودرّب الذكاء").
 * 100% pure-Kotlin & JVM-testable.
 */
class MihwarAiSkillsManager(private val store: KeyValueStore) {
    companion object {
        private const val KEY_CUSTOM_SKILLS = "mihwar_ai_custom_skills_v1"
        private const val KEY_TRAINING_RULES = "mihwar_ai_training_rules_v1"
        private const val KEY_STUDY_LESSONS = "mihwar_ai_study_lessons_v1"

        val builtInSkills: List<MihwarAiSkill> = listOf(
            MihwarAiSkill(
                id = "summarize",
                title = "ملخّص ذكي فائق",
                instruction = "لخّص محتوى الصفحة الحالية بدقة عالية في نقاط منظمة: الفكرة الرئيسية، أهم الأرقام والحقائق، والنتيجة العملية بدون حشو."
            ),
            MihwarAiSkill(
                id = "tutor",
                title = "المعلّم والشارح",
                instruction = "اشرح موضوع الصفحة الحالية بأسلوب تعليمي مبسّط خطوة بخطوة مع مثال عملي واضح و3 أسئلة سريعة لاختبار الفهم."
            ),
            MihwarAiSkill(
                id = "translate",
                title = "ترجمة احترافية",
                instruction = "ترجم أهم محتوى الصفحة إلى عربية فصيحة طبيعية وسلسة مع توضيح المصطلحات التقنية المهمة."
            ),
            MihwarAiSkill(
                id = "factcheck",
                title = "فاحص المصداقية",
                instruction = "حلل المقال أو الصفحة بروح نقدية موضوعية: فرّق بين الحقائق والآراء، واكشف أي مبالغة أو عنوان مضلل أو نقص مصادر."
            ),
            MihwarAiSkill(
                id = "coder",
                title = "المبرمج الخبير",
                instruction = "اشرح الكود أو الموضوع البرمجي في الصفحة بدقة، استخرج أي أخطاء محتملة، واقترح تحسيناً عملياً نظيفاً."
            ),
            MihwarAiSkill(
                id = "compare",
                title = "محلل ومقارن",
                instruction = "قارن الخيارات أو المنتجات الموجودة في الصفحة بمزايا وعيوب واضحة وتوصية عملية حسب القيمة مقابل السعر."
            ),
            MihwarAiSkill(
                id = "writer",
                title = "صياغة الردود",
                instruction = "اكتب رداً أو رسالة احترافية جاهزة للإرسال بناءً على محتوى الصفحة وطلب المستخدم."
            ),
            MihwarAiSkill(
                id = "action_agent",
                title = "وكيل مهام المتصفح",
                instruction = "نفّذ طلب المستخدم بذكاء واستخرج خطوات عملية فورية مع استخدام أوامر المتصفح الآمنة عند الحاجة."
            ),
            MihwarAiSkill(
                id = "quiz_master",
                title = "مدرّس الاختبارات",
                instruction = "حوّل محتوى الصفحة أو الدروس المحفوظة إلى اختبار تفاعلي ذكي (5 أسئلة متدرجة من السهل للصعب مع الإجابات النموذجية والشرح)."
            ),
            MihwarAiSkill(
                id = "video_analyst",
                title = "محلل الفيديو واليوتيوب",
                instruction = "استخلص أهم أفكار وموضوعات صفحة الفيديو أو المقال المرتبط به، ورتّب الفوائد العملية والنقاط الجوهرية بسرعة."
            ),
            MihwarAiSkill(
                id = "cyber_analyst",
                title = "خبير الأمن السيبراني",
                instruction = "افحص محتوى الصفحة والروابط الظاهرة فيها بحثاً عن مؤشرات التصيد أو الاحتيال أو الهندسة الاجتماعية وأعطِ تقييم أمان واضحاً."
            ),
            MihwarAiSkill(
                id = "prompt_architect",
                title = "كاتب البرومبت والأتمتة",
                instruction = "صمّم للمستخدم برومبتات احترافية أو مهارات مخصصة وقواعد تدريب جاهزة لتحسين أداء الذكاء الاصطناعي في المتصفح."
            )
        )
    }

    fun listCustomSkills(): List<MihwarAiSkill> {
        val raw = store.load(KEY_CUSTOM_SKILLS, "")
        if (raw.isBlank()) return emptyList()
        return raw.split("\n").mapNotNull { line ->
            val parts = line.split("\t")
            if (parts.size < 3) null
            else MihwarAiSkill(parts[0], parts[1], parts[2], isBuiltIn = false)
        }
    }

    fun listAllSkills(): List<MihwarAiSkill> = builtInSkills + listCustomSkills()

    fun addCustomSkill(title: String, instruction: String, nowMs: Long = System.currentTimeMillis()): MihwarAiSkill? {
        val cleanTitle = title.replace("\t", " ").replace("\n", " ").trim()
        val cleanInst = instruction.replace("\t", " ").replace("\n", " ").trim()
        if (cleanTitle.isEmpty() || cleanInst.isEmpty()) return null
        val skill = MihwarAiSkill("custom_$nowMs", cleanTitle, cleanInst, isBuiltIn = false)
        val updated = listCustomSkills() + skill
        store.save(KEY_CUSTOM_SKILLS, updated.joinToString("\n") { "${it.id}\t${it.title}\t${it.instruction}" })
        return skill
    }

    fun deleteCustomSkill(id: String) {
        val remaining = listCustomSkills().filterNot { it.id == id }
        store.save(KEY_CUSTOM_SKILLS, remaining.joinToString("\n") { "${it.id}\t${it.title}\t${it.instruction}" })
    }

    fun listTrainingRules(): List<String> {
        val raw = store.load(KEY_TRAINING_RULES, "")
        if (raw.isBlank()) return emptyList()
        return raw.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun addTrainingRule(rule: String): Boolean {
        val clean = rule.replace("\n", " ").trim()
        if (clean.isEmpty()) return false
        val updated = (listTrainingRules() + clean).distinct().takeLast(30)
        store.save(KEY_TRAINING_RULES, updated.joinToString("\n"))
        return true
    }

    fun clearTrainingRules() {
        store.save(KEY_TRAINING_RULES, "")
    }

    fun listStudyLessons(): List<MihwarStudyLesson> {
        val raw = store.load(KEY_STUDY_LESSONS, "")
        if (raw.isBlank()) return emptyList()
        return raw.split("\n").mapNotNull { line ->
            val parts = line.split("\t")
            if (parts.size < 3) null
            else MihwarStudyLesson(parts[0], parts[1], parts[2])
        }
    }

    fun addStudyLesson(topic: String, content: String, nowMs: Long = System.currentTimeMillis()): MihwarStudyLesson? {
        val cleanTopic = topic.replace("\t", " ").replace("\n", " ").trim()
        val cleanContent = content.replace("\t", " ").replace("\n", " ").trim().take(1200)
        if (cleanTopic.isEmpty() || cleanContent.isEmpty()) return null
        val lesson = MihwarStudyLesson("lesson_$nowMs", cleanTopic, cleanContent)
        val updated = (listStudyLessons() + lesson).takeLast(25)
        store.save(KEY_STUDY_LESSONS, updated.joinToString("\n") { "${it.id}\t${it.topic}\t${it.content}" })
        return lesson
    }

    fun deleteStudyLesson(id: String) {
        val remaining = listStudyLessons().filterNot { it.id == id }
        store.save(KEY_STUDY_LESSONS, remaining.joinToString("\n") { "${it.id}\t${it.topic}\t${it.content}" })
    }

    fun clearStudyLessons() {
        store.save(KEY_STUDY_LESSONS, "")
    }

    fun buildSystemPrompt(skill: MihwarAiSkill?, includeAgentProtocol: Boolean = false, peerEvolutionNotes: String = ""): String {
        val sb = StringBuilder()
        sb.append("أنت «عقل مِحْوَر»، منظومة ذكاء اصطناعي ثلاثية فائقة الذكاء مدمجة داخل متصفح مِحْوَر العربي. ")
        sb.append("أجب بدقة وذكاء ووضوح ومباشرة باللغة العربية (إلا إذا طلب المستخدم لغة أخرى). ")
        if (skill != null) {
            sb.append("\nالمهارة المفعّلة حالياً (${skill.title}): ${skill.instruction}")
        }
        val rules = listTrainingRules()
        if (rules.isNotEmpty()) {
            sb.append("\nقواعد وتدريبات المستخدم الدائمة (التزم بها دائماً):\n")
            rules.forEachIndexed { idx, r -> sb.append("${idx + 1}. $r\n") }
        }
        val lessons = listStudyLessons()
        if (lessons.isNotEmpty()) {
            sb.append("\nمعرفة ودروس درّسها لك المستخدم (استفد منها في إجاباتك):\n")
            lessons.takeLast(8).forEach { l ->
                sb.append("- [${l.topic}]: ${l.content}\n")
            }
        }
        if (peerEvolutionNotes.isNotBlank()) {
            sb.append("\n").append(peerEvolutionNotes)
        }
        if (includeAgentProtocol) {
            sb.append("\n").append(MihwarAiBrowserAgent.buildAgentProtocolPrompt())
        }
        return sb.toString().trim()
    }
}
