package org.example


import org.kalasim.Component
import org.kalasim.State
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock



abstract class Dispatcher(
    private val store: Store,
    val networkLatencyPerUnitMillis: Long = 25L,
    open val predictor: PrefetchPredictor? = null
) : Component() {

    private val readyQueue = ArrayDeque<Task>()
    private val tasksById = mutableMapOf<Int, Task>()
    private val remainingDeps = mutableMapOf<Int, Int>()
    private val dependents = mutableMapOf<Int, MutableList<Int>>()
    private val completed = mutableSetOf<Int>()
    private var prefetchCount = 0
    private var fetchMissCount = 0

    var lastCompletedType: String? = null

    // Состояние для пробуждения воркеров
    val workAvailable = State(false)

    fun submitAll(tasks: List<Task>) {
        //println("Submitting ${tasks.size} tasks to dispatcher")
        tasks.forEach { task ->
            tasksById[task.id] = task
            remainingDeps[task.id] = task.dependencies.size
            task.dependencies.forEach { depId ->
                dependents.getOrPut(depId) { mutableListOf() }.add(task.id)
            }
        }


        tasks.forEach { task ->
            if (store.contains(task.id)) {
                completeUnsafe(task.id)
            }
        }

        // готовые задачи (без зависимостей)
        tasks.forEach { task ->
            val rem = remainingDeps[task.id] ?: 0
            if (rem == 0 && !completed.contains(task.id)) {
                readyQueue.add(task)
            }
        }

        if (readyQueue.isNotEmpty()) {
            // Будим до 4 воркеров (максимум, сколько у вас)
            workAvailable.trigger(true, max = 4)
        }
    }

    protected abstract fun selectTaskForWorker(workerId: Int, readyQueue: ArrayDeque<Task>): Task?

    // неблокирующий вызов – воркер сам ждёт через workAvailable
    fun takeTask(workerId: Int): Task? {
        return selectTaskForWorker(workerId, readyQueue)
    }

    fun notifyTaskCompleted(taskId: Int) {
        completeUnsafe(taskId)
        if (readyQueue.isNotEmpty()) {
            workAvailable.trigger(true, max = 4)
        }
    }

    fun completedCount(): Int = completed.size
    fun totalCount(): Int = tasksById.size
    fun getTaskById(taskId: Int): Task? = tasksById[taskId]
    fun getDependents(taskId: Int): List<Int> = dependents[taskId].orEmpty()
    fun getRemainingDeps(taskId: Int): Int = remainingDeps[taskId] ?: 0
    fun isCompleted(taskId: Int): Boolean = completed.contains(taskId)

    private var prefetchHits = 0
    private val prefetchedIds = mutableSetOf<Int>()
    fun recordPrefetchHit() {
        prefetchHits++
    }

    fun getMetrics(): PredictorMetrics = PredictorMetrics(
        completed = completed.size,
        total = tasksById.size,
        prefetchCount = prefetchCount,
        prefetchHits = prefetchHits,
        fetchMissCount = fetchMissCount
    )

    fun getFromStore(depId: Int): Int? {
        val depTask = tasksById[depId] ?: return null
        return if (store.contains(depId)) {
            val value = store.get(depId, now)
            if (value != null && prefetchedIds.remove(depId)) {
                recordPrefetchHit()
            }
            value
        } else null
    }

    fun fetchAndCacheDependency(depId: Int, isPrefetch: Boolean = false): Int {
        val depTask = tasksById[depId] ?: error("Task $depId not found")
        if (store.contains(depId)) {
            if (isPrefetch) {
                prefetchedIds.add(depId)
            }
            return store.get(depId, now) ?: depTask.outputSize
        }
        store.put(depId, depTask.outputSize, now)
        if (isPrefetch) {
            prefetchCount++
            prefetchedIds.add(depId)
        } else {
            fetchMissCount++
        }
        return depTask.outputSize
    }

    fun prefetchDependency(depId: Int): Int? {
        val depTask = tasksById[depId] ?: return null
        if (store.contains(depId)) {
            prefetchedIds.add(depId)
            return store.get(depId, now)
        }
        return fetchAndCacheDependency(depId, isPrefetch = true)
    }

    private fun completeUnsafe(taskId: Int) {
        if (!completed.add(taskId)) return
        val task = tasksById[taskId]
        if (task != null) {
            lastCompletedType = task.type
        }
        val deps = dependents[taskId].orEmpty()
        for (dependentId in deps) {
            val rem = (remainingDeps[dependentId] ?: 0) - 1
            remainingDeps[dependentId] = rem
            if (rem == 0 && !completed.contains(dependentId)) {
                tasksById[dependentId]?.let { readyQueue.add(it) }
            }
        }
    }
}


data class PredictorMetrics(
    val completed: Int,
    val total: Int,
    val prefetchCount: Int,
    val prefetchHits: Int,
    val fetchMissCount: Int

)

