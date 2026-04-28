package org.example
import java.time.LocalTime
import org.apache.commons.math3.distribution.NormalDistribution
import kotlin.math.roundToInt
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

class Generator(
    val intensityDistribution: (timeOfDay: LocalTime) -> Double= { 10.0 },  // количество задач в разные часы дня
    val complexityDistribution:() -> Double =  NormalDistribution(10.0, 2.0).let { dist ->
        { dist.sample() }
    },
    val dagLimitsDistribution: () -> Double =  NormalDistribution(100.0, 20.0).let { dist ->
        {dist.sample()}},

    val inputSizeDistribution: () -> Double =  NormalDistribution(10.0, 2.0).let { dist ->
        {dist.sample()}},
    val outputSizeDistribution: () -> Double =  NormalDistribution(10.0, 2.0).let { dist ->
        {dist.sample()}}
) {

    data class Workload(
        val tasks: List<Task>,
        val edges: List<Pair<Int, Int>> // (from -> to) == task depends on to
    )



    fun generateDAG(
        totalVertices: Int,
        outDegreeRange: IntRange,
        window: Int = 100
    ): List<Pair<Int, Int>> {
        val edges = mutableListOf<Pair<Int, Int>>()
        val dist = NormalDistribution(6.0, 2.0)

        for (t in 1 until totalVertices) {
            val raw = dist.sample().roundToInt()
            val m = raw.coerceIn(outDegreeRange.first, outDegreeRange.last)


            val candidates = (max(0, t - window) until t).toList()
            if (candidates.isEmpty()) continue

            val chosen = candidates.shuffled().take(min(m, candidates.size))
            for (prev in chosen) {
                edges.add(t to prev)
            }
        }
        return edges
    }

    fun generateWorkload(
        totalVertices: Int,
        outDegreeRange: IntRange,
        window: Int = 100,
        workers: Int = 1,
        startId: Int = 0
    ): Workload {
        val edges = generateDAG(
            totalVertices = totalVertices,
            outDegreeRange = outDegreeRange,
            window = window
        )

        val dependencies = Array(totalVertices) { mutableListOf<Int>() }
        edges.forEach { (from, to) -> dependencies[from].add(to) }

        val tasks = (0 until totalVertices).map { localId ->
            val depsLocal = dependencies[localId].distinct().sorted()
            val duration = max(0.1, complexityDistribution())
            val inputSize = max(1.0, inputSizeDistribution()).roundToInt()
            val outputSize = max(1.0, outputSizeDistribution()).roundToInt()

            val preferredWorkerId = Random.nextInt(workers)

            Task(
                id = startId + localId,
                dependencies = depsLocal.map { startId + it },
                duration = duration,
                inputSize = inputSize,
                outputSize = outputSize,
                preferredWorkerId = preferredWorkerId
            )
        }

        val edgesShifted = edges.map { (from, to) -> (startId + from) to (startId + to) }
        return Workload(tasks = tasks, edges = edgesShifted)
    }

    fun printGraphEdges(edges: List<Pair<Int, Int>>, vertices: Int) {
        println("Граф с $vertices вершинами и ${edges.size} рёбрами:")
        println("Рёбра (from -> to):")
        edges.forEach { (from, to) ->
            println("  $from -> $to")
        }
    }

    /**
     * типы задач идут по цепочке INGEST -> TRANSFORM -> TRAIN -> EVALUATE
     * типы часто тянут зависимости "предыдущего" типа
     */
    fun generateTypedDemoWorkload(
        chains: Int,
        chainLength: Int,
        workers: Int
    ): Workload {
        val tasks = mutableListOf<Task>()
        val edges = mutableListOf<Pair<Int, Int>>()
        var nextId = 0

        repeat(chains) { c ->
            var prevId: Int? = null
            repeat(chainLength) { step ->
                val type = when (step % 4) {
                    0 -> TaskType.INGEST
                    1 -> TaskType.TRANSFORM
                    2 -> TaskType.TRAIN
                    else -> TaskType.EVALUATE
                }
                val deps = mutableListOf<Int>()
                prevId?.let { deps.add(it) }

                //  TRAIN/EVALUATE тянут еще один TRANSFORM из соседней цепочки
                if ((type == TaskType.TRAIN || type == TaskType.EVALUATE) && c > 0) {
                    val crossCandidate = tasks.lastOrNull { it.type == TaskType.TRANSFORM }
                    if (crossCandidate != null) deps.add(crossCandidate.id)
                }

                val task = Task(
                    id = nextId++,
                    dependencies = deps.distinct(),
                    duration = when (type) {
                        TaskType.INGEST -> 0.7
                        TaskType.TRANSFORM -> 1.2
                        TaskType.TRAIN -> 2.0
                        TaskType.EVALUATE -> 0.9
                    },
                    inputSize = when (type) {
                        TaskType.INGEST -> 25
                        TaskType.TRANSFORM -> 30
                        TaskType.TRAIN -> 60
                        TaskType.EVALUATE -> 20
                    },
                    outputSize = when (type) {
                        TaskType.INGEST -> 20
                        TaskType.TRANSFORM -> 35
                        TaskType.TRAIN -> 55
                        TaskType.EVALUATE -> 15
                    },
                    preferredWorkerId = if (workers > 0) nextId % workers else null,
                    type = type
                )

                tasks.add(task)
                deps.forEach { depId -> edges.add(task.id to depId) }
                prevId = task.id
            }
        }

        return Workload(tasks = tasks, edges = edges)
    }
}

