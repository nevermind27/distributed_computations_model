package org.example

import org.kalasim.Component
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.seconds

data class Task(
    val id: Int,
    val dependencies: List<Int>,
    val duration: Double, //условное время выполнения
    val inputSize: Int,
    val outputSize: Int,
    val preferredWorkerId: Int? = null,
    val type: String,
    val requiredKeys: Set<String> = emptySet(), // какие ключи нужны для выполнения - для предиктора
    val producedKeys: Set<String> = emptySet()
)
class Worker(
    val id: Int,
    val dispatcher: Dispatcher,
    private val predictor: PrefetchPredictor
) : Component() {

    var isBusy = false
    val cache = mutableMapOf<Int, Int>()
    val perf = mutableMapOf<String, TaskTypePerformance>()

    override fun process() = sequence {
        while (true) {
            isBusy = false

            val task = dispatcher.takeTask(id)
            if (task == null) {
                // Ждём появления задач (нужно добавить workAvailable в Dispatcher)
                wait(dispatcher.workAvailable, true)
                continue
            }

            isBusy = true

            // Проверка кэша
            if (cache.containsKey(task.id)) {
                dispatcher.notifyTaskCompleted(task.id)
                continue
            }

            // Загрузка зависимостей с симуляцией времени
            for (depId in task.dependencies) {
                var depSize = cache[depId]
                if (depSize == null) {
                    // сначала проверим глобальный Store
                    depSize = dispatcher.getFromStore(depId)
                    if (depSize == null) {
                        // Нет в Store → fetch miss!
                        depSize = dispatcher.fetchAndCacheDependency(depId, isPrefetch = false)
                    }
                    if (depSize != null) {
                        cache[depId] = depSize
                    }
                }
                if (depSize != null) {
                    hold((depSize * dispatcher.networkLatencyPerUnitMillis).seconds)
                }
            }

            // Выполнение задачи
            hold(task.duration.seconds)

            // Сохранение результата
            cache[task.id] = task.outputSize

            dispatcher.notifyTaskCompleted(task.id)

            predictor.onTaskCompleted(task, dispatcher)
            predictor.predictNextDependencyIds(task, dispatcher).forEach { depId ->
                dispatcher.prefetchDependency(depId)
            }
        }
    }
}

// для учета статистики по разным типам задач
class TaskTypePerformance(
    var count: Int = 0,           // количество наблюдений
    var sum: Double = 0.0,        // суммарное время
    var sumSq: Double = 0.0,      // сумма квадратов (для дисперсии)
    var expMean: Double = 0.0     // экспоненциальное сглаженное среднее (α=0.3)
) {
    fun addSample(duration: Double) {
        count++
        sum += duration
        sumSq += duration * duration
        if (count == 1) expMean = duration
        else expMean = 0.7 * expMean + 0.3 * duration
    }

    fun mean(): Double = sum / count
    fun variance(): Double = (sumSq - sum * sum / count) / (count - 1)
    fun stdErr(): Double = sqrt(variance() / count)
}

