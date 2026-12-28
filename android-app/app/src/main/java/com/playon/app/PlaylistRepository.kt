package com.playon.app

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CompletionService
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Loads the primary PlayON master playlist, then enriches its channels with
 * matching backups from every enabled server playlist in playon-sources.json.
 * The primary playlist remains the source of channel names/order/metadata.
 */
class PlaylistRepository(context: Context) {
    private val cacheFile = File(context.applicationContext.filesDir, "playon-playlist-cache.json")

    fun loadCached(): List<TvChannel> {
        return try {
        if (!cacheFile.isFile) return emptyList()
        val raw = cacheFile.readText(Charsets.UTF_8)
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val urls = item.optJSONArray("urls") ?: JSONArray()
            val sources = item.optJSONArray("sources") ?: JSONArray()
            val streamUrls = (0 until urls.length()).map { urls.optString(it) }.filter { it.isNotBlank() }
            val streamSources = (0 until sources.length()).mapNotNull { i ->
                val source = sources.optJSONObject(i) ?: return@mapNotNull null
                val url = source.optString("url")
                if (url.isBlank()) null else StreamSource(url, source.optString("tier", "UNKNOWN"), source.optString("provider", "Unknown"))
            }
            if (item.optString("name").isBlank() || streamUrls.isEmpty()) null else TvChannel(
                item.optString("name"), streamUrls, item.optString("logo").takeIf { it.isNotBlank() },
                item.optString("group", "All channels"), item.optString("tvgId").takeIf { it.isNotBlank() }, streamSources
            )
        }
        } catch (_: Exception) { emptyList() }
    }

    fun saveCache(channels: List<TvChannel>) {
        if (channels.isEmpty()) return
        try {
            val array = JSONArray()
            channels.forEach { channel ->
                val item = JSONObject()
                    .put("name", channel.name)
                    .put("logo", channel.logoUrl ?: "")
                    .put("group", channel.group)
                    .put("tvgId", channel.tvgId ?: "")
                    .put("urls", JSONArray(channel.streamUrls))
                val sources = JSONArray()
                channel.streamSources.forEach { source ->
                    sources.put(JSONObject().put("url", source.url).put("tier", source.tier).put("provider", source.provider))
                }
                item.put("sources", sources)
                array.put(item)
            }
            val temporary = File(cacheFile.parentFile, cacheFile.name + ".tmp")
            temporary.writeText(array.toString(), Charsets.UTF_8)
            if (!temporary.renameTo(cacheFile)) {
                cacheFile.writeText(temporary.readText(Charsets.UTF_8), Charsets.UTF_8)
                temporary.delete()
            }
        } catch (_: Exception) { }
    }
    @Volatile private var collectionSummary = "Backup collection not run"

    fun lastCollectionSummary(): String = collectionSummary

    fun load(playlistUrl: String): List<TvChannel> = enrichBackups(loadPrimary(playlistUrl), playlistUrl)

    fun loadPrimary(playlistUrl: String): List<TvChannel> {
        val primaryText = fetchText(playlistUrl, 6_000, 12_000)
            ?: error("Could not download the selected playlist")
        val primary = parse(primaryText, playlistUrl, "PlayON Master")
        if (!isPlayOnDefault(playlistUrl) || primary.isEmpty()) {
            collectionSummary = "Single playlist • ${primary.size} channels"
        }
        return primary
    }

    fun enrichBackups(primary: List<TvChannel>, playlistUrl: String): List<TvChannel> {
        if (!isPlayOnDefault(playlistUrl) || primary.isEmpty()) return primary
        return collectBackups(primary)
    }

    private fun collectBackups(primary: List<TvChannel>): List<TvChannel> {
        val configText = fetchText(SOURCE_CONFIG_URL, 3_000, 4_000)
        if (configText.isNullOrBlank()) {
            collectionSummary = "Master only • source list unavailable"
            return primary
        }

        val feeds = try {
            val array = JSONObject(configText).optJSONArray("playlists") ?: return primary
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                if (!item.optBoolean("enabled", false)) return@mapNotNull null
                val file = item.optString("output_file").trim()
                if (file.isBlank()) return@mapNotNull null
                Feed(item.optString("name").ifBlank { file }, file)
            }
        } catch (_: Exception) {
            collectionSummary = "Master only • invalid source list"
            return primary
        }

        if (feeds.isEmpty()) {
            collectionSummary = "Master only • no enabled backup feeds"
            return primary
        }

        val merged = primary.map { channel ->
            channel.copy(streamUrls = channel.streamUrls.toList(), streamSources = channel.streamSources.toList())
        }.toMutableList()
        val indexByName = merged.indices.associateBy { canonicalName(merged[it].name) }.toMutableMap()
        val seenUrls = merged.mapIndexed { index, channel ->
            index to channel.streamSources.map { it.url }.toMutableSet()
        }.toMap().toMutableMap()

        val pool = Executors.newFixedThreadPool(MAX_PARALLEL_FEEDS)
        val completion: CompletionService<FeedResult> = ExecutorCompletionService(pool)
        var submitted = 0
        feeds.forEach { feed ->
            completion.submit {
                val url = FEED_BASE_URL + feed.file.replace(" ", "%20")
                val text = fetchText(url, FEED_CONNECT_TIMEOUT_MS, FEED_READ_TIMEOUT_MS)
                if (text.isNullOrBlank()) FeedResult(feed, emptyList())
                else FeedResult(feed, parse(text, url, feed.name))
            }
            submitted++
        }

        var completed = 0
        var successfulFeeds = 0
        var addedSources = 0
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(COLLECTION_DEADLINE_MS)
        try {
            while (completed < submitted) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) break
                val future = completion.poll(remaining, TimeUnit.NANOSECONDS) ?: break
                completed++
                val result = try { future.get() } catch (_: Exception) { null } ?: continue
                if (result.channels.isEmpty()) continue
                successfulFeeds++
                result.channels.forEach { candidate ->
                    val key = canonicalName(candidate.name)
                    var targetIndex = indexByName[key]
                    // SA TV is absent from the master; recover it from a validated backup feed.
                    if (targetIndex == null && key == "satv") {
                        val added = candidate.copy(name = "SA TV")
                        merged.add(added)
                        targetIndex = merged.lastIndex
                        indexByName[key] = targetIndex
                        seenUrls[targetIndex] = added.streamSources.map { it.url }.toMutableSet()
                    }
                    val resolvedIndex = targetIndex ?: return@forEach
                    val known = seenUrls.getValue(resolvedIndex)
                    candidate.streamSources.forEach { source ->
                        if (source.url !in known && !source.tier.equals("DEAD", true) &&
                            !source.tier.equals("UNCERTAIN", true)) {
                            known.add(source.url)
                            val provider = source.provider.takeIf { it.isNotBlank() && it != "Unknown" }
                                ?: result.feed.name
                            val current = merged[resolvedIndex]
                            val list = current.streamSources.toMutableList()
                            list.add(source.copy(provider = provider))
                            val ordered = list.withIndex().sortedWith(
                                compareBy<IndexedValue<StreamSource>> { tierRank(it.value.tier) }
                                    .thenBy { providerRank(it.value.provider) }
                                    .thenBy { it.index }
                            ).map { it.value }
                            merged[resolvedIndex] = current.copy(
                                streamUrls = ordered.map { it.url },
                                streamSources = ordered
                            )
                            addedSources++
                        }
                    }
                }
            }
        } finally {
            pool.shutdownNow()
        }

        val timedOut = submitted - completed
        collectionSummary = "Backup feeds $successfulFeeds/${feeds.size} • +$addedSources links" +
            if (timedOut > 0) " • $timedOut timed out" else ""
        return merged
    }

    private fun fetchText(url: String, connectTimeout: Int, readTimeout: Int): String? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                this.connectTimeout = connectTimeout
                this.readTimeout = readTimeout
                requestMethod = "GET"
                setRequestProperty("User-Agent", "PlayON-Android/2.0")
                setRequestProperty("Accept", "*/*")
                instanceFollowRedirects = true
            }
            val status = connection.responseCode
            if (status !in 200..299) null
            else connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun isPlayOnDefault(url: String) =
        url.contains("Avijeet72/my-playlist/") && url.endsWith("/PlayON.m3u", true)

    private fun parse(text: String, playlistUrl: String, providerOverride: String): List<TvChannel> {
        val channels = mutableListOf<TvChannel>()
        var name = ""
        var logo: String? = null
        var group = "All channels"
        var tvgId: String? = null
        val sources = mutableListOf<StreamSource>()
        var pendingTier = "UNKNOWN"
        var pendingProvider = providerOverride

        fun addSource(raw: String, tier: String, provider: String) {
            val value = raw.trim()
            if (!value.startsWith("http://", true) && !value.startsWith("https://", true)) return
            if (tier.equals("DEAD", true) || tier.equals("UNCERTAIN", true)) return
            val resolved = try { URL(URL(playlistUrl), value).toString() } catch (_: Exception) { return }
            if (sources.none { it.url == resolved }) {
                val actualProvider = provider.takeIf { it.isNotBlank() && it != "Unknown" } ?: providerOverride
                sources += StreamSource(resolved, tier, actualProvider)
            }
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
            sources.clear(); pendingTier = "UNKNOWN"; pendingProvider = providerOverride
        }

        text.lineSequence().forEach { raw ->
            val line = raw.trim().removePrefix("\uFEFF")
            when {
                line.startsWith("#EXTINF", true) -> {
                    finishChannel()
                    name = line.substringAfterLast(',', "").trim()
                        .ifBlank { attribute(line, "tvg-name") ?: "Unknown channel" }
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
                        ?.substringAfter('=')?.trim().orEmpty().ifBlank { providerOverride }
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
                    pendingTier = "UNKNOWN"; pendingProvider = providerOverride
                }
                line.startsWith("#") -> Unit
                (line.startsWith("http://", true) || line.startsWith("https://", true)) && name.isNotBlank() -> {
                    addSource(line, pendingTier, pendingProvider)
                    pendingTier = "UNKNOWN"; pendingProvider = providerOverride
                }
            }
        }
        finishChannel()
        return channels
    }

    private fun canonicalName(value: String): String {
        val compact = value.lowercase().replace(Regex("[^a-z0-9]"), "")
            .replace(Regex("(fullhd|uhd|fhd|hd|sd|4k)$"), "")
        return when (compact) {
            "ekattor", "ekattorhd", "ekattortv" -> "ekattortv"
            "channel52", "52channel" -> "channel52"
            "satv", "satelevision" -> "satv"
            "channeli" -> "channeli"
            else -> compact
        }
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

    private data class Feed(val name: String, val file: String)
    private data class FeedResult(val feed: Feed, val channels: List<TvChannel>)

    companion object {
        private const val SOURCE_CONFIG_URL =
            "https://raw.githubusercontent.com/Avijeet72/my-playlist/main/playon-sources.json"
        private const val FEED_BASE_URL =
            "https://raw.githubusercontent.com/Avijeet72/my-playlist/main/"
        private const val MAX_PARALLEL_FEEDS = 8
        private const val COLLECTION_DEADLINE_MS = 8_000L
        private const val FEED_CONNECT_TIMEOUT_MS = 2_500
        private const val FEED_READ_TIMEOUT_MS = 3_500
    }
}
