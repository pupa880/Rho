package app.rho.ui

import app.rho.ui.components.widget.WidgetWebViewPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetWebViewPoolTest {
    @Test
    fun restoredHeightBelongsOnlyToTheLoadedWidgetAndItsCurrentLayout() {
        val pool = WidgetWebViewPool(maxSlots = 1)
        pool.registerCandidate("one")
        pool.registerCandidate("two")
        pool.syncVisibleWidgets(listOf("one"))
        val slot = pool.slots.single()
        slot.snapshotKey = "portrait"
        slot.heightDp = 542
        assertNull(pool.restoredHeightDp("one", "portrait"))
        slot.pageLoadedOnce = true
        pool.syncVisibleWidgets(emptyList())
        assertEquals(542, pool.restoredHeightDp("one", "portrait"))
        assertNull(pool.restoredHeightDp("one", "landscape"))
        pool.syncVisibleWidgets(listOf("two"))
        assertNull(pool.restoredHeightDp("one", "portrait"))
        assertNull(pool.restoredHeightDp("two", "portrait"))
        pool.release()
    }


    @Test
    fun activatesMultipleVisibleWidgetsSimultaneouslyUpToThreeSlots() {
        val pool = WidgetWebViewPool(context = null, maxSlots = 3)
        pool.registerCandidate("w1")
        pool.registerCandidate("w2")
        pool.registerCandidate("w3")

        pool.syncVisibleWidgets(listOf("w1", "w2"))
        assertEquals(setOf("w1", "w2"), pool.activeWidgetKeys)
        assertEquals(2, pool.slots.size)

        // Scrolling down reveals w3 while w2 stays visible: w1 remains warm in its slot.
        pool.syncVisibleWidgets(listOf("w2", "w3"))
        assertEquals(setOf("w2", "w3"), pool.activeWidgetKeys)
        assertEquals(3, pool.slots.size)
        assertEquals(setOf("w1", "w2", "w3"), pool.slots.mapNotNull { it.boundWidgetKey }.toSet())
    }

    @Test
    fun scrollingBackReusesWarmSlotWithoutEvictionOrSlotGrowth() {
        val pool = WidgetWebViewPool(context = null, maxSlots = 3)
        listOf("w1", "w2", "w3").forEach { pool.registerCandidate(it) }

        pool.syncVisibleWidgets(listOf("w1", "w2"))
        val w1SlotId = pool.slots.first { it.boundWidgetKey == "w1" }.id

        // Scroll past w1 to plain-text area (0 visible widgets), then back to w1.
        pool.syncVisibleWidgets(emptyList())
        assertTrue(pool.activeWidgetKeys.isEmpty())
        assertEquals("w1", pool.slots.first { it.id == w1SlotId }.boundWidgetKey)

        pool.syncVisibleWidgets(listOf("w1", "w3"))
        assertEquals(setOf("w1", "w3"), pool.activeWidgetKeys)
        assertEquals(w1SlotId, pool.slots.first { it.boundWidgetKey == "w1" }.id)
        assertEquals(3, pool.slots.size)
    }

    @Test
    fun fourthWidgetEvictsLeastRecentlyUsedOffscreenSlot() {
        val pool = WidgetWebViewPool(context = null, maxSlots = 3)
        listOf("w1", "w2", "w3", "w4").forEach { pool.registerCandidate(it) }

        pool.syncVisibleWidgets(listOf("w1"))
        pool.syncVisibleWidgets(listOf("w2"))
        pool.syncVisibleWidgets(listOf("w3"))
        val w1SlotId = pool.slots.first { it.boundWidgetKey == "w1" }.id

        // w4 arrives: w1 is the least recently used slot and should be reused in-place.
        pool.syncVisibleWidgets(listOf("w4"))
        assertEquals(setOf("w4"), pool.activeWidgetKeys)
        assertEquals(3, pool.slots.size)
        assertEquals("w4", pool.slots.first { it.id == w1SlotId }.boundWidgetKey)
        assertEquals(setOf("w2", "w3", "w4"), pool.slots.mapNotNull { it.boundWidgetKey }.toSet())
    }

    @Test
    fun explicitRequestActivateCapsAtMaxSlotsAndPrioritizesPinnedWidget() {
        val pool = WidgetWebViewPool(context = null, maxSlots = 3)
        listOf("w1", "w2", "w3", "w4").forEach { pool.registerCandidate(it) }

        pool.syncVisibleWidgets(listOf("w1", "w2", "w3", "w4"))
        assertEquals(3, pool.activeWidgetKeys.size)
        assertEquals(setOf("w1", "w2", "w3"), pool.activeWidgetKeys)

        // User taps the 4th visible widget: it takes the LRU slot and stays pinned on next sync.
        pool.requestActivate("w4")
        assertTrue(pool.isWidgetActive("w4"))
        assertEquals(3, pool.activeWidgetKeys.size)

        pool.syncVisibleWidgets(listOf("w1", "w2", "w3", "w4"))
        assertTrue(pool.isWidgetActive("w4"))
        assertEquals(3, pool.activeWidgetKeys.size)
    }

    @Test
    fun oneShotStaticSvgCandidateReleasesActiveSlotAfterSnapshot() {
        val pool = WidgetWebViewPool(context = null, maxSlots = 3)
        pool.registerCandidate("svg_static", keepLive = false)
        pool.registerCandidate("svg_anim", keepLive = true)

        pool.syncVisibleWidgets(listOf("svg_static", "svg_anim"))
        assertEquals(setOf("svg_static", "svg_anim"), pool.activeWidgetKeys)

        pool.releaseOneShotWidget("svg_static")
        assertFalse(pool.isWidgetActive("svg_static"))
        assertFalse(pool.isRegisteredCandidate("svg_static"))
        assertTrue(pool.isWidgetActive("svg_anim"))

        // Calling releaseOneShotWidget on a keepLive widget must be a no-op.
        pool.releaseOneShotWidget("svg_anim")
        assertTrue(pool.isWidgetActive("svg_anim"))
    }
}
