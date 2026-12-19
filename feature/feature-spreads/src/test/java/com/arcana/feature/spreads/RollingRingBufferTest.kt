package com.arcana.feature.spreads

import org.junit.Assert.assertEquals
import org.junit.Test

class RollingRingBufferTest {

    private data class Sample(val id: Int, val tsNano: Long)

    @Test
    fun evictsEntriesOlderThanSixtySecondWindow() {
        val window = 60_000_000_000L
        val buf = RollingRingBuffer<Sample>(
            maxCapacity = 100,
            maxWindowNanos = window,
            timestampOf = { it.tsNano },
        )

        buf.add(Sample(1, 0L), nowNano = 0L)
        buf.add(Sample(2, 30_000_000_000L), nowNano = 30_000_000_000L)
        buf.add(Sample(3, 65_000_000_000L), nowNano = 65_000_000_000L)

        val snap = buf.snapshot(nowNano = 65_000_000_000L)
        assertEquals(listOf(2, 3), snap.map { it.id })
        assertEquals(1, buf.expiredCount)
        assertEquals(0, buf.capacityEvictedCount)
        assertEquals(1, buf.droppedCount)
    }

    @Test
    fun evictsOldestWhenCapacityExceeded() {
        val buf = RollingRingBuffer<Sample>(
            maxCapacity = 3,
            maxWindowNanos = 60_000_000_000L,
            timestampOf = { it.tsNano },
        )

        for (i in 1..5) {
            buf.add(Sample(i, i * 1_000_000L), nowNano = i * 1_000_000L)
        }

        val snap = buf.snapshot(nowNano = 5_000_000L)
        assertEquals(listOf(3, 4, 5), snap.map { it.id })
        assertEquals(0, buf.expiredCount)
        assertEquals(2, buf.capacityEvictedCount)
        assertEquals(2, buf.droppedCount)
    }

    @Test
    fun separateBuffersDoNotEvictEachOther() {
        val window = 60_000_000_000L
        val accelBuf = RollingRingBuffer<Sample>(maxCapacity = 2, maxWindowNanos = window, timestampOf = { it.tsNano })
        val gyroBuf = RollingRingBuffer<Sample>(maxCapacity = 2, maxWindowNanos = window, timestampOf = { it.tsNano })

        // Flood accelerometer buffer
        for (i in 1..10) {
            accelBuf.add(Sample(i, i * 1_000L), nowNano = i * 1_000L)
        }
        // Single gyroscope sample stays untouched
        gyroBuf.add(Sample(99, 1_000L), nowNano = 10_000L)

        assertEquals(listOf(9, 10), accelBuf.snapshot(10_000L).map { it.id })
        assertEquals(8, accelBuf.capacityEvictedCount)
        assertEquals(listOf(99), gyroBuf.snapshot(10_000L).map { it.id })
        assertEquals(0, gyroBuf.droppedCount)
    }

    @Test
    fun clearResetsContentsAndCounters() {
        val buf = RollingRingBuffer<Sample>(maxCapacity = 2, maxWindowNanos = 10L, timestampOf = { it.tsNano })
        buf.add(Sample(1, 0L), nowNano = 0L)
        buf.add(Sample(2, 1L), nowNano = 1L)
        buf.add(Sample(3, 2L), nowNano = 2L)
        buf.clear()

        assertEquals(emptyList<Sample>(), buf.snapshot(2L))
        assertEquals(0, buf.expiredCount)
        assertEquals(0, buf.capacityEvictedCount)
        assertEquals(0, buf.droppedCount)
    }
}
