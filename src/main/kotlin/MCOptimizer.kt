package org.example

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.example.*
import org.kalasim.createSimulation
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

enum class EvictionPolicy { LRU, LFU, FIFO }
enum class PredictorType { NOOP, MARKOV }  // ADVANCED удалён
enum class DispatchStrategy { STUPID, SMART }

data class SystemParams(
    val evictionPolicy: EvictionPolicy,
    val workersCount: Int,
    val predictorType: PredictorType,
    val dispatchStrategy: DispatchStrategy,
    val cacheCapacity: Int,
    val confidenceThreshold: Double? = null,
    val decayHalfLife: Double? = null
)

interface ParamSpace {
    fun random(): SystemParams
    fun neighbor(current: SystemParams, temperature: Double): SystemParams
}

class SystemParamSpace(
    private val workersRange: IntRange = 2..32,
    private val cacheCapacityRange: IntRange = 1000..2000,
    private val thresholdRange: ClosedFloatingPointRange<Double> = 0.1..0.7,
    private val halfLifeRange: ClosedFloatingPointRange<Double> = 5.0..60.0
) : ParamSpace {

    private fun randomFromRange(range: IntRange): Int = Random.nextInt(range.first, range.last + 1)
    private fun randomFromRange(range: ClosedFloatingPointRange<Double>): Double =
        Random.nextDouble(range.start, range.endInclusive)

    override fun random(): SystemParams {
        val predictorType = PredictorType.values().random()
        return SystemParams(
            evictionPolicy = EvictionPolicy.values().random(),
            workersCount = randomFromRange(workersRange),
            predictorType = predictorType,
            dispatchStrategy = DispatchStrategy.values().random(),
            cacheCapacity = randomFromRange(cacheCapacityRange),
            confidenceThreshold = null,
            decayHalfLife = null
        )
    }

    override fun neighbor(current: SystemParams, temperature: Double): SystemParams {
        val stepFactor = (temperature / 100.0).coerceIn(0.1, 1.0)

        return when (Random.nextInt(5)) {  // только 5 вариантов (без ADVANCED)
            0 -> current.copy(evictionPolicy = randomNeighbor(current.evictionPolicy))
            1 -> current.copy(workersCount = (current.workersCount + randomIntStep(3, stepFactor))
                .coerceIn(workersRange))
            2 -> current.copy(predictorType = randomNeighbor(current.predictorType))
            3 -> current.copy(dispatchStrategy = randomNeighbor(current.dispatchStrategy))
            else -> current.copy(cacheCapacity = (current.cacheCapacity + randomIntStep(300, stepFactor))
                .coerceIn(cacheCapacityRange))
        }
    }

    private fun randomStep(maxDelta: Double, factor: Double): Double =
        (Random.nextDouble() - 0.5) * 2 * maxDelta * factor
    private fun randomIntStep(maxDelta: Int, factor: Double): Int =
        max(1, (randomStep(maxDelta.toDouble(), factor)).roundToInt())
    private fun <T : Enum<T>> randomNeighbor(current: T): T =
        current::class.java.enumConstants.filter { it != current }.randomOrNull() ?: current
}

typealias Objective = (SystemParams) -> Double

fun createDynamicObjective(
    mcGenerator: MCGenerator,
    intensityProvider: (Double) -> Double,
    simDurationMinutes: Double = 60.0,
    nRunsPerEval: Int = 5,
    parallelism: Int = max(1, Runtime.getRuntime().availableProcessors() / 2)
): Objective = { params ->
    println("Evaluating params: $params")
    val results = runBlocking {
        coroutineScope {
            (0 until nRunsPerEval).map { seed ->
                async(Dispatchers.Default) {
                    runDynamicSimulation(
                        params = params,
                        seed = seed,
                        mcGenerator = mcGenerator,
                        intensityProvider = intensityProvider,
                        simDurationMinutes = simDurationMinutes
                    )
                }
            }.awaitAll()
        }
    }

    results.forEach { result ->
        val hitRate = if (result.metrics.prefetchCount == 0) 0.0
        else result.metrics.prefetchHits.toDouble() / result.metrics.prefetchCount
        println(
            "  seed=${result.seed} cost=${"%.2f".format(result.cost)} " +
                    "completed=${result.metrics.completed}/${result.metrics.total} " +
                    "fetchMisses=${result.metrics.fetchMissCount} " +
                    "prefetchCount=${result.metrics.prefetchCount} " +
                    "prefetchHits=${result.metrics.prefetchHits} " +
                    "prefetchHitRate=${"%.2f".format(hitRate)}"
        )
    }

    val avgCost = results.map { it.cost }.average()
    val avgPrefetchCount = results.map { it.metrics.prefetchCount }.average()
    val avgPrefetchHits = results.map { it.metrics.prefetchHits }.average()
    val avgHitRate = if (avgPrefetchCount == 0.0) 0.0 else avgPrefetchHits / avgPrefetchCount
    val avgCompleted = results.map { it.metrics.completed }.average()
    val avgTotal = results.map { it.metrics.total }.average()

    println(
        "  avg cost=${"%.2f".format(avgCost)} " +
                "avgCompleted=${"%.1f".format(avgCompleted)}/${"%.1f".format(avgTotal)} " +
                "avgFetchMisses=${"%.2f".format(avgCost)} " +
                "avgPrefetchCount=${"%.2f".format(avgPrefetchCount)} " +
                "avgPrefetchHits=${"%.2f".format(avgPrefetchHits)} " +
                "avgPrefetchHitRate=${"%.2f".format(avgHitRate)}"
    )

    avgCost
}

data class SimulationResult(
    val metrics: PredictorMetrics,
    val cost: Double,
    val seed: Int
)

fun runDynamicSimulation(
    params: SystemParams,
    seed: Int,
    mcGenerator: MCGenerator,
    intensityProvider: (Double) -> Double,
    simDurationMinutes: Double
): SimulationResult {
    val predictor: PrefetchPredictor = when (params.predictorType) {
        PredictorType.NOOP -> NoopPrefetchPredictor()
        PredictorType.MARKOV -> MarkovPrefetchPredictor()
    }

    lateinit var metrics: PredictorMetrics
    createSimulation(randomSeed = seed) {
        val store = Store(capacity = params.cacheCapacity, evictionPolicy = params.evictionPolicy)
        val dispatcher = when (params.dispatchStrategy) {
            DispatchStrategy.STUPID -> StupidDispatcher(store)
            DispatchStrategy.SMART -> SmartDispatcher(store, predictor = predictor)
        }
        List(params.workersCount) { Worker(it, dispatcher, predictor) }

        val generator = DagGeneratorComponent(mcGenerator, dispatcher, intensityProvider)
        //generator.start()

        run(simDurationMinutes.minutes)
        metrics = dispatcher.getMetrics()
    }
    return SimulationResult(metrics = metrics, cost = metrics.fetchMissCount.toDouble(), seed = seed)
}

class SimulatedAnnealingOptimizer(
    private val objective: Objective,
    private val paramSpace: ParamSpace,
    private val initialTemperature: Double = 80.0,
    private val finalTemperature: Double = 0.5,
    private val coolingRate: Double = 0.93,
    private val maxIterations: Int = 80
) {

    data class OptimizationResult(
        val bestParams: SystemParams,
        val bestCost: Double
    )

    fun optimize(): OptimizationResult {
        var currentParams = paramSpace.random()
        var currentCost = objective(currentParams)
        var bestParams = currentParams
        var bestCost = currentCost
        var temperature = initialTemperature

        println("Starting simulated annealing: initialCost=${"%.2f".format(currentCost)}")

        var iteration = 0
        while (temperature > finalTemperature && iteration < maxIterations) {
            val candidate = paramSpace.neighbor(currentParams, temperature)
            val candidateCost = objective(candidate)
            val delta = candidateCost - currentCost
            if (delta <= 0.0 || Random.nextDouble() < exp(-delta / temperature)) {
                currentParams = candidate
                currentCost = candidateCost
            }
            if (currentCost < bestCost) {
                bestParams = currentParams
                bestCost = currentCost
            }
            if (iteration % 5 == 0 || currentCost == bestCost) {
                println(
                    "iter=$iteration temp=${"%.2f".format(temperature)} " +
                            "current=${"%.2f".format(currentCost)} best=${"%.2f".format(bestCost)} " +
                            "params=$currentParams"
                )
            }
            temperature *= coolingRate
            iteration++
        }
        return OptimizationResult(bestParams, bestCost)
    }
}