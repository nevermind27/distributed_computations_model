package org.example

import kotlinx.datetime.Instant
import kotlin.math.ln
import kotlin.math.tanh
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

interface PrefetchPredictor {
    fun predictNextDependencyIds(task: Task, dispatcher: Dispatcher): List<Int>
    fun onTaskCompleted(task: Task, dispatcher: Dispatcher)

    fun getPredictedNextTypes(taskType: String): Map<String, Double> = emptyMap()
}

class NoopPrefetchPredictor : PrefetchPredictor {
    override fun predictNextDependencyIds(task: Task, dispatcher: Dispatcher): List<Int> = emptyList()
    override fun onTaskCompleted(task: Task, dispatcher: Dispatcher) = Unit
    override fun getPredictedNextTypes(taskType: String): Map<String, Double> = emptyMap()
}



class MarkovPrefetchPredictor(
    private val decayHalfLife: Duration = 60.seconds,
    private val learningRate: Double = 0.9,
    private val order2Weight: Double = 0.6,
    private val maxPrefetchBudget: Int = 200,
    private val enablePrefetch: Boolean = true
) : PrefetchPredictor {

    // цепи 1-го и 2-го порядка
    private val order1 = mutableMapOf<String, MutableMap<String, Double>>()
    private val order2 = mutableMapOf<Pair<String, String>, MutableMap<String, Double>>()
    private val counts1 = mutableMapOf<Pair<String, String>, Int>()
    private val counts2 = mutableMapOf<Triple<String, String, String>, Int>()
    private val times1 = mutableMapOf<Pair<String, String>, Instant>()
    private val times2 = mutableMapOf<Triple<String, String, String>, Instant>()
    private var prevType: String? = null

    private val pendingPrefetches = mutableMapOf<Int, MutableSet<Int>>()

    override fun onTaskCompleted(task: Task, dispatcher: Dispatcher) {
        val now = dispatcher.now
        val dependents = dispatcher.getDependents(task.id).mapNotNull { dispatcher.getTaskById(it) }

        for (dep in dependents) {
            updateChains(task.type, dep.type, now)
        }

        // Обратная связь
        val prefetched = pendingPrefetches.remove(task.id) ?: emptySet()
        for (depId in prefetched) {
            val success = dependents.any { it.id == depId }
            val dep = dispatcher.getTaskById(depId)
            if (dep != null && task.type != dep.type) {
                updateChains(task.type, dep.type, now, reward = if (success) learningRate else -0.1)
            }
        }

        prevType = task.type
    }

    private fun updateChains(from: String, to: String, now: Instant, reward: Double = 1.0) {
        // 1-й порядок
        val row1 = order1.getOrPut(from) { mutableMapOf() }
        decay1(from to to, now)
        row1[to] = (row1[to] ?: 0.0) + reward
        times1[from to to] = now
        counts1[from to to] = (counts1[from to to] ?: 0) + 1

        // 2-й порядок
        prevType?.let { prev ->
            val key2 = prev to from
            val row2 = order2.getOrPut(key2) { mutableMapOf() }
            decay2(Triple(prev, from, to), now)
            row2[to] = (row2[to] ?: 0.0) + reward
            times2[Triple(prev, from, to)] = now
            counts2[Triple(prev, from, to)] = (counts2[Triple(prev, from, to)] ?: 0) + 1
        }
    }

    private fun decay1(key: Pair<String, String>, now: Instant) {
        val row = order1[key.first] ?: return
        val last = times1[key] ?: now
        val decay = expDecay(now, last)
        for (type in row.keys.toList()) {
            val current = row[type] ?: continue
            row[type] = current * decay
            if (row[type]!! < 0.01) row.remove(type)
        }
    }

    private fun decay2(key: Triple<String, String, String>, now: Instant) {
        val row = order2[key.first to key.second] ?: return
        val last = times2[key] ?: now
        val decay = expDecay(now, last)
        for (type in row.keys.toList()) {
            val current = row[type] ?: continue
            row[type] = current * decay
            if (row[type]!! < 0.01) row.remove(type)
        }
    }

    private fun expDecay(now: Instant, last: Instant): Double {
        val delta = (now - last).inWholeSeconds.toDouble()
        val halfLife = decayHalfLife.inWholeSeconds.toDouble()
        return Math.exp(-ln(2.0) * delta / halfLife)
    }

    override fun predictNextDependencyIds(task: Task, dispatcher: Dispatcher): List<Int> {
        if (!enablePrefetch) return emptyList()

        val dependents = dispatcher.getDependents(task.id).mapNotNull { dispatcher.getTaskById(it) }
        if (dependents.isEmpty()) return emptyList()

        // Получаем предсказанные типы с вероятностями
        val predicted = getPredictedNextTypes(task.type)
        if (predicted.isEmpty()) return emptyList()

        // Сортируем потомков по вероятности и оставшимся зависимостям
        val prioritized = dependents.sortedWith(
            compareByDescending<Task> { predicted[it.type] ?: 0.0 }
                .thenBy { dispatcher.getRemainingDeps(it.id) }
        ).take(4)

        // Отбираем зависимости с учётом бюджета
        val result = mutableListOf<Int>()
        var budget = maxPrefetchBudget
        for (dep in prioritized) {
            for (depId in dep.dependencies) {
                if (depId != task.id && !dispatcher.isCompleted(depId)) {
                    val size = dispatcher.getTaskById(depId)?.outputSize ?: 0
                    if (size <= budget) {
                        result.add(depId)
                        budget -= size
                    }
                }
            }
        }

        if (result.isNotEmpty()) {
            pendingPrefetches[task.id] = result.toMutableSet()
        }
        return result.distinct().take(4)
    }

    override fun getPredictedNextTypes(taskType: String): Map<String, Double> {
        // 1-й порядок
        val probs1 = order1[taskType]?.let { row ->
            val total = row.values.sum()
            if (total <= 0.0) return emptyMap()
            row.mapValues { it.value / total }
        } ?: emptyMap()

        // 2-й порядок
        val probs2 = prevType?.let { prev ->
            order2[prev to taskType]?.let { row ->
                val total = row.values.sum()
                if (total <= 0.0) return emptyMap()
                row.mapValues { it.value / total }
            }
        } ?: emptyMap()


        val mixed = mutableMapOf<String, Double>()
        val allTypes = (probs1.keys + probs2.keys).distinct()
        for (type in allTypes) {
            val p1 = probs1[type] ?: 0.0
            val p2 = probs2[type] ?: 0.0
            val weight2 = if (probs2.isNotEmpty()) order2Weight else 0.0
            mixed[type] = weight2 * p2 + (1.0 - weight2) * p1
        }

        // Адаптивный порог
        val firstKey = mixed.keys.firstOrNull()
        val sampleCount = if (firstKey != null) counts1[taskType to firstKey] ?: 1 else 1
        val threshold = 0.5 + 0.3 * tanh((sampleCount - 10) / 20.0)

        return mixed.filterValues { it > threshold }
    }
}