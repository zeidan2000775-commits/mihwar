package com.mihwar.browser

/**
 * F19: Honest local extractive key-points extractor using term-frequency +
 * sentence-position + length scoring (no misleading "AI" claims, not just first 4 lines).
 */
object LocalSummarizer {
    private val STOP_WORDS = setOf(
        "the", "and", "for", "that", "this", "with", "from", "are", "was", "were", "have", "has",
        "في", "من", "على", "إلى", "عن", "مع", "هذا", "هذه", "التي", "الذي", "كان", "كانت", "أن", "إن", "ما", "لا", "أو", "كل"
    )

    fun extractKeyPoints(rawText: String, maxSentences: Int = 5): String {
        val clean = rawText.replace(Regex("\\s+"), " ").trim()
        if (clean.length < 40) return "النص في الصفحة قصير جداً للاستخلاص."

        val sentences = clean.split(Regex("(?<=[.!?؟])\\s+|\\n+"))
            .map { it.trim() }
            .filter { it.length in 25..320 }
            .distinct()

        if (sentences.isEmpty()) return clean.take(400)
        if (sentences.size <= maxSentences) {
            return sentences.joinToString("\n\n• ", prefix = "• ")
        }

        val freq = HashMap<String, Int>()
        for (s in sentences) {
            tokenize(s).forEach { w -> freq[w] = (freq[w] ?: 0) + 1 }
        }

        val scored = sentences.mapIndexed { idx, s ->
            val words = tokenize(s)
            val tfScore = if (words.isEmpty()) 0.0 else words.sumOf { freq[it] ?: 0 }.toDouble() / words.size
            val posBoost = if (idx == 0) 1.35 else if (idx < 3) 1.15 else 1.0
            val lenBoost = if (s.length in 55..200) 1.15 else 0.95
            Triple(idx, s, tfScore * posBoost * lenBoost)
        }

        val top = scored.sortedByDescending { it.third }
            .take(maxSentences)
            .sortedBy { it.first }
            .map { it.second }

        return top.joinToString("\n\n• ", prefix = "• ")
    }

    private fun tokenize(sentence: String): List<String> =
        sentence.lowercase()
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 3 && !STOP_WORDS.contains(it) }
}
