package com.playon.app

import java.util.Locale

/**
 * Collapses duplicate playlist entries while retaining every distinct stream source.
 * Both EPG ids and normalized names are indexed: providers sometimes assign
 * different tvg-id values to the same displayed channel.
 */
internal object PlayOnChannelDeduplicator {
    fun merge(input: List<TvChannel>): List<TvChannel> {
        val merged = mutableListOf<TvChannel>()

        for (channel in input) {
            if (channel.name.isBlank()) continue
            val id = channel.tvgId?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val nameKey = normalizeName(channel.name)
            val matching = merged.indices.filter { index ->
                val existing = merged[index]
                val sameId = id.isNotBlank() &&
                    existing.tvgId?.trim()?.equals(id, ignoreCase = true) == true
                val sameName = nameKey.isNotBlank() && normalizeName(existing.name) == nameKey
                regionsCompatible(existing, channel) && (sameId || sameName)
            }

            if (matching.isEmpty()) {
                merged += channel.copy(
                    streamUrls = channel.streamUrls.distinct(),
                    streamSources = orderedSources(channel)
                )
                continue
            }

            // If an ID match and a name match point at separate groups, consolidate
            // both groups so one channel never appears twice after an alias collision.
            val target = matching.first()
            var combined = merged[target]
            for (index in matching.drop(1).asReversed()) {
                combined = combineChannels(combined, merged[index])
                merged.removeAt(index)
            }
            merged[target] = combineChannels(combined, channel)
        }
        return merged
    }

    private fun combineChannels(first: TvChannel, next: TvChannel): TvChannel {
        val combinedSources = mergeSources(first, next)
        return first.copy(
            streamUrls = combinedSources.map { it.url },
            logoUrl = first.logoUrl?.takeIf { it.isNotBlank() }
                ?: next.logoUrl?.takeIf { it.isNotBlank() },
            tvgId = first.tvgId?.takeIf { it.isNotBlank() }
                ?: next.tvgId?.takeIf { it.isNotBlank() },
            streamSources = combinedSources
        )
    }

    private fun regionsCompatible(first: TvChannel, next: TvChannel): Boolean {
        val firstRegions = regionMarkers(first)
        val nextRegions = regionMarkers(next)
        // Missing region metadata is not enough to reject a duplicate. But when
        // both entries explicitly identify different regions, keep them separate.
        return firstRegions.isEmpty() || nextRegions.isEmpty() ||
            firstRegions.any { it in nextRegions }
    }

    private fun regionMarkers(channel: TvChannel): Set<String> {
        val searchable = channel.name + " " + channel.group
        val markers = listOf(
            "bangladesh", "india", "united states", "usa", "united kingdom", "uk",
            "uae", "united arab emirates", "japan", "germany", "pakistan", "nepal",
            "sri lanka", "canada", "australia", "world", "international", "global",
            "asia", "europe", "africa", "middle east", "west bengal", "kolkata",
            "dhaka", "chittagong"
        )
        return markers.filterTo(mutableSetOf()) { marker ->
            Regex("(?iu)(?<![\\\\p{L}\\\\p{N}])" +
                Regex.escape(marker) + "(?![\\\\p{L}\\\\p{N}])").containsMatchIn(searchable)
        }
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
