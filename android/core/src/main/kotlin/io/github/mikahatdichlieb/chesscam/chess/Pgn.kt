// Ported from @chesscam/recorder 0.4.2, src/rules/pgn.ts (MIT, © 2026 ChessCam; see THIRD_PARTY_NOTICES.txt).
package io.github.mikahatdichlieb.chesscam.chess

private val COMMENT = Regex("\\{[^}]*\\}")
private val LINE_COMMENT = Regex(";[^\\n]*")
private val VARIATION = Regex("\\([^()]*\\)")
private val MOVE_NUMBER = Regex("^\\d+\\.+")
private val NAG = Regex("^\\$\\d+$")
private val RESULTS = setOf("*", "1-0", "0-1", "1/2-1/2")

// The SAN in PGN move text, e.g. "1. e4 e5 2. Nf3" or "1...e5", skipping move numbers, comments, variations, NAGs
// and the result
fun parseMoveText(text: String): List<String> {
    // Comments and variations removed first, as they can hold spaces; variations can nest
    var stripped = text.replace(COMMENT, " ").replace(LINE_COMMENT, " ")
    var previous = ""
    while (previous != stripped) {
        previous = stripped
        stripped = stripped.replace(VARIATION, " ")
    }
    return stripped.split(Regex("\\s+")).map { it.replace(MOVE_NUMBER, "") }
        .filter { it.isNotEmpty() && !NAG.matches(it) && it !in RESULTS }
}

fun makeOutcome(outcome: Outcome?): String = when {
    outcome == null -> "*"
    outcome.winner == null -> "1/2-1/2"
    outcome.winner == Color.WHITE -> "1-0"
    else -> "0-1"
}

// Seconds as H:MM:SS, for [%emt] and [%clk]
fun makeClock(seconds: Double): String {
    val whole = maxOf(0L, Math.round(seconds))
    return String.format(java.util.Locale.ROOT, "%d:%02d:%02d", whole / 3600, (whole / 60) % 60, whole % 60)
}

// A move, with a comment after it, without braces
class PgnMove(val san: String, val comment: String? = null)

// A PGN: the tags in order, a blank line, then the moves numbered from `fullmoves` with `turn` to play first, and the
// result
fun writePgn(headers: Map<String, String>, moves: List<PgnMove>, turn: Color, fullmoves: Int, result: String): String {
    val lines = headers.map { (key, value) -> "[$key \"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\"]" }
    val tokens = ArrayList<String>()
    var white = turn == Color.WHITE
    var number = fullmoves
    moves.forEachIndexed { index, move ->
        if (white) {
            tokens.add("$number.")
        } else if (index == 0) {
            tokens.add("$number...")
        }
        tokens.add(move.san)
        move.comment?.let { tokens.add("{ $it }") }
        if (!white) number += 1
        white = !white
    }
    tokens.add(result)
    return "${lines.joinToString("\n")}\n\n${tokens.joinToString(" ")}\n"
}
