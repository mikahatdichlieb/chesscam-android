package io.github.mikahatdichlieb.chesscam.data

import io.github.mikahatdichlieb.chesscam.chess.Game
import io.github.mikahatdichlieb.chesscam.chess.START_FEN
import io.github.mikahatdichlieb.chesscam.chess.gameOf
import io.github.mikahatdichlieb.chesscam.chess.makeBoard
import io.github.mikahatdichlieb.chesscam.chess.makePgn
import io.github.mikahatdichlieb.chesscam.chess.parseMoveText
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// A saved game: its id (when it started, in ms since the epoch), the game, and its PGN tags
class SavedGame(val id: Long, val game: Game, val tags: Map<String, String>) {
    val moveCount: Int get() = makeBoard(game.moves, game.start).history.size
}

private val TAG = Regex("""^\[(\w+) "((?:[^"\\]|\\.)*)"]$""")
private val EMT = Regex("""\[%emt (\d+):(\d+):(\d+)]""")

// Games as plain PGN files in app-private storage, one per game, rewritten after every move so a crash loses nothing.
// The PGN is already the export format, and nothing else needs querying, so there is no database.
class GameStore(private val dir: File) {
    fun file(id: Long): File = File(dir, "$id.pgn")

    fun pgn(id: Long): String = file(id).readText()

    fun save(id: Long, game: Game) {
        dir.mkdirs()
        val date = SimpleDateFormat("yyyy.MM.dd", Locale.ROOT).format(Date(id))
        // Written whole, then moved over the old file, so a crash mid-write leaves the last good copy
        val temp = File(dir, "$id.pgn.tmp")
        temp.writeText(makePgn(game, mapOf("Date" to date)))
        check(temp.renameTo(file(id))) { "Unable to save the game" }
    }

    fun delete(id: Long) {
        file(id).delete()
    }

    // Saved games, newest first; files that can't be read are skipped
    fun list(): List<SavedGame> = dir.listFiles { f -> f.name.endsWith(".pgn") }.orEmpty()
        .mapNotNull { it.name.removeSuffix(".pgn").toLongOrNull()?.let(::load) }
        .sortedByDescending { it.id }

    fun load(id: Long): SavedGame? = runCatching { parse(id, pgn(id)) }.getOrNull()

    // The game back from its PGN: the tags, the moves from the start position (FEN tag), and the times, from the
    // [%emt] of each move
    private fun parse(id: Long, pgn: String): SavedGame {
        val lines = pgn.lines()
        val tags = lines.mapNotNull { TAG.matchEntire(it.trim()) }
            .associate { it.groupValues[1] to it.groupValues[2].replace("\\\"", "\"").replace("\\\\", "\\") }
        val moveText = lines.filterNot { TAG.matches(it.trim()) }.joinToString("\n")
        val board = makeBoard(moveText, tags["FEN"] ?: START_FEN)
        // A game cut short at an illegal move would lose the rest when it is saved again, so the file is left alone
        val sans = parseMoveText(moveText)
        require(board.history.size == sans.size) { "Illegal move ${sans[board.history.size]} in game $id" }
        var total = 0.0
        val times = EMT.findAll(moveText).map { match ->
            val (h, m, s) = match.destructured
            total += (h.toLong() * 3600 + m.toLong() * 60 + s.toLong()) * 1000.0
            total
        }.take(board.history.size).toList()
        return SavedGame(id, gameOf(board, times), tags)
    }
}
