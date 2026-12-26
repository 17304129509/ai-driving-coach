package com.yujian.drive.ui

import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.TripSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceLabelsTest {

    @Test
    fun sourceLabels_coverAllLegacySources() {
        assertEquals("真实采集", TripSource.REAL.sourceLabel())
        assertEquals("模拟驾驶", TripSource.PREVIEW.sourceLabel())
        assertEquals("模拟数据", TripSource.DEMO.sourceLabel())
        assertEquals("导入回放", TripSource.IMPORTED.sourceLabel())
        assertEquals("导入回放", TripSource.PUBLIC_REPLAY.sourceLabel())
        assertEquals("导入回放 · 公开回放", TripSource.PUBLIC_REPLAY.sourceDetailLabel())
        assertEquals("预览，不计入统计", TripSource.PREVIEW.nonCountingNote)
        assertEquals(null, TripSource.REAL.nonCountingNote)
    }

    @Test
    fun onlyRealCountsAsReal() {
        TripSource.entries.forEach { source ->
            assertEquals(source == TripSource.REAL, source.countsAsReal())
        }
        assertTrue(TripSource.PREVIEW.isSimulation())
        assertTrue(TripSource.DEMO.isSimulation())
        assertTrue(TripSource.PUBLIC_REPLAY.isImport())
        assertTrue(TripSource.IMPORTED.isImport())
        assertFalse(TripSource.REAL.isSimulation())
    }

    @Test
    fun eventTypesAreAvailableForFiltering() {
        assertTrue(EventType.entries.isNotEmpty())
    }
}
