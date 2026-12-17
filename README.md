# مِحْوَر — MIHWAR Android Browser

متصفح أندرويد أصلي مبني باستخدام Kotlin وAndroid WebView، مع واجهة محلية مضمّنة وأدوات للتصفح والخصوصية والوسائط.

## المتطلبات

- JDK 17
- Android SDK Platform 35 وBuild Tools 35.0.0
- Gradle 8.7 (يُدار عبر GitHub Actions في إعداد المستودع الحالي)

## بناء نسخة Debug

من بيئة مثبت عليها Android SDK وGradle 8.7:

```bash
gradle --no-daemon assembleDebug
```

ملف APK الناتج:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## البناء عبر GitHub Actions

1. ارفع محتويات المستودع إلى GitHub.
2. افتح تبويب **Actions**.
3. شغّل **Build Mihwar Android APK** أو ادفع commit إلى `main` أو `master`.
4. بعد نجاح المهمة، افتح تفاصيل التشغيل وحمّل artifact باسم `Mihwar-Debug-APK`.

يُبنى حالياً APK من نوع Debug للاختبار. هذا ليس إصداراً موقعاً للنشر في Google Play.

## البنية

```text
.
├── .github/workflows/       # CI build workflow
├── app/
│   ├── src/main/
│   │   ├── assets/          # واجهة Mihwar HTML المحلية
│   │   ├── java/com/mihwar/browser/
│   │   │   ├── MainActivity.kt
│   │   │   ├── AdBlockEngine.kt
│   │   │   └── VideoAssistantJs.kt
│   │   ├── res/              # layouts, drawables, values
│   │   └── AndroidManifest.xml
│   ├── build.gradle.kts
│   └── proguard-rules.pro
├── build.gradle.kts
├── settings.gradle.kts
└── gradle.properties
```

## الأمان والخصوصية

- تُحمّل واجهة التطبيق المحلية عبر `WebViewAssetLoader` بدلاً من `file://`.
- وصول WebView إلى الملفات المحلية معطّل في واجهتي الصفحة الرئيسية والتصفح.
- المحتوى المختلط HTTP داخل صفحات HTTPS محظور.
- روابط التنزيل تُقيّد إلى HTTP وHTTPS وتُنظّف أسماء الملفات.
- لا تُضمّن مفاتيح أو أسرار أو بيانات توقيع في المستودع.

المتصفح يسمح بفتح مواقع HTTP كجزء من وظيفة التصفح؛ لذلك ينبغي اعتبار تصفح المواقع غير المشفرة أقل أماناً.

## الميزات الموجودة في المصدر

- واجهة رئيسية محلية تفاعلية.
- WebView للتصفح المباشر.
- تنقل خلف/أمام والعودة للرئيسية.
- حاجب نطاقات وإخفاء عناصر إعلانية عبر CSS/JavaScript.
- تنزيلات عبر Android DownloadManager.
- اكتشاف بعض روابط الوسائط الظاهرة في الطلبات وعناصر الصفحة.
- أدوات فيديو أساسية وPicture-in-Picture.
- وضع سطح المكتب وتغيير تكبير النص.

وجود الميزة في المصدر لا يعني أنها اجتازت اختباراً على كل موقع أو جهاز. حجب الإعلانات واكتشاف الوسائط يعتمدان على بنية المواقع وقد لا يعملان مع كل خدمة أو بث محمي.

## حالة التحقق

راجع `docs/PROJECT_AUDIT.md` لمعرفة ما تم تعديله وما بقي بحاجة إلى بناء أو اختبار على جهاز Android فعلي.
