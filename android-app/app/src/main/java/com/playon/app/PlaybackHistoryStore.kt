package com.playon.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import org.json.JSONObject
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min

/**
 * Local, device/network-scoped playback telemetry.
 * Raw stream URLs are never written to preferences; only a SHA-256 key is stored.
 */
class PlaybackHistoryStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "playon_playback_history_v1", Context.MODE_PRIVATE
    )
    private val profile = buildProfile(context)

    data class Stats(
        val attempts: Int,
        val successes: Int,
        val failures: Int,
        val firstFrameTotalMs: Long,
        val firstFrameSamples: Int,
        val stallCount: Int,
        val totalStallMs: Long,
        val cooldownUntilMs: Long,
        val lastSuccessMs: Long
    ) {
        val successRate: Double
            get() = if (attempts == 0) 0.5 else successes.toDouble() / attempts
        val averageFirstFrameMs: Long
            get() = if (firstFrameSamples == 0) 0L else firstFrameTotalMs / firstFrameSamples
    }

    @Synchronized
    fun stats(source: StreamSource): Stats = read(source)

    @Synchronized
    fun isCoolingDown(source: StreamSource, nowMs: Long = System.currentTimeMillis()): Boolean =
        read(source).cooldownUntilMs > nowMs

    @Synchronized
    fun recordAttempt(source: StreamSource) {
        update(source) { it.put("attempts", it.optInt("attempts") + 1) }
    }

    @Synchronized
    fun recordFirstFrame(source: StreamSource, firstFrameMs: Long) {
        update(source) {
            it.put("successes", it.optInt("successes") + 1)
            it.put("firstFrameTotalMs", it.optLong("firstFrameTotalMs") + max(0L, firstFrameMs))
            it.put("firstFrameSamples", it.optInt("firstFrameSamples") + 1)
            it.put("lastSuccessMs", System.currentTimeMillis())
            it.put("consecutiveFailures", 0)
            it.put("cooldownUntilMs", 0L)
        }
    }

    @Synchronized
    fun recordFailure(source: StreamSource) {
        update(source) {
            val failures = it.optInt("failures") + 1
            val consecutive = it.optInt("consecutiveFailures") + 1
            val cooldownSeconds = min(600L, 30L shl min(4, consecutive - 1))
            it.put("failures", failures)
            it.put("consecutiveFailures", consecutive)
            it.put("cooldownUntilMs", System.currentTimeMillis() + cooldownSeconds * 1_000L)
        }
    }

    @Synchronized
    fun recordStall(source: StreamSource, durationMs: Long) {
        update(source) {
            it.put("stallCount", it.optInt("stallCount") + 1)
            it.put("totalStallMs", it.optLong("totalStallMs") + max(0L, durationMs))
        }
    }

    /** Higher is better. New sources start neutral until enough real playback samples exist. */
    fun score(source: StreamSource): Double {
        val s = stats(source)
        if (s.attempts < 2) return 50.0
        val success = s.successRate * 30.0
        val speed = if (s.firstFrameSamples == 0) 12.5 else
            (25.0 * (1.0 - (s.averageFirstFrameMs.coerceAtMost(8_000L) / 8_000.0)))
        val stallsPerAttempt = s.stallCount.toDouble() / max(1, s.attempts)
        val stallFrequency = 15.0 * (1.0 - min(1.0, stallsPerAttempt))
        val stallDuration = 15.0 * (1.0 - min(1.0, s.totalStallMs.toDouble() / max(1, s.attempts) / 20_000.0))
        val ageMs = if (s.lastSuccessMs == 0L) Long.MAX_VALUE else
            (System.currentTimeMillis() - s.lastSuccessMs).coerceAtLeast(0L)
        val recency = if (ageMs == Long.MAX_VALUE) 0.0 else
            15.0 * (1.0 - min(1.0, ageMs.toDouble() / (24 * 60 * 60 * 1_000.0)))
        return success + speed + stallFrequency + stallDuration + recency
    }

    fun profileLabel(): String = profile

    private fun read(source: StreamSource): Stats {
        val json = readJson(source)
        return Stats(
            attempts = json.optInt("attempts"),
            successes = json.optInt("successes"),
            failures = json.optInt("failures"),
            firstFrameTotalMs = json.optLong("firstFrameTotalMs"),
            firstFrameSamples = json.optInt("firstFrameSamples"),
            stallCount = json.optInt("stallCount"),
            totalStallMs = json.optLong("totalStallMs"),
            cooldownUntilMs = json.optLong("cooldownUntilMs"),
            lastSuccessMs = json.optLong("lastSuccessMs")
        )
    }

    private fun update(source: StreamSource, change: (JSONObject) -> Unit) {
        val json = readJson(source)
        change(json)
        prefs.edit().putString(storageKey(source), json.toString()).apply()
    }

    private fun readJson(source: StreamSource): JSONObject =
        try { JSONObject(prefs.getString(storageKey(source), "{}") ?: "{}") }
        catch (_: Exception) { JSONObject() }

    private fun storageKey(source: StreamSource): String =
        "source_" + profile + "_" + sha256(source.url)

    private fun sha256(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun buildProfile(context: Context): String {
        val model = Build.MODEL.lowercase().replace(Regex("[^a-z0-9]+"), "_").take(32)
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val network = if (Build.VERSION.SDK_INT >= 23) {
            val caps = manager?.getNetworkCapabilities(manager.activeNetwork)
            when {
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "wifi"
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "cell"
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "ethernet"
                else -> "other"
            }
        } else "unknown"
        return "${model}_${network}"
    }
}
