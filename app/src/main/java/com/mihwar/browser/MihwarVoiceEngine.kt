package com.mihwar.browser

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

class MihwarVoiceEngine(context: Context, private val onStateChanged: (Boolean) -> Unit) :
    TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    private var ready = false
    @Volatile var isSpeakingNow = false
        private set

    override fun onInit(status: Int) {
        ready = (status == TextToSpeech.SUCCESS)
        if (ready) {
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    isSpeakingNow = true
                    onStateChanged(true)
                }

                override fun onDone(utteranceId: String?) {
                    isSpeakingNow = false
                    onStateChanged(false)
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
        val clean = rawText.replace(Regex("\\s+"), " ").trim().take(3200)
        if (clean.isEmpty()) return false

        val isArabic = Regex("[\\u0600-\\u06FF]").containsMatchIn(clean)
        val locale = if (isArabic) Locale("ar", "SA") else Locale.US
        val res = tts?.setLanguage(locale)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts?.setLanguage(if (isArabic) Locale("ar") else Locale.ENGLISH)
        }
        tts?.setSpeechRate(rate.coerceIn(0.6f, 1.8f))
        tts?.stop()
        tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "mihwar_tts_${System.currentTimeMillis()}")
        isSpeakingNow = true
        onStateChanged(true)
        return true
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
