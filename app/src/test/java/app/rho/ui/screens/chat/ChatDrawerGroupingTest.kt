package app.rho.ui.screens.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ChatDrawerGroupingTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val today = LocalDate.of(2026, 12, 28)

    private fun millisOn(date: LocalDate, hour: Int = 12): Long =
        date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun bucketForConversation_classifiesCalendarDays() {
        assertEquals(ConversationTimeBucket.TODAY, bucketForConversation(millisOn(today), today, zone))
        assertEquals(ConversationTimeBucket.YESTERDAY, bucketForConversation(millisOn(today.minusDays(1)), today, zone))
        assertEquals(ConversationTimeBucket.LAST_7_DAYS, bucketForConversation(millisOn(today.minusDays(2)), today, zone))
        assertEquals(ConversationTimeBucket.LAST_7_DAYS, bucketForConversation(millisOn(today.minusDays(6)), today, zone))
        assertEquals(ConversationTimeBucket.LAST_30_DAYS, bucketForConversation(millisOn(today.minusDays(7)), today, zone))
        assertEquals(ConversationTimeBucket.LAST_30_DAYS, bucketForConversation(millisOn(today.minusDays(29)), today, zone))
        assertEquals(ConversationTimeBucket.OLDER, bucketForConversation(millisOn(today.minusDays(30)), today, zone))
    }

    @Test
    fun buildDrawerEntries_groupsWithoutSearchAndFlattensWithSearch() {
        val convs = listOf(
            DrawerConversationItem("1", "Kotlin 协程", false, millisOn(today, 18)),
            DrawerConversationItem("2", "Android 动画", false, millisOn(today, 9)),
            DrawerConversationItem("3", "kotlin Flow 调试", false, millisOn(today.minusDays(1))),
            DrawerConversationItem("4", "旧项目笔记", false, millisOn(today.minusDays(40))),
        )

        val grouped = buildDrawerEntries(convs, "", today, zone)
        assertEquals(
            listOf(
                "header_TODAY",
                "1",
                "2",
                "header_YESTERDAY",
                "3",
                "header_OLDER",
                "4",
            ),
            grouped.map { it.key },
        )

        val searched = buildDrawerEntries(convs, "  KOTLIN ", today, zone)
        assertEquals(listOf("1", "3"), searched.map { it.key })
        assertTrue(searched.all { it is ChatDrawerListEntry.Item })
    }

    @Test
    fun resolveScrollTargetIndex_keepsHeaderVisibleWhenAppropriate() {
        val convs = listOf(
            DrawerConversationItem("1", "A", false, millisOn(today)),
            DrawerConversationItem("2", "B", false, millisOn(today)),
            DrawerConversationItem("3", "C", false, millisOn(today.minusDays(1))),
            DrawerConversationItem("4", "D", false, millisOn(today.minusDays(1))),
        )
        val entries = buildDrawerEntries(convs, "", today, zone)
        // [0: TODAY, 1: "1", 2: "2", 3: YESTERDAY, 4: "3", 5: "4"]
        assertEquals(0, resolveScrollTargetIndex(entries, null))
        assertEquals(0, resolveScrollTargetIndex(entries, "missing"))
        assertEquals(0, resolveScrollTargetIndex(entries, "1"))
        assertEquals(2, resolveScrollTargetIndex(entries, "2"))
        assertEquals(3, resolveScrollTargetIndex(entries, "3"))
        assertEquals(5, resolveScrollTargetIndex(entries, "4"))
    }

    @Test
    fun findMatchRanges_findsAllCaseInsensitiveOccurrences() {
        assertTrue(findMatchRanges("Hello World", "").isEmpty())
        assertTrue(findMatchRanges("Hello World", "xyz").isEmpty())
        assertEquals(
            listOf(0..2, 7..9),
            findMatchRanges("FooBar foo baz", "FOO"),
        )
        assertEquals(
            listOf(0..1, 2..3),
            findMatchRanges("aaaa", "aa"),
        )
    }
}
