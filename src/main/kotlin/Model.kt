package org.example

enum class TaskType {
    INGEST, TRANSFORM, TRAIN, EVALUATE
}

data class Task(
    val id: Int,
    val dependencies: List<Int>,
    val duration: Double, // условное время выполнения
    val inputSize: Int,
    val outputSize: Int,
    val preferredWorkerId: Int? = null,
    val type: TaskType = TaskType.TRANSFORM
)

class Worker(
    val id: Int,
    val cache: Store,
    val dispatcher: Dispatcher,
    private val predictor: PrefetchPredictor = NoopPrefetchPredictor()
){
    @Volatile var isBusy: Boolean = false

    fun start(): Thread {
        val thread = Thread {
            while (true) {
                isBusy = false
                val task = dispatcher.takeTask(workerId = id) ?: break
                isBusy = true

                if (cache.contains(task.id)) {
                    dispatcher.notifyTaskCompleted(task.id)
                    continue
                }

                // load from store
                var loadTime = 0.0
                for (depId in task.dependencies) {
                    val depSize = cache.get(depId) ?: dispatcher.fetchAndCacheDependency(depId)
                    loadTime += cache.accessTime * depSize
                }
                sleepSimulated(loadTime)

                sleepSimulated(task.duration)

                cache.put(task.id, task.outputSize)

                dispatcher.notifyTaskCompleted(task.id)
                predictor.onTaskCompleted(task, dispatcher)

                val prefetchIds = predictor.predictNextDependencyIds(task, dispatcher).take(1)
                prefetchIds.forEach { depId ->
                    if (!cache.contains(depId)) {
                        dispatcher.prefetchDependency(depId)
                    }
                }
            }
        }
        thread.name = "worker-$id"
        thread.isDaemon = true
        thread.start()
        return thread
    }

    private fun sleepSimulated(timeUnits: Double) {
        val ms = (timeUnits * dispatcher.timeUnitMillis).toLong().coerceAtLeast(0L)
        if (ms > 0) Thread.sleep(ms)
    }
}
