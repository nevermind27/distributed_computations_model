package org.example
import kotlinx.datetime.Instant
import org.kalasim.Component
import kotlin.time.Duration.Companion.seconds
import kotlin.math.ln
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

class DagGeneratorComponent(
    private val mcGenerator: MCGenerator,
    private val dispatcher: Dispatcher,
    private val intensityProvider: (Double) -> Double
) : Component() {

    private var nextTaskId = 1

    override fun process() = sequence {
        var currentTime = 0.0
        while (true) {
            // Получаем интенсивность в текущий момент времени
            val intensity = intensityProvider(currentTime) // задач в минуту
            val intervalMinutes = 1.0 / intensity  // интервал в минутах
            val intervalSeconds = intervalMinutes * 60.0

            hold(intervalSeconds.seconds)
            currentTime += intervalSeconds / 60.0

            // Генерируем новый DAG и отправляем задачи в диспетчер
            val dag = mcGenerator.generateDag(nextTaskId)
            nextTaskId += dag.getAllTasks().size
            dispatcher.submitAll(dag.getAllTasks())
        }
    }
}
