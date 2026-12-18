package com.mihwar.browser

object VideoAssistantJs {
    val injectScript = """
        (function(){
          if(window.__mihwarVideoPro) return;
          window.__mihwarVideoPro = true;
          try {
            Object.defineProperty(document, 'hidden', { get: function(){ return false; }, configurable: true });
            Object.defineProperty(document, 'visibilityState', { get: function(){ return 'visible'; }, configurable: true });
          } catch(e){}

          // Double-tap left/right on HTML5 video for -10s / +10s seek (Samsung Video Assistant style)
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
          setInterval(scanMedia, 3500);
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

    val extractPageTextJs = """
        (function(){
          var main = document.querySelector('article, main, [role="main"]') || document.body;
          var clone = main.cloneNode(true);
          clone.querySelectorAll('script,style,nav,footer,header,aside,noscript').forEach(function(n){ n.remove(); });
          return (clone.innerText || '').replace(/\s+/g, ' ').trim().slice(0, 3200);
        })();
    """.trimIndent()
}
