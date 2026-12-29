package com.playon.app

import java.util.Locale

/**
 * Collapses duplicate playlist entries while retaining every distinct stream source.
 *
 * Identity rules intentionally match the PlayON website:
 * 1. A non-blank tvg-id is the primary identity.
 * 2. Otherwise use the normalized channel name (HD/FHD/UHD/4K/SD/LIVE
 *    labels and punctuation are ignored).
 */
internal object PlayOnChannelDeduplicator {
    fun merge(input: List<TvChannel>): List<TvChannel> {
        val merged = LinkedHashMap<String, TvChannel>()

        for (channel in input) {
            if (channel.name.isBlank()) continue

            val id = channel.tvgId?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val normalizedName = normalizeName(channel.name)
            val identity = if (id.isNotBlank()) {
                "id:$id"
            } else {
                "name:${normalizedName.ifBlank { channel.name.trim().lowercase(Locale.ROOT) }}"
            }

            val existing = merged[identity]
            if (existing == null) {
                merged[identity] = channel.copy(
                    streamUrls = channel.streamUrls.distinct(),
                    streamSources = orderedSources(channel)
                )
                continue
            }

            val combinedSources = mergeSources(existing, channel)
            merged[identity] = existing.copy(
                streamUrls = combinedSources.map { it.url },
                logoUrl = existing.logoUrl?.takeIf { it.isNotBlank() }
                    ?: channel.logoUrl?.takeIf { it.isNotBlank() },
                tvgId = existing.tvgId?.takeIf { it.isNotBlank() }
                    ?: channel.tvgId?.takeIf { it.isNotBlank() },
                streamSources = combinedSources
            )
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
            )
            .map { it.value }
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
            )
            .map { it.value }
    }

    private fun normalizeName(value: String): String = value
        .lowercase(Locale.ROOT)
        .replace(Regex("\\b(hd|fhd|uhd|4k|sd|live)\\b"), "")
        .replace(Regex("[^a-z0-9]"), "")
        .trim()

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
