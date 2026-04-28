package org.example

import java.util.PriorityQueue
import kotlin.math.max

fun main() {
    val gen = Generator()
    val workerConfigs = listOf(10)
    val repetitions = 1

    println("Repetitions per worker config: $repetitions")
    println()

    workerConfigs.forEach { workersCount ->
        val workload = gen.generateTypedDemoWorkload(
            chains = 15,
            chainLength = 15,
            workers = workersCount
        )

        val baselineRuns = mutableListOf<RunResult>()
        val markovRuns = mutableListOf<RunResult>()

        repeat(repetitions) {
            baselineRuns += runDiscreteSimulation(
                tasks = workload.tasks,
                workersCount = workersCount,
                useMarkovPredictor = false
            )
            markovRuns += runDiscreteSimulation(
                tasks = workload.tasks,
                workersCount = workersCount,
                useMarkovPredictor = true
            )
        }

        printSingleRunComparison(workersCount, baselineRuns.first(), markovRuns.first())
    }
}

private data class RunResult(
    val wallElapsedMs: Long,
    val simulatedTime: Double,
    val metrics: DispatcherMetrics
)

private data class CompletionEvent(
    val finishAt: Double,
    val workerId: Int,
    val taskId: Int
)

private class LocalMarkovPredictor(private val enabled: Boolean) {
    private val transitions = mutableMapOf<TaskType, MutableMap<TaskType, Int>>()

    fun onTaskCompleted(task: Task, dependents: List<Int>, taskById: Map<Int, Task>) {
        if (!enabled) return
        val nextTypes = dependents.mapNotNull { taskById[it]?.type }
        if (nextTypes.isEmpty()) return
        val row = transitions.getOrPut(task.type) { mutableMapOf() }
        nextTypes.forEach { t -> row[t] = (row[t] ?: 0) + 1 }
    }

    fun predictPrefetchIds(
        task: Task,
        completed: Set<Int>,
        dependents: List<Int>,
        remainingDeps: Map<Int, Int>,
        taskById: Map<Int, Task>
    ): List<Int> {
        if (!enabled) return emptyList()

        val likelyTypes = transitions[task.type]
            ?.entries
            ?.sortedByDescending { it.value }
            ?.map { it.key }
            .orEmpty()
            .toSet()

        val prioritizedDependents = dependents
            .mapNotNull { taskById[it] }
            .sortedWith(
                compareBy<Task>(
                    { remainingDeps[it.id] ?: Int.MAX_VALUE },
                    { if (it.type in likelyTypes) 0 else 1 },
                    { it.id }
                )
            )
            .take(4)

        return prioritizedDependents
            .flatMap { dependentTask ->
                dependentTask.dependencies.filter { depId ->
                    depId != task.id && !completed.contains(depId)
                }
            }
            .distinct()
            .take(2)
    }
}

private fun runDiscreteSimulation(
    tasks: List<Task>,
    workersCount: Int,
    useMarkovPredictor: Boolean
): RunResult {
    val store = Store(accessTime = 5, capacity = 500)
    val taskById = tasks.associateBy { it.id }
    val remainingDeps = tasks.associate { it.id to it.dependencies.size }.toMutableMap()
    val dependents = mutableMapOf<Int, MutableList<Int>>()
    tasks.forEach { t -> t.dependencies.forEach { d -> dependents.getOrPut(d) { mutableListOf() }.add(t.id) } }

    val readyQueue = ArrayDeque(tasks.filter { it.dependencies.isEmpty() }.sortedBy { it.id })
    val completed = mutableSetOf<Int>()
    val workerAvailableAt = DoubleArray(workersCount) { 0.0 }
    val events = PriorityQueue<CompletionEvent>(compareBy { it.finishAt })
    val predictor = LocalMarkovPredictor(enabled = useMarkovPredictor)

    var simulatedTime = 0.0
    var fetchMisses = 0
    var prefetchCount = 0
    val wallStart = System.currentTimeMillis()

    while (completed.size < tasks.size) {
        while (readyQueue.isNotEmpty()) {
            val freeWorker = (0 until workersCount).firstOrNull { workerAvailableAt[it] <= simulatedTime } ?: break
            val task = readyQueue.removeFirst()
            if (completed.contains(task.id)) continue

            var loadCost = 0.0
            for (depId in task.dependencies) {
                val depTask = taskById[depId] ?: error("Unknown dependency task $depId")
                val depSize = store.get(depId) ?: run {
                    fetchMisses++
                    store.put(depId, depTask.outputSize)
                    depTask.outputSize
                }
                loadCost += store.accessTime * depSize
            }

            val startAt = max(simulatedTime, workerAvailableAt[freeWorker])
            val finishAt = startAt + loadCost + task.duration
            workerAvailableAt[freeWorker] = finishAt
            events.add(CompletionEvent(finishAt = finishAt, workerId = freeWorker, taskId = task.id))
        }

        val nextEvent = events.poll() ?: break
        simulatedTime = nextEvent.finishAt
        val doneTask = taskById[nextEvent.taskId] ?: error("Unknown completed task ${nextEvent.taskId}")
        if (!completed.add(doneTask.id)) continue

        store.put(doneTask.id, doneTask.outputSize)
        val depList = dependents[doneTask.id].orEmpty()
        depList.forEach { depTaskId ->
            val rem = (remainingDeps[depTaskId] ?: 0) - 1
            remainingDeps[depTaskId] = rem
            if (rem == 0) {
                taskById[depTaskId]?.let { readyQueue.add(it) }
            }
        }

        predictor.onTaskCompleted(doneTask, depList, taskById)
        val prefetchIds = predictor.predictPrefetchIds(
            task = doneTask,
            completed = completed,
            dependents = depList,
            remainingDeps = remainingDeps,
            taskById = taskById
        )
        prefetchIds.forEach { depId ->
            if (!store.contains(depId)) {
                val depTask = taskById[depId] ?: return@forEach
                if (depTask.outputSize <= store.getFreeSpace()) {
                    store.put(depId, depTask.outputSize)
                    prefetchCount++
                }
            }
        }
    }

    val wallElapsed = System.currentTimeMillis() - wallStart
    val metrics = DispatcherMetrics(
        completed = completed.size,
        total = tasks.size,
        prefetchCount = prefetchCount,
        fetchMissCount = fetchMisses
    )
    return RunResult(wallElapsedMs = wallElapsed, simulatedTime = simulatedTime, metrics = metrics)
}

private fun printSingleRunComparison(
    workers: Int,
    baseline: RunResult,
    markov: RunResult
) {
    println(" Workers: $workers (single run)")
    println("No predictor sim time   : ${baseline.simulatedTime.format2()}")
    println("Markov sim time         : ${markov.simulatedTime.format2()}")
    println("No predictor wall ms    : ${baseline.wallElapsedMs}")
    println("Markov wall ms          : ${markov.wallElapsedMs}")
    println("No predictor misses     : ${baseline.metrics.fetchMissCount}")
    println("Markov misses           : ${markov.metrics.fetchMissCount}")
    println("Markov prefetches       : ${markov.metrics.prefetchCount}")
}

private fun Double.format2(): String = String.format("%.2f", this)