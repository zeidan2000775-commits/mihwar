package com.mihwar.browser

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * F19: Unlimited chunked TTS engine — splits long articles into clean sentence-aligned
 * chunks (~1,500 chars each) so reading never silently cuts off at 3,200 characters.
 */
class MihwarVoiceEngine(context: Context, private val onStateChanged: (Boolean) -> Unit) :
    TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    private var ready = false
    @Volatile var isSpeakingNow = false
        private set
    private var lastUtteranceId: String = ""

    override fun onInit(status: Int) {
        ready = (status == TextToSpeech.SUCCESS)
        if (ready) {
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    isSpeakingNow = true
                    onStateChanged(true)
                }
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == lastUtteranceId) {
                        isSpeakingNow = false
                        onStateChanged(false)
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    isSpeakingNow = false
                    onStateChanged(false)
                }
            })
        }
    }

    fun speak(rawText: String, rate: Float = 1.0f): Boolean {
        if (!ready) return false
        val clean = rawText.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return false

        val isArabic = Regex("[\\u0600-\\u06FF]").containsMatchIn(clean)
        val locale = if (isArabic) Locale("ar", "SA") else Locale.US
        val res = tts?.setLanguage(locale)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts?.setLanguage(if (isArabic) Locale("ar") else Locale.ENGLISH)
        }
        tts?.setSpeechRate(rate.coerceIn(0.6f, 1.8f))
        tts?.stop()

        val chunks = splitIntoChunks(clean, maxLen = 1500)
        val batchId = System.currentTimeMillis()
        chunks.forEachIndexed { idx, chunk ->
            val uid = "mihwar_tts_${batchId}_$idx"
            if (idx == chunks.lastIndex) lastUtteranceId = uid
            val mode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            tts?.speak(chunk, mode, null, uid)
        }
        isSpeakingNow = true
        onStateChanged(true)
        return true
    }

    private fun splitIntoChunks(text: String, maxLen: Int): List<String> {
        if (text.length <= maxLen) return listOf(text)
        val result = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            var end = (start + maxLen).coerceAtMost(text.length)
            if (end < text.length) {
                val breakIdx = text.lastIndexOfAny(charArrayOf('.', '!', '?', '؟', '،', ' '), end)
                if (breakIdx > start + maxLen / 2) end = breakIdx + 1
            }
            val part = text.substring(start, end).trim()
            if (part.isNotEmpty()) result.add(part)
            start = end
        }
        return result
    }

    fun stop() {
        tts?.stop()
        isSpeakingNow = false
        onStateChanged(false)
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
    }
}
