# Mihwar Browser — Manual QA Matrix for «مساعد مِحْوَر» (TTS, Media & PiP)

1. **Default Autoplay Gesture Guard**: Open a video news page without tapping play → video must NOT autoplay (`mediaPlaybackRequiresUserGesture = true`).
2. **Opt-in Autoplay & Background Play**: Enable «التشغيل بالخلفية» inside «مساعد مِحْوَر → الفيديو», press Home → `MihwarMediaService` notification appears with «إيقاف مؤقت» and «إيقاف» controls; audio continues smoothly.
3. **Picture-in-Picture (PiP)**: Start a video, tap «صورة داخل صورة (PiP)» → bottom chrome hides cleanly, video enters 16:9 PiP window, returning restores chrome.
4. **TTS Pause / Resume / Tab-Close Cleanup**: Start reading a long Arabic article → tap «إيقاف مؤقت» → progress bar holds position → tap «استئناف» → resumes from paused chunk → close tab while speaking → audio stops immediately with zero leak.
5. **JS Bridge Origin Security**: Video media sniffing via `MihwarBridge.onMediaFound` rejects mismatched origins and logs sanitized event only.
