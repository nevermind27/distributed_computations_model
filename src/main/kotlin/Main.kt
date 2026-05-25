// Main.kt
package org.example

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.apache.commons.math3.distribution.NormalDistribution
import kotlinx.datetime.LocalTime
import org.apache.commons.math3.stat.inference.TTest
import kotlin.math.max
import kotlin.math.sqrt

fun main() = runBlocking {
    val fullTemplateDag = createFinancialTemplateDAG()
    println("Template DAG contains ${fullTemplateDag.getAllTasks().size} tasks.")
    println("Tasks: ${fullTemplateDag.getAllTasks().map { it.id to it.type }}")

    val mcGenerator = MCGenerator(
        fullDAG = fullTemplateDag,
        channel = Channel<DAG>(Channel.UNLIMITED),
        intensityDistribution = { _: LocalTime -> 10.0 },
        sizeDistribution = {
            val mean = 3.0
            val std = sqrt(mean)
            NormalDistribution(mean, std).sample().toInt().coerceIn(1, fullTemplateDag.getAllTasks().size)
        },
        breadthFirst = true,
        durationSampler = { base -> max(0.1, NormalDistribution(base, base * 0.2).sample()) },
        inputSizeSampler = { it.coerceAtLeast(1) },
        outputSizeSampler = { it.coerceAtLeast(1) },
        transitionProbabilities = transitionProbabilities,
        useTransitionProbabilities = true
    )

    // Интенсивность генерации (задач/минуту) в зависимости от симуляционного времени (сек)
    val intensityProvider: (Double) -> Double = { simTimeSec ->
        val minute = simTimeSec / 60.0
        when {
            minute < 30 -> 5.0
            minute < 60 -> 20.0
            else -> 10.0
        }
    }

    val objective = createDynamicObjective(
        mcGenerator = mcGenerator,
        intensityProvider = intensityProvider,
        simDurationMinutes = 1000.0,
        nRunsPerEval = 3,
        parallelism = 2
    )

    val optimizer = SimulatedAnnealingOptimizer(
        objective = objective,
        paramSpace = SystemParamSpace(),
        initialTemperature = 80.0,
        finalTemperature = 0.5,
        coolingRate = 0.93,
        maxIterations = 20
    )

    val result = optimizer.optimize()

    println("\n=== Optimization result ===")
    println("Best fetch misses = ${"%.2f".format(result.bestCost)}")
    println("Best params = ${result.bestParams}")

    val validationResult = runDynamicSimulation(
        params = result.bestParams,
        seed = 999,
        mcGenerator = mcGenerator,
        intensityProvider = intensityProvider,
        simDurationMinutes = 60.0
    )
    val validationHitRate = if (validationResult.metrics.prefetchCount == 0) 0.0 else validationResult.metrics.prefetchHits.toDouble() / validationResult.metrics.prefetchCount
    println("Validation run fetch misses = ${"%.2f".format(validationResult.cost)}")
    println("Validation metrics: completed=${validationResult.metrics.completed}/${validationResult.metrics.total}, " +
            "fetchMisses=${validationResult.metrics.fetchMissCount}, " +
            "prefetchCount=${validationResult.metrics.prefetchCount}, " +
            "prefetchHits=${validationResult.metrics.prefetchHits}, " +
            "prefetchHitRate=${"%.2f".format(validationHitRate)}")

    runPairedComparison(
        baseParams = result.bestParams,
        mcGenerator = mcGenerator,
        intensityProvider = intensityProvider,
        simDurationMinutes = 60.0,
        seeds = 0..4
    )

    val visualizer = StatisticsVisualizer()

    val noopParams = SystemParams(
        evictionPolicy = EvictionPolicy.LRU,
        workersCount = 6,
        predictorType = PredictorType.NOOP,
        dispatchStrategy = DispatchStrategy.SMART,
        cacheCapacity = 1367
    )

    val noopResults = runMultipleSimulations(noopParams, 30, mcGenerator, intensityProvider)
    val markovResults = runMultipleSimulations(result.bestParams, 30, mcGenerator, intensityProvider)

    val noopMisses = noopResults.map { it.cost }
    val markovMisses = markovResults.map { it.cost }

    println("\n=== final stats (N=30) ===")
    println("NOOP:   mean=${mean(noopMisses).format(2)}, sd=${std(noopMisses).format(2)}")
    println("MARKOV: mean=${mean(markovMisses).format(2)}, sd=${std(markovMisses).format(2)}")

    val (ciLowNoop, ciHighNoop) = confidenceInterval(noopMisses)
    val (ciLowMarkov, ciHighMarkov) = confidenceInterval(markovMisses)
    println("NOOP 95% CI:   [${ciLowNoop.format(2)}, ${ciHighNoop.format(2)}]")
    println("MARKOV 95% CI: [${ciLowMarkov.format(2)}, ${ciHighMarkov.format(2)}]")

    // Парный t-тест
    val pValue = pairedTTest(noopMisses, markovMisses)
    println("Paired t-test p-value = ${"%.4f".format(pValue)}")
    if (pValue < 0.05) println("Difference is meaningful (p less then 0.05)") else println("Difference is not meaningful (p more then 0.05)")

    visualizer.plotBoxplotComparison(noopMisses, markovMisses)
    visualizer.plotConfidenceIntervals(
        means = mapOf("NOOP" to mean(noopMisses), "MARKOV" to mean(markovMisses)),
        ciLower = mapOf("NOOP" to ciLowNoop, "MARKOV" to ciLowMarkov),
        ciUpper = mapOf("NOOP" to ciHighNoop, "MARKOV" to ciHighMarkov)
    )

    saveToCsv(noopMisses, markovMisses, "experiment_results.csv")
}


fun pairedTTest(noop: List<Double>, markov: List<Double>): Double {
    val tTest = TTest()
    return tTest.pairedTTest(noop.toDoubleArray(), markov.toDoubleArray())
}
