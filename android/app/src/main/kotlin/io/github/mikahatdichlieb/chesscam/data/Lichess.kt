package io.github.mikahatdichlieb.chesscam.data

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// Imports a game into Lichess anonymously, so it needs no login, and returns the game's page, as the web app does.
// The app's only network request, made when the user asks for it. Blocks, so call it off the main thread.
fun importToLichess(pgn: String): String {
    val connection = URL("https://lichess.org/api/import").openConnection() as HttpURLConnection
    try {
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        connection.outputStream.use { it.write("pgn=${URLEncoder.encode(pgn, "UTF-8")}".toByteArray()) }
        val code = connection.responseCode
        if (code !in 200..299) {
            // e.g. 429 when too many games were imported in a short time
            throw IOException("Lichess answered $code")
        }
        return JSONObject(connection.inputStream.bufferedReader().readText()).getString("url")
    } finally {
        connection.disconnect()
    }
}
