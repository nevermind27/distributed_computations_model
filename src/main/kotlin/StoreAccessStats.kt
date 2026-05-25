package org.example

/**
 * Статистика обращений к центральному хранилищу (для отчёта по prefetch / cache).
 * Считается в симуляции вокруг вызовов Store.
 */

data class StoreAccessStats(
    val readHits: Long,
    val readMissesDemand: Long,
    val putsAfterTask: Long,
    val putsPrefetch: Long,
    val evictionApprox: Long
) {
    val totalReads: Long get() = readHits + readMissesDemand
}

class StoreAccessStatsCollector {
    var readHits: Long = 0
        private set
    var readMissesDemand: Long = 0
        private set
    var putsAfterTask: Long = 0
        private set
    var putsPrefetch: Long = 0
        private set
    var evictionApprox: Long = 0
        private set

    fun onReadHit() {
        readHits++
    }

    fun onReadMissDemand() {
        readMissesDemand++
    }

    fun onPutAfterTask() {
        putsAfterTask++
    }

    fun onPutPrefetch() {
        putsPrefetch++
    }

    /** LRU: при каждом вытеснении одной записи (приближённо). */
    fun onEviction(count: Int = 1) {
        evictionApprox += count
    }

    fun snapshot(): StoreAccessStats = StoreAccessStats(
        readHits = readHits,
        readMissesDemand = readMissesDemand,
        putsAfterTask = putsAfterTask,
        putsPrefetch = putsPrefetch,
        evictionApprox = evictionApprox
    )
}

