package com.arcana.core.domain.shuffle

import com.arcana.core.domain.model.Arcana
import com.arcana.core.domain.model.Card
import com.arcana.core.domain.model.CardCategory
import com.arcana.core.domain.model.Position
import com.arcana.core.domain.model.category
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

enum class ArcanaType {
    MAJOR,
    MINOR,
}

data class CardIdentity(
    val id: Int,
    val arcanaType: ArcanaType,
    val cardKey: String,
    val card: Card,
)

data class CardLocalState(
    val orientationRevision: Int = 0,
)

data class CardState(
    val identity: CardIdentity,
    val isReversed: Boolean,
    val localState: CardLocalState = CardLocalState(),
)

data class SpreadSlotAssignment(
    val slotIndex: Int,
    val card: CardState,
    val effectiveReversed: Boolean,
)

data class DrawResult(
    val finalDeck: List<CardState>,
    val assignments: List<SpreadSlotAssignment>,
)

/**
 * Single-draw session boundary. Owns a defensive copy of the session seed and the
 * single RNG shared by all five shuffle stages.
 */
class DrawSession(
    seed: ByteArray,
    val rng: Random = Sha512CounterDrbgRandom(seed),
) {
    private val _seed: ByteArray = seed.copyOf()

    val seed: ByteArray
        get() = _seed.copyOf()

    companion object {
        fun fromSecureRandom(bytes: Int = 64): DrawSession {
            val seed = ByteArray(bytes)
            SecureRandom().nextBytes(seed)
            return DrawSession(seed)
        }
    }
}

/**
 * Deterministic SHA-512 Counter DRBG consuming the full session seed (e.g. 64 bytes)
 * without truncating it to a 64-bit Long.
 */
class Sha512CounterDrbgRandom(seed: ByteArray) : Random() {
    private val seedCopy: ByteArray = seed.copyOf()
    private val digest: MessageDigest = MessageDigest.getInstance("SHA-512")
    private var counter: Long = 0L
    private var buffer: ByteArray = ByteArray(0)
    private var offset: Int = 0

    private fun refill() {
        digest.reset()
        digest.update(DOMAIN_TAG)
        digest.update(seedCopy)
        val ctrBytes = ByteBuffer.allocate(Long.SIZE_BYTES)
            .order(ByteOrder.BIG_ENDIAN)
            .putLong(counter++)
            .array()
        digest.update(ctrBytes)
        buffer = digest.digest()
        offset = 0
    }

    private fun nextByte(): Int {
        if (offset >= buffer.size) refill()
        return buffer[offset++].toInt() and 0xFF
    }

    override fun nextBits(bitCount: Int): Int {
        require(bitCount in 0..32) { "bitCount must be in 0..32" }
        if (bitCount == 0) return 0
        val value = nextInt()
        return value ushr (32 - bitCount)
    }

    override fun nextInt(): Int {
        val b0 = nextByte()
        val b1 = nextByte()
        val b2 = nextByte()
        val b3 = nextByte()
        return (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
    }

    override fun nextInt(until: Int): Int {
        require(until > 0) { "until must be positive: $until" }
        if ((until and (until - 1)) == 0) {
            // Power of two: exact without bias
            return ((nextInt().toLong() and 0xFFFFFFFFL) * until ushr 32).toInt()
        }
        // Rejection sampling to avoid modulo bias
        val uBound = until.toLong()
        val limit = (1L shl 32) - ((1L shl 32) % uBound)
        while (true) {
            val r = nextInt().toLong() and 0xFFFFFFFFL
            if (r < limit) {
                return (r % uBound).toInt()
            }
        }
    }

    private companion object {
        val DOMAIN_TAG = "Arcana/DRBG/SHA512/v1".toByteArray(Charsets.UTF_8)
    }
}

/**
 * Builds the fixed natural order deck (1..78), all upright, with zero randomness.
 */
object TarotDeckFactory {
    fun createInitialDeck(cards: List<Card>): List<CardState> =
        cards.mapIndexed { index, card ->
            CardState(
                identity = CardIdentity(
                    id = index + 1,
                    arcanaType = if (card.arcana is Arcana.Major) ArcanaType.MAJOR else ArcanaType.MINOR,
                    cardKey = card.id,
                    card = card,
                ),
                isReversed = false,
                localState = CardLocalState(),
            )
        }
}

data class OrientationEvolutionPolicy(
    val minFlips: Int = 1,
    val maxFlips: Int = 12,
)

private data class CardPhysicsState(
    var card: CardState,
    var x: Float,
    var y: Float,
    var vx: Float,
    var vy: Float,
    var angle: Float,
    var angularVelocity: Float,
)

/**
 * Executes the fixed five-stage shuffle pipeline using a single session RNG:
 * 1. Fisher-Yates (+ orientation evolution >= 1 flip)
 * 2. 2D physical water wash (+ turning / guaranteed >= 1 flip)
 * 3. Overhand / Hindu strip shuffle (+ packet flip / guaranteed >= 1 flip)
 * 4. Three-way cut (+ orientation evolution >= 1 flip)
 * 5. Final Fisher-Yates (+ orientation evolution >= 1 flip)
 */
class SilentFourActsEngine {

    fun shuffleAndAssign(
        initialDeck: List<CardState>,
        session: DrawSession,
        positions: List<Position>,
        onlyUpright: Boolean,
    ): DrawResult {
        require(initialDeck.isNotEmpty()) { "Deck cannot be empty" }
        require(positions.size in 1..initialDeck.size) {
            "Position count ${positions.size} must be in 1..${initialDeck.size}"
        }

        val rng = session.rng
        val deck = initialDeck.toMutableList()

        // Stage 1: First Fisher-Yates
        stageFisherYates(deck, rng, OrientationEvolutionPolicy(minFlips = 1, maxFlips = 12))

        // Stage 2: 2D physical water wash
        stageWaterWash(deck, rng)

        // Stage 3: Overhand / Hindu strip shuffle
        stageOverhandStrip(deck, rng)

        // Stage 4: Three-way cut
        stageThreeWayCut(deck, rng)

        // Stage 5: Final Fisher-Yates (deck order is frozen right after this)
        stageFisherYates(deck, rng, OrientationEvolutionPolicy(minFlips = 1, maxFlips = 12))

        val frozenDeck = deck.toList()
        val assignments = drawForPositions(frozenDeck, positions, onlyUpright)

        return DrawResult(
            finalDeck = frozenDeck,
            assignments = assignments,
        )
    }

    /**
     * For each position in order (1..N), scan the remaining frozen deck from the top
     * and take the first card matching that position's allowedCategories (no replacement).
     */
    private fun drawForPositions(
        frozenDeck: List<CardState>,
        positions: List<Position>,
        onlyUpright: Boolean,
    ): List<SpreadSlotAssignment> {
        val remaining = frozenDeck.toMutableList()
        return positions.sortedBy { it.index }.map { position ->
            val allowed = position.allowedCategories.ifEmpty { CardCategory.ALL }
            val matchIndex = remaining.indexOfFirst { it.identity.card.category in allowed }
            require(matchIndex >= 0) {
                "No remaining card matches draw pool for position ${position.index}"
            }
            val card = remaining.removeAt(matchIndex)
            SpreadSlotAssignment(
                slotIndex = position.index,
                card = card,
                effectiveReversed = if (onlyUpright) false else card.isReversed,
            )
        }
    }

    private fun stageFisherYates(
        deck: MutableList<CardState>,
        rng: Random,
        policy: OrientationEvolutionPolicy,
    ) {
        for (i in deck.lastIndex downTo 1) {
            val j = rng.nextInt(i + 1)
            val tmp = deck[i]
            deck[i] = deck[j]
            deck[j] = tmp
        }
        evolveOrientations(deck, rng, policy)
    }

    private fun stageWaterWash(deck: MutableList<CardState>, rng: Random) {
        val bounds = 100f
        val dt = 0.02f
        val stepsPerRound = 12
        val twoPi = (2.0 * PI).toFloat()
        val piF = PI.toFloat()

        val rounds = 2 + rng.nextInt(4) // 2..5
        val flipProb = 0.15f + rng.nextFloat() * 0.20f // 0.15..0.35

        val phys = deck.map { card ->
            CardPhysicsState(
                card = card,
                x = 5f + rng.nextFloat() * (bounds - 10f),
                y = 5f + rng.nextFloat() * (bounds - 10f),
                vx = -20f + rng.nextFloat() * 40f,
                vy = -20f + rng.nextFloat() * 40f,
                angle = rng.nextFloat() * twoPi,
                angularVelocity = -4f + rng.nextFloat() * 8f,
            )
        }.toMutableList()

        var flips = 0
        repeat(rounds) {
            val cx = 25f + rng.nextFloat() * 50f
            val cy = 25f + rng.nextFloat() * 50f
            val swirl = (if (rng.nextBoolean()) 1f else -1f) * (8f + rng.nextFloat() * 10f)

            repeat(stepsPerRound) {
                for (p in phys) {
                    val dx = p.x - cx
                    val dy = p.y - cy
                    val dist = sqrt(dx * dx + dy * dy) + 1f
                    val fx = (-dy / dist) * swirl + (-3f + rng.nextFloat() * 6f)
                    val fy = (dx / dist) * swirl + (-3f + rng.nextFloat() * 6f)

                    p.vx = (p.vx + fx * dt) * 0.985f
                    p.vy = (p.vy + fy * dt) * 0.985f
                    p.x += p.vx * dt
                    p.y += p.vy * dt

                    if (p.x < 0f) {
                        p.x = -p.x
                        p.vx = -p.vx * 0.8f
                    } else if (p.x > bounds) {
                        p.x = 2f * bounds - p.x
                        p.vx = -p.vx * 0.8f
                    }
                    if (p.y < 0f) {
                        p.y = -p.y
                        p.vy = -p.vy * 0.8f
                    } else if (p.y > bounds) {
                        p.y = 2f * bounds - p.y
                        p.vy = -p.vy * 0.8f
                    }

                    p.angle += p.angularVelocity * dt
                }
            }

            for (p in phys) {
                if (abs(p.angle) > piF && rng.nextFloat() < flipProb) {
                    p.card = flipCard(p.card)
                    p.angle = 0f
                    flips++
                }
            }
        }

        if (flips == 0) {
            val pick = rng.nextInt(phys.size)
            phys[pick].card = flipCard(phys[pick].card)
        }

        val projAngle = rng.nextFloat() * twoPi
        val px = cos(projAngle)
        val py = sin(projAngle)

        phys.sortWith(
            compareBy<CardPhysicsState> { it.x * px + it.y * py }
                .thenBy { it.card.identity.id },
        )

        for (i in deck.indices) {
            deck[i] = phys[i].card
        }
    }

    private fun stageOverhandStrip(deck: MutableList<CardState>, rng: Random) {
        val n = deck.size
        val rounds = 3 + rng.nextInt(5) // 3..7
        var flips = 0

        val result = ArrayList<CardState>(n)
        repeat(rounds) {
            result.clear()
            var idx = 0
            while (idx < n) {
                val chunk = minOf(3 + rng.nextInt(10), n - idx) // 3..12
                val flipPacket = rng.nextFloat() < 0.25f
                if (flipPacket) {
                    for (k in idx + chunk - 1 downTo idx) {
                        result.add(flipCard(deck[k]))
                        flips++
                    }
                } else {
                    for (k in idx until idx + chunk) {
                        result.add(deck[k])
                    }
                }
                idx += chunk
            }
            result.reverse()
            for (i in 0 until n) {
                deck[i] = result[i]
            }
        }

        if (flips == 0) {
            val pick = rng.nextInt(n)
            deck[pick] = flipCard(deck[pick])
        }
    }

    private fun stageThreeWayCut(deck: MutableList<CardState>, rng: Random) {
        val n = deck.size
        if (n < 3) {
            evolveOrientations(deck, rng, OrientationEvolutionPolicy(minFlips = 1, maxFlips = n))
            return
        }
        val c1 = 1 + rng.nextInt(n - 2)
        val c2 = (c1 + 1) + rng.nextInt(n - 1 - c1)

        val seg0 = deck.subList(0, c1).toList()
        val seg1 = deck.subList(c1, c2).toList()
        val seg2 = deck.subList(c2, n).toList()
        val segs = listOf(seg0, seg1, seg2)

        val order = THREE_CUT_PERMS[rng.nextInt(THREE_CUT_PERMS.size)]
        deck.clear()
        for (idx in order) {
            deck.addAll(segs[idx])
        }

        evolveOrientations(deck, rng, OrientationEvolutionPolicy(minFlips = 1, maxFlips = minOf(6, n)))
    }

    private fun evolveOrientations(
        deck: MutableList<CardState>,
        rng: Random,
        policy: OrientationEvolutionPolicy,
    ) {
        val n = deck.size
        val minF = policy.minFlips.coerceIn(1, n)
        val maxF = policy.maxFlips.coerceIn(minF, n)
        val flipCount = minF + rng.nextInt(maxF - minF + 1)

        val indices = IntArray(n) { it }
        for (i in 0 until flipCount) {
            val j = i + rng.nextInt(n - i)
            val tmp = indices[i]
            indices[i] = indices[j]
            indices[j] = tmp
            val targetIdx = indices[i]
            deck[targetIdx] = flipCard(deck[targetIdx])
        }
    }

    private fun flipCard(card: CardState): CardState = card.copy(
        isReversed = !card.isReversed,
        localState = card.localState.copy(
            orientationRevision = card.localState.orientationRevision + 1,
        ),
    )

    private companion object {
        val THREE_CUT_PERMS = arrayOf(
            intArrayOf(0, 1, 2),
            intArrayOf(0, 2, 1),
            intArrayOf(1, 0, 2),
            intArrayOf(1, 2, 0),
            intArrayOf(2, 0, 1),
            intArrayOf(2, 1, 0),
        )
    }
}
