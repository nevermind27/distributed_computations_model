package org.example


class StupidDispatcher(
    store: Store,
    networkLatencyPerUnitUnitMillis: Long = 25L
) : Dispatcher(store, networkLatencyPerUnitUnitMillis) {
    override fun selectTaskForWorker(workerId: Int, readyQueue: ArrayDeque<Task>): Task? {
        if (readyQueue.isEmpty()) return null

        val idx = readyQueue.indexOfFirst { it.preferredWorkerId == workerId }
        return if (idx >= 0) readyQueue.removeAt(idx) else readyQueue.removeFirst()
    }
}