package com.mihwar.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MihwarAssistTest {

    @Test
    fun ttsChunkerSplitsLongArabicTextOnSentenceBoundaries() {
        val sentence = "متصفح محور يحمي خصوصيتك ويوفر قراءة صوتية واضحة وسريعة للمقالات الطويلة. "
        val longText = sentence.repeat(15)
        val chunks = TtsChunker.splitIntoChunks(longText, maxLen = 200)
        assertTrue(chunks.size >= 4)
        chunks.forEach { c -> assertTrue(c.length <= 205) }
        assertTrue(TtsChunker.splitIntoChunks("   ").isEmpty())
    }

    @Test
    fun ttsSessionTrackerSupportsPauseResumeStopAndProgress() {
        val tracker = TtsSessionTracker().apply { ttsReady = true; arabicSupported = true }
        val longText = "الجملة الأولى في المقال للتجربة الصوتية. ".repeat(20)
        assertTrue(tracker.start(longText, 1.2f))
        assertEquals(TtsPlaybackStatus.SPEAKING, tracker.status)

        tracker.onChunkStarted(1)
        val midSnap = tracker.snapshot()
        assertEquals(2, midSnap.currentChunk)
        assertTrue(midSnap.progressPercent in 1..100)

        assertTrue(tracker.pause())
        assertEquals(TtsPlaybackStatus.PAUSED, tracker.status)
        assertEquals("استئناف", AssistUiStateResolver.resolveTtsControls(tracker.snapshot()).primaryLabel)

        assertTrue(tracker.resume(1.5f))
        assertEquals(TtsPlaybackStatus.SPEAKING, tracker.status)
        assertEquals("إيقاف مؤقت", AssistUiStateResolver.resolveTtsControls(tracker.snapshot()).primaryLabel)

        tracker.stop()
        assertEquals(TtsPlaybackStatus.IDLE, tracker.status)
        assertEquals(0, tracker.snapshot().progressPercent)
    }

    @Test
    fun ttsMissingEngineAndMissingArabicTriggerInstallPrompt() {
        val unavailable = TtsSessionTracker().apply { markUnavailable() }
        assertFalse(unavailable.start("مرحبا بالعالم", 1.0f))
        val snap1 = unavailable.snapshot()
        assertEquals(TtsPlaybackStatus.UNAVAILABLE, snap1.status)
        assertTrue(AssistUiStateResolver.resolveTtsControls(snap1).showInstallVoiceData)

        val noArabic = TtsSessionTracker().apply { ttsReady = true; arabicSupported = false }
        val snap2 = noArabic.snapshot()
        assertTrue(AssistUiStateResolver.resolveTtsControls(snap2).showInstallVoiceData)
        assertTrue(snap2.statusMessage.contains("العربي"))
    }

    @Test
    fun localSummarizerExtractsKeywordsAvoidsRedundancyAndUsesHonestLabel() {
        val article = """
            يعتمد متصفح محور على قاعدة بيانات محلية سريعة لتنظيم السجل والإشارات المرجعية بأمان تام.
            يعتمد متصفح محور على قاعدة بيانات محلية سريعة لتنظيم السجل والإشارات المرجعية بأمان تام جداً.
            كما يوفر التطبيق طبقة أمان صارمة تمنع المحتوى المختلط والاتصالات غير المشفرة افتراضياً.
            وتتيح أداة القراءة الصوتية إيقاف النص مؤقتاً واستئنافه مع عرض شريط التقدم بوضوح.
            يمكن للمستخدم التحكم في سرعة الفيديو ووضع صورة داخل صورة دون تشغيل مفاجئ للوسائط.
            في الختام يقدم محور تجربة تصفح عربية متكاملة وخفيفة على الجهاز دون أي تكلفة.
        """.trimIndent()

        val result = LocalSummarizer.extractDetailed(article, maxSentences = 3)
        assertEquals("نقاط مستخلصة محليًا", result.headerLabel)
        assertEquals(3, result.points.size)
        assertTrue(result.keywords.isNotEmpty())
        assertFalse(result.headerLabel.contains("ذكاء اصطناعي"))
    }

    @Test
    fun webViewFactoryRequiresUserGestureForMediaByDefault() {
        val defaultPolicy = WebViewFactory.buildDefaultSecurityPolicy(isSecret = false)
        assertTrue(defaultPolicy.mediaPlaybackRequiresUserGesture)

        val defaultSite = WebViewFactory.computeSitePolicy(
            sitePrefs = SiteDisplayPrefs(),
            globalDesktopMode = false,
            globalDarkWeb = false,
            globalTextZoom = 100,
            isSecret = false,
            allowAutoplayMedia = false
        )
        assertTrue(defaultSite.mediaPlaybackRequiresUserGesture)

        val optInSite = WebViewFactory.computeSitePolicy(
            sitePrefs = SiteDisplayPrefs(),
            globalDesktopMode = false,
            globalDarkWeb = false,
            globalTextZoom = 100,
            isSecret = false,
            allowAutoplayMedia = true
        )
        assertFalse(optInSite.mediaPlaybackRequiresUserGesture)
    }
}
