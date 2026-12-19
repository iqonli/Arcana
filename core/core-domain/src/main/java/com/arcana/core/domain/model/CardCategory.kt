package com.arcana.core.domain.model

/**
 * Draw-pool category matching the five filter categories in the Card Library.
 */
enum class CardCategory {
    MAJOR,
    WANDS,
    CUPS,
    SWORDS,
    PENTACLES;

    companion object {
        val ALL: Set<CardCategory> = entries.toSet()

        fun encode(categories: Set<CardCategory>): String? {
            if (categories.isEmpty() || categories.size == entries.size) return null
            return entries.filter { it in categories }.joinToString(",") { it.name }
        }

        fun decode(raw: String?): Set<CardCategory> {
            if (raw.isNullOrBlank()) return ALL
            val parsed = raw.split(",")
                .mapNotNull { token -> runCatching { valueOf(token.trim()) }.getOrNull() }
                .toSet()
            return parsed.ifEmpty { ALL }
        }
    }
}

val Card.category: CardCategory
    get() = when (val a = arcana) {
        is Arcana.Major -> CardCategory.MAJOR
        is Arcana.Minor -> when (a.suit) {
            Suit.WANDS -> CardCategory.WANDS
            Suit.CUPS -> CardCategory.CUPS
            Suit.SWORDS -> CardCategory.SWORDS
            Suit.PENTACLES -> CardCategory.PENTACLES
        }
    }
