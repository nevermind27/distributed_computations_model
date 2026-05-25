package org.example

import kotlin.math.sqrt

/**
 * утилита для сравнения NOOP vs MARKOV
 */
fun runPairedComparison(
    baseParams: SystemParams,
    mcGenerator: MCGenerator,
    intensityProvider: (Double) -> Double,
    simDurationMinutes: Double = 60.0,
    seeds: IntRange = 0..4
) {
    val variants = listOf(PredictorType.NOOP, PredictorType.MARKOV)
    val results = variants.associateWith { mutableListOf<SimulationResult>() }

    println("Running paired comparison: variants=${variants.map { it.name }} seeds=${seeds.first}-${seeds.last}")
    println("Base params: $baseParams")

    for (seed in seeds) {
        for (v in variants) {
            val params = baseParams.copy(predictorType = v)
            val r = runDynamicSimulation(params, seed, mcGenerator, intensityProvider, simDurationMinutes)
            results[v]!!.add(r)
            println("  seed=$seed variant=${v.name} params=$params fetchMisses=${r.metrics.fetchMissCount} prefetch=${r.metrics.prefetchCount} hits=${r.metrics.prefetchHits}")
        }
    }

    data class Agg(val avgMiss: Double, val sdMiss: Double, val avgPrefetch: Double, val avgPrefetchHits: Double)

    fun summarize(list: List<SimulationResult>): Agg {
        val misses = list.map { it.metrics.fetchMissCount.toDouble() }
        val pref = list.map { it.metrics.prefetchCount.toDouble() }
        val hits = list.map { it.metrics.prefetchHits.toDouble() }
        val avgMiss = misses.average()
        val sdMiss = sqrt(misses.map { (it - avgMiss) * (it - avgMiss) }.average())
        return Agg(avgMiss, sdMiss, pref.average(), hits.average())
    }

    val agg = results.mapValues { summarize(it.value) }

    println("\nSummary:")
    println("variant,avgFetchMiss,sdFetchMiss,avgPrefetch,avgPrefetchHits")
    for ((v, a) in agg) {
        println("${v.name},${"%.2f".format(a.avgMiss)},${"%.2f".format(a.sdMiss)},${"%.2f".format(a.avgPrefetch)},${"%.2f".format(a.avgPrefetchHits)}")
    }

    val noopAvg = agg[PredictorType.NOOP]!!.avgMiss
    for (v in variants.filter { it != PredictorType.NOOP }) {
        val red = if (noopAvg == 0.0) 0.0 else (noopAvg - agg[v]!!.avgMiss) / noopAvg * 100.0
        println("Reduction vs NOOP -> ${v.name}: ${"%.2f".format(red)}%")
    }

    val csv = StringBuilder("variant,seed,fetchMiss,prefetchCount,prefetchHits\n")
    for (v in variants) {
        results[v]!!.forEachIndexed { idx, r ->
            csv.append("${v.name},$idx,${r.metrics.fetchMissCount},${r.metrics.prefetchCount},${r.metrics.prefetchHits}\n")
        }
    }
    try {
        java.io.File("experiment_results.csv").writeText(csv.toString())
        println("Saved: experiment_results.csv")
    } catch (e: Exception) {
        println("Failed to save CSV: ${e.message}")
    }
}
