package com.playon.app

import java.net.HttpURLConnection
import java.net.URL

class PlaylistRepository {
    fun load(playlistUrl: String): List<TvChannel> {
        val connection = (URL(playlistUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 35_000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "PlayON-Android/2.0")
            setRequestProperty("Accept", "*/*")
            instanceFollowRedirects = true
        }
        try {
            val status = connection.responseCode
            if (status !in 200..299) error("Playlist server returned HTTP $status")
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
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
        val sources = mutableListOf<String>()

        fun finishChannel() {
            if (name.isNotBlank() && sources.isNotEmpty()) {
                channels += TvChannel(
                    name = name,
                    streamUrls = sources.distinct(),
                    logoUrl = logo,
                    group = group,
                    tvgId = tvgId
                )
            }
            name = ""
            logo = null
            group = "All channels"
            tvgId = null
            sources.clear()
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
                    val directive = line.substringAfter(':', "").trim()
                    val candidate = directive.substringAfter('|', directive).trim()
                    addUrl(candidate, sources)
                }
                line.startsWith("http://", true) || line.startsWith("https://", true) -> {
                    if (name.isNotBlank()) addUrl(line, sources)
                }
            }
        }
        finishChannel()
        return channels
    }

    private fun addUrl(value: String, target: MutableList<String>) {
        val candidate = value.trim()
        if ((candidate.startsWith("https://", true) || candidate.startsWith("http://", true)) &&
            candidate !in target
        ) target += candidate
    }

    private fun attribute(line: String, key: String): String? {
        val regex = Regex("""${'$'}{Regex.escape(key)}\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
        return regex.find(line)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
    }
}
