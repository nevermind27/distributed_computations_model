package org.example

import kotlin.math.sqrt

class SmartDispatcher(
    store: Store,
    networkLatencyPerUnitMillis: Long = 25L,
    override val predictor: PrefetchPredictor? = null
) : Dispatcher(store, networkLatencyPerUnitMillis, predictor) {

    override fun selectTaskForWorker(workerId: Int, readyQueue: ArrayDeque<Task>): Task? {
        if (readyQueue.isEmpty()) return null

        // Если нет предиктора, используем простой FIFO
        if (predictor == null) return readyQueue.removeFirst()

        // Используем предыдущий тип для предсказания следующего типа
        val lastType = lastCompletedType ?: return readyQueue.removeFirst()
        val predictedTypes = predictor.getPredictedNextTypes(lastType)

        if (predictedTypes.isEmpty()) {
            // Если нет предсказаний, используем FIFO
            return readyQueue.removeFirst()
        }

        val predicted = readyQueue.firstOrNull { it.type in predictedTypes }
        if (predicted != null) {
            readyQueue.remove(predicted)
            return predicted
        }

        // Если нет задачи предсказанного типа, сортируем по эвристике
        val sorted = readyQueue.sortedWith(
            compareBy(
                //  Задачи с меньшим количеством зависимостей - выше
                { getRemainingDeps(it.id) },
                // задачи меньшего размера - выше (занимают мало места)
                { it.outputSize }
            )
        )

        val selected = sorted.firstOrNull() ?: return readyQueue.removeFirst()
        readyQueue.remove(selected)
        return selected
    }
}
