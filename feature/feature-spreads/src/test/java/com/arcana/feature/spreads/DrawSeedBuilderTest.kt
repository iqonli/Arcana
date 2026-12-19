package com.arcana.feature.spreads

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DrawSeedBuilderTest {

    private fun emptyBundle(truncated: Boolean = false, droppedTouch: Int = 0) = RawHoldCaptureBundle(
        downNano = 100L,
        upNano = 200L,
        durationNano = 100L,
        touchRecords = emptyList(),
        sensorRecords = emptyList(),
        accuracyRecords = emptyList(),
        windowTruncated = truncated,
        droppedTouchCount = droppedTouch,
    )

    @Test
    fun differentQuestionTextsProduceDifferentSeedsWithFixedEntropy() {
        val entropy = ByteArray(64) { it.toByte() }
        val s1 = DrawSeedBuilder.buildSessionWithEntropy(
            DrawSeedInput(DrawQuestionInput("今天的指引是什么？", 50L), emptyBundle()),
            entropy,
        )
        val s2 = DrawSeedBuilder.buildSessionWithEntropy(
            DrawSeedInput(DrawQuestionInput("What should I focus on? ✨", 50L), emptyBundle()),
            entropy,
        )
        assertFalse(s1.seed.contentEquals(s2.seed))
    }

    @Test
    fun untrimmedWhitespaceChangesSeed() {
        val entropy = ByteArray(64) { it.toByte() }
        val s1 = DrawSeedBuilder.buildSessionWithEntropy(
            DrawSeedInput(DrawQuestionInput("hello", 50L), emptyBundle()),
            entropy,
        )
        val s2 = DrawSeedBuilder.buildSessionWithEntropy(
            DrawSeedInput(DrawQuestionInput(" hello ", 50L), emptyBundle()),
            entropy,
        )
        assertFalse(s1.seed.contentEquals(s2.seed))
    }

    @Test
    fun emptyQuestionAndEmojiAreEncodedDeterministically() {
        val entropy = ByteArray(64) { (it + 3).toByte() }
        val sEmpty1 = DrawSeedBuilder.buildSessionWithEntropy(
            DrawSeedInput(DrawQuestionInput("", 50L), emptyBundle()),
            entropy,
        )
        val sEmpty2 = DrawSeedBuilder.buildSessionWithEntropy(
            DrawSeedInput(DrawQuestionInput("", 50L), emptyBundle()),
            entropy,
        )
        assertArrayEquals(sEmpty1.seed, sEmpty2.seed)

        val sEmoji = DrawSeedBuilder.buildSessionWithEntropy(
            DrawSeedInput(DrawQuestionInput("🔮🌟?!", 50L), emptyBundle()),
            entropy,
        )
        assertFalse(sEmpty1.seed.contentEquals(sEmoji.seed))
    }

    @Test
    fun sameQuestionDifferentEntropyProducesDifferentSeeds() {
        val q = DrawQuestionInput("同一个问题", 50L)
        val s1 = DrawSeedBuilder.buildSessionWithEntropy(DrawSeedInput(q, emptyBundle()), ByteArray(64) { 1 })
        val s2 = DrawSeedBuilder.buildSessionWithEntropy(DrawSeedInput(q, emptyBundle()), ByteArray(64) { 2 })
        assertFalse(s1.seed.contentEquals(s2.seed))
    }

    @Test
    fun truncationMetadataAffectsDerivedSeed() {
        val entropy = ByteArray(64) { it.toByte() }
        val q = DrawQuestionInput("test", 50L)
        val sFull = DrawSeedBuilder.buildSessionWithEntropy(DrawSeedInput(q, emptyBundle(false, 0)), entropy)
        val sTrunc = DrawSeedBuilder.buildSessionWithEntropy(DrawSeedInput(q, emptyBundle(true, 12)), entropy)
        assertFalse(sFull.seed.contentEquals(sTrunc.seed))
    }
}
