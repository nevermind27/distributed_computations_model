package org.example

import kotlinx.datetime.Instant

class Store(
    val capacity: Int = 1000,
    private val evictionPolicy: EvictionPolicy = EvictionPolicy.LRU,
    private val accessStats: StoreAccessStatsCollector? = null
) {
    private val results = mutableMapOf<Int, StoredResult>()
    private var filledMemory = 0

    data class StoredResult(
        val taskId: Int,
        val resultSize: Int,
        val insertionTime: Instant,
        val lastAccessTime: Instant,
        val accessCount: Int
    )

    fun get(taskId: Int, simTime: Instant): Int? {
        val result = results[taskId]
        return if (result != null) {
            accessStats?.onReadHit()
            results[taskId] = result.copy(
                lastAccessTime = simTime,
                accessCount = result.accessCount + 1
            )
            result.resultSize
        } else {
            accessStats?.onReadMissDemand()
            null
        }
    }

    fun put(taskId: Int, resultSize: Int, simTime: Instant) {
        if (results.containsKey(taskId)) {
            filledMemory -= results[taskId]!!.resultSize
            results.remove(taskId)
        }

        if (resultSize > capacity) {
            println("Warning: Result size $resultSize exceeds capacity $capacity, task $taskId will not be cached")
            return
        }

        while (resultSize > capacity - filledMemory && results.isNotEmpty()) {
            removeOldest()
            accessStats?.onEviction(1)
        }

        if (resultSize <= capacity - filledMemory) {
            results[taskId] = StoredResult(
                taskId = taskId,
                resultSize = resultSize,
                insertionTime = simTime,
                lastAccessTime = simTime,
                accessCount = 1
            )
            filledMemory += resultSize
        } else {
            println("Warning: Cannot cache task $taskId, size $resultSize too large after eviction")
        }
    }

    fun contains(taskId: Int): Boolean = results.containsKey(taskId)
    fun getUsedMemory(): Int = filledMemory
    fun getFreeSpace(): Int = capacity - filledMemory
    fun size(): Int = results.size

    fun clear() {
        results.clear()
        filledMemory = 0
    }

    private fun removeOldest() {
        val candidate = when (evictionPolicy) {
            EvictionPolicy.FIFO -> results.minByOrNull { it.value.insertionTime }
            EvictionPolicy.LRU -> results.minByOrNull { it.value.lastAccessTime }
            EvictionPolicy.LFU -> results.minWithOrNull(compareBy({ it.value.accessCount }, { it.value.insertionTime }))
        }
        candidate?.let { (key, value) ->
            filledMemory -= value.resultSize
            results.remove(key)
        }
    }

    fun remove(taskId: Int): Boolean {
        val result = results.remove(taskId) ?: return false
        filledMemory -= result.resultSize
        return true
    }

    fun getStats() = CacheStats(
        storedTasks = results.size,
        usedMemory = filledMemory,
        totalCapacity = capacity,
        utilizationPercent = if (capacity > 0) (filledMemory.toDouble() / capacity) * 100 else 0.0
    )

    data class CacheStats(
        val storedTasks: Int,
        val usedMemory: Int,
        val totalCapacity: Int,
        val utilizationPercent: Double
    )
}
