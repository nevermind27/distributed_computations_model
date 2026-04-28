package org.example

interface PrefetchPredictor {
    fun predictNextDependencyIds(task: Task, dispatcher: Dispatcher): List<Int>
    fun onTaskCompleted(task: Task, dispatcher: Dispatcher)
}

class NoopPrefetchPredictor : PrefetchPredictor {
    override fun predictNextDependencyIds(task: Task, dispatcher: Dispatcher): List<Int> = emptyList()
    override fun onTaskCompleted(task: Task, dispatcher: Dispatcher) = Unit
}

/**
 * Простой предиктор: для каждого типа задачи хранит,
 * зависимости каких типов чаще всего нужны следующим задачам
 */
class MarkovPrefetchPredictor : PrefetchPredictor {
    private val transitions = mutableMapOf<TaskType, MutableMap<TaskType, Int>>() // from -> next
    private val lock = Any()

    override fun predictNextDependencyIds(task: Task, dispatcher: Dispatcher): List<Int> {
        val likelyNextTypes = synchronized(lock) {
            transitions[task.type]
                ?.entries
                ?.sortedByDescending { it.value }
                ?.map { it.key }
                .orEmpty()
        }.toSet()

        val dependents = dispatcher.getDependents(task.id).mapNotNull { dispatcher.getTaskById(it) }

        val prioritized = dependents
            .sortedWith(
                compareBy<Task>(
                    { dispatcher.getRemainingDeps(it.id) },
                    { if (it.type in likelyNextTypes) 0 else 1 },
                    { it.id }
                )
            )
            .take(4)

        return prioritized
            .flatMap { nextTask ->
                nextTask.dependencies.filter { depId ->
                    depId != task.id && !dispatcher.isCompleted(depId)
                }
            }
            .distinct()
    }

    override fun onTaskCompleted(task: Task, dispatcher: Dispatcher) {
        val nextTypes = dispatcher.getDependents(task.id).mapNotNull { depId ->
            dispatcher.getTaskById(depId)?.type
        }
        if (nextTypes.isEmpty()) return
        synchronized(lock) {
            val row = transitions.getOrPut(task.type) { mutableMapOf() }
            nextTypes.forEach { nextType ->
                row[nextType] = (row[nextType] ?: 0) + 1
            }
        }
    }
}
