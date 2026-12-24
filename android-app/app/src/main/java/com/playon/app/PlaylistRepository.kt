package com.playon.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

class PlaylistRepository {
    suspend fun load(playlistUrl: String): List<TvChannel> = withContext(Dispatchers.IO) {
        val connection = (URL(playlistUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 20_000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "PlayON-Android/1.0")
            instanceFollowRedirects = true
        }
        try {
            val status = connection.responseCode
            if (status !in 200..299) error("Playlist server returned HTTP $status")
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                parse(reader.readLines())
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun parse(lines: List<String>): List<TvChannel> {
        val channels = mutableListOf<TvChannel>()
        var name = ""
        var logo: String? = null
        var group = "All channels"
        var tvgId: String? = null
        for (raw in lines) {
            val line = raw.trim()
            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                name = line.substringAfterLast(',', "").trim().ifBlank { "Unknown channel" }
                logo = attribute(line, "tvg-logo")
                group = attribute(line, "group-title") ?: "All channels"
                tvgId = attribute(line, "tvg-id")
            } else if (line.isNotBlank() && !line.startsWith("#") && name.isNotBlank()) {
                if (line.startsWith("http://", true) || line.startsWith("https://", true)) {
                    channels += TvChannel(name, line, logo, group, tvgId)
                }
                name = ""
                logo = null
                group = "All channels"
                tvgId = null
            }
        }
        return channels
    }

    private fun attribute(line: String, key: String): String? {
        val regex = Regex("""${Regex.escape(key)}\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
        return regex.find(line)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
    }
}
