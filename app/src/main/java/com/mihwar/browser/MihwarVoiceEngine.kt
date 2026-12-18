package com.mihwar.browser

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

enum class TtsPlaybackStatus {
    IDLE,
    SPEAKING,
    PAUSED,
    UNAVAILABLE,
    ARABIC_DATA_MISSING,
    ERROR
}

data class TtsUiSnapshot(
    val status: TtsPlaybackStatus = TtsPlaybackStatus.IDLE,
    val currentChunk: Int = 0,
    val totalChunks: Int = 0,
    val progressPercent: Int = 0,
    val ttsReady: Boolean = false,
    val arabicSupported: Boolean = true,
    val statusMessage: String = ""
)

/**
 * Pure-Kotlin TTS text chunker and playback session tracker (100% JVM-testable).
 */
object TtsChunker {
    fun splitIntoChunks(rawText: String, maxLen: Int = 450): List<String> {
        val clean = rawText.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return emptyList()
        if (clean.length <= maxLen) return listOf(clean)
        val result = mutableListOf<String>()
        var start = 0
        while (start < clean.length) {
            var end = (start + maxLen).coerceAtMost(clean.length)
            if (end < clean.length) {
                val breakIdx = clean.lastIndexOfAny(charArrayOf('.', '!', '?', '؟', '،', ' '), end)
                if (breakIdx > start + maxLen / 2) end = breakIdx + 1
            }
            val part = clean.substring(start, end).trim()
            if (part.isNotEmpty()) result.add(part)
            start = end
        }
        return result
    }

    fun computeProgressPercent(currentChunkIndex: Int, totalChunks: Int, completed: Boolean = false): Int {
        if (totalChunks <= 0) return 0
        if (completed) return 100
        return (((currentChunkIndex + 1).coerceIn(0, totalChunks) * 100) / totalChunks).coerceIn(0, 100)
    }
}

class TtsSessionTracker {
    var chunks: List<String> = emptyList()
        private set
    var currentIndex: Int = 0
        private set
    var status: TtsPlaybackStatus = TtsPlaybackStatus.IDLE
        private set
    var rate: Float = 1.0f
        private set
    var ttsReady: Boolean = false
    var arabicSupported: Boolean = true

    fun start(rawText: String, speechRate: Float): Boolean {
        if (!ttsReady) {
            status = TtsPlaybackStatus.UNAVAILABLE
            return false
        }
        val split = TtsChunker.splitIntoChunks(rawText)
        if (split.isEmpty()) return false
        chunks = split
        currentIndex = 0
        rate = speechRate.coerceIn(0.6f, 2.0f)
        status = TtsPlaybackStatus.SPEAKING
        return true
    }

    fun pause(): Boolean {
        if (status != TtsPlaybackStatus.SPEAKING || chunks.isEmpty()) return false
        status = TtsPlaybackStatus.PAUSED
        return true
    }

    fun resume(speechRate: Float = rate): Boolean {
        if (status != TtsPlaybackStatus.PAUSED || chunks.isEmpty() || !ttsReady) return false
        rate = speechRate.coerceIn(0.6f, 2.0f)
        status = TtsPlaybackStatus.SPEAKING
        return true
    }

    fun onChunkStarted(index: Int) {
        if (index in chunks.indices) {
            currentIndex = index
            status = TtsPlaybackStatus.SPEAKING
        }
    }

    fun onChunkCompleted(index: Int) {
        if (index >= chunks.lastIndex && status == TtsPlaybackStatus.SPEAKING) {
            currentIndex = chunks.lastIndex.coerceAtLeast(0)
            status = TtsPlaybackStatus.IDLE
        }
    }

    fun stop() {
        chunks = emptyList()
        currentIndex = 0
        status = if (ttsReady) TtsPlaybackStatus.IDLE else TtsPlaybackStatus.UNAVAILABLE
    }

    fun markUnavailable() {
        ttsReady = false
        status = TtsPlaybackStatus.UNAVAILABLE
    }

    fun markError() {
        status = TtsPlaybackStatus.ERROR
    }

    fun snapshot(): TtsUiSnapshot {
        val total = chunks.size
        val pct = when (status) {
            TtsPlaybackStatus.IDLE -> 0
            TtsPlaybackStatus.SPEAKING, TtsPlaybackStatus.PAUSED ->
                TtsChunker.computeProgressPercent(currentIndex, total)
            else -> 0
        }
        val msg = when {
            !ttsReady -> "محرك النطق (TTS) غير متوفر على الجهاز."
            !arabicSupported -> "بيانات الصوت العربي غير مثبّتة — يُنصح بتثبيتها."
            status == TtsPlaybackStatus.SPEAKING -> "جاري القراءة (${currentIndex + 1} / $total) • ${String.format("%.1f", rate)}x"
            status == TtsPlaybackStatus.PAUSED -> "متوقف مؤقتاً عند الجزء ${currentIndex + 1} من $total"
            status == TtsPlaybackStatus.ERROR -> "حدث خطأ أثناء القراءة الصوتية."
            else -> "جاهز للقراءة الصوتية"
        }
        return TtsUiSnapshot(
            status = status,
            currentChunk = if (total > 0) (currentIndex + 1).coerceAtMost(total) else 0,
            totalChunks = total,
            progressPercent = pct,
            ttsReady = ttsReady,
            arabicSupported = arabicSupported,
            statusMessage = msg
        )
    }
}

/**
 * Chunked Android TextToSpeech engine with Pause/Resume/Stop, live progress tracking,
 * Arabic voice-data availability detection, and leak-free listener lifecycle.
 */
class MihwarVoiceEngine(
    context: Context,
    private val onSpeakingFlagChanged: (Boolean) -> Unit
) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    private val tracker = TtsSessionTracker()
    private var activeBatchId: Long = 0L

    @Volatile
    private var uiSnapshotListener: ((TtsUiSnapshot) -> Unit)? = null

    val isSpeakingNow: Boolean
        get() = tracker.status == TtsPlaybackStatus.SPEAKING

    val isPausedNow: Boolean
        get() = tracker.status == TtsPlaybackStatus.PAUSED

    fun currentSnapshot(): TtsUiSnapshot = tracker.snapshot()

    fun setSnapshotListener(listener: ((TtsUiSnapshot) -> Unit)?) {
        uiSnapshotListener = listener
        listener?.invoke(tracker.snapshot())
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tracker.ttsReady = true
            val arSa = tts?.isLanguageAvailable(Locale("ar", "SA")) ?: TextToSpeech.LANG_NOT_SUPPORTED
            val arAny = tts?.isLanguageAvailable(Locale("ar")) ?: TextToSpeech.LANG_NOT_SUPPORTED
            tracker.arabicSupported =
                (arSa >= TextToSpeech.LANG_AVAILABLE) || (arAny >= TextToSpeech.LANG_AVAILABLE)

            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    val (batch, idx) = parseUtteranceId(utteranceId) ?: return
                    if (batch != activeBatchId) return
                    tracker.onChunkStarted(idx)
                    emitState()
                }

                override fun onDone(utteranceId: String?) {
                    val (batch, idx) = parseUtteranceId(utteranceId) ?: return
                    if (batch != activeBatchId) return
                    tracker.onChunkCompleted(idx)
                    emitState()
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    val (batch, _) = parseUtteranceId(utteranceId) ?: return
                    if (batch != activeBatchId) return
                    tracker.markError()
                    emitState()
                }
            })
        } else {
            tracker.markUnavailable()
        }
        emitState()
    }

    fun speak(rawText: String, rate: Float = 1.0f): Boolean {
        if (!tracker.start(rawText, rate)) {
            emitState()
            return false
        }
        queueFromIndex(startIndex = 0, rate = rate)
        emitState()
        return true
    }

    fun pause(): Boolean {
        if (!tracker.pause()) return false
        activeBatchId = System.currentTimeMillis() // invalidate in-flight callbacks
        tts?.stop()
        emitState()
        return true
    }

    fun resume(rate: Float = tracker.rate): Boolean {
        if (!tracker.resume(rate)) return false
        queueFromIndex(startIndex = tracker.currentIndex, rate = rate)
        emitState()
        return true
    }

    fun updateRate(newRate: Float) {
        val clamped = newRate.coerceIn(0.6f, 2.0f)
        if (tracker.status == TtsPlaybackStatus.SPEAKING) {
            pause()
            resume(clamped)
        } else {
            tts?.setSpeechRate(clamped)
            emitState()
        }
    }

    fun stop() {
        activeBatchId = System.currentTimeMillis()
        tts?.stop()
        tracker.stop()
        emitState()
    }

    fun shutdown() {
        uiSnapshotListener = null
        activeBatchId = 0L
        tts?.stop()
        tts?.shutdown()
        tts = null
        tracker.stop()
    }

    private fun queueFromIndex(startIndex: Int, rate: Float) {
        val chunks = tracker.chunks
        if (chunks.isEmpty() || startIndex !in chunks.indices) return
        val sample = chunks[startIndex]
        val isArabic = Regex("[\\u0600-\\u06FF]").containsMatchIn(sample)
        val locale = if (isArabic) Locale("ar", "SA") else Locale.US
        val res = tts?.setLanguage(locale)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            val fallbackRes = tts?.setLanguage(if (isArabic) Locale("ar") else Locale.ENGLISH)
            if (isArabic && (fallbackRes == TextToSpeech.LANG_MISSING_DATA || fallbackRes == TextToSpeech.LANG_NOT_SUPPORTED)) {
                tracker.arabicSupported = false
            }
        }
        tts?.setSpeechRate(rate.coerceIn(0.6f, 2.0f))
        tts?.stop()

        val batchId = System.currentTimeMillis()
        activeBatchId = batchId
        for (idx in startIndex until chunks.size) {
            val uid = "mihwar_tts_${batchId}_$idx"
            val mode = if (idx == startIndex) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            tts?.speak(chunks[idx], mode, null, uid)
        }
    }

    private fun parseUtteranceId(uid: String?): Pair<Long, Int>? {
        if (uid.isNullOrBlank() || !uid.startsWith("mihwar_tts_")) return null
        val parts = uid.removePrefix("mihwar_tts_").split("_")
        if (parts.size != 2) return null
        val batch = parts[0].toLongOrNull() ?: return null
        val idx = parts[1].toIntOrNull() ?: return null
        return batch to idx
    }

    private fun emitState() {
        val snap = tracker.snapshot()
        onSpeakingFlagChanged(snap.status == TtsPlaybackStatus.SPEAKING)
        uiSnapshotListener?.invoke(snap)
    }
}
