package com.playon.app

import java.util.Locale

/**
 * Collapses duplicate playlist entries while retaining every distinct stream source.
 * Both EPG ids and normalized names are indexed: providers sometimes assign
 * different tvg-id values to the same displayed channel.
 */
internal object PlayOnChannelDeduplicator {
    fun merge(input: List<TvChannel>): List<TvChannel> {
        val merged = LinkedHashMap<String, TvChannel>()
        val idToKey = HashMap<String, String>()
        val nameToKey = HashMap<String, String>()

        for (channel in input) {
            if (channel.name.isBlank()) continue
            val id = channel.tvgId?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val normalizedName = normalizeName(channel.name)
            val nameKey = normalizedName.takeIf { it.isNotBlank() }
            val existingKey = id.takeIf { it.isNotBlank() }?.let(idToKey::get)
                ?: nameKey?.let(nameToKey::get)
            val key = existingKey ?: when {
                id.isNotBlank() -> "id:" + id
                nameKey != null -> "name:" + nameKey
                else -> "name:" + channel.name.trim().lowercase(Locale.ROOT)
            }

            val existing = merged[key]
            if (existing == null) {
                merged[key] = channel.copy(
                    streamUrls = channel.streamUrls.distinct(),
                    streamSources = orderedSources(channel)
                )
            } else {
                val combinedSources = mergeSources(existing, channel)
                merged[key] = existing.copy(
                    streamUrls = combinedSources.map { it.url },
                    logoUrl = existing.logoUrl?.takeIf { it.isNotBlank() }
                        ?: channel.logoUrl?.takeIf { it.isNotBlank() },
                    tvgId = existing.tvgId?.takeIf { it.isNotBlank() }
                        ?: channel.tvgId?.takeIf { it.isNotBlank() },
                    streamSources = combinedSources
                )
            }

            if (id.isNotBlank()) idToKey.putIfAbsent(id, key)
            if (nameKey != null) nameToKey.putIfAbsent(nameKey, key)
        }
        return merged.values.toList()
    }

    private fun mergeSources(first: TvChannel, next: TvChannel): List<StreamSource> {
        val byUrl = LinkedHashMap<String, StreamSource>()
        for (source in orderedSources(first) + orderedSources(next)) {
            if (!source.url.startsWith("http://", true) &&
                !source.url.startsWith("https://", true)
            ) continue
            val previous = byUrl[source.url]
            if (previous == null || sourceRank(source) < sourceRank(previous)) {
                byUrl[source.url] = source
            }
        }
        return byUrl.values.withIndex()
            .sortedWith(
                compareBy<IndexedValue<StreamSource>> { tierRank(it.value.tier) }
                    .thenBy { providerRank(it.value.provider) }
                    .thenBy { it.index }
            ).map { it.value }
    }

    private fun orderedSources(channel: TvChannel): List<StreamSource> {
        val sources = LinkedHashMap<String, StreamSource>()
        channel.streamSources.forEach { sources.putIfAbsent(it.url, it) }
        channel.streamUrls.forEach { url ->
            if (url.isNotBlank()) sources.putIfAbsent(url, StreamSource(url))
        }
        return sources.values.withIndex()
            .sortedWith(
                compareBy<IndexedValue<StreamSource>> { tierRank(it.value.tier) }
                    .thenBy { providerRank(it.value.provider) }
                    .thenBy { it.index }
            ).map { it.value }
    }

    // Keep Unicode letters (including Bengali); remove only quality/codec labels.
    private fun normalizeName(value: String): String {
        val withoutQuality = value.lowercase(Locale.ROOT).replace(
            Regex("(?iu)(?<![\\p{L}\\p{N}])(hd|fhd|uhd|4k|sd|live|[0-9]{3,4}p|hevc|h\\.?265|h\\.?264)(?![\\p{L}\\p{N}])"),
            " "
        )
        return withoutQuality.filter { it.isLetterOrDigit() }
    }

    private fun sourceRank(source: StreamSource): Int =
        tierRank(source.tier) * 10 + providerRank(source.provider)

    private fun tierRank(tier: String): Int = when (tier.uppercase(Locale.ROOT)) {
        "STRONG" -> 0
        "MEDIUM" -> 1
        "SLOW" -> 2
        "WEAK" -> 3
        else -> 4
    }

    private fun providerRank(provider: String): Int = when {
        provider.contains("ayna", true) -> 0
        provider.contains("akash", true) -> 2
        else -> 1
    }
}
