package com.mihwar.browser

/**
 * Clean MutationObserver-based video assistant.
 * Security: passes window.location.origin on every MihwarBridge call for strict native origin verification.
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
              window.MihwarBridge.onMediaFound(window.location.origin || '', JSON.stringify(list));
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
          if(window.__mihwarBgPlayHooked) return;
          window.__mihwarBgPlayHooked = true;
          try {
            Object.defineProperty(document, 'hidden', { get: function(){ return false; }, configurable: true });
            Object.defineProperty(document, 'webkitHidden', { get: function(){ return false; }, configurable: true });
            Object.defineProperty(document, 'visibilityState', { get: function(){ return 'visible'; }, configurable: true });
            Object.defineProperty(document, 'webkitVisibilityState', { get: function(){ return 'visible'; }, configurable: true });
            var stopEvt = function(e){ e.stopImmediatePropagation(); };
            document.addEventListener('visibilitychange', stopEvt, true);
            document.addEventListener('webkitvisibilitychange', stopEvt, true);
            window.addEventListener('pagehide', stopEvt, true);
            window.addEventListener('blur', stopEvt, true);
          } catch(e){}
        })();
    """.trimIndent()

    val toggleLoopJs = """
        (function(){
          var looped = false;
          document.querySelectorAll('video,audio').forEach(function(m){
            m.loop = !m.loop;
            looped = m.loop;
          });
          return looped;
        })();
    """.trimIndent()

    val pauseAllMediaJs = "document.querySelectorAll('video,audio').forEach(function(m){ try{ m.pause(); }catch(e){} });"

    fun setPlaybackRateJs(rate: Double) =
        "document.querySelectorAll('video,audio').forEach(function(v){v.playbackRate=$rate;});"

    fun seekByJs(sec: Int) =
        "document.querySelectorAll('video').forEach(function(v){v.currentTime=Math.max(0,v.currentTime+($sec));});"

    val toggleFitJs = """
        document.querySelectorAll('video').forEach(function(v){
          v.style.objectFit = (v.style.objectFit === 'cover') ? 'contain' : 'cover';
        });
    """.trimIndent()

    val extractPageTextJs = """
        (function(){
          var main = document.querySelector('article, main, [role="main"]') || document.body;
          var clone = main.cloneNode(true);
          clone.querySelectorAll('script,style,nav,footer,header,aside,noscript').forEach(function(n){ n.remove(); });
          return (clone.innerText || '').replace(/\s+/g, ' ').trim().slice(0, 40000);
        })();
    """.trimIndent()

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
                    window.MihwarBridge.onBlobDownloaded(window.location.origin || '', String(reader.result), '$safeMime', '$safeName');
                  }
                };
                reader.readAsDataURL(b);
              }).catch(function(){});
            })();
        """.trimIndent()
    }
}
