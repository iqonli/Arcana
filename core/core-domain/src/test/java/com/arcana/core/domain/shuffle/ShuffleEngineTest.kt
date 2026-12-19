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

class ShuffleEngineTest {

    private fun build78Cards(): List<Card> {
        val list = mutableListOf<Card>()
        for (n in 0..21) {
            list.add(dummyCard("major_$n", Arcana.Major(n)))
        }
        for (suit in Suit.entries) {
            for (rank in Rank.entries) {
                list.add(dummyCard("${suit.name}_${rank.name}", Arcana.Minor(suit, rank)))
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
    fun initialDeckIsNaturalOrderAndAllUpright() {
        val deck = TarotDeckFactory.createInitialDeck(build78Cards())
        assertEquals(78, deck.size)
        assertEquals((1..78).toList(), deck.map { it.identity.id })
        assertTrue(deck.all { !it.isReversed })
    }

    @Test
    fun fullPipelinePreservesAllCardsAndRespectsOnlyUprightWithoutChangingRng() {
        val initial = TarotDeckFactory.createInitialDeck(build78Cards())
        val positions = (1..5).map { idx ->
            Position(idx, "P$idx", "", PositionCoords(0.5f, 0.5f))
        }
        val seed = ByteArray(64) { i -> (i * 7 + 3).toByte() }
        val engine = SilentFourActsEngine()

        val rNormal = engine.shuffleAndAssign(initial, DrawSession(seed), positions, onlyUpright = false)
        val rUpright = engine.shuffleAndAssign(initial, DrawSession(seed), positions, onlyUpright = true)

        assertEquals(78, rNormal.finalDeck.size)
        assertEquals((1..78).toSet(), rNormal.finalDeck.map { it.identity.id }.toSet())
        assertEquals(
            rNormal.finalDeck.map { it.identity.id to it.isReversed },
            rUpright.finalDeck.map { it.identity.id to it.isReversed },
        )
        assertTrue(rUpright.assignments.all { !it.effectiveReversed })
        assertTrue(rNormal.finalDeck.any { it.localState.orientationRevision >= 1 })
    }

    @Test
    fun perSlotDrawPoolScansTopDownWithoutReplacement() {
        val initial = TarotDeckFactory.createInitialDeck(build78Cards())
        val positions = listOf(
            Position(1, "Wands", "", PositionCoords(0.2f, 0.5f), setOf(CardCategory.WANDS)),
            Position(2, "Pentacles", "", PositionCoords(0.5f, 0.5f), setOf(CardCategory.PENTACLES)),
            Position(3, "Any", "", PositionCoords(0.8f, 0.5f), CardCategory.ALL),
        )
        val seed = ByteArray(64) { i -> (i * 13 + 11).toByte() }
        val result = SilentFourActsEngine().shuffleAndAssign(initial, DrawSession(seed), positions, onlyUpright = false)

        assertEquals(CardCategory.WANDS, result.assignments[0].card.identity.card.category)
        assertEquals(CardCategory.PENTACLES, result.assignments[1].card.identity.card.category)
        assertEquals(3, result.assignments.map { it.card.identity.id }.toSet().size)
        assertFalse(result.assignments[0].card.identity.id == result.assignments[2].card.identity.id)
    }
}
