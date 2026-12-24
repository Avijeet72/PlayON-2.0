package com.playon.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

class PlaylistRepository {
    suspend fun load(playlistUrl: String): List<TvChannel> = withContext(Dispatchers.IO) {
        val connection = (URL(playlistUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 30_000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "PlayON-Android/1.0")
            setRequestProperty("Accept", "*/*")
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
        var streamUrl: String? = null

        fun finishChannel() {
            val url = streamUrl
            if (name.isNotBlank() && !url.isNullOrBlank()) {
                channels += TvChannel(name, url, logo, group, tvgId)
            }
            name = ""
            logo = null
            group = "All channels"
            tvgId = null
            streamUrl = null
        }

        for (raw in lines) {
            val line = raw.trim().removePrefix("\uFEFF")
            when {
                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    finishChannel()
                    name = line.substringAfterLast(',', "").trim().ifBlank {
                        attribute(line, "tvg-name") ?: "Unknown channel"
                    }
                    logo = attribute(line, "tvg-logo")
                    group = attribute(line, "group-title") ?: "All channels"
                    tvgId = attribute(line, "tvg-id")
                }

                line.startsWith("#PLAYON-SOURCE:", ignoreCase = true) && name.isNotBlank() -> {
                    // PlayON master playlists store source URLs inside directives:
                    // #PLAYON-SOURCE:Server name|https://example/stream.m3u8
                    // Keep the first ranked source for now; playback fallback is a separate step.
                    if (streamUrl == null) {
                        val directive = line.substringAfter(':', "")
                        val candidate = directive.substringAfter('|', "").trim()
                        if (candidate.startsWith("http://", true) ||
                            candidate.startsWith("https://", true)
                        ) {
                            streamUrl = candidate
                        }
                    }
                }

                line.startsWith("http://", true) || line.startsWith("https://", true) -> {
                    if (name.isNotBlank() && streamUrl == null) streamUrl = line
                }
            }
        }
        finishChannel()
        return channels
    }

    private fun attribute(line: String, key: String): String? {
        val regex = Regex("""${'$'}{Regex.escape(key)}\\s*=\\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
        return regex.find(line)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
    }
}
