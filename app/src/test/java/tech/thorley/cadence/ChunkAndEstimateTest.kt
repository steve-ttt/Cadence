package tech.thorley.cadence

import tech.thorley.cadence.chunk.TextChunker
import tech.thorley.cadence.estimate.CostEstimator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ChunkAndEstimateTest {
    @Test
    fun chunkingIsLosslessAndRespectsMaxCharsAndAbbrevs() {
        val text = "Meet Dr. Smith at 8:30 a.m. in the lab. " +
            "He will show 3.14159 at 9:00 p.m. sharp!\n\n" +
            "Second paragraph with more prose that forces multiple chunks to be created cleanly."
        val chunks = TextChunker.chunkText(text, maxChars = 45)
        assertTrue(chunks.size >= 3)
        assertEquals("Rejoined chunks must be lossless", text, chunks.joinToString(""))
        for (c in chunks) {
            assertTrue("Chunk length " + c.length + " exceeded 45", c.length <= 45)
        }
        assertFalse(
            "Should not break right after a.m. if an earlier boundary exists",
            chunks.any { it.trimEnd().endsWith("a.m.") }
        )
    }

    @Test
    fun costEstimatorMatchesPythonV0OracleFor2026And2027AndBatch() {
        val d2026 = LocalDate.of(2026, 12, 28)
        val d2027 = LocalDate.of(2027, 1, 1)

        val est2026 = CostEstimator.estimateText(856_906, on = d2026, batch = false)
        val est2027 = CostEstimator.estimateText(856_906, on = d2027, batch = false)
        val estBatch = CostEstimator.estimateText(856_906, on = d2026, batch = true)

        assertEquals(856_906, est2026.chars)
        assertEquals(214_227, est2026.tokens)
        assertEquals(57_127.07, est2026.durationSeconds, 0.01)

        val lite2026 = est2026.costUsd["gemini-3.8-flash-lite-tts"]!!
        val flash2026 = est2026.costUsd["gemini-3.8-flash-tts"]!!
        val f25_2026 = est2026.costUsd["gemini-2.5-flash-preview-tts"]!!
        assertEquals(8.676174, lite2026, 0.0001)
        assertEquals(12.960704, flash2026, 0.0001)
        assertEquals(14.38888, f25_2026, 0.0001)

        assertEquals(lite2026 * 2.0, est2027.costUsd["gemini-3.8-flash-lite-tts"]!!, 0.0001)
        assertEquals(flash2026 * 2.0, est2027.costUsd["gemini-3.8-flash-tts"]!!, 0.0001)
        assertEquals(f25_2026, est2027.costUsd["gemini-2.5-flash-preview-tts"]!!, 0.0001)

        assertEquals(lite2026 * 0.5, estBatch.costUsd["gemini-3.8-flash-lite-tts"]!!, 0.0001)
        assertEquals(flash2026 * 0.5, estBatch.costUsd["gemini-3.8-flash-tts"]!!, 0.0001)
    }
}
