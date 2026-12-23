package com.mihwar.browser

enum class LibraryItemType(val labelAr: String, val badgeHex: String) {
    BOOKMARK("إشارة", "#E6C896"),
    HISTORY("سجل", "#5C9CFF"),
    NOTE("ملاحظة", "#34D399"),
    OFFLINE_PAGE("محفوظة", "#C9A96E")
}

enum class LibraryFilterTab(val labelAr: String) {
    ALL("الكل"),
    BOOKMARKS("الإشارات"),
    HISTORY("السجل"),
    NOTES("الملاحظات"),
    SAVED_PAGES("محفوظة")
}

enum class LibraryTimeFilter(val labelAr: String, val windowMs: Long?) {
    ALL("كل الأوقات", null),
    TODAY("اليوم", 24L * 60L * 60L * 1000L),
    LAST_7_DAYS("آخر 7 أيام", 7L * 24L * 60L * 60L * 1000L),
    LAST_30_DAYS("آخر 30 يوماً", 30L * 24L * 60L * 60L * 1000L)
}

data class LibraryItem(
    val id: String,
    val type: LibraryItemType,
    val title: String,
    val subtitle: String,
    val url: String,
    val timestamp: Long,
    val noteId: Long? = null
)

data class LibraryEmptyState(
    val title: String,
    val subtitle: String
)

/**
 * Pure-Kotlin unified Library engine for "مكتبة مِحْوَر".
 * Merges Bookmarks, History, and Notes with instant search, type & time filters,
 * and polished empty states (including future offline Saved Pages placeholder).
 */
object MihwarLibraryEngine {

    fun mergeAll(
        bookmarks: List<BookmarkItem>,
        history: List<HistoryItem>,
        notes: List<MemoryNoteItem>,
        offlinePages: List<OfflinePageRecord> = emptyList()
    ): List<LibraryItem> {
        val out = ArrayList<LibraryItem>(bookmarks.size + history.size + notes.size)
        for (b in bookmarks) {
            out.add(
                LibraryItem(
                    id = "bm:${b.url}",
                    type = LibraryItemType.BOOKMARK,
                    title = b.title.ifBlank { b.url },
                    subtitle = UrlResolver.extractHost(b.url).ifBlank { b.url },
                    url = b.url,
                    timestamp = b.createdAt
                )
            )
        }
        for (h in history) {
            out.add(
                LibraryItem(
                    id = "hist:${h.url}:${h.visitedAt}",
                    type = LibraryItemType.HISTORY,
                    title = h.title.ifBlank { h.url },
                    subtitle = UrlResolver.extractHost(h.url).ifBlank { h.url },
                    url = h.url,
                    timestamp = h.visitedAt
                )
            )
        }
        for (n in notes) {
            val host = if (n.url.isNotBlank()) UrlResolver.extractHost(n.url).ifBlank { n.url } else "ملاحظة شخصية"
            out.add(
                LibraryItem(
                    id = "note:${n.id}",
                    type = LibraryItemType.NOTE,
                    title = n.text,
                    subtitle = host,
                    url = n.url,
                    timestamp = n.createdAt,
                    noteId = n.id
                )
            )
        }
        for (op in offlinePages) {
            val kb = (op.sizeBytes / 1024L).coerceAtLeast(1L)
            out.add(
                LibraryItem(
                    id = "offline:${op.id}",
                    type = LibraryItemType.OFFLINE_PAGE,
                    title = op.title,
                    subtitle = "${UrlResolver.extractHost(op.url)} · ${kb} KB (بدون إنترنت)",
                    url = "file://${op.filePath}",
                    timestamp = op.savedAt,
                    noteId = op.id
                )
            )
        }
        return out.sortedByDescending { it.timestamp }
    }

    fun filterItems(
        items: List<LibraryItem>,
        tab: LibraryFilterTab,
        timeFilter: LibraryTimeFilter,
        query: String,
        nowMs: Long = System.currentTimeMillis()
    ): List<LibraryItem> {
        val q = query.trim().lowercase()
        val cutoff = timeFilter.windowMs?.let { nowMs - it }

        return items.filter { item ->
            val typeOk = when (tab) {
                LibraryFilterTab.ALL -> true
                LibraryFilterTab.BOOKMARKS -> item.type == LibraryItemType.BOOKMARK
                LibraryFilterTab.HISTORY -> item.type == LibraryItemType.HISTORY
                LibraryFilterTab.NOTES -> item.type == LibraryItemType.NOTE
                LibraryFilterTab.SAVED_PAGES -> item.type == LibraryItemType.OFFLINE_PAGE
            }
            if (!typeOk) return@filter false
            if (cutoff != null && item.timestamp < cutoff) return@filter false
            if (q.isEmpty()) return@filter true
            item.title.lowercase().contains(q) ||
                item.subtitle.lowercase().contains(q) ||
                item.url.lowercase().contains(q) ||
                item.type.labelAr.lowercase().contains(q)
        }
    }

    fun countByTab(items: List<LibraryItem>): Map<LibraryFilterTab, Int> = mapOf(
        LibraryFilterTab.ALL to items.size,
        LibraryFilterTab.BOOKMARKS to items.count { it.type == LibraryItemType.BOOKMARK },
        LibraryFilterTab.HISTORY to items.count { it.type == LibraryItemType.HISTORY },
        LibraryFilterTab.NOTES to items.count { it.type == LibraryItemType.NOTE },
        LibraryFilterTab.SAVED_PAGES to items.count { it.type == LibraryItemType.OFFLINE_PAGE }
    )

    fun emptyStateFor(tab: LibraryFilterTab, timeFilter: LibraryTimeFilter, query: String): LibraryEmptyState {
        if (tab == LibraryFilterTab.SAVED_PAGES) {
            return LibraryEmptyState(
                title = "الصفحات المحفوظة للقراءة لاحقاً",
                subtitle = "قسم جاهز لميزة حفظ المقالات والصفحات دون إنترنت مستقبلاً — كل بياناتك محلية بالكامل على جهازك."
            )
        }
        if (query.isNotBlank()) {
            return LibraryEmptyState(
                title = "لا توجد نتائج مطابقة لـ \"${query.trim().take(28)}\"",
                subtitle = "جرّب كلمات أقصر أو بدّل فلتر النوع أو المدة الزمنية."
            )
        }
        if (timeFilter != LibraryTimeFilter.ALL) {
            return LibraryEmptyState(
                title = "لا توجد عناصر خلال «${timeFilter.labelAr}»",
                subtitle = "اختر «كل الأوقات» لعرض جميع العناصر المحفوظة في مكتبة مِحْوَر."
            )
        }
        return when (tab) {
            LibraryFilterTab.ALL -> LibraryEmptyState(
                title = "مكتبة مِحْوَر فارغة حالياً",
                subtitle = "ستظهر هنا إشاراتك المرجعية وسجل التصفح وملاحظاتك الشخصية في مكان واحد."
            )
            LibraryFilterTab.BOOKMARKS -> LibraryEmptyState(
                title = "لا توجد إشارات مرجعية بعد",
                subtitle = "احفظ مواقعك المفضلة للوصول السريع من هنا في أي وقت."
            )
            LibraryFilterTab.HISTORY -> LibraryEmptyState(
                title = "سجل التصفح نظيف",
                subtitle = "تُحفظ زيارات التبويبات العادية محلياً هنا (التبويبات السرية لا تُسجل أبداً)."
            )
            LibraryFilterTab.NOTES -> LibraryEmptyState(
                title = "لا توجد ملاحظات محفوظة",
                subtitle = "أضف ملاحظة سريعة أو احفظ نقاطاً من أي صفحة لتعود إليها لاحقاً."
            )
            LibraryFilterTab.SAVED_PAGES -> LibraryEmptyState(
                title = "الصفحات المحفوظة للقراءة لاحقاً",
                subtitle = "قريباً ستتمكن من حفظ الصفحات محلياً للقراءة دون اتصال."
            )
        }
    }

    fun buildShareText(item: LibraryItem): String = when {
        item.url.isNotBlank() && item.title.isNotBlank() && item.title != item.url ->
            "${item.title}\n${item.url}"
        item.url.isNotBlank() -> item.url
        else -> item.title
    }
}
