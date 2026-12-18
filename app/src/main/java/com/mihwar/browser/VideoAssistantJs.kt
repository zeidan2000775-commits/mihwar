package com.mihwar.browser

/**
 * F20: Clean MutationObserver-based video assistant with ZERO 3.5s global polling
 * and ZERO unconditional document.hidden/visibilityState spoofing.
 */
object VideoAssistantJs {
    val injectScript = """
        (function(){
          if(window.__mihwarVideoPro) return;
          window.__mihwarVideoPro = true;

          var lastTap = 0;
          document.addEventListener('touchend', function(e){
            var v = e.target && e.target.tagName === 'VIDEO' ? e.target : null;
            if(!v) return;
            var now = Date.now();
            if(now - lastTap < 300){
              var rect = v.getBoundingClientRect();
              var x = (e.changedTouches && e.changedTouches[0]) ? e.changedTouches[0].clientX : rect.width/2;
              if(x > rect.left + rect.width * 0.62){
                v.currentTime = Math.min(v.duration || 99999, v.currentTime + 10);
              } else if(x < rect.left + rect.width * 0.38){
                v.currentTime = Math.max(0, v.currentTime - 10);
              }
            }
            lastTap = now;
          }, { passive: true });

          var scanTimer = null;
          function scanMedia(){
            var list = [];
            document.querySelectorAll('video, audio, source').forEach(function(el){
              var src = el.currentSrc || el.src;
              if(src && src.startsWith('http') && list.indexOf(src) === -1) list.push(src);
            });
            if(list.length && window.MihwarBridge){
              window.MihwarBridge.onMediaFound(JSON.stringify(list));
            }
          }
          scanMedia();
          try {
            var mo = new MutationObserver(function(){
              if(scanTimer) return;
              scanTimer = setTimeout(function(){ scanTimer = null; scanMedia(); }, 1200);
            });
            if(document.body) mo.observe(document.body, { childList: true, subtree: true });
          } catch(e){}
        })();
    """.trimIndent()

    val enableBackgroundVisibilityJs = """
        (function(){
          try {
            Object.defineProperty(document, 'hidden', { get: function(){ return false; }, configurable: true });
            Object.defineProperty(document, 'visibilityState', { get: function(){ return 'visible'; }, configurable: true });
          } catch(e){}
        })();
    """.trimIndent()

    fun setPlaybackRateJs(rate: Double) =
        "document.querySelectorAll('video,audio').forEach(function(v){v.playbackRate=$rate;});"

    fun seekByJs(sec: Int) =
        "document.querySelectorAll('video').forEach(function(v){v.currentTime=Math.max(0,v.currentTime+($sec));});"

    val toggleFitJs = """
        document.querySelectorAll('video').forEach(function(v){
          v.style.objectFit = (v.style.objectFit === 'cover') ? 'contain' : 'cover';
        });
    """.trimIndent()

    // F19: Removed 3,200-char silent cap (extracts up to 40,000 chars for full chunked TTS reading)
    val extractPageTextJs = """
        (function(){
          var main = document.querySelector('article, main, [role="main"]') || document.body;
          var clone = main.cloneNode(true);
          clone.querySelectorAll('script,style,nav,footer,header,aside,noscript').forEach(function(n){ n.remove(); });
          return (clone.innerText || '').replace(/\s+/g, ' ').trim().slice(0, 40000);
        })();
    """.trimIndent()

    // F18: Fetch blob: URL inside page context and hand Base64 data to native MihwarBridge
    fun fetchBlobToBridgeJs(blobUrl: String, fileName: String, mimeType: String): String {
        val safeUrl = blobUrl.replace("'", "\\'")
        val safeName = fileName.replace("'", "\\'")
        val safeMime = mimeType.replace("'", "\\'")
        return """
            (function(){
              fetch('$safeUrl').then(function(r){ return r.blob(); }).then(function(b){
                var reader = new FileReader();
                reader.onloadend = function(){
                  if(window.MihwarBridge && reader.result){
                    window.MihwarBridge.onBlobDownloaded(String(reader.result), '$safeMime', '$safeName');
                  }
                };
                reader.readAsDataURL(b);
              }).catch(function(){});
            })();
        """.trimIndent()
    }
}
