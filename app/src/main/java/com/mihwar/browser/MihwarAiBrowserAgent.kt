package com.mihwar.browser

enum class AiActionType {
    OPEN_URL,
    SEARCH,
    SAVE_OFFLINE,
    TOGGLE_READER,
    TOGGLE_EYE_COMFORT,
    SPEAK,
    BOOKMARK,
    REMEMBER,
    HIGHLIGHT
}

data class AiBrowserAction(
    val type: AiActionType,
    val argument: String = ""
)

data class AgentParsedReply(
    val cleanText: String,
    val actions: List<AiBrowserAction>
)

/**
 * Safe, whitelisted browser action parser & security validator for Mihwar's Triple AI Agent.
 * Strictly blocks dangerous URI schemes (javascript:, file:, data:, intent:) and caps actions per reply.
 * 100% pure-Kotlin & JVM-testable.
 */
object MihwarAiBrowserAgent {
    private val ACTION_REGEX = Regex("""\[ACTION:([A-Z_]+)(?:\|([^\]]*))?]""")
    private const val MAX_ACTIONS_PER_REPLY = 4

    fun buildAgentProtocolPrompt(): String = """
وضع الوكيل التنفيذي مفعّل: يمكنك تنفيذ أوامر متصفح آمنة عند طلب المستخدم فقط بإضافة وسم في نهاية ردك:
- [ACTION:OPEN_URL|https://example.com] لفتح رابط HTTPS آمن في تبويب جديد
- [ACTION:SEARCH|عبارة البحث] للبحث في الويب بتبويب جديد
- [ACTION:SAVE_OFFLINE] لحفظ الصفحة الحالية لقراءتها بدون إنترنت
- [ACTION:TOGGLE_READER] لتفعيل وضع القراءة المريح
- [ACTION:TOGGLE_EYE_COMFORT] لتبديل فلتر راحة العين الليلي
- [ACTION:BOOKMARK|عنوان] لحفظ الصفحة الحالية في المفضلة
- [ACTION:SPEAK|نص قصير] لقراءة ملخص صوتياً
- [ACTION:HIGHLIGHT|كلمة] لتظليل كلمة مهمة والانتقال إليها في الصفحة
- [ACTION:REMEMBER|قاعدة] لتعلّم وحفظ تفضيل جديد ذكره المستخدم دائماً
استخدم الأوامر فقط عندما تخدم طلب المستخدم فعلاً، واشرح بوضوح ما قمت به.
    """.trimIndent()

    fun isSafeHttpsUrl(rawUrl: String): Boolean {
        val u = rawUrl.trim()
        if (!u.startsWith("https://", ignoreCase = true)) return false
        val lower = u.lowercase()
        if (lower.contains("javascript:") || lower.contains("data:") || lower.contains("file:") || lower.contains("intent:")) {
            return false
        }
        val hostPart = u.removePrefix("https://").removePrefix("HTTPS://").substringBefore("/").substringBefore("?")
        return hostPart.contains(".") && !hostPart.contains(" ") && hostPart.length in 4..253
    }

    fun parseResponse(rawText: String): AgentParsedReply {
        val found = ArrayList<AiBrowserAction>()
        for (match in ACTION_REGEX.findAll(rawText)) {
            if (found.size >= MAX_ACTIONS_PER_REPLY) break
            val cmd = match.groupValues[1].trim()
            val arg = match.groupValues.getOrNull(2)?.trim().orEmpty()
            val action = when (cmd) {
                "OPEN_URL" -> if (isSafeHttpsUrl(arg)) AiBrowserAction(AiActionType.OPEN_URL, arg) else null
                "SEARCH" -> if (arg.isNotBlank()) AiBrowserAction(AiActionType.SEARCH, arg.take(200)) else null
                "SAVE_OFFLINE" -> AiBrowserAction(AiActionType.SAVE_OFFLINE)
                "TOGGLE_READER" -> AiBrowserAction(AiActionType.TOGGLE_READER)
                "TOGGLE_EYE_COMFORT" -> AiBrowserAction(AiActionType.TOGGLE_EYE_COMFORT)
                "BOOKMARK" -> AiBrowserAction(AiActionType.BOOKMARK, arg.take(120))
                "SPEAK" -> if (arg.isNotBlank()) AiBrowserAction(AiActionType.SPEAK, arg.take(400)) else null
                "REMEMBER" -> if (arg.isNotBlank()) AiBrowserAction(AiActionType.REMEMBER, arg.take(220)) else null
                "HIGHLIGHT" -> if (arg.isNotBlank()) AiBrowserAction(AiActionType.HIGHLIGHT, arg.take(80)) else null
                else -> null
            }
            if (action != null) found.add(action)
        }
        val cleaned = ACTION_REGEX.replace(rawText, "").replace(Regex("\n{3,}"), "\n\n").trim()
        return AgentParsedReply(
            cleanText = cleaned.ifBlank { "تم تنفيذ الأمر بنجاح." },
            actions = found
        )
    }

    fun buildHighlightKeywordJs(keyword: String): String {
        val safe = keyword.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ").trim()
        return """
            (function(){
              var q = '$safe';
              if (!q || !document.body) return '0';
              if (window.find && window.find(q, false, false, true, false, false, false)) {
                return '1';
              }
              return '0';
            })();
        """.trimIndent()
    }
}
