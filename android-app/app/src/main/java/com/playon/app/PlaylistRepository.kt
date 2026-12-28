package com.playon.app

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL

class PlaylistRepository {
    fun loadCached(context: Context, playlistUrl: String): List<TvChannel> {
        val cachedText = context.getSharedPreferences(CACHE_NAME, Context.MODE_PRIVATE)
            .getString(cacheKey(playlistUrl), null)
            ?: return emptyList()
        return parse(cachedText.lineSequence().toList())
    }

    fun refresh(context: Context, playlistUrl: String): List<TvChannel> {
        val connection = (URL(playlistUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 20_000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "PlayON-Android/2.0")
            setRequestProperty("Accept", "*/*")
            instanceFollowRedirects = true
        }
        val playlistText = try {
            val status = connection.responseCode
            if (status !in 200..299) error("Playlist server returned HTTP $status")
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }

        val parsed = parse(playlistText.lineSequence().toList())
        if (parsed.isEmpty()) error("Playlist contains no playable channels")

        // Persist only a valid playlist so a failed/empty refresh never destroys the last good cache.
        val saved = context.getSharedPreferences(CACHE_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(cacheKey(playlistUrl), playlistText)
            .commit()
        if (!saved) error("Could not save playlist cache")
        return parsed
    }

    private fun cacheKey(url: String) = "playlist_${url.hashCode()}"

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
        val regex = Regex(Regex.escape(key) + """\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
        return regex.find(line)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
    }

    companion object {
        private const val CACHE_NAME = "playon_playlist_cache"
    }
}
