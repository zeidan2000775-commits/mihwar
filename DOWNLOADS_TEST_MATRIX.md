# Mihwar Browser — Manual QA Matrix for Downloads Center (API 26–35)

| Android Version | API | Storage Path | Key Test Cases | Expected Result |
|---|---|---|---|---|
| Android 8.0 / 8.1 | 26–27 | Legacy `Environment.DIRECTORY_DOWNLOADS` | Normal HTTPS PDF, Blob image download, duplicate filename | Saves without crash; duplicate becomes `name (1).ext`; opens via Downloads Center |
| Android 9 | 28 | Legacy `Environment.DIRECTORY_DOWNLOADS` | Cancel running download, Retry failed download, Delete from history | Status transitions `جارٍ` → `ملغي` → `إعادة المحاولة` cleanly |
| Android 10 | 29 | Scoped Storage (`MediaStore.Downloads`) | Blob PDF/Image download with zero storage permissions | File persists in Downloads via `content://` URI; opens directly |
| Android 13 | 33 | Scoped Storage + `POST_NOTIFICATIONS` | DownloadManager completion notification + calm Snackbar | Notification & calm in-app Snackbar with "فتح" action |
| Android 14 / 15 | 34–35 | Scoped Storage + `RECEIVER_EXPORTED` | `.apk` download open warning/block + Secret Mode download | Warning dialog (or strict block) on `.apk`; Secret Mode download never appears in normal history |
