package org.example

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.max

class StatisticsVisualizer {

	private fun ensureDir(path: String) {
		val dir = File(path)
		if (!dir.exists()) dir.mkdirs()
	}

	private fun saveImage(img: BufferedImage, path: String) {
		ensureDir(File(path).parent ?: "plots")
		ImageIO.write(img, "png", File(path))
		println("Saved plot: $path")
	}

	fun plotConfidenceIntervals(
		means: Map<String, Double>,
		ciLower: Map<String, Double>,
		ciUpper: Map<String, Double>,
		title: String = "Fetch misses с 95% доверительными интервалами",
		xLabel: String = "Стратегия",
		yLabel: String = "Fetch misses"
	) {
		val strategies = means.keys.toList()
		val values = strategies.map { means[it] ?: 0.0 }
		val lowers = strategies.map { ciLower[it] ?: values[strategies.indexOf(it)] }
		val uppers = strategies.map { ciUpper[it] ?: values[strategies.indexOf(it)] }

		val width = 800
		val height = 600
		val img = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
		val g = img.createGraphics()
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
		g.color = Color.WHITE
		g.fillRect(0, 0, width, height)

		val paddingTop = 60
		val paddingBottom = 80
		val paddingLeft = 80
		val paddingRight = 60
		val plotWidth = width - paddingLeft - paddingRight
		val plotHeight = height - paddingTop - paddingBottom

		val maxY = (uppers.maxOrNull() ?: 1.0) * 1.1
		val minY = (lowers.minOrNull() ?: 0.0).coerceAtMost(0.0)
		val yRange = maxY - minY

		g.color = Color.BLACK
		g.font = Font("SansSerif", Font.BOLD, 18)
		g.drawString(title, (width - g.fontMetrics.stringWidth(title)) / 2, 30)

		g.font = Font("SansSerif", Font.PLAIN, 12)
		for (i in 0..4) {
			val yVal = minY + (i * yRange / 4)
			val y = paddingTop + plotHeight - (i * plotHeight / 4).toInt()
			val label = String.format("%.1f", yVal)
			g.drawString(label, paddingLeft - 35, y + 5)
		}

		g.drawString(yLabel, 20, height / 2)


		val barW = plotWidth / (strategies.size * 2)
		for ((i, s) in strategies.withIndex()) {
			val xCenter = paddingLeft + (i * 2 + 1) * barW
			g.drawString(s, xCenter - g.fontMetrics.stringWidth(s) / 2, paddingTop + plotHeight + 25)
		}

		g.drawString(xLabel, width / 2 - g.fontMetrics.stringWidth(xLabel) / 2, height - 10)


		for ((i, s) in strategies.withIndex()) {
			val x = paddingLeft + (i * 2 + 0) * barW + barW / 2
			val mean = values[i]
			val low = lowers[i]
			val up = uppers[i]
			val yMean = paddingTop + plotHeight - (mean / maxY * plotHeight).toInt()
			val yLow = paddingTop + plotHeight - (low / maxY * plotHeight).toInt()
			val yUp = paddingTop + plotHeight - (up / maxY * plotHeight).toInt()

			// bar
			g.color = Color(70, 130, 180)
			g.fillRect(x, yMean, barW, (paddingTop + plotHeight - yMean))

			// error bar
			g.color = Color.BLACK
			g.stroke = BasicStroke(2f)
			g.drawLine(x + barW / 2, yLow, x + barW / 2, yUp)
			g.drawLine(x + barW / 2 - 6, yLow, x + barW / 2 + 6, yLow)
			g.drawLine(x + barW / 2 - 6, yUp, x + barW / 2 + 6, yUp)
		}

		saveImage(img, "plots/ci_comparison.png")
		g.dispose()
	}

	fun plotBoxplotComparison(
		noop: List<Double>,
		markov: List<Double>,
		title: String = "Сравнение fetch misses: NOOP vs MARKOV",
		xLabel: String = "Стратегия",
		yLabel: String = "Fetch misses"
	) {
		val groups = listOf(noop, markov)
		val names = listOf("NOOP", "MARKOV")

		val width = 800
		val height = 600
		val img = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
		val g = img.createGraphics()
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
		g.color = Color.WHITE
		g.fillRect(0, 0, width, height)

		val paddingTop = 60
		val paddingBottom = 80
		val paddingLeft = 80
		val paddingRight = 60
		val plotWidth = width - paddingLeft - paddingRight
		val plotHeight = height - paddingTop - paddingBottom

		val all = (noop + markov).ifEmpty { listOf(0.0) }
		val maxY = (all.maxOrNull() ?: 1.0) * 1.1
		val minY = (all.minOrNull() ?: 0.0).coerceAtMost(0.0)
		val yRange = maxY - minY


		g.color = Color.BLACK
		g.font = Font("SansSerif", Font.BOLD, 18)
		g.drawString(title, (width - g.fontMetrics.stringWidth(title)) / 2, 30)

		g.font = Font("SansSerif", Font.PLAIN, 12)
		for (i in 0..4) {
			val yVal = minY + (i * yRange / 4)
			val y = paddingTop + plotHeight - (i * plotHeight / 4).toInt()
			val label = String.format("%.1f", yVal)
			g.drawString(label, paddingLeft - 35, y + 5)
		}

		g.drawString(yLabel, 20, height / 2)

		val boxW = 60
		for ((i, grp) in groups.withIndex()) {
			val xCenter = (paddingLeft + (i + 0.5) * (plotWidth / groups.size)).toInt()
			val q1 = percentile(grp, 25.0)
			val q2 = percentile(grp, 50.0)
			val q3 = percentile(grp, 75.0)
			val minVal = grp.minOrNull() ?: 0.0
			val maxVal = grp.maxOrNull() ?: 0.0

			val yQ1 = paddingTop + plotHeight - (q1 / maxY * plotHeight).toInt()
			val yQ2 = paddingTop + plotHeight - (q2 / maxY * plotHeight).toInt()
			val yQ3 = paddingTop + plotHeight - (q3 / maxY * plotHeight).toInt()
			val yMin = paddingTop + plotHeight - (minVal / maxY * plotHeight).toInt()
			val yMaxBox = paddingTop + plotHeight - (maxVal / maxY * plotHeight).toInt()

			g.color = Color(200, 200, 255)
			g.fillRect(xCenter - boxW / 2, yQ3, boxW, yQ1 - yQ3)
			g.color = Color.BLACK
			g.drawRect(xCenter - boxW / 2, yQ3, boxW, yQ1 - yQ3)

			g.drawLine(xCenter - boxW / 2, yQ2, xCenter + boxW / 2, yQ2)

			g.drawLine(xCenter, yQ3, xCenter, yMaxBox)
			g.drawLine(xCenter, yQ1, xCenter, yMin)

			g.font = Font("SansSerif", Font.PLAIN, 12)
			g.drawString(names[i], xCenter - g.fontMetrics.stringWidth(names[i]) / 2, paddingTop + plotHeight + 25)
		}

		g.drawString(xLabel, width / 2 - g.fontMetrics.stringWidth(xLabel) / 2, height - 10)

		saveImage(img, "plots/boxplot_comparison.png")
		g.dispose()
	}


	private fun percentile(data: List<Double>, p: Double): Double {
		if (data.isEmpty()) return 0.0
		val sorted = data.sorted()
		val rank = p / 100.0 * (sorted.size - 1)
		val lower = sorted[rank.toInt()]
		val upper = sorted[minOf(sorted.lastIndex, rank.toInt() + 1)]
		val frac = rank - rank.toInt()
		return lower + (upper - lower) * frac
	}
}