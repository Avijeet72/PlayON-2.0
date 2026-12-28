package com.playon.app

data class TvChannel(
    val name: String,
    val streamUrls: List<String>,
    val logoUrl: String? = null,
    val group: String = "All channels",
    val tvgId: String? = null
)
