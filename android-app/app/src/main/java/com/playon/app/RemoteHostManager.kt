package com.playon.app

import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class RemotePairingInfo(val room: String, val pin: String, val hostToken: String)

class RemoteHostManager {
    companion object {
        private const val WORKER_URL = "https://playon2remote.playon2.workers.dev"
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }

    private val client = OkHttpClient.Builder()
        .pingInterval(25, TimeUnit.SECONDS)
        .build()

    @Volatile private var socket: WebSocket? = null
    @Volatile private var pairing: RemotePairingInfo? = null

    fun create(
        onReady: (RemotePairingInfo) -> Unit,
        onMessage: (JSONObject) -> Unit,
        onStatus: (String) -> Unit
    ) {
        close()
        onStatus("Creating secure remote session…")
        val request = Request.Builder()
            .url("$WORKER_URL/api/create")
            .post("{}".toRequestBody(JSON))
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                onStatus("Remote setup failed: ${error.message ?: "Network error"}")
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (!it.isSuccessful) {
                        onStatus("Remote setup failed (HTTP ${it.code})")
                        return
                    }
                    val data = try {
                        JSONObject(it.body?.string().orEmpty())
                    } catch (_: Exception) {
                        onStatus("Remote server returned an invalid response")
                        return
                    }
                    val info = RemotePairingInfo(
                        room = data.optString("room"),
                        pin = data.optString("pin"),
                        hostToken = data.optString("hostToken")
                    )
                    if (info.room.isBlank() || info.pin.length != 6 || info.hostToken.isBlank()) {
                        onStatus("Remote server returned incomplete pairing details")
                        return
                    }
                    pairing = info
                    openSocket(info, onReady, onMessage, onStatus)
                }
            }
        })
    }

    private fun openSocket(
        info: RemotePairingInfo,
        onReady: (RemotePairingInfo) -> Unit,
        onMessage: (JSONObject) -> Unit,
        onStatus: (String) -> Unit
    ) {
        val url = WORKER_URL.replaceFirst("https://", "wss://") +
            "/ws?room=${info.room}&role=host&token=${info.hostToken}"
        val request = Request.Builder().url(url).build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                onStatus("Remote ready · Waiting for your phone or TV remote")
                onReady(info)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    onMessage(JSONObject(text))
                } catch (_: Exception) {
                    onStatus("Received an invalid remote command")
                }
            }

            override fun onFailure(webSocket: WebSocket, error: Throwable, response: Response?) {
                onStatus("Remote connection error: ${error.message ?: "Connection lost"}")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                onStatus("Remote disconnected")
            }
        })
    }

    fun send(payload: JSONObject) {
        socket?.send(payload.toString())
    }

    fun sendState(
        channel: String,
        server: String,
        paused: Boolean,
        muted: Boolean,
        volume: Float,
        fullscreen: Boolean
    ) {
        val state = JSONObject()
            .put("type", "state")
            .put("connected", true)
            .put("channel", channel)
            .put("server", server)
            .put("paused", paused)
            .put("muted", muted)
            .put("volume", volume.coerceIn(0f, 1f))
            .put("fullscreen", fullscreen)
        send(state)
    }

    fun close() {
        socket?.close(1000, "Host closed remote session")
        socket = null
        pairing = null
    }
}
