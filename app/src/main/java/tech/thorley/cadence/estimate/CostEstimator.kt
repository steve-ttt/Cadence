package tech.thorley.cadence.estimate

import tech.thorley.cadence.ingest.Book
import java.time.LocalDate
import kotlin.math.ceil
import kotlin.math.round

data class TextEstimate(
    val chars: Int,
    val tokens: Int,
    val durationSeconds: Double,
    val costUsd: Map<String, Double>
)

data class ChapterEstimate(
    val index: Int,
    val title: String,
    val estimate: TextEstimate
)

data class BookEstimate(
    val title: String,
    val author: String,
    val chapters: List<ChapterEstimate>,
    val total: TextEstimate,
    val batch: Boolean,
    val pricingNote: String
)

object CostEstimator {
    const val CHARS_PER_TOKEN = 4
    const val CHARS_PER_SECOND = 15.0
    const val AUDIO_TOKENS_PER_SECOND = 25.0

    val PRICE_CHANGE_DATE: LocalDate = LocalDate.of(2027, 1, 1)

    private val PRICES: LinkedHashMap<String, Pair<Pair<Double, Double>, Pair<Double, Double>>> = linkedMapOf(
        "gemini-3.8-flash-lite-tts" to ((0.50 to 6.00) to (1.00 to 12.00)),
        "gemini-3.8-flash-tts" to ((0.50 to 9.00) to (1.00 to 18.00)),
        "gemini-2.5-flash-preview-tts" to ((0.50 to 10.00) to (0.50 to 10.00))
    )

    val GEMINI_MODELS: List<String> = PRICES.keys.toList()

    fun prices(model: String, on: LocalDate = LocalDate.now()): Pair<Double, Double> {
        val (before, after) = PRICES[model] ?: error("Unknown Gemini TTS model: $model")
        return if (!on.isBefore(PRICE_CHANGE_DATE)) after else before
    }

    fun estimateText(chars: Int, on: LocalDate = LocalDate.now(), batch: Boolean = false): TextEstimate {
        val tokens = ceil(chars.toDouble() / CHARS_PER_TOKEN).toInt()
        val seconds = chars / CHARS_PER_SECOND
        val audioTokens = seconds * AUDIO_TOKENS_PER_SECOND
        val mult = if (batch) 0.5 else 1.0
        val cost = LinkedHashMap<String, Double>()
        for (model in GEMINI_MODELS) {
            val (pin, pout) = prices(model, on)
            val raw = (tokens * pin / 1e6 + audioTokens * pout / 1e6) * mult
            cost[model] = roundTo(raw, 6)
        }
        return TextEstimate(
            chars = chars,
            tokens = tokens,
            durationSeconds = roundTo(seconds, 2),
            costUsd = cost
        )
    }

    fun estimateText(text: String, on: LocalDate = LocalDate.now(), batch: Boolean = false): TextEstimate =
        estimateText(text.length, on, batch)

    fun estimateBook(book: Book, on: LocalDate = LocalDate.now(), batch: Boolean = false): BookEstimate {
        val chapters = book.chapters.map { ch ->
            ChapterEstimate(ch.index, ch.title, estimateText(ch.text, on, batch))
        }
        val total = TextEstimate(
            chars = chapters.sumOf { it.estimate.chars },
            tokens = chapters.sumOf { it.estimate.tokens },
            durationSeconds = roundTo(chapters.sumOf { it.estimate.durationSeconds }, 2),
            costUsd = GEMINI_MODELS.associateWith { m ->
                roundTo(chapters.sumOf { it.estimate.costUsd[m] ?: 0.0 }, 6)
            }
        )
        val prefix = if (batch) "USD, Gemini paid tier, Batch/Flex (half price); " else "USD, Gemini paid tier; "
        return BookEstimate(
            title = book.title,
            author = book.author,
            chapters = chapters,
            total = total,
            batch = batch,
            pricingNote = prefix + "3.8 TTS prices double on 1 Jan 2027. Tokens/duration are estimates."
        )
    }

    fun formatDuration(seconds: Double): String {
        val totalSec = round(seconds).toLong().coerceAtLeast(0L)
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    fun formatDurationShort(seconds: Double): String {
        val totalMin = round(seconds / 60.0).toLong().coerceAtLeast(1L)
        val h = totalMin / 60
        val m = totalMin % 60
        return if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    private fun roundTo(value: Double, decimals: Int): Double {
        var factor = 1.0
        repeat(decimals) { factor *= 10.0 }
        return round(value * factor) / factor
    }
}
