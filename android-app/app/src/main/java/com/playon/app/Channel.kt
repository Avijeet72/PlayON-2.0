package com.playon.app

data class StreamSource(val url: String, val tier: String = "UNKNOWN", val provider: String = "Unknown")

data class TvChannel(
    val name: String,
    val streamUrls: List<String>,
    val logoUrl: String? = null,
    val group: String = "All channels",
    val tvgId: String? = null,
    val streamSources: List<StreamSource> = emptyList()
)
