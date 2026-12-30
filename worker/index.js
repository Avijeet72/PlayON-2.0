const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type"
};

function json(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store", ...CORS_HEADERS }
  });
}

function randomToken(bytes = 24) {
  const data = crypto.getRandomValues(new Uint8Array(bytes));
  return btoa(String.fromCharCode(...data))
    .replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    if (url.pathname === "/api/create" && request.method === "POST") {
      const room = crypto.randomUUID().replace(/-/g, "").slice(0, 12);
      const id = env.REMOTE_ROOM.idFromName(room);
      const stub = env.REMOTE_ROOM.get(id);
      const response = await stub.fetch(`https://remote-room.internal/create?room=${encodeURIComponent(room)}`, {
        method: "POST"
      });
      const headers = new Headers(response.headers);
      headers.set("Access-Control-Allow-Origin", "*");
      headers.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
      headers.set("Access-Control-Allow-Headers", "Content-Type");

      return new Response(response.body, {
        status: response.status,
        headers
      });
    }

    if (url.pathname === "/api/join" && request.method === "POST") {
      let body;
      try { body = await request.json(); }
      catch { return json({ error: "Invalid request body" }, 400); }
      const room = String(body.room || "").trim();
      const pin = String(body.pin || "").trim();
      if (!/^[a-f0-9]{12}$/i.test(room) || !/^\d{6}$/.test(pin)) {
        return json({ error: "Invalid room ID or pairing code" }, 400);
      }
      const stub = env.REMOTE_ROOM.get(env.REMOTE_ROOM.idFromName(room));
      const response = await stub.fetch("https://remote-room.internal/join", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ pin })
      });
      const headers = new Headers(response.headers);
      headers.set("Access-Control-Allow-Origin", "*");
      headers.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
      headers.set("Access-Control-Allow-Headers", "Content-Type");

      return new Response(response.body, {
        status: response.status,
        headers
      });
    }

    if (url.pathname === "/ws" && request.method === "GET") {
      const room = String(url.searchParams.get("room") || "");
      if (!/^[a-f0-9]{12}$/i.test(room)) return new Response("Invalid room", { status: 400 });
      const stub = env.REMOTE_ROOM.get(env.REMOTE_ROOM.idFromName(room));
      return stub.fetch(request);
    }

    // Public Android update metadata and APK are relayed through PlayON so the app
    // never needs to contain upstream repository URLs.
    if (url.pathname === "/api/app-release" && request.method === "GET") {
      try {
        const upstream = await fetch("https://api.github.com/repos/Avijeet72/PlayON-2.0/releases/latest", {
          headers: { "Accept": "application/vnd.github+json", "User-Agent": "PlayON-Update-Service" },
          cf: { cacheTtl: 0, cacheEverything: false }
        });
        if (!upstream.ok) return json({ error: "Update metadata unavailable" }, upstream.status);
        const release = await upstream.json();
        const assets = (release.assets || []).filter(asset => asset.name === "PlayON-Android-Lite.apk");
        const proxyAsset = url.origin + "/api/app-release.apk";
        return json({
          tag_name: release.tag_name || "",
          body: "",
          assets: assets.map(asset => ({
            name: asset.name,
            size: asset.size || 0,
            content_type: asset.content_type || "application/vnd.android.package-archive",
            browser_download_url: proxyAsset
          }))
        }, 200);
      } catch {
        return json({ error: "Update metadata unavailable" }, 502);
      }
    }

    if (url.pathname === "/api/app-release.apk" && request.method === "GET") {
      try {
        const metadata = await fetch("https://api.github.com/repos/Avijeet72/PlayON-2.0/releases/latest", {
          headers: { "Accept": "application/vnd.github+json", "User-Agent": "PlayON-Update-Service" },
          cf: { cacheTtl: 0, cacheEverything: false }
        });
        if (!metadata.ok) return new Response("Update unavailable", { status: 502 });
        const release = await metadata.json();
        const asset = (release.assets || []).find(item => item.name === "PlayON-Android-Lite.apk");
        if (!asset?.browser_download_url) return new Response("Update APK not found", { status: 404 });
        const apk = await fetch(asset.browser_download_url, {
          headers: { "User-Agent": "PlayON-Update-Service" },
          redirect: "follow"
        });
        if (!apk.ok || !apk.body) return new Response("Update download failed", { status: 502 });
        const headers = new Headers({
          "Content-Type": "application/vnd.android.package-archive",
          "Content-Disposition": 'attachment; filename="PlayON-Android-Lite.apk"',
          "Cache-Control": "no-store"
        });
        const size = apk.headers.get("Content-Length");
        if (size) headers.set("Content-Length", size);
        return new Response(apk.body, { status: 200, headers });
      } catch {
        return new Response("Update download failed", { status: 502 });
      }
    }

    return json({ service: "PlayON 2.0 Remote", ok: true }, 200);
  }
};

export class RemoteRoom {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.env = env;
  }

  async fetch(request) {
    const url = new URL(request.url);

    if (url.pathname === "/create" && request.method === "POST") {
      const pin = String(crypto.getRandomValues(new Uint32Array(1))[0] % 1000000).padStart(6, "0");
      const hostToken = randomToken();
      await this.ctx.storage.put("room", {
        pin,
        hostToken,
        remoteToken: null,
        createdAt: Date.now()
      });
      const roomId = url.searchParams.get("room");
      if (!roomId || !/^[a-f0-9]{12}$/i.test(roomId)) return json({ error: "Invalid room ID" }, 400);
      return json({ room: roomId, pin, hostToken });
    }

    if (url.pathname === "/join" && request.method === "POST") {
      const room = await this.ctx.storage.get("room");
      if (!room || Date.now() - room.createdAt > 2 * 60 * 60 * 1000) {
        return json({ error: "Pairing room expired. Create a new QR code." }, 410);
      }
      let body;
      try { body = await request.json(); }
      catch { return json({ error: "Invalid request body" }, 400); }
      if (String(body.pin || "") !== room.pin) {
        return json({ error: "Incorrect pairing code" }, 403);
      }
      const remoteToken = randomToken();
      room.remoteToken = remoteToken;
      await this.ctx.storage.put("room", room);
      return json({ remoteToken });
    }

    if (url.pathname === "/ws") {
      if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
        return new Response("WebSocket upgrade required", { status: 426 });
      }
      const room = await this.ctx.storage.get("room");
      if (!room || Date.now() - room.createdAt > 2 * 60 * 60 * 1000) {
        return new Response("Pairing room expired", { status: 410 });
      }
      const role = url.searchParams.get("role");
      const token = url.searchParams.get("token");
      const valid = (role === "host" && token === room.hostToken) ||
                    (role === "remote" && token && token === room.remoteToken);
      if (!valid) return new Response("Unauthorized", { status: 401 });

      const pair = new WebSocketPair();
      const client = pair[0];
      const server = pair[1];
      this.ctx.acceptWebSocket(server);
      server.serializeAttachment({ role });

      if (role === "remote") {
        for (const peer of this.ctx.getWebSockets()) {
          const info = peer.deserializeAttachment();
          if (info?.role === "host" && peer.readyState === WebSocket.OPEN) {
            peer.send(JSON.stringify({ type: "remoteConnected" }));
          }
        }
      } else {
        const remoteOnline = this.ctx.getWebSockets().some(peer =>
          peer !== server &&
          peer.readyState === WebSocket.OPEN &&
          peer.deserializeAttachment()?.role === "remote"
        );
        if (remoteOnline) server.send(JSON.stringify({ type: "remoteConnected" }));
      }
      return new Response(null, { status: 101, webSocket: client });
    }

    return new Response("Not found", { status: 404 });
  }

  webSocketMessage(socket, message) {
    let payload;
    try {
      payload = typeof message === "string" ? message : new TextDecoder().decode(message);
      JSON.parse(payload);
    } catch {
      socket.send(JSON.stringify({ type: "error", error: "Invalid message" }));
      return;
    }
    const sender = socket.deserializeAttachment();
    for (const peer of this.ctx.getWebSockets()) {
      if (peer !== socket && peer.readyState === WebSocket.OPEN) {
        const target = peer.deserializeAttachment();
        if (target?.role && target.role !== sender?.role) {
          try { peer.send(payload); } catch {}
        }
      }
    }
  }

  webSocketClose(socket, code, reason) {
    const role = socket.deserializeAttachment()?.role;
    const notice = role === "remote"
      ? { type: "remoteDisconnected" }
      : { type: "hostDisconnected" };
    for (const peer of this.ctx.getWebSockets()) {
      if (peer !== socket && peer.readyState === WebSocket.OPEN) {
        try { peer.send(JSON.stringify(notice)); } catch {}
      }
    }
  }

  webSocketError(socket) {
    try { socket.close(1011, "Remote relay error"); } catch {}
  }
}
