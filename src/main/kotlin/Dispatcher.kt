package org.example

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class Dispatcher(
    private val store: Store,
    val timeUnitMillis: Long = 25L
) {
    private val lock = ReentrantLock()
    private val hasWork = lock.newCondition()
    private val readyQueue = java.util.ArrayDeque<Task>()
    private val tasksById = mutableMapOf<Int, Task>()
    private val remainingDeps = mutableMapOf<Int, Int>()
    private val dependents = mutableMapOf<Int, MutableList<Int>>() // depId -> list of tasks that depend on it
    private val completed = mutableSetOf<Int>()
    private var prefetchCount = 0
    private var fetchMissCount = 0

    @Volatile private var closed: Boolean = false

    fun submitAll(tasks: List<Task>) {
        lock.withLock {
            tasks.forEach { task ->
                tasksById[task.id] = task
                remainingDeps[task.id] = task.dependencies.size
                task.dependencies.forEach { depId ->
                    dependents.getOrPut(depId) { mutableListOf() }.add(task.id)
                }
            }

            // сразу "выполняем" задачи, которые уже есть в кеше
            tasks.forEach { task ->
                if (store.contains(task.id)) {
                    completeUnsafe(task.id)
                }
            }

            // кладём готовые (deps==0) в очередь
            tasks.forEach { task ->
                val rem = remainingDeps[task.id] ?: 0
                if (rem == 0 && !completed.contains(task.id)) {
                    readyQueue.add(task)
                }
            }
            hasWork.signalAll()
        }
    }

    /**
     * пока что логика "первому свободному воркеру": кто вызвал takeTask — тот и свободен
     * @todo: умная диспетчеризация в зависимости от наличия в кешах данных
     */
    fun takeTask(workerId: Int): Task? {
        lock.withLock {
            while (true) {
                if (closed) return null
                val task = pollReadyPreferWorker(workerId)
                if (task != null) return task
                hasWork.await()
            }
        }
    }

    fun notifyTaskCompleted(taskId: Int) {
        lock.withLock {
            completeUnsafe(taskId)
            if (completed.size == tasksById.size && tasksById.isNotEmpty()) {
                closed = true
            }
            hasWork.signalAll()
        }
    }

    fun completedCount(): Int = lock.withLock { completed.size }
    fun totalCount(): Int = lock.withLock { tasksById.size }
    fun getTaskById(taskId: Int): Task? = lock.withLock { tasksById[taskId] }
    fun getCompletedTaskIdsByType(type: TaskType): List<Int> = lock.withLock {
        completed.mapNotNull { id ->
            val t = tasksById[id]
            if (t?.type == type) id else null
        }
    }
    fun getDependents(taskId: Int): List<Int> = lock.withLock { dependents[taskId].orEmpty().toList() }
    fun getRemainingDeps(taskId: Int): Int = lock.withLock { remainingDeps[taskId] ?: 0 }
    fun isCompleted(taskId: Int): Boolean = lock.withLock { completed.contains(taskId) }
    fun getMetrics(): DispatcherMetrics = lock.withLock {
        DispatcherMetrics(
            completed = completed.size,
            total = tasksById.size,
            prefetchCount = prefetchCount,
            fetchMissCount = fetchMissCount
        )
    }

    fun fetchAndCacheDependency(depId: Int, isPrefetch: Boolean = false): Int {
        val depTask = lock.withLock { tasksById[depId] }
            ?: error("Dependency task $depId is unknown")

        // Симуляция "запроса данных" вне кеша (например, удаленное хранилище).
        Thread.sleep((depTask.outputSize.toLong() * timeUnitMillis).coerceAtLeast(1L))
        store.put(depId, depTask.outputSize)

        lock.withLock {
            if (isPrefetch) {
                prefetchCount++
            } else {
                fetchMissCount++
            }
        }
        return depTask.outputSize
    }

    fun prefetchDependency(depId: Int) {
        if (store.contains(depId)) return
        fetchAndCacheDependency(depId, isPrefetch = true)
    }

    private fun completeUnsafe(taskId: Int) {
        if (!completed.add(taskId)) return

        val deps = dependents[taskId].orEmpty()
        for (dependentId in deps) {
            val rem = (remainingDeps[dependentId] ?: 0) - 1
            remainingDeps[dependentId] = rem
            if (rem == 0 && !completed.contains(dependentId)) {
                tasksById[dependentId]?.let { readyQueue.add(it) }
            }
        }
    }

    private fun pollReadyPreferWorker(workerId: Int): Task? {
        if (readyQueue.isEmpty()) return null

        val idx = readyQueue.indexOfFirst { it.preferredWorkerId == workerId }
        return if (idx >= 0) readyQueue.removeAt(idx) else readyQueue.removeFirst()
    }
}

data class DispatcherMetrics(
    val completed: Int,
    val total: Int,
    val prefetchCount: Int,
    val fetchMissCount: Int
)

private fun <T> java.util.ArrayDeque<T>.indexOfFirst(pred: (T) -> Boolean): Int {
    var i = 0
    for (x in this) {
        if (pred(x)) return i
        i++
    }
    return -1
}

private fun <T> java.util.ArrayDeque<T>.removeAt(index: Int): T {
    require(index >= 0) { "index must be >= 0" }
    val it = this.iterator()
    var i = 0
    var value: T? = null
    while (it.hasNext()) {
        val v = it.next()
        if (i == index) {
            value = v
            it.remove()
            break
        }
        i++
    }
    return value ?: throw IndexOutOfBoundsException("index=$index size=$size")
}
