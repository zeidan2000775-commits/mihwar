package com.mihwar.browser

data class LocalExtractionResult(
    val headerLabel: String = "نقاط مستخلصة محليًا",
    val points: List<String>,
    val keywords: List<String>,
    val formattedText: String
)

/**
 * Honest local extractive key-points engine ("نقاط مستخلصة محليًا" — never misrepresented as full AI).
 * Uses term frequency, keyword density, sentence position (intro + conclusion), ideal length curve,
 * and Jaccard redundancy filtering.
 */
object LocalSummarizer {
    const val HONEST_LABEL = "نقاط مستخلصة محليًا"

    private val STOP_WORDS = setOf(
        "the", "and", "for", "that", "this", "with", "from", "are", "was", "were", "have", "has",
        "had", "not", "but", "you", "your", "their", "they", "will", "would", "can", "could", "into",
        "about", "more", "also", "been", "being", "than", "then", "when", "where", "which", "while",
        "في", "من", "على", "إلى", "عن", "مع", "هذا", "هذه", "التي", "الذي", "الذين", "كان", "كانت",
        "أن", "إن", "ما", "لا", "أو", "كل", "بعد", "قبل", "بين", "عند", "كما", "لأن", "حتى", "وقد",
        "وهو", "وهي", "ذلك", "تلك", "أكثر", "حول", "خلال", "ضمن", "يمكن", "تم", "يتم"
    )

    fun extractKeyPoints(rawText: String, maxSentences: Int = 5): String {
        return extractDetailed(rawText, maxSentences).formattedText
    }

    fun extractDetailed(rawText: String, maxSentences: Int = 5): LocalExtractionResult {
        val clean = rawText.replace(Regex("\\s+"), " ").trim()
        if (clean.length < 40) {
            return LocalExtractionResult(
                points = emptyList(),
                keywords = emptyList(),
                formattedText = "النص في الصفحة قصير جداً للاستخلاص."
            )
        }

        val sentences = clean.split(Regex("(?<=[.!?؟])\\s+|\\n+"))
            .map { it.trim() }
            .filter { it.length in 25..340 }
            .distinct()

        if (sentences.isEmpty()) {
            val fallback = clean.take(400)
            return LocalExtractionResult(
                points = listOf(fallback),
                keywords = topKeywords(clean, 5),
                formattedText = fallback
            )
        }

        val freq = HashMap<String, Int>()
        val sentenceTokens = sentences.map { s ->
            val toks = tokenize(s)
            toks.forEach { w -> freq[w] = (freq[w] ?: 0) + 1 }
            toks
        }
        val topKw = freq.entries
            .sortedByDescending { it.value }
            .take(6)
            .map { it.key }

        if (sentences.size <= maxSentences) {
            return LocalExtractionResult(
                points = sentences,
                keywords = topKw,
                formattedText = sentences.joinToString("\n\n• ", prefix = "• ")
            )
        }

        val maxFreq = (freq.values.maxOrNull() ?: 1).coerceAtLeast(1).toDouble()
        val lastIdx = sentences.lastIndex

        data class Candidate(val idx: Int, val text: String, val tokens: Set<String>, val score: Double)

        val candidates = sentences.mapIndexed { idx, s ->
            val words = sentenceTokens[idx]
            val uniqueWords = words.toSet()
            val normTf = if (words.isEmpty()) 0.0 else words.sumOf { (freq[it] ?: 0) / maxFreq } / words.size
            val kwHits = uniqueWords.count { it in topKw }
            val kwBoost = 1.0 + (kwHits * 0.12)
            val posBoost = when {
                idx == 0 -> 1.35
                idx in 1..2 -> 1.15
                idx == lastIdx -> 1.10
                else -> 1.0
            }
            val lenBoost = when (s.length) {
                in 55..210 -> 1.18
                in 35..54 -> 0.98
                else -> 0.88
            }
            Candidate(idx, s, uniqueWords, normTf * kwBoost * posBoost * lenBoost)
        }.sortedByDescending { it.score }

        // Select top non-redundant sentences (Jaccard overlap < 0.55)
        val chosen = mutableListOf<Candidate>()
        for (cand in candidates) {
            if (chosen.size >= maxSentences) break
            val tooSimilar = chosen.any { jaccard(it.tokens, cand.tokens) >= 0.55 }
            if (!tooSimilar) chosen.add(cand)
        }
        val orderedPoints = chosen.sortedBy { it.idx }.map { it.text }
        return LocalExtractionResult(
            points = orderedPoints,
            keywords = topKw,
            formattedText = orderedPoints.joinToString("\n\n• ", prefix = "• ")
        )
    }

    private fun topKeywords(text: String, limit: Int): List<String> {
        val freq = HashMap<String, Int>()
        tokenize(text).forEach { w -> freq[w] = (freq[w] ?: 0) + 1 }
        return freq.entries.sortedByDescending { it.value }.take(limit).map { it.key }
    }

    private fun jaccard(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val inter = a.count { it in b }.toDouble()
        val union = (a.size + b.size - inter).coerceAtLeast(1.0)
        return inter / union
    }

    private fun tokenize(sentence: String): List<String> =
        sentence.lowercase()
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 3 && !STOP_WORDS.contains(it) }
}
