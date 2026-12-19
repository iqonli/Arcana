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

enum class ShuffleStage {
    FISHER_YATES_1,
    STOCHASTIC_2D_FLOW,
    OVERHAND_STRIP,
    THREE_WAY_CUT,
    FISHER_YATES_FINAL,
}

data class ShuffleStageSnapshot(
    val stage: ShuffleStage,
    val flipsCount: Int,
    val deckSnapshot: List<CardState>,
)

fun interface StageObserver {
    fun onStageCompleted(snapshot: ShuffleStageSnapshot)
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
 * Single-draw session boundary.
 *
 * Production callers always pass only [seed], so the session RNG is strictly derived
 * from [seed] and can never mismatch it. Tests may use [forTesting] to inject a
 * recording/controlled PRNG.
 */
class DrawSession private constructor(
    seed: ByteArray,
    val rng: Random,
) {
    private val _seed: ByteArray = seed.copyOf()

    val seed: ByteArray
        get() = _seed.copyOf()

    constructor(seed: ByteArray) : this(
        seed = seed.copyOf(),
        rng = Sha512CounterDrbgRandom(seed),
    )

    companion object {
        fun fromSecureRandom(bytes: Int = 64): DrawSession {
            val seed = ByteArray(bytes)
            SecureRandom().nextBytes(seed)
            return DrawSession(seed)
        }

        internal fun forTesting(seed: ByteArray, rng: Random): DrawSession =
            DrawSession(seed = seed.copyOf(), rng = rng)
    }
}

/**
 * Custom project-specific deterministic PRNG backed by SHA-512 in counter mode.
 * Consumes the full session seed (e.g. 64 bytes) without truncating it to a 64-bit Long,
 * and uses rejection sampling in [nextInt] to avoid modulo bias.
 *
 * Note: this is a lightweight custom counter generator, not a NIST SP 800-90A DRBG.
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
        return nextInt() ushr (32 - bitCount)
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
            return ((nextInt().toLong() and 0xFFFFFFFFL) * until ushr 32).toInt()
        }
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
        val DOMAIN_TAG = "Arcana/PRNG/SHA512-CTR/v1".toByteArray(Charsets.UTF_8)
    }
}

/**
 * Builds the fixed natural order deck (1..78), all upright, with zero randomness.
 * Uses a canonical ID table so initial card numbering never depends on Repository
 * query order.
 */
object TarotDeckFactory {

    val CANONICAL_CARD_IDS: List<String> = listOf(
        "major_00_fool", "major_01_magician", "major_02_high_priestess", "major_03_empress",
        "major_04_emperor", "major_05_hierophant", "major_06_lovers", "major_07_chariot",
        "major_08_strength", "major_09_hermit", "major_10_wheel", "major_11_justice",
        "major_12_hanged_man", "major_13_death", "major_14_temperance", "major_15_devil",
        "major_16_tower", "major_17_star", "major_18_moon", "major_19_sun",
        "major_20_judgement", "major_21_world",
        "wands_01_ace", "wands_02", "wands_03", "wands_04", "wands_05", "wands_06",
        "wands_07", "wands_08", "wands_09", "wands_10",
        "wands_page", "wands_knight", "wands_queen", "wands_king",
        "cups_01_ace", "cups_02", "cups_03", "cups_04", "cups_05", "cups_06",
        "cups_07", "cups_08", "cups_09", "cups_10",
        "cups_page", "cups_knight", "cups_queen", "cups_king",
        "swords_01_ace", "swords_02", "swords_03", "swords_04", "swords_05", "swords_06",
        "swords_07", "swords_08", "swords_09", "swords_10",
        "swords_page", "swords_knight", "swords_queen", "swords_king",
        "pentacles_01_ace", "pentacles_02", "pentacles_03", "pentacles_04", "pentacles_05", "pentacles_06",
        "pentacles_07", "pentacles_08", "pentacles_09", "pentacles_10",
        "pentacles_page", "pentacles_knight", "pentacles_queen", "pentacles_king",
    )

    private val CANONICAL_INDEX: Map<String, Int> =
        CANONICAL_CARD_IDS.withIndex().associate { (idx, id) -> id to (idx + 1) }

    fun createInitialDeck(cards: List<Card>): List<CardState> {
        val byId = cards.associateBy { it.id }
        val allCanonicalPresent = CANONICAL_CARD_IDS.all { it in byId }
        val orderedCards: List<Pair<Int, Card>> = if (allCanonicalPresent && cards.size == CANONICAL_CARD_IDS.size) {
            CANONICAL_CARD_IDS.mapIndexed { idx, key -> (idx + 1) to byId.getValue(key) }
        } else {
            // Fallback for custom/test decks whose IDs differ from the canonical 78 set
            cards.sortedBy { CANONICAL_INDEX[it.id] ?: Int.MAX_VALUE }
                .mapIndexed { idx, card -> (idx + 1) to card }
        }
        return orderedCards.map { (id, card) ->
            CardState(
                identity = CardIdentity(
                    id = id,
                    arcanaType = if (card.arcana is Arcana.Major) ArcanaType.MAJOR else ArcanaType.MINOR,
                    cardKey = card.id,
                    card = card,
                ),
                isReversed = false,
                localState = CardLocalState(),
            )
        }
    }
}

/**
 * Bipartite maximum matching helper (Kuhn's augmenting-path algorithm) guaranteeing
 * that if a valid card-pool assignment exists, it is always found.
 */
object CardPoolMatcher {
    private val STANDARD_COUNTS: Map<CardCategory, Int> = mapOf(
        CardCategory.MAJOR to 22,
        CardCategory.WANDS to 14,
        CardCategory.CUPS to 14,
        CardCategory.SWORDS to 14,
        CardCategory.PENTACLES to 14,
    )

    fun canSatisfyStandardDeck(positions: List<Position>): Boolean {
        val poolCategories = ArrayList<CardCategory>(78)
        for ((category, count) in STANDARD_COUNTS) {
            repeat(count) { poolCategories.add(category) }
        }
        val slotAllowed = positions.map { it.allowedCategories.ifEmpty { CardCategory.ALL } }
        return hasFullMatching(slotAllowed, poolCategories)
    }

    fun hasFullMatching(
        slotAllowed: List<Set<CardCategory>>,
        remainingCategories: List<CardCategory>,
    ): Boolean {
        if (slotAllowed.isEmpty()) return true
        if (slotAllowed.size > remainingCategories.size) return false

        val numSlots = slotAllowed.size
        val numCards = remainingCategories.size
        val cardMatch = IntArray(numCards) { -1 }

        // Build adjacency lists restricted to matching categories
        val adj = Array(numSlots) { s ->
            val allowed = slotAllowed[s]
            val matches = IntArray(numCards)
            var count = 0
            for (c in 0 until numCards) {
                if (remainingCategories[c] in allowed) {
                    matches[count++] = c
                }
            }
            matches.copyOf(count)
        }

        // Fast fail if any slot has zero candidates
        if (adj.any { it.isEmpty() }) return false

        fun dfs(slot: Int, visited: BooleanArray): Boolean {
            for (cardIdx in adj[slot]) {
                if (visited[cardIdx]) continue
                visited[cardIdx] = true
                if (cardMatch[cardIdx] == -1 || dfs(cardMatch[cardIdx], visited)) {
                    cardMatch[cardIdx] = slot
                    return true
                }
            }
            return false
        }

        for (slot in 0 until numSlots) {
            val visited = BooleanArray(numCards)
            if (!dfs(slot, visited)) return false
        }
        return true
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
 * 2. 2D stochastic dynamics perturbation (+ angle-normalized turning / >= 1 flip)
 * 3. Overhand / Hindu strip shuffle (+ packet flip / >= 1 flip)
 * 4. Three-way cut (+ orientation evolution >= 1 flip)
 * 5. Final Fisher-Yates (+ orientation evolution >= 1 flip)
 *
 * Note: Stage 2 models a lightweight 2D velocity/vortex perturbation with boundary
 * damping and random-axis linear projection (without card-to-card collision resolution).
 * Final permutation fairness is guaranteed by Stage 5.
 */
class SilentFourActsEngine {

    fun shuffleAndAssign(
        initialDeck: List<CardState>,
        session: DrawSession,
        positions: List<Position>,
        onlyUpright: Boolean,
        stageObserver: StageObserver? = null,
    ): DrawResult {
        require(initialDeck.isNotEmpty()) { "Deck cannot be empty" }
        require(positions.size in 1..initialDeck.size) {
            "Position count ${positions.size} must be in 1..${initialDeck.size}"
        }

        val rng = session.rng
        val deck = initialDeck.toMutableList()

        // Stage 1: First Fisher-Yates
        val f1 = stageFisherYates(deck, rng, OrientationEvolutionPolicy(minFlips = 1, maxFlips = 12))
        stageObserver?.onStageCompleted(ShuffleStageSnapshot(ShuffleStage.FISHER_YATES_1, f1, deck.toList()))

        // Stage 2: 2D stochastic dynamics perturbation
        val f2 = stageStochastic2DFlow(deck, rng)
        stageObserver?.onStageCompleted(ShuffleStageSnapshot(ShuffleStage.STOCHASTIC_2D_FLOW, f2, deck.toList()))

        // Stage 3: Overhand / Hindu strip shuffle
        val f3 = stageOverhandStrip(deck, rng)
        stageObserver?.onStageCompleted(ShuffleStageSnapshot(ShuffleStage.OVERHAND_STRIP, f3, deck.toList()))

        // Stage 4: Three-way cut
        val f4 = stageThreeWayCut(deck, rng)
        stageObserver?.onStageCompleted(ShuffleStageSnapshot(ShuffleStage.THREE_WAY_CUT, f4, deck.toList()))

        // Stage 5: Final Fisher-Yates (deck order is frozen right after this)
        val f5 = stageFinalFisherYates(deck, rng)
        stageObserver?.onStageCompleted(ShuffleStageSnapshot(ShuffleStage.FISHER_YATES_FINAL, f5, deck.toList()))

        val frozenDeck = deck.toList()
        val assignments = drawForPositions(frozenDeck, positions, onlyUpright)

        return DrawResult(
            finalDeck = frozenDeck,
            assignments = assignments,
        )
    }

    /**
     * Scans from the top of the remaining frozen deck for each position in order (1..N),
     * selecting the FIRST matching card that still preserves a valid bipartite matching
     * for all remaining positions (no replacement).
     */
    private fun drawForPositions(
        frozenDeck: List<CardState>,
        positions: List<Position>,
        onlyUpright: Boolean,
    ): List<SpreadSlotAssignment> {
        val sortedPositions = positions.sortedBy { it.index }
        val remainingCards = frozenDeck.toMutableList()
        val remainingCats = frozenDeck.map { it.identity.card.category }.toMutableList()
        val allAllowed = sortedPositions.map { it.allowedCategories.ifEmpty { CardCategory.ALL } }

        require(CardPoolMatcher.hasFullMatching(allAllowed, remainingCats)) {
            "No valid card-pool assignment exists for this spread configuration."
        }

        return sortedPositions.mapIndexed { idx, position ->
            val allowed = allAllowed[idx]
            val tailAllowed = allAllowed.subList(idx + 1, allAllowed.size)
            var chosenIndex = -1

            for (c in remainingCards.indices) {
                if (remainingCats[c] !in allowed) continue
                if (tailAllowed.isEmpty()) {
                    chosenIndex = c
                    break
                }
                val candidateCats = ArrayList<CardCategory>(remainingCats.size - 1)
                for (k in remainingCats.indices) {
                    if (k != c) candidateCats.add(remainingCats[k])
                }
                if (CardPoolMatcher.hasFullMatching(tailAllowed, candidateCats)) {
                    chosenIndex = c
                    break
                }
            }

            require(chosenIndex >= 0) {
                "No remaining card matches draw pool for position ${position.index}"
            }

            val card = remainingCards.removeAt(chosenIndex)
            remainingCats.removeAt(chosenIndex)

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
    ): Int {
        for (i in deck.lastIndex downTo 1) {
            val j = rng.nextInt(i + 1)
            val tmp = deck[i]
            deck[i] = deck[j]
            deck[j] = tmp
        }
        return evolveOrientations(deck, rng, policy)
    }

    private fun stageStochastic2DFlow(deck: MutableList<CardState>, rng: Random): Int {
        val bounds = 100f
        val dt = 0.02f
        val stepsPerRound = 12
        val piF = PI.toFloat()
        val twoPi = 2f * piF

        val rounds = 2 + rng.nextInt(4) // 2..5
        val flipProb = 0.15f + rng.nextFloat() * 0.20f // 0.15..0.35

        val phys = deck.map { card ->
            CardPhysicsState(
                card = card,
                x = 5f + rng.nextFloat() * (bounds - 10f),
                y = 5f + rng.nextFloat() * (bounds - 10f),
                vx = -20f + rng.nextFloat() * 40f,
                vy = -20f + rng.nextFloat() * 40f,
                angle = normalizeAngle(rng.nextFloat() * twoPi - piF),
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

                    p.angle = normalizeAngle(p.angle + p.angularVelocity * dt)
                }
            }

            for (p in phys) {
                if (abs(p.angle) > piF * 0.5f && rng.nextFloat() < flipProb) {
                    p.card = flipCard(p.card)
                    p.angle = 0f
                    flips++
                }
            }
        }

        if (flips == 0) {
            val pick = rng.nextInt(phys.size)
            phys[pick].card = flipCard(phys[pick].card)
            flips = 1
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
        return flips
    }

    private fun normalizeAngle(angleRad: Float): Float {
        val piF = PI.toFloat()
        val twoPi = 2f * piF
        var a = angleRad % twoPi
        if (a > piF) a -= twoPi
        if (a < -piF) a += twoPi
        return a
    }

    private fun stageOverhandStrip(deck: MutableList<CardState>, rng: Random): Int {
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
            flips = 1
        }
        return flips
    }

    private fun stageThreeWayCut(deck: MutableList<CardState>, rng: Random): Int {
        val n = deck.size
        if (n < 3) {
            return evolveOrientations(deck, rng, OrientationEvolutionPolicy(minFlips = 1, maxFlips = n))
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

        return evolveOrientations(deck, rng, OrientationEvolutionPolicy(minFlips = 1, maxFlips = minOf(6, n)))
    }

    private fun stageFinalFisherYates(
        deck: MutableList<CardState>,
        rng: Random,
    ): Int {
        for (i in deck.lastIndex downTo 1) {
            val j = rng.nextInt(i + 1)
            val tmp = deck[i]
            deck[i] = deck[j]
            deck[j] = tmp
        }
        var flips = 0
        for (i in deck.indices) {
            if (rng.nextBoolean()) {
                deck[i] = flipCard(deck[i])
                flips++
            }
        }
        if (flips == 0) {
            val pick = rng.nextInt(deck.size)
            deck[pick] = flipCard(deck[pick])
            flips = 1
        }
        return flips
    }

    private fun evolveOrientations(
        deck: MutableList<CardState>,
        rng: Random,
        policy: OrientationEvolutionPolicy,
    ): Int {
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
        return flipCount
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
