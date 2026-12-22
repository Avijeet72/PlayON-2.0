/**
 * PlayON Custom Stream Proxy
 *
 * Deploy this Worker separately from the existing PlayON remote-control Worker.
 * Configure ALLOWED_HOSTS as a comma-separated list of exact stream hostnames.
 * Example: s1.sm-monirul.top,another-authorized-stream.example
 *
 * This is intentionally an allow-list proxy, not an unrestricted open proxy.
 */
const MAX_REDIRECTS = 3;
const MAX_PLAYLIST_BYTES = 4 * 1024 * 1024;
const MAX_TARGET_URL_LENGTH = 4096;
const MAX_REQUESTS_PER_WINDOW = 60;
const RATE_WINDOW_MS = 60 * 1000;

// Per-isolate fallback limiter. Configure a Cloudflare rate-limit binding
// for distributed enforcement in production; this local guard is best-effort.
const localRateWindows = new Map();

function isRateLimited(request, env) {
  const ip = request.headers.get("CF-Connecting-IP") || "unknown";
  if (env.RATE_LIMITER?.limit) {
    return env.RATE_LIMITER.limit({ key: ip }).then((result) => !result.success);
  }
  const now = Date.now();
  let bucket = localRateWindows.get(ip);
  if (!bucket || now - bucket.startedAt >= RATE_WINDOW_MS) {
    bucket = { startedAt: now, count: 0 };
  }
  bucket.count += 1;
  localRateWindows.set(ip, bucket);
  if (localRateWindows.size > 2000) {
    for (const [key, value] of localRateWindows) {
      if (now - value.startedAt >= RATE_WINDOW_MS) localRateWindows.delete(key);
    }
  }
  return bucket.count > MAX_REQUESTS_PER_WINDOW;
}

function allowedHosts(env) {
  return new Set(
    String(env.ALLOWED_HOSTS || "")
      .split(",")
      .map((host) => host.trim().toLowerCase())
      .filter(Boolean)
  );
}

function isAllowed(url, hosts) {
  if (!["http:", "https:"].includes(url.protocol)) return false;
  if (url.username || url.password) return false;
  const host = url.hostname.toLowerCase();
  if (!hosts.has(host)) return false;
  if (
    host === "localhost" ||
    host.endsWith(".localhost") ||
    host.endsWith(".local") ||
    /^\d+(\.\d+){3}$/.test(host) ||
    host.includes(":")
  ) return false;
  return true;
}

function proxyUrl(target, requestUrl) {
  const out = new URL(requestUrl.origin + requestUrl.pathname);
  out.searchParams.set("url", target.href);
  return out.href;
}

function corsHeaders(extra = {}) {
  return {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Methods": "GET, HEAD, OPTIONS",
    "Access-Control-Allow-Headers": "Range, If-Range, Accept, Origin, User-Agent",
    "Access-Control-Expose-Headers": "Accept-Ranges, Content-Length, Content-Range, Content-Type",
    "Vary": "Origin",
    ...extra
  };
}

function isPlaylist(contentType, url, text) {
  return /mpegurl|vnd\.apple\.mpegurl/i.test(contentType) ||
    /\.m3u8?$/i.test(url.pathname) ||
    text.trimStart().startsWith("#EXTM3U");
}

function rewritePlaylist(text, baseUrl, requestUrl) {
  return text.split(/\r?\n/).map((line) => {
    const trimmed = line.trim();
    if (!trimmed) return line;

    // Rewrite URI="..." attributes used by keys, maps and media renditions.
    if (trimmed.startsWith("#")) {
      return line.replace(/URI="([^"]+)"/gi, (_match, value) => {
        try {
          const absolute = new URL(value, baseUrl);
          return 'URI="' + proxyUrl(absolute, requestUrl) + '"';
        } catch {
          return 'URI="' + value + '"';
        }
      });
    }

    try {
      const absolute = new URL(trimmed, baseUrl);
      return proxyUrl(absolute, requestUrl);
    } catch {
      return line;
    }
  }).join("\n");
}

async function fetchAllowed(target, request, hosts) {
  let current = target;
  for (let redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
    if (!isAllowed(current, hosts)) {
      return new Response("Target host is not in ALLOWED_HOSTS.", {
        status: 403,
        headers: corsHeaders({ "Content-Type": "text/plain; charset=utf-8" })
      });
    }

    const headers = new Headers();
    for (const name of ["range", "if-range", "accept", "user-agent"]) {
      const value = request.headers.get(name);
      if (value) headers.set(name, value);
    }

    const upstream = await fetch(current.href, {
      method: request.method === "HEAD" ? "HEAD" : "GET",
      headers,
      redirect: "manual",
      signal: AbortSignal.timeout(15000)
    });

    if ([301, 302, 303, 307, 308].includes(upstream.status)) {
      const location = upstream.headers.get("Location");
      if (!location || redirects === MAX_REDIRECTS) return new Response("Too many redirects.", { status: 502, headers: corsHeaders() });
      current = new URL(location, current);
      continue;
    }
    return { upstream, finalUrl: current };
  }
  return new Response("Redirect limit exceeded.", { status: 502, headers: corsHeaders() });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: corsHeaders() });
    }
    if (!["GET", "HEAD"].includes(request.method)) {
      return new Response("Method not allowed.", { status: 405, headers: corsHeaders() });
    }

    const raw = url.searchParams.get("url");
    if (!raw) return new Response("Missing url parameter.", { status: 400, headers: corsHeaders() });
    if (raw.length > MAX_TARGET_URL_LENGTH) {
      return new Response("Target URL is too long.", { status: 414, headers: corsHeaders() });
    }
    if (await isRateLimited(request, env)) {
      return new Response("Rate limit exceeded. Try again shortly.", {
        status: 429,
        headers: corsHeaders({ "Retry-After": "60" })
      });
    }

    let target;
    try { target = new URL(raw); } catch {
      return new Response("Invalid target URL.", { status: 400, headers: corsHeaders() });
    }

    const hosts = allowedHosts(env);
    if (!hosts.size || !isAllowed(target, hosts)) {
      return new Response("Target host is not allowed. Configure ALLOWED_HOSTS.", {
        status: 403,
        headers: corsHeaders({ "Content-Type": "text/plain; charset=utf-8" })
      });
    }

    try {
      const result = await fetchAllowed(target, request, hosts);
      if (result instanceof Response) return result;
      const { upstream, finalUrl } = result;
      const responseHeaders = new Headers();
      for (const name of ["content-type", "content-length", "content-range", "accept-ranges", "cache-control", "last-modified", "etag"]) {
        const value = upstream.headers.get(name);
        if (value) responseHeaders.set(name, value);
      }

      const type = upstream.headers.get("content-type") || "";
      const looksPlaylist = /mpegurl|vnd\.apple\.mpegurl/i.test(type) || /\.m3u8?$/i.test(finalUrl.pathname);

      if (looksPlaylist && request.method !== "HEAD") {
        const declaredLength = Number(upstream.headers.get("content-length") || 0);
        if (declaredLength > MAX_PLAYLIST_BYTES) {
          return new Response("Playlist exceeds size limit.", { status: 413, headers: corsHeaders() });
        }
        const text = await upstream.text();
        if (text.length > MAX_PLAYLIST_BYTES) {
          return new Response("Playlist exceeds size limit.", { status: 413, headers: corsHeaders() });
        }
        const body = rewritePlaylist(text, finalUrl, url);
        responseHeaders.delete("content-length");
        responseHeaders.set("Content-Type", "application/vnd.apple.mpegurl; charset=utf-8");
        responseHeaders.set("Cache-Control", "no-store");
        return new Response(body, {
          status: upstream.status,
          headers: corsHeaders(Object.fromEntries(responseHeaders))
        });
      }

      return new Response(request.method === "HEAD" ? null : upstream.body, {
        status: upstream.status,
        headers: corsHeaders(Object.fromEntries(responseHeaders))
      });
    } catch (error) {
      return new Response("Upstream request failed: " + (error?.name || "Error"), {
        status: 502,
        headers: corsHeaders({ "Content-Type": "text/plain; charset=utf-8" })
      });
    }
  }
};
