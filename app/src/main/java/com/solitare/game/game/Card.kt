package com.solitare.game.game

/**
 * Suit of a playing card. Red suits are Hearts and Diamonds.
 */
enum class Suit(val symbol: String, val isRed: Boolean) {
    HEARTS("♥", true),
    DIAMONDS("♦", true),
    CLUBS("♣", false),
    SPADES("♠", false)
}

/**
 * Rank from Ace (1) through King (13).
 */
enum class Rank(val label: String, val value: Int) {
    ACE("A", 1),
    TWO("2", 2),
    THREE("3", 3),
    FOUR("4", 4),
    FIVE("5", 5),
    SIX("6", 6),
    SEVEN("7", 7),
    EIGHT("8", 8),
    NINE("9", 9),
    TEN("10", 10),
    JACK("J", 11),
    QUEEN("Q", 12),
    KING("K", 13)
}

/**
 * Immutable card identity with mutable face-up state for play.
 */
data class Card(
    val suit: Suit,
    val rank: Rank,
    val faceUp: Boolean = false
) {
    val isRed: Boolean get() = suit.isRed
    val id: String get() = "${rank.name}_${suit.name}"

    fun flip(up: Boolean = !faceUp): Card = copy(faceUp = up)

    override fun toString(): String = "${rank.label}${suit.symbol}${if (faceUp) "" else "↓"}"
}
