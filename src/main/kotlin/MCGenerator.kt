package org.example

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.datetime.Clock
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.apache.commons.math3.distribution.NormalDistribution
import kotlin.math.ln
import kotlin.random.Random
import kotlin.math.sqrt


class MCGenerator(
    val fullDAG: DAG,
    private val channel: Channel<DAG>,

    val intensityDistribution: (LocalTime) -> Double = { 10.0 },
    val maxIntensity: Double? = null,
    val sizeDistribution: () -> Int = { // DAG parameters
        val mean = 3.0
        val std = sqrt(mean)
        NormalDistribution(mean, std).sample().toInt().coerceIn(1, fullDAG.getAllTasks().size)
    },
    // Вероятность включить очередную вершину
    val inclusionProbability: (depth: Int) -> Double = { 0.7 },
    // если true – при развилке обходим всех детей (обход в ширину), если false – выбираем одного случайного (в глубину)
    val breadthFirst: Boolean = true,

    // Распределения для параметров задач
    val durationSampler: (baseDuration: Double) -> Double = { base -> NormalDistribution(base, base*0.2).sample() },
    val inputSizeSampler: (baseInputSize: Int) -> Int = { base -> base },
    val outputSizeSampler: (baseOutputSize: Int) -> Int = { base -> base },

    val transitionProbabilities: Map<Int, Map<Int, Double>> = emptyMap(),
    
    // флаг: использовать ли вероятности переходов
    val useTransitionProbabilities: Boolean = false
) {

    private val childrenMap: Map<Int, List<Int>> by lazy {
        val adjacency = fullDAG.templateAdjacency
        val children = mutableMapOf<Int, MutableList<Int>>()
        adjacency.forEach { (task, prereqs) ->
            prereqs.forEach { prereq ->
                children.getOrPut(prereq) { mutableListOf() }.add(task)
            }
        }
        children
    }
    
    private val allPrototypes = fullDAG.getAllTasks()
    
    /**
     * Выбирает следующий узел с учетом вероятностей переходов
     */
    private fun selectNextNode(currentId: Int, availableChildren: List<Int>): Int? {
        if (availableChildren.isEmpty()) return null
        
        if (!useTransitionProbabilities || transitionProbabilities.isEmpty()) {
            return if (breadthFirst) null else availableChildren.randomOrNull()
        }
        
        // получаем вероятности переходов из текущего узла
        val probs = transitionProbabilities[currentId] ?: emptyMap()
        
        // фильтруем только доступных детей
        val candidates = availableChildren.filter { childId ->
            childId in probs.keys
        }
        
        if (candidates.isEmpty()) {
            // если нет кандидатов с вероятностями, используем всех дочерних
            return if (breadthFirst) null else availableChildren.randomOrNull()
        }
        
        // Для BFS: возвращаем всех кандидатов, для DFS: выбираем одного по вероятности
        return if (breadthFirst) {
            null // BFS обрабатывается отдельно
        } else {
            // Взвешенный случайный выбор
            selectWeightedRandom(candidates, probs)
        }
    }
    
    /**
     * Возвращает список кандидатов для BFS с учетом вероятностей
     */
    private fun getCandidatesForBFS(currentId: Int, availableChildren: List<Int>): List<Int> {
        if (!useTransitionProbabilities || transitionProbabilities.isEmpty()) {
            return availableChildren
        }
        
        val probs = transitionProbabilities[currentId] ?: emptyMap()
        
        // Фильтруем детей, у которых вероятность > 0
        return availableChildren.filter { childId ->
            probs[childId] ?: 0.0 > 0
        }
    }
    
    /**
     * Взвешенный случайный выбор
     */
    private fun selectWeightedRandom(candidates: List<Int>, probabilities: Map<Int, Double>): Int {
        val totalProb = candidates.sumOf { probabilities[it] ?: 0.0 }
        if (totalProb <= 0) return candidates.random()
        
        var random = Random.nextDouble() * totalProb
        for (candidate in candidates) {
            val prob = probabilities[candidate] ?: 0.0
            if (random < prob) return candidate
            random -= prob
        }
        return candidates.last()
    }
    
    /**
     * генерирует случайный DAG с использованием вероятностей переходов
     */
    fun generateDag(taskIdStart: Int = 1): DAG {
        if (allPrototypes.isEmpty()) {
            println("ERROR: Cannot generate DAG - no task prototypes available")
            return DAG(::getTaskPrototypeById, emptyMap())
        }
        
        val maxSize = allPrototypes.size
        val targetSize = sizeDistribution().coerceIn(1, maxSize)
        
        // Выбираем стартовую вершину с учетом вероятностей (если заданы)
        val startTask = selectStartNode() ?: allPrototypes.random()
        val selectedVertices = mutableSetOf<Int>()
        val queue = ArrayDeque<Int>()
        queue.add(startTask.id)
        selectedVertices.add(startTask.id)
        
        // Обход с вероятностным включением и учетом вероятностей переходов
        while (selectedVertices.size < targetSize && queue.isNotEmpty()) {
            val currentId = queue.removeFirst()
            val children = childrenMap[currentId] ?: emptyList()
            
            val candidates = if (breadthFirst) {
                getCandidatesForBFS(currentId, children)
            } else {
                val nextNode = selectNextNode(currentId, children)
                if (nextNode != null) listOf(nextNode) else emptyList()
            }
            
            for (childId in candidates) {
                if (childId !in selectedVertices && selectedVertices.size < targetSize) {
                    // Проверяем вероятность включения (можно связать с вероятностью перехода)
                    val inclusionProb = if (useTransitionProbabilities) {
                        val transitionProb = transitionProbabilities[currentId]?.get(childId) ?: 0.5
                        inclusionProbability(0) * transitionProb
                    } else {
                        inclusionProbability(0)
                    }
                    
                    if (Random.nextDouble() < inclusionProb.coerceIn(0.0, 1.0)) {
                        selectedVertices.add(childId)
                        queue.add(childId)
                    }
                }
            }
        }
        
        val finalSize = selectedVertices.size
       // println("Generated DAG with $finalSize tasks (target $targetSize) - using probabilities: $useTransitionProbabilities")
        
        // Создаем новый DAG
        val oldIds = selectedVertices.sorted()
        val oldToNewId = oldIds.withIndex().associate { (index, oldId) -> oldId to taskIdStart + index }
        val newDag = DAG(::getTaskPrototypeById, fullDAG.templateAdjacency)
        
        for (oldId in oldIds) {
            val prototype = allPrototypes.find { it.id == oldId }
                ?: error("Prototype not found for id $oldId")
            
            val dependencies = fullDAG.templateAdjacency[oldId]
                .orEmpty()
                .filter { it in selectedVertices }
                .map { oldToNewId[it]!! }
            
            val newTask = Task(
                id = oldToNewId[oldId]!!,
                dependencies = dependencies,
                duration = durationSampler(prototype.duration).coerceAtLeast(0.0),
                inputSize = inputSizeSampler(prototype.inputSize).coerceAtLeast(0),
                outputSize = outputSizeSampler(prototype.outputSize).coerceAtLeast(0),
                type = prototype.type,
                requiredKeys = prototype.requiredKeys,
                producedKeys = prototype.producedKeys
            )
            newDag.addTask(newTask)
        }
        
        return newDag
    }
    
    /**
     * Выбор стартового узла с учетом вероятностей
     */
    private fun selectStartNode(): Task? {
        if (!useTransitionProbabilities || transitionProbabilities.isEmpty()) {
            return null
        }
        
        // Ищем узлы, которые могут быть стартовыми (не имеют входящих переходов или сами заданы)
        val startCandidates = allPrototypes.filter { task ->
            transitionProbabilities.keys.contains(task.id) &&
            transitionProbabilities.none { (_, targets) -> targets.containsKey(task.id) }
        }
        
        return if (startCandidates.isNotEmpty()) startCandidates.random() else null
    }
    private val lambdaMax: Double by lazy {
        maxIntensity ?: computeMaxIntensity()
    }

    private fun computeMaxIntensity(): Double {
        var max = 0.0
        for (hour in 0..23) {
            for (minute in 0..59) {
                val time = LocalTime(hour, minute, 0)
                val intensity = intensityDistribution(time)
                if (intensity > max) max = intensity
            }
        }
        return max.let { if (it <= 0.0) 1.0 else it } // избегаем нуля
    }

    // Генерация интервала для стационарного потока с интенсивностью lambdaMax
    private fun generateCandidateIntervalMs(): Long {
        val meanDelayMs = 60_000.0 / lambdaMax
        val u = Random.nextDouble()
        val delayMs = -ln(1 - u) * meanDelayMs
        return delayMs.toLong().coerceAtLeast(0)
    }

    // Основной цикл генерации с прореживанием
    suspend fun generateWorkload() {
        while (true) {
            val candidateDelay = generateCandidateIntervalMs()
            delay(candidateDelay)

            // определяем текущее время и интенсивность
            val now = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).time
            val lambdaNow = intensityDistribution(now)

            // принимаем событие с вероятностью lambdaNow / lambdaMax
            val acceptProbability = (lambdaNow / lambdaMax).coerceIn(0.0, 1.0)
            if (Random.nextDouble() < acceptProbability) {
                val dag = generateDag()
                channel.send(dag)
            }
        }
    }
}


class DAG(
    public val getPrototype: (Int) -> Task? = ::getTaskPrototypeById,
    public val templateAdjacency: Map<Int, List<Int>>
) {
    val tasks = mutableListOf<Task>()
    private val dependencies = mutableMapOf<Int, MutableList<Int>>()

    fun addTask(task: Task): Int {
        tasks.add(task)
        dependencies[task.id] = mutableListOf()
        return task.id
    }

    fun addDependency(dependentId: Int, prerequisiteId: Int) {
        dependencies[dependentId]?.add(prerequisiteId)
    }

    fun getAllTasks(): List<Task> = tasks.toList()

}





const val TID_MARKET = -1
const val TID_SCHEDULE = -2
const val TID_PRICE_IRS = -3
const val TID_PRICE_FX = -4
const val TID_RISK = -5
const val TID_AGGREGATE = -6
/*for tasks
LOAD_MARKET_DATA,
GENERATE_SCHEDULE,
PRICE_IRS,
PRICE_FX,
RISK_CALC,
AGGREGATE_REPORT
*/

fun getTaskPrototypeById(id: Int): Task? = when (id) {
    TID_MARKET -> Task(
        id = id,
        dependencies = emptyList(),
        duration = 2.0,
        inputSize = 0,
        outputSize = 500,
        type = "LOAD_MARKET_DATA",
        producedKeys = setOf("market_snapshot")
    )
    TID_SCHEDULE -> Task(
        id = id,
        dependencies = emptyList(),
        duration = 0.8,
        inputSize = 50,
        outputSize = 200,
        type = "GENERATE_SCHEDULE",
        requiredKeys = setOf("deal_params_{id}"),
        producedKeys = setOf("schedule_{id}")
    )
    TID_PRICE_IRS -> Task(
        id = id,
        dependencies = emptyList(),
        duration = 1.5,
        inputSize = 100,
        outputSize = 50,
        type = "PRICE_IRS",
        requiredKeys = setOf("market_snapshot", "schedule_{id}"),
        producedKeys = setOf("npv_{id}")
    )
    TID_PRICE_FX -> Task(
        id = id,
        dependencies = emptyList(),
        duration = 0.8,
        inputSize = 100,
        outputSize = 50,
        type = "PRICE_FX",
        requiredKeys = setOf("market_snapshot"),
        producedKeys = setOf("npv_{id}")
    )
    TID_RISK -> Task(
        id = id,
        dependencies = emptyList(),
        duration = 1.2,
        inputSize = 50,
        outputSize = 80,
        type = "RISK_CALC",
        requiredKeys = setOf("npv_{id}"),
        producedKeys = setOf("dv01_{id}")
    )
    TID_AGGREGATE -> Task(
        id = id,
        dependencies = emptyList(),
        duration = 0.5,
        inputSize = 100,
        outputSize = 30,
        type = "AGGREGATE_REPORT",
        requiredKeys = setOf("npv_{id}", "dv01_{id}"),
        producedKeys = setOf("aggregated_risk")
    )
    else -> null
}
fun createFinancialTemplateDAG(): DAG {
    val adjacency = mapOf(
        TID_MARKET to emptyList(),
        TID_SCHEDULE to emptyList(),
        TID_PRICE_IRS to listOf(TID_MARKET, TID_SCHEDULE),
        TID_PRICE_FX to listOf(TID_MARKET),
        TID_RISK to listOf(TID_PRICE_IRS, TID_PRICE_FX),
        TID_AGGREGATE to listOf(TID_PRICE_IRS, TID_PRICE_FX, TID_RISK)
    )

    val dag = DAG(::getTaskPrototypeById, adjacency)
    adjacency.keys.forEach { taskId ->
        getTaskPrototypeById(taskId)?.let { dag.addTask(it) }
    }
    return dag
}

val transitionProbabilities =
    mapOf(
    TID_MARKET to mapOf(
        TID_SCHEDULE to 0.2,
        TID_PRICE_IRS to 0.5,
        TID_PRICE_FX to 0.3
    ),
    TID_SCHEDULE to mapOf(
        TID_PRICE_IRS to 0.95,
        TID_AGGREGATE to 0.05
    ),
    TID_PRICE_IRS to mapOf(
        TID_RISK to 0.7,
        TID_AGGREGATE to 0.3
    ),
    TID_PRICE_FX to mapOf(
        TID_RISK to 0.8,
        TID_AGGREGATE to 0.2
    ),
    TID_RISK to mapOf(
        TID_AGGREGATE to 0.95
    ),
    TID_AGGREGATE to emptyMap()   // терминальное состояние
)