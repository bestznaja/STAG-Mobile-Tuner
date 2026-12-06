package com.stag.mobiletuner

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader

object TorqueAnalyzer {

    data class BinResult(
        val label: String,
        val count: Int,
        val avgTrim: Double,
        val suggestedDeltaByte: Int,
        val msIndices: IntArray
    )

    data class AnalysisReport(
        val totalRows: Int,
        val overallAvgTrim: Double,
        val maxRpm: Double,
        val bins: List<BinResult>
    )

    fun analyzeCsv(input: InputStream): AnalysisReport {
        val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
        val headerLine = reader.readLine() ?: return AnalysisReport(0, 0.0, 0.0, emptyList())
        val headers = headerLine.split(",").map { it.trim() }

        val idxRpm = headers.indexOfFirst { it.contains("Engine RPM", ignoreCase = true) }
        val idxStft = headers.indexOfFirst { it.contains("Short Term", ignoreCase = true) }
        val idxLtft = headers.indexOfFirst { it.contains("Long Term", ignoreCase = true) }
        val idxMap = headers.indexOfFirst { it.contains("Manifold Pressure", ignoreCase = true) }

        if (idxStft < 0) return AnalysisReport(0, 0.0, 0.0, emptyList())

        val b1 = mutableListOf<Double>() // Idle <5 psi
        val b2 = mutableListOf<Double>() // Light 5-7 psi
        val b3 = mutableListOf<Double>() // Cruise 7-9.5 psi
        val b4 = mutableListOf<Double>() // Heavy >9.5 psi
        var totalTrimSum = 0.0
        var totalCount = 0
        var maxRpm = 0.0

        reader.forEachLine { line ->
            val cols = line.split(",")
            if (cols.size <= idxStft) return@forEachLine
            val stft = cols[idxStft].trim().toDoubleOrNull() ?: return@forEachLine
            val ltft = if (idxLtft in cols.indices) cols[idxLtft].trim().toDoubleOrNull() ?: 0.0 else 0.0
            val rpm = if (idxRpm in cols.indices) cols[idxRpm].trim().toDoubleOrNull() ?: 0.0 else 0.0
            val map = if (idxMap in cols.indices) cols[idxMap].trim().toDoubleOrNull() ?: 5.0 else 5.0

            val trim = stft + ltft
            totalTrimSum += trim
            totalCount++
            if (rpm > maxRpm) maxRpm = rpm

            when {
                map < 5.0 -> b1.add(trim)
                map < 7.0 -> b2.add(trim)
                map < 9.5 -> b3.add(trim)
                else -> b4.add(trim)
            }
        }

        fun makeBin(label: String, list: List<Double>, indices: IntArray): BinResult {
            val avg = if (list.isNotEmpty()) list.average() else 0.0
            // 1% fuel trim ~ 1 byte (0.01) around multiplier ~1.00
            val delta = when {
                list.isEmpty() -> 0
                avg > 2.5 -> Math.round(avg).toInt().coerceAtMost(12)
                avg < -2.5 -> Math.round(avg).toInt().coerceAtLeast(-12)
                else -> 0
            }
            return BinResult(label, list.size, avg, delta, indices)
        }

        val bins = listOf(
            makeBin("1. เดินเบา (< 5.0 psi)", b1, intArrayOf(20, 30, 40)),
            makeBin("2. ขับเบาๆ (5.0-7.0 psi)", b2, intArrayOf(50, 60)),
            makeBin("3. ลอยตัว (7.0-9.5 psi)", b3, intArrayOf(80, 100)),
            makeBin("4. เร่งแซง (> 9.5 psi)", b4, intArrayOf(120, 140, 160, 180, 200))
        )

        val overall = if (totalCount > 0) totalTrimSum / totalCount else 0.0
        return AnalysisReport(totalCount, overall, maxRpm, bins)
    }
}
