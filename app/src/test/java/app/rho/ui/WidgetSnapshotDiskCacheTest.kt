package app.rho.ui

import app.rho.ui.components.widget.buildWidgetSnapshotKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class WidgetSnapshotDiskCacheTest {

    @Test
    fun snapshotKeyIsDeterministicAndBucketsWidth() {
        val code = "<script>render('hi')</script>"
        val k1 = buildWidgetSnapshotKey(code = code, isDark = false, widthDp = 360, templateVersion = "v2")
        val k2 = buildWidgetSnapshotKey(code = code, isDark = false, widthDp = 372, templateVersion = "v2")
        assertEquals(64, k1.length)
        assertEquals(k1, k2)

        val darkKey = buildWidgetSnapshotKey(code = code, isDark = true, widthDp = 360, templateVersion = "v2")
        assertNotEquals(k1, darkKey)

        val tabletKey = buildWidgetSnapshotKey(code = code, isDark = false, widthDp = 640, templateVersion = "v2")
        assertNotEquals(k1, tabletKey)

        val nextVersionKey = buildWidgetSnapshotKey(code = code, isDark = false, widthDp = 360, templateVersion = "v3")
        assertNotEquals(k1, nextVersionKey)
    }
}
