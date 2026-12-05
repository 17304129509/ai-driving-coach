package com.yujian.core.domain

/**
 * Version marker for the pure-Kotlin analysis core.
 *
 * The core has no Android dependencies on purpose: every detector, scene model and
 * decision rule can be replayed and verified on the JVM with synthetic drives.
 */
object AnalysisCore {
    const val VERSION: String = "1.0.0"
}
