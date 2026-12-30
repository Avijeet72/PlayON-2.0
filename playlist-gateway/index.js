const ALLOWED_PLAYLISTS = new Set([
  "PlayON.m3u",
  "Active-PlayON.m3u",
  "temporay.m3u",
  "21dec26",
  "Tvchit-active.m3u",
  "Bypass-3-active.m3u",
  "neoxinic-active.m3u",
  "Rokonip.m3u",
  "FreeHunter-active.m3u",
  "backupserver4.m3u"
]);

const ALLOWED_ORIGINS = new Set([
  "https://playon-2-0.pages.dev"
]);

function cors(origin) {
  const headers = {
    "Vary": "Origin",
    "Access-Control-Allow-Methods": "GET, HEAD, OPTIONS",
    "Access-Control-Allow-Headers": "If-None-Match, Content-Type",
    "Access-Control-Expose-Headers": "ETag, Cache-Control, Last-Modified"
  };
  if (origin && ALLOWED_ORIGINS.has(origin)) {
    headers["Access-Control-Allow-Origin"] = origin;
  }
  return headers;
}

function text(body, status, headers = {}) {
  return new Response(body, {
    status,
    headers: {
      "Content-Type": "text/plain; charset=utf-8",
      "X-Content-Type-Options": "nosniff",
      ...headers
    }
  });
}

function decodeBase64(value) {
  const binary = atob(value.replace(/\n/g, ""));
  const bytes = Uint8Array.from(binary, char => char.charCodeAt(0));
  return new TextDecoder("utf-8").decode(bytes);
}

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    const origin = request.headers.get("Origin") || "";

    if (request.method === "OPTIONS") {
      if (origin && !ALLOWED_ORIGINS.has(origin)) {
        return text("Origin not allowed.", 403, cors(""));
      }
      return new Response(null, { status: 204, headers: cors(origin) });
    }

    if (!["GET", "HEAD"].includes(request.method)) {
      return text("Method not allowed.", 405, cors(origin));
    }

    if (origin && !ALLOWED_ORIGINS.has(origin)) {
      return text("Origin not allowed.", 403, cors(""));
    }

    if (url.pathname === "/health") {
      return new Response(JSON.stringify({ service: "PlayON Playlist Gateway", ok: true }), {
        headers: { "Content-Type": "application/json", ...cors(origin) }
      });
    }

    if (url.pathname !== "/playlist") {
      return text("Not found.", 404, cors(origin));
    }

    const name = url.searchParams.get("name") || "";
    if (!ALLOWED_PLAYLISTS.has(name)) {
      return text("Playlist not allowed.", 404, cors(origin));
    }

    if (!env.GITHUB_TOKEN || !env.GITHUB_OWNER || !env.GITHUB_REPO) {
      return text("Gateway is not configured.", 503, cors(origin));
    }

    const cacheUrl = new URL(url.origin + "/playlist");
    cacheUrl.searchParams.set("name", name);
    const cacheKey = new Request(cacheUrl.toString(), { method: "GET" });
    const cache = caches.default;

    if (request.method === "GET") {
      const cached = await cache.match(cacheKey);
      if (cached) {
        const headers = new Headers(cached.headers);
        Object.entries(cors(origin)).forEach(([key, value]) => headers.set(key, value));
        return new Response(cached.body, { status: cached.status, headers });
      }
    }

    const ref = env.GITHUB_REF || "main";
    const apiUrl = "https://api.github.com/repos/" +
      encodeURIComponent(env.GITHUB_OWNER) + "/" +
      encodeURIComponent(env.GITHUB_REPO) + "/contents/" +
      name.split("/").map(encodeURIComponent).join("/") +
      "?ref=" + encodeURIComponent(ref);

    try {
      const upstream = await fetch(apiUrl, {
        headers: {
          "Authorization": "Bearer " + env.GITHUB_TOKEN,
          "Accept": "application/vnd.github.raw",
          "X-GitHub-Api-Version": "2022-11-28",
          "User-Agent": "PlayON-Playlist-Gateway"
        },
        signal: AbortSignal.timeout(12000)
      });

      if (!upstream.ok) {
        return text(
          upstream.status === 404 ? "Playlist not found." :
          upstream.status === 401 || upstream.status === 403 ? "Repository access is not configured." :
          "Playlist source is temporarily unavailable.",
          upstream.status === 404 ? 404 : upstream.status === 401 || upstream.status === 403 ? 503 : 502,
          cors(origin)
        );
      }

      const body = await upstream.text();
      if (!body.startsWith("#EXTM3U") || body.length > 8 * 1024 * 1024) {
        return text("Invalid playlist response.", 502, cors(origin));
      }

      const headers = {
        "Content-Type": "application/vnd.apple.mpegurl; charset=utf-8",
        "Cache-Control": "public, max-age=120, s-maxage=120",
        "X-Content-Type-Options": "nosniff",
        "Access-Control-Allow-Origin": origin || "https://playon-2-0.pages.dev",
        "Vary": "Origin"
      };
      const response = new Response(body, { status: 200, headers });

      if (request.method === "GET") {
        const cacheResponse = response.clone();
        ctx.waitUntil(cache.put(cacheKey, cacheResponse));
      }

      return request.method === "HEAD"
        ? new Response(null, { status: 200, headers })
        : response;
    } catch {
      return text("Playlist source is temporarily unavailable.", 502, cors(origin));
    }
  }
};
