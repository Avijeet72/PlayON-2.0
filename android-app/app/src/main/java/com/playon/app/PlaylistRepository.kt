package com.playon.app

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL

class PlaylistRepository {
    fun load(playlistUrl: String): List<TvChannel> = refresh(null, playlistUrl)

    fun loadCached(context: Context, playlistUrl: String): List<TvChannel> {
        val cached = context.getSharedPreferences("playon_playlist_cache", Context.MODE_PRIVATE)
            .getString(cacheKey(playlistUrl), null) ?: return emptyList()
        return parse(cached.lineSequence().toList(), playlistUrl)
    }

    fun loadBundledStarter(context: Context, playlistUrl: String): List<TvChannel> {
        return try {
            context.assets.open("playon-starter.m3u").bufferedReader(Charsets.UTF_8).use { reader ->
                parse(reader.readLines(), playlistUrl)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun refresh(context: Context?, playlistUrl: String): List<TvChannel> {
        val connection = (URL(playlistUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 20_000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "PlayON-Android/2.0")
            setRequestProperty("Accept", "*/*")
            instanceFollowRedirects = true
        }
        val text = try {
            val status = connection.responseCode
            if (status !in 200..299) error("Playlist server returned HTTP $status")
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally { connection.disconnect() }
        val parsed = parse(text.lineSequence().toList(), playlistUrl)
        if (parsed.isEmpty()) error("Playlist contains no playable channels")
        if (context != null) {
            val saved = context.getSharedPreferences("playon_playlist_cache", Context.MODE_PRIVATE)
                .edit().putString(cacheKey(playlistUrl), text).commit()
            if (!saved) error("Could not save playlist cache")
        }
        return parsed
    }

    private fun cacheKey(url: String) = "playlist_${url.hashCode()}"

    private fun parse(lines: List<String>, playlistUrl: String): List<TvChannel> {
        val channels = mutableListOf<TvChannel>()
        var name = ""
        var logo: String? = null
        var group = "All channels"
        var tvgId: String? = null
        val sources = mutableListOf<StreamSource>()
        var pendingTier = "UNKNOWN"
        var pendingProvider = "Unknown"

        fun addSource(raw: String, tier: String, provider: String) {
            val value = raw.trim()
            if (!value.startsWith("http://", true) && !value.startsWith("https://", true)) return
            if (tier == "DEAD" || tier == "UNCERTAIN") return
            val resolved = try { URL(URL(playlistUrl), value).toString() } catch (_: Exception) { return }
            if (sources.none { it.url == resolved }) sources += StreamSource(resolved, tier, provider.ifBlank { "Unknown" })
        }

        fun finishChannel() {
            if (name.isNotBlank() && sources.isNotEmpty()) {
                val ordered = sources.withIndex().sortedWith(
                    compareBy<IndexedValue<StreamSource>> { tierRank(it.value.tier) }
                        .thenBy { providerRank(it.value.provider) }.thenBy { it.index }
                ).map { it.value }
                channels += TvChannel(name, ordered.map { it.url }, logo, group, tvgId, ordered)
            }
            name = ""; logo = null; group = "All channels"; tvgId = null
            sources.clear(); pendingTier = "UNKNOWN"; pendingProvider = "Unknown"
        }

        for (raw in lines) {
            val line = raw.trim().removePrefix("\uFEFF")
            when {
                line.startsWith("#EXTINF", true) -> {
                    finishChannel()
                    name = line.substringAfterLast(',', "").trim().ifBlank { attribute(line, "tvg-name") ?: "Unknown channel" }
                    logo = attribute(line, "tvg-logo")
                    group = attribute(line, "group-title") ?: "All channels"
                    tvgId = attribute(line, "tvg-id")
                }
                line.startsWith("#PLAYON-SOURCE-TIER:", true) && name.isNotBlank() -> {
                    val parts = line.substringAfter(':').split("|").map { it.trim() }
                    pendingTier = parts.firstOrNull()?.uppercase()?.takeIf {
                        it in setOf("STRONG", "MEDIUM", "SLOW", "WEAK", "UNCERTAIN", "DEAD")
                    } ?: "UNKNOWN"
                    pendingProvider = parts.firstOrNull { it.startsWith("server=", true) }
                        ?.substringAfter('=')?.trim().orEmpty().ifBlank { "Unknown" }
                }
                line.startsWith("#PLAYON-SOURCE:", true) && name.isNotBlank() -> {
                    val directive = line.substringAfter(':').trim()
                    val match = Regex("^(STRONG|MEDIUM|SLOW|WEAK|UNCERTAIN|DEAD)\\s+(.+)$", RegexOption.IGNORE_CASE).find(directive)
                    if (match != null) addSource(match.groupValues[2], match.groupValues[1].uppercase(), pendingProvider)
                    else {
                        val separator = directive.indexOf('|')
                        if (separator > 0) addSource(directive.substring(separator + 1), pendingTier,
                            directive.substring(0, separator).trim().ifBlank { pendingProvider })
                    }
                    pendingTier = "UNKNOWN"; pendingProvider = "Unknown"
                }
                line.startsWith("#") -> Unit
                (line.startsWith("http://", true) || line.startsWith("https://", true)) && name.isNotBlank() -> {
                    addSource(line, pendingTier, pendingProvider)
                    pendingTier = "UNKNOWN"; pendingProvider = "Unknown"
                }
            }
        }
        finishChannel()
        return PlayOnChannelDeduplicator.merge(channels)
    }

    private fun tierRank(tier: String) = when (tier.uppercase()) {
        "STRONG" -> 0; "MEDIUM" -> 1; "SLOW" -> 2; "WEAK" -> 3; else -> 4
    }
    private fun providerRank(provider: String) = when {
        provider.contains("ayna", true) -> 0
        provider.contains("akash", true) -> 2
        else -> 1
    }
    private fun attribute(line: String, key: String): String? {
        val regex = Regex(Regex.escape(key) + """\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
        return regex.find(line)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
    }
}
