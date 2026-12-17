package com.mihwar.browser

object VideoAssistantJs {
    val injectScript: String = """
        (function(){
          if(window.__mihwarVideoAssist) return;
          window.__mihwarVideoAssist = true;
          Object.defineProperty(document, 'hidden', { get: () => false, configurable: true });
          Object.defineProperty(document, 'visibilityState', { get: () => 'visible', configurable: true });
          window.addEventListener('visibilitychange', e => e.stopImmediatePropagation(), true);

          function scanMedia() {
            const urls = new Set();
            document.querySelectorAll('video, video source, audio, audio source').forEach(el => {
              const s = el.currentSrc || el.src;
              if(s && s.startsWith('http')) urls.add(s);
            });
            if(urls.size > 0 && window.MihwarBridge) {
              window.MihwarBridge.onMediaFound(JSON.stringify(Array.from(urls)));
            }
          }
          setInterval(scanMedia, 2500);

          window.__mihwarVideoAction = function(action, val) {
            const v = document.querySelector('video');
            if(!v) return 'لا يوجد فيديو نشط في هذه الصفحة';
            if(action === 'skip') { v.currentTime = Math.max(0, v.currentTime + val); return (val > 0 ? '+' : '') + val + ' ثوانٍ'; }
            if(action === 'speed') { v.playbackRate = val; return 'السرعة ' + val + 'x'; }
            if(action === 'fit') { v.style.objectFit = (v.style.objectFit === 'cover' ? 'contain' : 'cover'); return 'تم تبديل مقاس الفيديو'; }
            return 'تم';
          };
        })();
    """.trimIndent()

    val extractPageTextJs: String = """
        (function(){
          const title = document.title || '';
          const ps = Array.from(document.querySelectorAll('article p, main p, p'))
            .map(p => (p.innerText || '').trim())
            .filter(t => t.length > 40)
            .slice(0, 12);
          return JSON.stringify({ title: title, paragraphs: ps });
        })();
    """.trimIndent()
}
