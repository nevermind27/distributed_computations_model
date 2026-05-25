package org.example

import kotlin.math.sqrt

/**
 * Запустить несколько прогонов с разными seed'ами и собрать результаты.
 */
fun runMultipleSimulations(
    params: SystemParams,
    nRuns: Int,
    mcGenerator: MCGenerator,
    intensityProvider: (Double) -> Double,
    simDurationMinutes: Double = 60.0
): List<SimulationResult> {
    val results = mutableListOf<SimulationResult>()
    for (seed in 0 until nRuns) {
        val r = runDynamicSimulation(params, seed, mcGenerator, intensityProvider, simDurationMinutes)
        results.add(r)
    }
    return results
}

/**
 * 95% confidence interval (normal approximation)
 */
fun confidenceInterval(data: List<Double>, z: Double = 1.96): Pair<Double, Double> {
    if (data.isEmpty()) return Pair(0.0, 0.0)
    val mean = data.average()
    val sd = sqrt(data.map { (it - mean) * (it - mean) }.average())
    val se = sd / kotlin.math.sqrt(data.size.toDouble())
    return Pair(mean - z * se, mean + z * se)
}

fun saveToCsv(noop: List<Double>, markov: List<Double>, filename: String) {
    java.io.File(filename).printWriter().use { writer ->
        writer.println("seed,NOOP,MARKOV")
        val n = maxOf(noop.size, markov.size)
        for (i in 0 until n) {
            val a = if (i < noop.size) noop[i] else Double.NaN
            val b = if (i < markov.size) markov[i] else Double.NaN
            writer.println("$i,$a,$b")
        }
    }
}

fun mean(data: List<Double>): Double = if (data.isEmpty()) 0.0 else data.average()

fun std(data: List<Double>): Double {
    if (data.size <= 1) return 0.0
    val m = mean(data)
    return kotlin.math.sqrt(data.map { (it - m) * (it - m) }.sum() / (data.size - 1))
}

fun Double.format(digits: Int) = "%.$digits" + "f".format(this)
