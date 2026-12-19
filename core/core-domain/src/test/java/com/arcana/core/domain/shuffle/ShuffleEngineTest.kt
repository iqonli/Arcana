package com.arcana.core.domain.shuffle

import com.arcana.core.domain.model.Arcana
import com.arcana.core.domain.model.Card
import com.arcana.core.domain.model.CardCategory
import com.arcana.core.domain.model.Position
import com.arcana.core.domain.model.PositionCoords
import com.arcana.core.domain.model.Rank
import com.arcana.core.domain.model.Suit
import com.arcana.core.domain.model.category
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ShuffleEngineTest {

    private class RecordingRandom(private val delegate: Random) : Random() {
        var calls: Int = 0
            private set

        override fun nextBits(bitCount: Int): Int {
            calls++
            return delegate.nextBits(bitCount)
        }

        override fun nextInt(): Int {
            calls++
            return delegate.nextInt()
        }

        override fun nextInt(until: Int): Int {
            calls++
            return delegate.nextInt(until)
        }
    }

    private fun buildCanonical78Cards(): List<Card> {
        val list = mutableListOf<Card>()
        for (n in 0..21) {
            val id = TarotDeckFactory.CANONICAL_CARD_IDS[n]
            list.add(dummyCard(id, Arcana.Major(n)))
        }
        var idx = 22
        for (suit in Suit.entries) {
            for (rank in Rank.entries) {
                val id = TarotDeckFactory.CANONICAL_CARD_IDS[idx++]
                list.add(dummyCard(id, Arcana.Minor(suit, rank)))
            }
        }
        return list
    }

    private fun dummyCard(id: String, arcana: Arcana) = Card(
        id = id,
        name = id,
        arcana = arcana,
        keywordsUpright = emptyList(),
        keywordsReversed = emptyList(),
        uprightMeaning = "",
        reversedMeaning = "",
        description = "",
        element = null,
        astrology = null,
        numerology = null,
        imageRef = id,
    )

    @Test
    fun initialDeckUsesFixedCanonicalIdentityRegardlessOfInputOrder() {
        val shuffledInput = buildCanonical78Cards().reversed()
        val deck = TarotDeckFactory.createInitialDeck(shuffledInput)
        assertEquals(78, deck.size)
        assertEquals((1..78).toList(), deck.map { it.identity.id })
        assertEquals(TarotDeckFactory.CANONICAL_CARD_IDS, deck.map { it.identity.cardKey })
        assertTrue(deck.all { !it.isReversed })
    }

    @Test
    fun allFiveStagesRunInOrderShareSingleRngAndFlipAtLeastOneCardEach() {
        val initial = TarotDeckFactory.createInitialDeck(buildCanonical78Cards())
        val positions = (1..3).map { Position(it, "P$it", "", PositionCoords(0.5f, 0.5f)) }
        val seed = ByteArray(64) { i -> (i * 5 + 1).toByte() }
        val recordingRng = RecordingRandom(Sha512CounterDrbgRandom(seed))
        val session = DrawSession.forTesting(seed, recordingRng)

        val events = mutableListOf<ShuffleStageSnapshot>()
        val callsPerStage = mutableListOf<Int>()
        var lastCalls = 0

        val result = SilentFourActsEngine().shuffleAndAssign(
            initialDeck = initial,
            session = session,
            positions = positions,
            onlyUpright = false,
            stageObserver = { snap ->
                events.add(snap)
                callsPerStage.add(recordingRng.calls - lastCalls)
                lastCalls = recordingRng.calls
            },
        )

        assertEquals(
            listOf(
                ShuffleStage.FISHER_YATES_1,
                ShuffleStage.STOCHASTIC_2D_FLOW,
                ShuffleStage.OVERHAND_STRIP,
                ShuffleStage.THREE_WAY_CUT,
                ShuffleStage.FISHER_YATES_FINAL,
            ),
            events.map { it.stage },
        )
        assertTrue("Every stage must consume RNG", callsPerStage.all { it > 0 })
        assertTrue("Every stage must flip at least 1 card", events.all { it.flipsCount >= 1 })
        assertEquals(78, result.finalDeck.size)
        assertEquals((1..78).toSet(), result.finalDeck.map { it.identity.id }.toSet())
    }

    @Test
    fun onlyUprightDoesNotMutateUnderlyingCardStateOrRngConsumption() {
        val initial = TarotDeckFactory.createInitialDeck(buildCanonical78Cards())
        val positions = (1..5).map { Position(it, "P$it", "", PositionCoords(0.5f, 0.5f)) }
        val seed = ByteArray(64) { i -> (i * 7 + 3).toByte() }

        val rngA = RecordingRandom(Sha512CounterDrbgRandom(seed))
        val rngB = RecordingRandom(Sha512CounterDrbgRandom(seed))
        val engine = SilentFourActsEngine()

        val rNormal = engine.shuffleAndAssign(initial, DrawSession.forTesting(seed, rngA), positions, onlyUpright = false)
        val rUpright = engine.shuffleAndAssign(initial, DrawSession.forTesting(seed, rngB), positions, onlyUpright = true)

        assertEquals(rngA.calls, rngB.calls)
        assertEquals(rNormal.finalDeck, rUpright.finalDeck)
        assertEquals(
            rNormal.assignments.map { it.card },
            rUpright.assignments.map { it.card },
        )
        assertTrue(rUpright.assignments.all { !it.effectiveReversed })
    }

    @Test
    fun bipartiteMatchingSucceedsWhenGreedyWouldFail() {
        val initial = TarotDeckFactory.createInitialDeck(buildCanonical78Cards())
        // Slot 1 allows ALL; slots 2..23 require all 22 Major Arcana cards!
        val positions = buildList {
            add(Position(1, "Any", "", PositionCoords(0.1f, 0.1f), CardCategory.ALL))
            for (i in 2..23) {
                add(Position(i, "Major $i", "", PositionCoords(0.5f, 0.5f), setOf(CardCategory.MAJOR)))
            }
        }
        assertTrue(CardPoolMatcher.canSatisfyStandardDeck(positions))

        val seed = ByteArray(64) { i -> (i * 17 + 9).toByte() }
        val result = SilentFourActsEngine().shuffleAndAssign(initial, DrawSession(seed), positions, onlyUpright = false)
        assertEquals(23, result.assignments.size)
        assertTrue(result.assignments.drop(1).all { it.card.identity.card.category == CardCategory.MAJOR })
        assertTrue(result.assignments.first().card.identity.card.category != CardCategory.MAJOR)
        assertEquals(23, result.assignments.map { it.card.identity.id }.toSet().size)
    }

    @Test
    fun bipartiteMatchingRejectsInfeasibleSpread() {
        val positions = (1..23).map { i ->
            Position(i, "Major $i", "", PositionCoords(0.5f, 0.5f), setOf(CardCategory.MAJOR))
        }
        assertFalse(CardPoolMatcher.canSatisfyStandardDeck(positions))
    }

    @Test
    fun drawSessionDefensivelyCopiesSeed() {
        val original = ByteArray(64) { it.toByte() }
        val session = DrawSession(original)
        original[0] = 0x7F
        val exposed = session.seed
        exposed[1] = 0x7F
        assertEquals(0.toByte(), session.seed[0])
        assertEquals(1.toByte(), session.seed[1])
    }

    @Test
    fun sameSeedProducesIdenticalDeckAndAssignments() {
        val initial = TarotDeckFactory.createInitialDeck(buildCanonical78Cards())
        val positions = (1..5).map { Position(it, "P$it", "", PositionCoords(0.5f, 0.5f)) }
        val seed = ByteArray(64) { i -> (i * 19 + 5).toByte() }
        val engine = SilentFourActsEngine()

        val first = engine.shuffleAndAssign(initial, DrawSession(seed), positions, onlyUpright = false)
        val second = engine.shuffleAndAssign(initial, DrawSession(seed), positions, onlyUpright = false)

        assertEquals(first.finalDeck, second.finalDeck)
        assertEquals(first.assignments, second.assignments)
    }

    @Test
    fun seventyEightSlotMixedPoolStressTestCompletesWithAllUniqueCards() {
        val initial = TarotDeckFactory.createInitialDeck(buildCanonical78Cards())
        val positions = buildList {
            // 10 Major-only, 10 Wands-only, 10 Cups-only, 10 Swords-only, 10 Pentacles-only, 28 All
            for (i in 1..10) add(Position(i, "M$i", "", PositionCoords(0.5f, 0.5f), setOf(CardCategory.MAJOR)))
            for (i in 11..20) add(Position(i, "W$i", "", PositionCoords(0.5f, 0.5f), setOf(CardCategory.WANDS)))
            for (i in 21..30) add(Position(i, "C$i", "", PositionCoords(0.5f, 0.5f), setOf(CardCategory.CUPS)))
            for (i in 31..40) add(Position(i, "S$i", "", PositionCoords(0.5f, 0.5f), setOf(CardCategory.SWORDS)))
            for (i in 41..50) add(Position(i, "P$i", "", PositionCoords(0.5f, 0.5f), setOf(CardCategory.PENTACLES)))
            for (i in 51..78) add(Position(i, "A$i", "", PositionCoords(0.5f, 0.5f), CardCategory.ALL))
        }
        val seed = ByteArray(64) { i -> (i * 23 + 7).toByte() }
        val result = SilentFourActsEngine().shuffleAndAssign(initial, DrawSession(seed), positions, onlyUpright = false)

        assertEquals(78, result.assignments.size)
        assertEquals((1..78).toSet(), result.assignments.map { it.card.identity.id }.toSet())
    }
}
