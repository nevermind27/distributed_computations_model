package org.example

import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlin.random.Random

class Store(
    val accessTime: Int = 1,      // время доступа к хранилищу (в условных единицах)
    val capacity: Int = 1000      // общая ёмкость хранилища
) {
    private val lock = Any()
    private val results = mutableMapOf<Int, StoredResult>()
    private var filledMemory = 0

    data class StoredResult(
        val taskId: Int,
        val resultSize: Int,
        val timestamp: Instant
    )
    fun get(taskId: Int): Int? {
        synchronized(lock) {
            val result = results[taskId]
            return if (result != null) {
                results[taskId] = result.copy(timestamp = Clock.System.now())
                result.resultSize
            } else {
                null
            }
        }
    }
    fun put(taskId: Int, resultSize: Int) {
        synchronized(lock) {
            if (results.containsKey(taskId)) {
                val oldSize = results[taskId]!!.resultSize
                filledMemory -= oldSize
                results.remove(taskId)
            }

            if (resultSize > capacity) {
                println("Warning: Result size $resultSize exceeds capacity $capacity, task $taskId will not be cached")
                return
            }

            // Вытесняем старые результаты, пока не освободится место
            while (resultSize > capacity - filledMemory && results.isNotEmpty()) {
                removeOldest()
            }

            if (resultSize <= capacity - filledMemory) {
                results[taskId] = StoredResult(
                    taskId = taskId,
                    resultSize = resultSize,
                    timestamp = Clock.System.now()
                )
                filledMemory += resultSize
            } else {
                println("Warning: Cannot cache task $taskId, size $resultSize too large after eviction")
            }
        }
    }

    // Проверка наличия результата в кеше
    fun contains(taskId: Int): Boolean = synchronized(lock) { results.containsKey(taskId) }

    // Получение текущего использования памяти
    fun getUsedMemory(): Int = synchronized(lock) { filledMemory }

    // Получение свободного места
    fun getFreeSpace(): Int = synchronized(lock) { capacity - filledMemory }

    // Количество кешированных результатов
    fun size(): Int = synchronized(lock) { results.size }

    // Очистка кеша
    fun clear() {
        synchronized(lock) {
            results.clear()
            filledMemory = 0
        }
    }

    // LRU
    private fun removeOldest() {
        if (results.isEmpty()) return

        var oldestKey: Int? = null
        var oldestTime: Instant? = null

        for ((key, value) in results) {
            if (oldestTime == null || value.timestamp < oldestTime) {
                oldestTime = value.timestamp
                oldestKey = key
            }
        }

        oldestKey?.let { key ->
            val value = results[key] ?: return
            filledMemory -= value.resultSize
            results.remove(key)
        }
    }
    // Удаление результата по ID
    fun remove(taskId: Int): Boolean {
        synchronized(lock) {
            val result = results.remove(taskId)
            if (result != null) {
                filledMemory -= result.resultSize
                return true
            }
            return false
        }
    }

    // Статистика использования кеша
    fun getStats(): CacheStats = synchronized(lock) {
        CacheStats(
            storedTasks = results.size,
            usedMemory = filledMemory,
            totalCapacity = capacity,
            utilizationPercent = (filledMemory.toDouble() / capacity) * 100
        )
    }

    data class CacheStats(
        val storedTasks: Int,
        val usedMemory: Int,
        val totalCapacity: Int,
        val utilizationPercent: Double
    )
}