package com.github.damontecres.wholphin.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameTimesTest {
    /** The order one real, broken file's times came out of the decoder in: frame numbers, as they were labelled. */
    private val shuffled =
        listOf(
            0, 3, 2, 1, 5, 4, 8, 7, 6, 11, 10, 12, 9, 15, 14, 16, 13, 18, 17, 20,
            19, 21, 22, 25, 26, 24, 27, 23, 30, 31, 29, 32, 28, 35, 34, 36, 33, 39, 38, 40,
            37, 43, 42, 44, 41, 46, 45, 49, 48, 50, 47, 53, 52, 54, 51, 56, 55, 59, 58, 60,
            57, 62, 61, 65, 64, 66, 63, 69, 68, 70, 67, 73, 72, 74, 71, 77, 76, 78, 75, 81,
            80, 82, 79, 85, 84, 86, 83, 88, 87, 91, 90, 92, 89, 95, 94, 96, 93, 99, 98, 100,
            97, 103, 104, 102, 105, 101, 108, 109, 107, 110, 106, 111, 114, 113, 112, 117, 116, 115,
        )

    private val step = 41_708L

    /** Feeds times in ahead of the frames, as a decoder is fed, and returns what each frame ends up labelled. */
    private fun play(
        times: FrameTimes,
        frames: List<Int>,
        start: Long = 0,
        dropped: Set<Int> = emptySet(),
    ): List<Long> {
        val total = frames.size + dropped.size
        var fed = 0
        return frames.mapIndexed { n, frame ->
            while (fed < total && fed <= maxOf(n + 6, frame)) times.goesIn(start + step * fed++)
            times.comesOut(start + step * frame)
        }
    }

    @Test
    fun `a sound file is left alone`() {
        val times = FrameTimes()
        val frames = (0 until 500).toList()
        assertEquals(frames.map { it * step }, play(times, frames))
        assertFalse(times.repairing)
    }

    @Test
    fun `a sound file with dropped frames is left alone`() {
        val times = FrameTimes()
        val frames = (0 until 500).filter { it % 7 != 3 }
        assertEquals(frames.map { it * step }, play(times, frames, dropped = (0 until 500).filter { it % 7 == 3 }.toSet()))
        assertFalse(times.repairing)
    }

    @Test
    fun `shuffled times come out in order`() {
        val times = FrameTimes()
        val out = play(times, shuffled)
        assertTrue(times.repairing)
        // It takes a few frames to notice. After that each frame has exactly its own time
        assertEquals((12 until shuffled.size).map { it * step }, out.drop(12))
        assertEquals(shuffled.size, out.toSet().size)
    }

    @Test
    fun `after a seek they are in order from the first frame`() {
        val times = FrameTimes()
        play(times, shuffled)
        times.flush()
        val start = 900_000_000L
        assertEquals(shuffled.indices.map { start + it * step }, play(times, shuffled, start))
    }

    @Test
    fun `frames the decoder drops do not leave the picture behind`() {
        val times = FrameTimes()
        play(times, shuffled)
        times.flush()
        val dropped = setOf(1, 2, 3)
        val out = play(times, shuffled.filter { it !in dropped }, dropped = dropped)
        assertEquals((shuffled.size - 20 until shuffled.size).map { it * step }, out.takeLast(20))
        assertEquals(out.sorted(), out)
    }
}
