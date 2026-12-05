package com.yujian.core.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class AnalysisCoreTest {
    @Test
    fun version_isStable() {
        assertEquals("1.0.0", AnalysisCore.VERSION)
    }
}
