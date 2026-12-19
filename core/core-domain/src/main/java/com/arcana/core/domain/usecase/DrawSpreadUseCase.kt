package com.arcana.core.domain.usecase

import com.arcana.core.domain.model.Card
import com.arcana.core.domain.model.DrawnCard
import com.arcana.core.domain.model.Orientation
import com.arcana.core.domain.model.Spread
import com.arcana.core.domain.repository.CardRepository
import com.arcana.core.domain.shuffle.DrawSession
import com.arcana.core.domain.shuffle.SilentFourActsEngine
import com.arcana.core.domain.shuffle.TarotDeckFactory
import javax.inject.Inject

class DrawSpreadUseCase @Inject constructor(
    private val cardRepository: CardRepository,
) {
    private val engine = SilentFourActsEngine()

    suspend operator fun invoke(
        spread: Spread,
        allowReversed: Boolean = true,
        session: DrawSession? = null,
    ): List<DrawnCard> {
        val cards: List<Card> = cardRepository.getAllCards()
        require(cards.size >= spread.cardCount) {
            "Deck size ${cards.size} smaller than spread size ${spread.cardCount}"
        }
        val activeSession = session ?: DrawSession.fromSecureRandom()
        val initialDeck = TarotDeckFactory.createInitialDeck(cards)
        val result = engine.shuffleAndAssign(
            initialDeck = initialDeck,
            session = activeSession,
            positions = spread.positions,
            onlyUpright = !allowReversed,
        )
        return result.assignments.map { assignment ->
            DrawnCard(
                card = assignment.card.identity.card,
                orientation = if (assignment.effectiveReversed) Orientation.REVERSED else Orientation.UPRIGHT,
                positionIndex = assignment.slotIndex,
            )
        }
    }
}
