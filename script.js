"use strict";

/* ==========================================
   PLAYON IPTV PLAYER
   SMART AUTO FALLBACK EDITION
========================================== */


/* ==========================================
   DEFAULT SERVER SETTINGS
========================================== */

const DEFAULT_SERVERS = [
    {
        name: "Server 1 - Main",
        enabled: true,
        urls: [
            {
                url: "https://playon-playlist-gateway.playon2.workers.dev/playlist?name=PlayON.m3u",
                enabled: true
            },
            {
                url: "https://raw.githubusercontent.com/Mrbotrx/BDXI_KB/a167f3b6290caaf1711620d27c0575b9d769ac40/KBC/KBC_playlist.m3u",
                enabled: true
            },
            {
                url: "https://playon-playlist-gateway.playon2.workers.dev/playlist?name=temporay.m3u",
                enabled: true
            },
            {
                url: "https://playon-playlist-gateway.playon2.workers.dev/playlist?name=21dec26",
                enabled: true
            }
        ]
    },
    {
        name: "Server 2 - Bypass",
        enabled: true,
        url: "https://playon-playlist-gateway.playon2.workers.dev/playlist?name=Tvchit-active.m3u"
    },
    {
        name: "Server 3 - BDIX",
        enabled: true,
        url: "https://playon-playlist-gateway.playon2.workers.dev/playlist?name=Bypass-3-active.m3u"
    },
    {
        name: "Server 4 - BD IPTV",
        enabled: true,
        url: "https://playon-playlist-gateway.playon2.workers.dev/playlist?name=neoxinic-active.m3u"
    },
    {
        name: "Server 5 - Multiple",
        enabled: true,
        url: "https://playon-playlist-gateway.playon2.workers.dev/playlist?name=Rokonip.m3u"
    },
    {
        name: "Server 6 - FreeHunter",
        enabled: true,
        url: "https://playon-playlist-gateway.playon2.workers.dev/playlist?name=FreeHunter-active.m3u"
    },
    {
        name: "Server 7 - SHIPTV",
        enabled: true,
        url: "https://raw.githubusercontent.com/shiptv75/SHIPTV/c7d7b3488ce6dc137d5a4d5f246fd4562cd4af2a/playlist.m3u"
    },
    {
        name: "Server 8 - Backup Server 4",
        enabled: true,
        url: "https://playon-playlist-gateway.playon2.workers.dev/playlist?name=backupserver4.m3u"
    }
];

const PROXY_URL =
    "https://playon-custom-stream-proxy.playon2.workers.dev/";

const STORAGE_KEY = "playon_servers_v1";
const FILE_DB_NAME = "playon_local_playlists";
const FILE_DB_VERSION = 2;
const FILE_STORE_NAME = "playlists";
const PLAYLIST_CACHE_STORE = "playlist_cache";

const OLD_IPTV_ORG_URL =
    "https://iptv-org.github.io/iptv/index.m3u";

const NAVIGATION_HIDE_DELAY = 3000;

// Temporary branding: show the PlayON logo on every channel row.
const PLAYON_CHANNEL_LOGO = "./PlayON.svg";
let playONActiveCategory = "all";

const PLAYON_FAVORITES_KEY = "playon_favourite_channels_v1";
let playONFavoriteKeys = (() => {
    try {
        const saved = JSON.parse(localStorage.getItem(PLAYON_FAVORITES_KEY) || "[]");
        return new Set(Array.isArray(saved) ? saved.filter(key => typeof key === "string") : []);
    } catch (_) {
        return new Set();
    }
})();

function getChannelFavoriteKey(channel) {
    if (!channel) return "";
    return JSON.stringify([
        String(channel.serverId || ""),
        String(channel.url || channel.name || "")
    ]);
}

function isFavoriteChannel(channel) {
    return playONFavoriteKeys.has(getChannelFavoriteKey(channel));
}

function savePlayONFavorites() {
    try {
        localStorage.setItem(PLAYON_FAVORITES_KEY, JSON.stringify([...playONFavoriteKeys]));
    } catch (error) {
        console.warn("PlayON favourites could not be saved", error);
    }
}

function toggleFavoriteChannel(channel) {
    const key = getChannelFavoriteKey(channel);
    if (!key) return;
    if (playONFavoriteKeys.has(key)) playONFavoriteKeys.delete(key);
    else playONFavoriteKeys.add(key);
    savePlayONFavorites();
    renderChannels();
}


const STREAM_START_TIMEOUT = 1800;
const NETWORK_RETRY_DELAY = 500;
const MAX_NETWORK_RETRIES = 2;


// Persistent PlayON preferences. Stored locally in this browser only.
const PLAYON_SETTINGS_KEY = "playon_preferences_v1";
const playONSettingsDefaults = { volume:70, remember:true, autoFullscreen:false, reconnect:true, smartRecovery:true, shortcuts:true, lightTheme:false, amoledTheme:false, autoNext:false, compactList:false, videoMode:"stretch", qualityMode:"auto" };
let playONSettings = (() => { try { return { ...playONSettingsDefaults, ...JSON.parse(localStorage.getItem(PLAYON_SETTINGS_KEY) || "{}") }; } catch { return { ...playONSettingsDefaults }; } })();
function savePlayONSettings() { try { localStorage.setItem(PLAYON_SETTINGS_KEY, JSON.stringify(playONSettings)); } catch (error) { console.warn("PlayON settings could not be saved", error); } }
function applyPlayONTheme() { document.body.classList.toggle("playon-light-theme", !!playONSettings.lightTheme); }
function applyPlayONAmoledTheme() { document.body.classList.toggle("playon-amoled-theme", !!playONSettings.amoledTheme); }

const $ = id => document.getElementById(id);

const video = $("video");
const videoContainer = $("video-container");
const playerShell = $("player-shell");
const channelsBox = $("channels");
const searchInput = $("channel-search");
const channelName = $("channel-name");
const channelCount = $("channel-count");
const searchStatus = $("search-status");
const clearSearchButton = $("clear-search");

function clearProlongedBufferTimer() {
    if (prolongedBufferTimer) clearTimeout(prolongedBufferTimer);
    prolongedBufferTimer = null;
}

function scheduleProlongedBufferRecovery() {
    // waiting/stalled can fire repeatedly during one buffering episode.
    // Keep the first timer instead of resetting it on every event.
    if (prolongedBufferTimer || !playONSettings.smartRecovery || video.paused) return;

    const watchedSession = playbackSession;
    const watchedIndex = currentAttemptIndex;
    const watchedUrl = currentAttemptURL;
    const startTime = video.currentTime;

    prolongedBufferTimer = setTimeout(() => {
        prolongedBufferTimer = null;
        if (
            watchedSession !== playbackSession ||
            watchedIndex !== currentAttemptIndex ||
            watchedUrl !== currentAttemptURL ||
            video.paused ||
            video.currentTime > startTime + 0.25
        ) return;

        console.warn("PlayON: Buffering made no progress for 3 seconds. Starting recovery.");
        if (currentAttemptURL) {
            recordStreamFailure(currentAttemptURL);
            // A source that has stalled for the full recovery window should
            // not consume another retry before trying the next playlist URL.
            sameUrlRetryUsed.add(currentAttemptURL);
        }
        tryNextFallback(watchedSession);
    }, 3000);
}

video.addEventListener("waiting", () => {
    scheduleProlongedBufferRecovery();
    recordPlayONStall(playbackSession, "start");
});
video.addEventListener("stalled", () => {
    scheduleProlongedBufferRecovery();
    recordPlayONStall(playbackSession, "start");
});
video.addEventListener("playing", () => {
    clearProlongedBufferTimer();
    recordPlayONStall(playbackSession, "end");
});
video.addEventListener("timeupdate", () => {
    const diagnostic = currentAttemptDiagnostic;
    if (!diagnostic?.hasPlayed || Date.now() - (diagnostic.lastBufferSnapshotAt || 0) < 8000) return;
    diagnostic.lastBufferSnapshotAt = Date.now();
    savePlayONDiagnostic("buffer-snapshot", { buffer: getPlayONDiagnosticBufferState() });
});
video.addEventListener("error", () => {
    if (!currentAttemptDiagnostic) return;
    savePlayONDiagnostic("media-error", {
        mediaErrorCode: Number(video.error?.code || 0) || null,
        mediaErrorMessage: String(video.error?.message || "").slice(0, 180),
        buffer: getPlayONDiagnosticBufferState()
    });
});

let hls = null;
let mpegtsPlayer = null;
let dashPlayer = null;
let engineFallbackTried = false;
let servers = [];
let channelList = [];
let activeServerId = null;
let currentChannelIndex = -1;
let navigationChannelIndex = -1;
let currentVideoMode = "stretch";
let navigationTimer = null;

let playbackSession = 0;
let fallbackQueue = [];
let fallbackServersLoadedForSession = new Set();
// Give only the first automatic Main Server startup one same-URL retry.
let firstPrimaryStartupRetryPending = false;
let firstPrimaryStartupRetry = null;
let startupTimer = null;
let networkRetryCount = 0;
let mediaRecoveryUsed = false;
let currentAttemptIndex = -1;
let nativePlaybackSession = -1;
let sameUrlRetryUsed = new Set();
let recoveryTransitioning = false;
let prolongedBufferTimer = null;

// Experimental live-delay mode. If repeated buffer stalls occur,
// the current playback session automatically returns to the safer target.
let lowDelayFallbackForSession = false;
let lowDelayStallCount = 0;
let lowDelayStallWindowStart = 0;

const makeId = () =>
    window.crypto?.randomUUID?.() ||
    "server-" + Date.now() + "-" +
    Math.random().toString(36).slice(2);


/* ==========================================
   INDEXED DB
========================================== */

function openPlaylistDB() {
    return new Promise((resolve, reject) => {
        const request = indexedDB.open(
            FILE_DB_NAME,
            FILE_DB_VERSION
        );

        request.onupgradeneeded = () => {
            const db = request.result;

            if (!db.objectStoreNames.contains(FILE_STORE_NAME)) {
                db.createObjectStore(FILE_STORE_NAME, {
                    keyPath: "id"
                });
            }

            // Keep remote playlist snapshots separately from uploaded files.
            if (!db.objectStoreNames.contains(PLAYLIST_CACHE_STORE)) {
                db.createObjectStore(PLAYLIST_CACHE_STORE, {
                    keyPath: "id"
                });
            }
        };

        request.onsuccess = () => resolve(request.result);
        request.onerror = () => reject(request.error);
    });
}

async function saveLocalPlaylist(id, name, content) {
    const db = await openPlaylistDB();

    return new Promise((resolve, reject) => {
        const tx = db.transaction(FILE_STORE_NAME, "readwrite");

        tx.objectStore(FILE_STORE_NAME).put({
            id,
            name,
            content
        });

        tx.oncomplete = () => {
            db.close();
            resolve();
        };

        tx.onerror = () => {
            db.close();
            reject(tx.error);
        };
    });
}

async function getLocalPlaylist(id) {
    const db = await openPlaylistDB();

    return new Promise((resolve, reject) => {
        const request = db
            .transaction(FILE_STORE_NAME, "readonly")
            .objectStore(FILE_STORE_NAME)
            .get(id);

        request.onsuccess = () => {
            db.close();
            resolve(request.result || null);
        };

        request.onerror = () => {
            db.close();
            reject(request.error);
        };
    });
}

async function deleteLocalPlaylist(id) {
    const db = await openPlaylistDB();

    return new Promise((resolve, reject) => {
        const tx = db.transaction(FILE_STORE_NAME, "readwrite");

        tx.objectStore(FILE_STORE_NAME).delete(id);

        tx.oncomplete = () => {
            db.close();
            resolve();
        };

        tx.onerror = () => {
            db.close();
            reject(tx.error);
        };
    });
}

/* ==========================================
   REMOTE PLAYLIST CACHE
========================================== */

async function savePlaylistCache(serverId, content, playlistURL) {
    if (!serverId || typeof content !== "string" ||
        !content.includes("#EXTM3U")) return;

    let db;
    try {
        db = await openPlaylistDB();

        await new Promise((resolve, reject) => {
            const tx = db.transaction(PLAYLIST_CACHE_STORE, "readwrite");
            tx.objectStore(PLAYLIST_CACHE_STORE).put({
                id: serverId,
                content,
                playlistURL,
                updatedAt: Date.now()
            });
            tx.oncomplete = resolve;
            tx.onerror = () => reject(tx.error);
            tx.onabort = () => reject(tx.error);
        });
    } catch (error) {
        // Cache is an optimization. A quota/private-mode error must not
        // prevent normal live playback.
        console.warn("PlayON: Playlist cache could not be saved:", error);
    } finally {
        db?.close();
    }
}

async function getPlaylistCache(serverId) {
    let db;
    try {
        db = await openPlaylistDB();

        return await new Promise((resolve, reject) => {
            const request = db
                .transaction(PLAYLIST_CACHE_STORE, "readonly")
                .objectStore(PLAYLIST_CACHE_STORE)
                .get(serverId);

            request.onsuccess = () => resolve(request.result || null);
            request.onerror = () => reject(request.error);
        });
    } catch (error) {
        console.warn("PlayON: Playlist cache unavailable:", error);
        return null;
    } finally {
        db?.close();
    }
}


/* ==========================================
   SERVER STORAGE
========================================== */

function ensureDefaultServers(saved) {
    const result = Array.isArray(saved) ? saved : [];

    const customServers = result.filter(s =>
        s &&
        typeof s.url === "string" &&
        s.url !== OLD_IPTV_ORG_URL &&
        !DEFAULT_SERVERS.some(item =>
            item.name === s.name
        )
    ).map(s => ({
        id: s.id || makeId(),
        name: s.name || "My Server",
        url: s.url,
        type: s.type === "file" ? "file" : "url",
        enabled: s.enabled !== false
    }));

    const defaults = DEFAULT_SERVERS.map((item, index) => {
        const existing = result.find(s =>
            s &&
            (
                s.name === item.name ||
                s.id === "playon-default-" + (index + 1)
            )
        );

        const configuredSources = Array.isArray(item.urls) ? item.urls : [{ url: item.url, enabled: true }];
        const savedSources = Array.isArray(existing?.urls) ? existing.urls : [];
        const urls = configuredSources.map(source => {
            const sourceURL = typeof source.url === "string" ? source.url.trim() : "";
            const savedSource = savedSources.find(saved =>
                saved && typeof saved.url === "string" && saved.url.trim() === sourceURL
            );
            // Default playlist-link switches are controlled by DEFAULT_SERVERS in script.js.
            // Browser-saved values must not override the code.
            const enabled = source.enabled === true;
            return { url: sourceURL, enabled };
        });

        return {
            id: existing?.id || "playon-default-" + (index + 1),
            name: item.name,
            url: urls[0]?.url || "",
            urls,
            // The hard-coded server flag is authoritative for built-in servers.
            enabled: item.enabled !== false,
            type: "url"
        };
    });

    return [...defaults, ...customServers];
}

function getServerPlaylistUrls(server) {
    if (!server || server.enabled === false || server.type === "file") return [];
    if (Array.isArray(server.urls)) {
        return server.urls.filter(source =>
            source && source.enabled === true &&
            typeof source.url === "string" && source.url.trim()
        ).map(source => source.url.trim());
    }
    return typeof server.url === "string" && server.url.trim() ? [server.url.trim()] : [];
}

function isServerAvailable(server) {
    if (!server || server.enabled === false) return false;
    return server.type === "file" || getServerPlaylistUrls(server).length > 0;
}

function getAvailableServers() {
    return servers.filter(isServerAvailable);
}

function getEnabledCachedPlaylistURL(server, cached) {
    const cachedURL = cached?.playlistURL;
    if (typeof cachedURL !== "string" || !cachedURL) return null;

    return getServerPlaylistUrls(server).find(sourceURL =>
        sourceURL === cachedURL || getProxyURL(sourceURL) === cachedURL
    ) || null;
}

function saveServers() {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(servers));
}

function loadSavedServers() {
    try {
        servers = ensureDefaultServers(
            JSON.parse(localStorage.getItem(STORAGE_KEY) || "[]")
        );
    } catch {
        servers = ensureDefaultServers([]);
    }

    saveServers();
    activeServerId = getAvailableServers()[0]?.id || null;
}

function isDefaultServer(server) {
    return DEFAULT_SERVERS.some(s =>
        s.name === server.name
    );
}

function getActiveServer() {
    return servers.find(s => s.id === activeServerId) || null;
}

function getActiveChannels() {
    return channelList
        .map((channel, index) => ({ ...channel, index }))
        .filter(channel => channel.serverId === activeServerId);
}

// The All Channels navigation always displays the primary Main server,
// regardless of which playlist tab was selected previously.
async function showMainServerChannels() {
    const mainServer = servers.find(server =>
        server.name === DEFAULT_SERVERS[0]?.name && isServerAvailable(server)
    ) || getAvailableServers()[0];

    if (!mainServer) {
        activeServerId = null;
        renderServerTabs();
        renderChannels();
        updateChannelCount();
        if (searchStatus) searchStatus.textContent = "No enabled servers are available.";
        return;
    }

    const alreadyLoaded = channelList.some(channel => channel.serverId === mainServer.id);

    if (!alreadyLoaded) {
        if (searchStatus) searchStatus.textContent = "Loading Main server channels...";
        try {
            await loadOneServer(mainServer, false, false);
        } catch (error) {
            if (searchStatus) searchStatus.textContent = "Main server could not be loaded: " + (error?.message || "Unknown error");
            return;
        }
    }

    activeServerId = mainServer.id;
    playONActiveCategory = "all";
    document.querySelectorAll(".category-tab").forEach(tab => tab.classList.toggle("active", tab.dataset.category === "all"));
    if (searchInput) searchInput.value = "";
    updateClearButton();
    renderServerTabs();
    renderChannels();
    updateChannelCount();

    const count = getActiveChannels().length;
    if (searchStatus) {
        searchStatus.textContent = count
            ? `Showing ${count.toLocaleString()} channels from ${mainServer.name}.`
            : "The Main server playlist loaded, but it contains no channels.";
    }
}

function getPlayingChannel() {
    return currentChannelIndex >= 0
        ? channelList[currentChannelIndex]
        : null;
}


/* ==========================================
   SERVER MANAGER
========================================== */

function createServerManager() {
    const panel = $("playlist-panel");
    if (!panel) return;

    const manager = document.createElement("div");
    manager.id = "playon-server-manager";

    manager.innerHTML = `
        <div class="server-manager-heading"><h3 class="server-heading">My Playlists &amp; Servers</h3><button type="button" id="playlist-drawer-close" class="playlist-drawer-close" aria-label="Close My Playlists">×</button></div>
        <p class="server-hint">Add your own IPTV playlist by URL or upload an M3U / M3U8 file. Your saved playlists stay on this device.</p>

        <form id="server-add-form">
            <input id="server-name-input"
                type="text" placeholder="Playlist name" required>

            <input id="server-url-input"
                type="url" placeholder="Paste your M3U / M3U8 playlist URL" required>

            <button type="submit" class="load-btn">＋ Add My Playlist</button>
        </form>

        <div class="local-playlist-box">
            <h4>Upload Your Playlist File</h4>

            <input id="local-playlist-name"
                type="text" placeholder="Playlist name (optional)">

            <label for="local-playlist-input" class="local-upload-label">
                ＋ Choose M3U / M3U8 File
            </label>

            <input id="local-playlist-input" type="file"
                accept=".m3u,.m3u8" hidden>

            <p id="local-upload-status">
                Choose an M3U / M3U8 file from this device.
            </p>
        </div>

        <button type="button" id="load-all-servers">
            Load All Servers
        </button>

        <div id="server-list"></div>

        <p class="server-hint">
            Your custom playlists are saved on this device. Default servers are also available.
        </p>
    `;

    panel.appendChild(manager);

    $("playlist-drawer-close")?.addEventListener("click", () => {
        document.body.classList.remove("playlist-drawer-open");
    });

    $("server-add-form").addEventListener("submit", event => {
        event.preventDefault();

        const name = $("server-name-input").value.trim();
        const url = $("server-url-input").value.trim();

        try {
            const parsed = new URL(url);

            if (!["http:", "https:"].includes(parsed.protocol)) {
                throw new Error();
            }

            if (servers.some(s => s.url === parsed.href)) {
                alert("This playlist is already added.");
                return;
            }

            const server = {
                id: makeId(),
                name,
                url: parsed.href,
                type: "url"
            };

            servers.push(server);
            saveServers();

            $("server-name-input").value = "";
            $("server-url-input").value = "";

            renderServerList();
            renderServerTabs();
            loadOneServer(server, true);

        } catch {
            alert("Enter a valid HTTP/HTTPS playlist URL.");
        }
    });

    $("local-playlist-input").addEventListener(
        "change",
        handleLocalPlaylistUpload
    );

    $("load-all-servers").addEventListener("click", loadAllServers);

    renderServerList();
}


/* ==========================================
   LOCAL PLAYLIST UPLOAD
========================================== */

async function handleLocalPlaylistUpload(event) {
    const file = event.target.files?.[0];
    if (!file) return;

    const status = $("local-upload-status");

    try {
        if (!/\.(m3u|m3u8)$/i.test(file.name)) {
            throw new Error("Select an M3U or M3U8 file.");
        }

        status.textContent = "Reading playlist...";

        const content = await file.text();

        if (!content.includes("#EXTM3U")) {
            throw new Error("Invalid M3U playlist.");
        }

        const name = $("local-playlist-name").value.trim() ||
            file.name.replace(/\.(m3u|m3u8)$/i, "");

        const server = {
            id: makeId(),
            name,
            url: "local-file://" + makeId(),
            type: "file"
        };

        await saveLocalPlaylist(server.id, file.name, content);

        servers.push(server);
        saveServers();

        $("local-playlist-name").value = "";

        renderServerList();
        renderServerTabs();

        await loadOneServer(server, true);

        status.textContent = "Playlist uploaded successfully.";

    } catch (error) {
        status.textContent = error.message;
        alert("Upload failed: " + error.message);

    } finally {
        event.target.value = "";
    }
}


/* ==========================================
   SERVER LIST
========================================== */

function renderServerList() {
    const list = $("server-list");
    if (!list) return;
    list.innerHTML = "";

    // Hidden built-in servers stay in the internal configuration, but are not shown in PlayON.
    servers.filter(server => !isDefaultServer(server) || isServerAvailable(server))
        .forEach(server => {
            const index = servers.indexOf(server);
            const item = document.createElement("div");
            item.className = "server-item";
            item.dataset.serverId = server.id;

            const info = document.createElement("div");
            info.className = "server-info";
            const name = document.createElement("strong");
            name.textContent = server.name;
            const type = document.createElement("small");
            type.textContent = server.type === "file" ? "Local Playlist" : `Server ${index + 1}`;
            info.append(name, type);

            const actions = document.createElement("div");
            actions.className = "server-buttons";
            const load = document.createElement("button");
            load.textContent = "Load";
            load.type = "button";
            load.disabled = !isServerAvailable(server);
            load.addEventListener("click", () => loadOneServer(server, true));
            actions.appendChild(load);

            if (!isDefaultServer(server)) {
                const remove = document.createElement("button");
                remove.textContent = "×";
                remove.type = "button";
                remove.className = "server-remove";
                remove.addEventListener("click", () => removeServer(server));
                actions.appendChild(remove);
            }

            item.append(info, actions);
            list.appendChild(item);
        });
}

async function removeServer(server) {
    if (isDefaultServer(server)) {
        alert("Default servers cannot be removed.");
        return;
    }

    if (!confirm(`Remove ${server.name}?`)) return;

    const playing = getPlayingChannel();

    if (playing?.serverId === server.id) {
        stopPlayer();
        currentChannelIndex = -1;
    }

    servers = servers.filter(s => s.id !== server.id);
    channelList = channelList.filter(c => c.serverId !== server.id);

    if (server.type === "file") {
        try {
            await deleteLocalPlaylist(server.id);
        } catch (error) {
            console.error(error);
        }
    }

    if (playing && playing.serverId !== server.id) {
        currentChannelIndex = channelList.findIndex(
            c => c.serverId === playing.serverId && c.url === playing.url
        );
    }

    if (activeServerId === server.id) {
        activeServerId = servers[0]?.id || null;
    }

    saveServers();
    renderServerList();
    renderServerTabs();
    renderChannels();
    updateChannelCount();
}


/* ==========================================
   SERVER TABS
========================================== */

function createServerTabs() {
    const tabs = document.createElement("div");
    tabs.id = "playon-server-tabs";
    tabs.className = "playon-server-tabs";

    channelsBox.parentNode.insertBefore(tabs, channelsBox);
}

function renderServerTabs() {
    const tabs = $("playon-server-tabs");
    if (!tabs) return;

    tabs.innerHTML = "";

    getAvailableServers().forEach(server => {
        const count = channelList.filter(
            c => c.serverId === server.id
        ).length;

        const button = document.createElement("button");
        button.type = "button";
        button.className = "playon-server-tab";

        if (server.id === activeServerId) {
            button.classList.add("active");
        }

        button.textContent = server.name;

        const badge = document.createElement("small");
        badge.textContent = count;
        button.appendChild(badge);

        button.addEventListener("click", () => {
            const playing = getPlayingChannel();

            cancelFallback();

            if (playing && playing.serverId !== server.id) {
                stopPlayer();
                currentChannelIndex = -1;
            }

            activeServerId = server.id;

            searchInput.value = "";
            updateClearButton();

            renderServerTabs();
            renderChannels();
            updateChannelCount();

            // Switching server should immediately start its first channel.
            const firstChannel = getActiveChannels()[0];
            if (firstChannel) {
                video.autoplay = true;
                video.playsInline = true;
                playChannel(firstChannel.index);
            }
        });

        tabs.appendChild(button);
    });
}


/* ==========================================
   M3U PARSER
========================================== */

function parseM3U(data, playlistUrl, server) {
    const parsed = [];
    const groupedChannels = new Map();
    const lines = data.split(/\r?\n/);

    let current = null;

    const flushChannel = () => {
        if (!current || !current.streamUrls.length) {
            current = null;
            return;
        }

        const uniqueUrls = [...new Set(current.streamUrls)];
        const normalizedName = normalizeChannelName(current.name);
        const tvgId = String(current.tvgId || "").trim();
        const identity = tvgId
            ? "id:" + tvgId.toLowerCase()
            : "name:" + (normalizedName || String(current.name).trim().toLowerCase());

        const existing = groupedChannels.get(identity);
        if (existing) {
            for (const url of uniqueUrls) {
                if (!existing.streamUrls.includes(url)) existing.streamUrls.push(url);
            }
            if (!existing.url && existing.streamUrls.length) {
                existing.url = existing.streamUrls[0];
            }
            existing.sourceServerMap = existing.sourceServerMap || {};
            existing.sourceTierMap = existing.sourceTierMap || {};
            for (const [url, sourceServer] of Object.entries(current.sourceServerMap || {})) {
                existing.sourceServerMap[url] = sourceServer;
            }
            for (const [url, tier] of Object.entries(current.sourceTierMap || {})) {
                existing.sourceTierMap[url] = tier;
            }
            if (!existing.logo && current.logo) existing.logo = current.logo;
            if (!existing.tvgId && tvgId) existing.tvgId = tvgId;
            if (!existing.tvgName && current.tvgName) existing.tvgName = current.tvgName;
        } else {
            const channel = {
                id: makeId(),
                name: current.name,
                tvgName: current.tvgName || current.name,
                tvgId,
                url: uniqueUrls[0],
                streamUrls: uniqueUrls,
                sourceServerMap: { ...(current.sourceServerMap || {}) },
                sourceTierMap: { ...(current.sourceTierMap || {}) },
                logo: current.logo,
                server: server.name,
                serverId: server.id
            };
            groupedChannels.set(identity, channel);
            parsed.push(channel);
        }

        current = null;
    };

    for (const raw of lines) {
        const line = raw.trim();
        if (!line) continue;

        if (line.startsWith("#EXTINF:")) {
            flushChannel();

            const comma = line.lastIndexOf(",");
            const name = comma >= 0
                ? line.slice(comma + 1).trim()
                : "Unknown Channel";
            const logoMatch = line.match(/tvg-logo="([^"]*)"/i);
            const idMatch = line.match(/tvg-id="([^"]*)"/i);
            const tvgNameMatch = line.match(/tvg-name="([^"]*)"/i);

            current = {
                name: name || (tvgNameMatch ? tvgNameMatch[1].trim() : "Unknown Channel"),
                tvgName: tvgNameMatch ? tvgNameMatch[1].trim() : (name || "Unknown Channel"),
                tvgId: idMatch ? idMatch[1].trim() : "",
                logo: logoMatch ? logoMatch[1] : "",
                streamUrls: [],
                sourceServerMap: {},
                sourceTierMap: {},
                pendingSourceTier: "UNKNOWN",
                pendingSourceServer: ""
            };
            continue;
        }

        if (line.startsWith("#PLAYON-SOURCE-TIER:")) {
            if (!current) continue;
            const tierParts = line.slice("#PLAYON-SOURCE-TIER:".length).split("|").map(part => part.trim());
            const tierValue = (tierParts[0] || "").toUpperCase();
            const serverPart = tierParts.find(part => /^server=/i.test(part));
            current.pendingSourceTier = ["STRONG", "MEDIUM", "SLOW", "WEAK", "UNCERTAIN"].includes(tierValue)
                ? tierValue
                : "UNKNOWN";
            // Preserve the playlist builder's provider label (e.g. AynaOTT).
            // The hostname alone may not identify the source provider.
            current.pendingSourceServer = serverPart
                ? serverPart.slice(serverPart.indexOf("=") + 1).trim()
                : "";
            continue;
        }

        if (line.startsWith("#PLAYON-SOURCE:")) {
            if (!current) continue;
            const directive = line.slice("#PLAYON-SOURCE:".length).trim();
            let sourceServer = current.pendingSourceServer || server.name;
            let sourceURL = "";
            let sourceTier = current.pendingSourceTier || "UNKNOWN";

            // Current master format: #PLAYON-SOURCE:STRONG https://host/path
            // Also accept MEDIUM/SLOW labels emitted by the private playlist builder.
            const tieredMatch = directive.match(/^(STRONG|MEDIUM|SLOW|WEAK|UNCERTAIN)\s+(.+)$/i);
            if (tieredMatch) {
                sourceTier = tieredMatch[1].toUpperCase();
                sourceURL = tieredMatch[2].trim();
            } else {
                // Backward-compatible format: #PLAYON-SOURCE-TIER:STRONG
                // followed by #PLAYON-SOURCE:Server Name|https://host/path
                const separator = directive.indexOf("|");
                if (separator <= 0) continue;
                sourceServer = directive.slice(0, separator).trim() || server.name;
                sourceURL = directive.slice(separator + 1).trim();
            }

            try {
                const url = new URL(sourceURL, playlistUrl);
                if (["http:", "https:"].includes(url.protocol)) {
                    if (!current.streamUrls.includes(url.href)) current.streamUrls.push(url.href);
                    if (tieredMatch && !current.pendingSourceServer) {
                        sourceServer = url.hostname;
                    }
                    // This exact Ekattor HD Main Server URL is confirmed by the
                    // playlist owner as Akash Go; do not relabel other GPCDN URLs.
                    if (
                        /ekattor\s*hd/i.test(`${current.name} ${current.tvgName}`) &&
                        url.href === "https://nkafmbewiff.gpcdn.net/tile_1/master.m3u8"
                    ) {
                        sourceServer = "Akash Go";
                    }
                    current.sourceServerMap[url.href] = sourceServer;
                    current.sourceTierMap[url.href] = sourceTier;
                    current.pendingSourceTier = "UNKNOWN";
                    current.pendingSourceServer = "";
                }
            } catch (error) {
                console.warn("Invalid PlayON source directive:", sourceURL);
            }
            continue;
        }

        if (line.startsWith("#")) continue;
        if (!current) continue;

        try {
            if (server.type === "file" && !/^https?:\/\//i.test(line)) {
                console.warn("Skipping relative stream:", line);
                continue;
            }

            const url = new URL(line, playlistUrl);
            if (!["http:", "https:"].includes(url.protocol)) continue;
            if (!current.streamUrls.includes(url.href)) current.streamUrls.push(url.href);
            if (!current.sourceServerMap[url.href]) {
                const isEkattorAkashGo =
                    /ekattor\s*hd/i.test(`${current.name} ${current.tvgName}`) &&
                    url.href === "https://nkafmbewiff.gpcdn.net/tile_1/master.m3u8";
                current.sourceServerMap[url.href] = isEkattorAkashGo ? "Akash Go" : server.name;
            }
            current.sourceTierMap[url.href] = "UNKNOWN";
        } catch (error) {
            console.warn("Invalid stream:", line);
        }
    }

    flushChannel();
    return parsed;
}
/* ==========================================
   SMART NEXT-CHANNEL CONNECTION WARMUP
========================================== */

const PRECONNECT_LINK_ATTRIBUTE = "data-playon-preconnect";

function warmNextChannelConnection(currentIndex) {
    if (!Array.isArray(channelList) || !channelList.length) return;

    const active = getActiveChannels();
    if (!active.length) return;

    const position = active.findIndex(item => item.index === currentIndex);
    const candidates = [
        channelList[currentIndex],
        position >= 0 && active[position + 1]
            ? channelList[active[position + 1].index]
            : null
    ].filter(channel => channel?.url);

    // Preconnect to the current/next channel endpoints, including alternate
    // URLs grouped under the same EXTINF entry. This only prepares connections.
    const origins = [];
    for (const channel of candidates) {
        const urls = Array.isArray(channel.streamUrls)
            ? channel.streamUrls
            : [channel.url];
        for (const streamUrl of urls) {
            try {
                const parsed = new URL(streamUrl, window.location.href);
                if (["http:", "https:"].includes(parsed.protocol) &&
                    !origins.includes(parsed.origin)) {
                    origins.push(parsed.origin);
                }
            } catch {
                // Ignore malformed or non-HTTP stream URLs.
            }
        }
    }

    const existing = [...document.head.querySelectorAll(
        `link[${PRECONNECT_LINK_ATTRIBUTE}]`
    )];
    const existingOrigins = new Set(existing.map(link => link.href));

    for (const origin of origins) {
        if (existingOrigins.has(origin + "/")) continue;

        const link = document.createElement("link");
        link.rel = "preconnect";
        link.href = origin;
        link.crossOrigin = "anonymous";
        link.setAttribute(PRECONNECT_LINK_ATTRIBUTE, "true");
        document.head.appendChild(link);
    }

    // Keep the hint list small so it does not waste browser connections.
    const links = [...document.head.querySelectorAll(
        `link[${PRECONNECT_LINK_ATTRIBUTE}]`
    )];
    links.slice(0, Math.max(0, links.length - 2)).forEach(link => link.remove());
}


const NEXT_CHANNEL_PREFETCH_ATTRIBUTE = "data-playon-next-prefetch";
let nextChannelPrefetchController = null;

// Best-effort warm cache for the next HLS channel.
async function warmNextHlsMedia(url, signal) {
    const fetchOptions = { mode: "cors", credentials: "omit", cache: "force-cache", referrerPolicy: "no-referrer", signal };
    const readText = async resourceURL => {
        const response = await fetch(resourceURL, fetchOptions);
        if (!response.ok) throw new Error("Prefetch HTTP " + response.status);
        return response.text();
    };

    let playlistURL = new URL(url, window.location.href);
    let playlist = await readText(playlistURL.href);
    if (signal.aborted) return;

    // Resolve a master playlist to its lowest-bandwidth variant.
    if (/#EXT-X-STREAM-INF:/i.test(playlist)) {
        const lines = playlist.split(/\r?\n/);
        let best = null;
        for (let i = 0; i < lines.length; i++) {
            const info = lines[i].match(/#EXT-X-STREAM-INF:([^\n]+)/i);
            if (!info) continue;
            const uri = lines.slice(i + 1).find(line => line.trim() && !line.trim().startsWith("#"));
            if (!uri) continue;
            const bandwidth = Number(info[1].match(/BANDWIDTH=(\d+)/i)?.[1] || 0);
            if (!best || bandwidth < best.bandwidth) best = { uri: uri.trim(), bandwidth };
        }
        if (!best) return;
        playlistURL = new URL(best.uri, playlistURL);
        playlist = await readText(playlistURL.href);
    }

    if (signal.aborted) return;
    const firstSegment = playlist.split(/\r?\n/)
        .map(line => line.trim())
        .find(line => line && !line.startsWith("#"));
    if (!firstSegment) return;

    const segmentURL = new URL(firstSegment, playlistURL);
    if (!["http:", "https:"].includes(segmentURL.protocol)) return;
    const segmentResponse = await fetch(segmentURL.href, fetchOptions);
    if (!segmentResponse.ok) return;

    // Warm at most 4 MB of the next channel's first segment. Some IPTV
    // CDNs omit Content-Length, so enforce the cap while streaming instead
    // of skipping useful prefetches whenever the size header is unavailable.
    const maxBytes = 4 * 1024 * 1024;
    const declaredSize = Number(segmentResponse.headers.get("content-length") || 0);
    if (declaredSize > maxBytes) {
        try { await segmentResponse.body?.cancel(); } catch (_) {}
        return;
    }

    if (!segmentResponse.body?.getReader) {
        if (declaredSize > 0 && declaredSize <= maxBytes) {
            await segmentResponse.arrayBuffer();
        }
        return;
    }

    const reader = segmentResponse.body.getReader();
    let receivedBytes = 0;
    try {
        while (true) {
            const { done, value } = await reader.read();
            if (done) break;
            receivedBytes += value?.byteLength || 0;
            if (receivedBytes > maxBytes) {
                await reader.cancel();
                break;
            }
        }
    } finally {
        try { reader.releaseLock(); } catch (_) {}
    }
}

function clearNextChannelManifestPrefetch() {
    if (nextChannelPrefetchController) {
        nextChannelPrefetchController.abort();
        nextChannelPrefetchController = null;
    }
    document.head.querySelectorAll(
        `link[${NEXT_CHANNEL_PREFETCH_ATTRIBUTE}]`
    ).forEach(link => link.remove());
}

// Hint the browser to fetch only the next HLS playlist (not video segments).
// This is deliberately skipped on data-saving and very slow connections.
function prefetchNextChannelManifest(currentIndex) {
    clearNextChannelManifestPrefetch();

    if (navigator.connection?.saveData ||
        ["slow-2g", "2g"].includes(navigator.connection?.effectiveType)) return;

    const active = getActiveChannels();
    const position = active.findIndex(item => item.index === currentIndex);
    const next = position >= 0 ? channelList[active[position + 1]?.index] : null;
    const url = next?.url;

    // MPEG-TS and unknown URLs are not prefetched.
    if (!url || getStreamFormat(url) !== "hls") return;

    try {
        const parsed = new URL(url, window.location.href);
        if (!["http:", "https:"].includes(parsed.protocol)) return;

        const link = document.createElement("link");
        link.rel = "prefetch";
        link.as = "fetch";
        link.href = parsed.href;
        link.crossOrigin = "anonymous";
        link.referrerPolicy = "no-referrer";
        link.setAttribute(NEXT_CHANNEL_PREFETCH_ATTRIBUTE, "true");
        document.head.appendChild(link);
        nextChannelPrefetchController = new AbortController();
        warmNextHlsMedia(parsed.href, nextChannelPrefetchController.signal)
            .catch(error => {
                if (error?.name !== "AbortError") {
                    console.debug("PlayON: Next-channel warm cache skipped:", error);
                }
            });
    } catch {
        // Prefetch is optional and must never interrupt playback.
    }
}

/* ==========================================
   LOAD SERVER
========================================== */

function isSkyM3U(server, url = server.url) {
    return server.type !== "file" &&
        typeof url === "string" &&
        url.includes("go.skym3u.dev");
}

function getProxyURL(url) {
    return PROXY_URL + "?url=" + encodeURIComponent(url);
}

async function loadOneServer(server, activate = false, silent = false) {
    const row = [...document.querySelectorAll(".server-item")]
        .find(item => item.dataset.serverId === server.id);
    const playing = getPlayingChannel();

    if (!isServerAvailable(server)) {
        channelList = channelList.filter(channel => channel.serverId !== server.id);
        if (activeServerId === server.id) activeServerId = getAvailableServers()[0]?.id || null;
        renderServerTabs();
        renderChannels();
        updateChannelCount();
        return false;
    }

    try {
        row?.classList.add("server-loading");

        let data;
        let playlistURL = server.url;
        let parsed = [];

        if (server.type === "file") {
            const saved = await getLocalPlaylist(server.id);

            if (!saved) {
                throw new Error("Local playlist not found. Upload again.");
            }

            data = saved.content;
            playlistURL = "https://playon.invalid/";
            parsed = parseM3U(data, playlistURL, server);

        } else {
            const sources = getServerPlaylistUrls(server);
            if (!sources.length) {
                channelList = channelList.filter(channel => channel.serverId !== server.id);
                if (activeServerId === server.id) activeServerId = getAvailableServers()[0]?.id || null;
                renderServerTabs();
                renderChannels();
                updateChannelCount();
                return false;
            }

            const failures = [];

            // Try enabled playlist URLs in their listed order. A URL is accepted
            // only when it returns a valid M3U containing playable channel entries.
            for (const sourceURL of sources) {
                const requestURL = isSkyM3U(server, sourceURL)
                    ? getProxyURL(sourceURL)
                    : sourceURL;
                const controller = new AbortController();
                const timeoutId = setTimeout(() => controller.abort(), 5000);

                try {
                    const response = await fetch(requestURL, {
                        cache: "no-store",
                        signal: controller.signal
                    });

                    if (!response.ok) {
                        throw new Error(`HTTP ${response.status}`);
                    }

                    const candidateData = (await response.text()).replace(/^\uFEFF/, "").trim();
                    if (!candidateData.includes("#EXTM3U")) {
                        throw new Error("Invalid M3U playlist.");
                    }

                    const candidateChannels = parseM3U(candidateData, sourceURL, server);
                    if (!candidateChannels.length) {
                        throw new Error("Playlist contains no playable channel entries.");
                    }

                    data = candidateData;
                    playlistURL = sourceURL;
                    parsed = candidateChannels;
                    break;
                } catch (error) {
                    const message = error?.name === "AbortError"
                        ? "Server response timed out after 5 seconds."
                        : (error?.message || "Unknown playlist error");
                    failures.push(`${sourceURL}: ${message}`);
                    console.warn(`PlayON: ${server.name} playlist source failed:`, sourceURL, error);
                } finally {
                    clearTimeout(timeoutId);
                }
            }

            if (!parsed.length) {
                throw new Error(
                    `All ${sources.length} enabled playlist URL(s) failed. ` +
                    (failures.at(-1) || "No valid playlist was returned.")
                );
            }

            // Cache only the source that actually supplied a valid playlist.
            void savePlaylistCache(server.id, data, playlistURL);
        }

        channelList = channelList.filter(c => c.serverId !== server.id);
        channelList.push(...parsed);

        // A background playlist must never stop a channel playing from
        // another server. Re-index only when refreshing that same server.
        if (playing && playing.serverId === server.id) {
            currentChannelIndex = channelList.findIndex(
                c => c.serverId === playing.serverId && c.url === playing.url
            );

            if (currentChannelIndex === -1) stopPlayer();
        }

        if (activate) {
            if (playing && playing.serverId !== server.id) {
                stopPlayer();
                currentChannelIndex = -1;
            }

            activeServerId = server.id;
            searchInput.value = "";
            updateClearButton();
        }

        renderServerTabs();
        renderChannels();
        updateChannelCount();

        console.info(`${server.name}: ${parsed.length} channels loaded from ${playlistURL}`);

        if (!parsed.length && !silent) {
            alert(`${server.name}: No playable stream URLs found.`);
        }

    } catch (error) {
        console.error(error);
        if (!silent) {
            alert(`Unable to load ${server.name}:\n${error.message}`);
        }

    } finally {
        row?.classList.remove("server-loading");
    }
}


async function loadAllServers() {
    const button = $("load-all-servers");
    // Remember the first auto-started primary channel so it can be retried
    // once backup playlists are available, without slowing normal channel starts.
    let autoStartedPrimaryChannelName = "";

    if (button) {
        button.disabled = true;
        button.textContent = "Loading main playlist...";
    }

    const availableServers = getAvailableServers();
    const selectedId = activeServerId;
    const primary = availableServers.find(server => server.id === selectedId) || availableServers[0] || null;

    try {
        // INSTANT START: use the last saved playlist snapshot immediately.
        // The network refresh below still runs on every visit.
        if (primary && primary.type !== "file") {
            const cached = await getPlaylistCache(primary.id);

            const cachedSourceURL = getEnabledCachedPlaylistURL(primary, cached);
            if (cached?.content?.includes("#EXTM3U") && cachedSourceURL) {
                const cachedChannels = parseM3U(cached.content, cachedSourceURL, primary);

                if (cachedChannels.length) {
                    channelList = channelList.filter(c => c.serverId !== primary.id);
                    channelList.push(...cachedChannels);
                    activeServerId = primary.id;

                    renderServerList();
                    renderServerTabs();
                    renderChannels();
                    updateChannelCount();

                    const cachedFirst = getActiveChannels()[0];
                    if (currentChannelIndex === -1 && cachedFirst) {
                        firstPrimaryStartupRetryPending = true;
                        autoStartedPrimaryChannelName = cachedFirst.name;
                        video.muted = true;
                        video.autoplay = true;
                        video.playsInline = true;
                        playChannel(cachedFirst.index);
                    }

                    console.info(
                        `PlayON: Instant startup from cached playlist (${cachedChannels.length} channels).`
                    );
                }
            }
        }

        // Refresh the primary playlist in the background/foreground path.
        // A cached stream already playing is not restarted unnecessarily.
        if (primary) {
            await loadOneServer(primary, false, false);
        }

        activeServerId = primary?.id || null;
        renderServerList();
        renderServerTabs();
        renderChannels();
        updateChannelCount();

        if (currentChannelIndex === -1) {
            let firstChannel = getActiveChannels()[0];

            if (!firstChannel) {
                const available = getAvailableServers().find(server =>
                    channelList.some(channel => channel.serverId === server.id)
                );
                if (available) {
                    activeServerId = available.id;
                    firstChannel = getActiveChannels()[0];
                }
            }

            if (firstChannel) {
                firstPrimaryStartupRetryPending = true;
                autoStartedPrimaryChannelName = firstChannel.name;
                video.muted = true;
                video.autoplay = true;
                video.playsInline = true;
                playChannel(firstChannel.index);
            }
        }

        // Backup playlists are intentionally not loaded during startup.
        // They are fetched sequentially only if the selected channel exhausts
        // its Main Server sources, through tryNextFallback().
        // If the selected playlist was empty or failed, start the first
        // channel found in a secondary playlist after those sources load.
        if (currentChannelIndex === -1) {
            const available = getAvailableServers().find(server =>
                channelList.some(channel => channel.serverId === server.id)
            );
            if (available) {
                activeServerId = available.id;
                const firstChannel = getActiveChannels()[0];
                if (firstChannel) {
                    video.muted = true;
                    video.autoplay = true;
                    video.playsInline = true;
                    playChannel(firstChannel.index);
                }
            }
        }

        // Preserve the user's selected server after background loading,
        // unless it had no channels and a fallback server was selected.
        const selectedHasChannels = channelList.some(
            channel => channel.serverId === selectedId
        );
        if (selectedHasChannels) activeServerId = selectedId;
        else if (!getActiveServer() || !isServerAvailable(getActiveServer())) activeServerId = getAvailableServers()[0]?.id || null;

    } finally {
        if (button) {
            button.disabled = false;
            button.textContent = "Load All Servers";
        }

        renderServerList();
        renderServerTabs();
        renderChannels();
        updateChannelCount();
    }
}


/* ==========================================
   CHANNEL DISPLAY
========================================== */

function updateChannelCount() {
    if (!channelCount) return;

    if (playONActiveCategory === "favorites") {
        const count = channelList.filter(isFavoriteChannel).length;
        channelCount.textContent = `${count.toLocaleString()} FAVOURITES`;
        return;
    }

    const count = getActiveChannels().length;
    channelCount.textContent = `${count.toLocaleString()} CHANNELS`;
}

(function setupPlayONTVMode() {
    let saved = false;
    try { saved = localStorage.getItem("playon_tv_mode") === "1"; } catch (_) {}
    document.body.classList.toggle("playon-tv-mode", saved);
    document.addEventListener("keydown", event => {
        if (!document.body.classList.contains("playon-tv-mode")) return;
        if (event.altKey || event.ctrlKey || event.metaKey) return;
        if (event.target instanceof HTMLInputElement || event.target instanceof HTMLTextAreaElement || event.target?.isContentEditable) return;
        const key = event.key;
        if (key === "Escape") return;
        if (key === "Backspace" || key === "BrowserBack") {
            event.preventDefault();
            if (document.fullscreenElement) document.exitFullscreen?.().catch?.(() => {});
            else document.querySelector("#playlist-menu-btn")?.click();
            return;
        }
        // Let the dedicated player-control navigation handle arrows while
        // focus is inside the player. Do not force focus back to channel cards.
        if (event.target?.closest?.("#player-shell")) return;
        const items = [...document.querySelectorAll("#channels .channel")];
        if (!items.length) return;
        let index = items.indexOf(document.activeElement?.closest?.("#channels .channel"));
        if (index < 0) index = Math.max(0, items.findIndex(el => el.classList.contains("selected")));
        const grid = document.querySelector("#channels");
        const columns = Math.max(1, getComputedStyle(grid).gridTemplateColumns.split(" ").filter(Boolean).length);
        let next = index;
        if (key === "ArrowRight") next = Math.min(items.length - 1, index + 1);
        else if (key === "ArrowLeft") next = Math.max(0, index - 1);
        else if (key === "ArrowDown") next = Math.min(items.length - 1, index + columns);
        else if (key === "ArrowUp") next = Math.max(0, index - columns);
        else if (key === "Enter" || key === " ") { event.preventDefault(); items[index]?.click(); return; }
        else return;
        event.preventDefault();
        items[next]?.focus({preventScroll:true});
        items[next]?.scrollIntoView({block:"nearest",inline:"nearest"});
    });
})();

function renderChannels() {
    if (!channelsBox) return;

    const query = (searchInput?.value || "").trim().toLowerCase();
    const favouritesView = playONActiveCategory === "favorites";
    const guideTitle = document.querySelector(".guide-heading h2");
    const guideLabel = document.querySelector(".guide-heading .small-label");
    if (guideTitle) guideTitle.textContent = favouritesView ? "Favourites" : "All Channels";
    if (guideLabel) guideLabel.textContent = favouritesView ? "YOUR SAVED CHANNELS" : "EXPLORE YOUR PLAYLIST";

    channelsBox.innerHTML = "";

    const sourceChannels = playONActiveCategory === "favorites"
        ? channelList.map((channel, index) => ({ ...channel, index })).filter(isFavoriteChannel)
        : getActiveChannels();

    const filtered = sourceChannels.filter(channel => {
        const name = String(channel.name || "").toLowerCase();
        if (!name.includes(query)) return false;
        if (playONActiveCategory === "favorites" || playONActiveCategory === "all") return true;
        const rules = {
            bangla: /bangla|bangladesh|jamuna|somoy|btv|atn|ntv|channel i|ekhon|boishakhi|ananda|asian tv|bijoy|independent|dbc| maasranga|r tv|gazi|deepto|desh tv|news24/,
            indian: /india|indian|star |sony|zee|colors|sun tv|tamil|telugu|malayalam|kannada|marathi|bengali|hindi|&tv|aaj tak|ndtv|republic|abp|sadhna/,
            news: /news|cnn|bbc|al jazeera|republic|ndtv|aaj tak|times now|zee news|abp/,
            sports: /sport|espn|star sports|ten |sony sports|willow|ptv sports|fox sports/,
            entertainment: /movie|cinema|movies|music|mtv|zee |star |sony |colors|nat geo|discovery|animal planet|cartoon|kids|comedy/
        };
        return rules[playONActiveCategory]?.test(name) || false;
    });

    // Build the channel grid off-DOM, then insert it once. This avoids
    // thousands of individual live-DOM insertions on large playlists.
    const channelFragment = document.createDocumentFragment();

    filtered.forEach((channel, channelPosition) => {
        const item = document.createElement("button");
        item.type = "button";
        item.className = "channel";

        if (channel.index === currentChannelIndex) {
            item.classList.add("selected");
        }

        const logo = document.createElement("img");
        logo.className = "channel-logo";
        logo.src = PLAYON_CHANNEL_LOGO;
        logo.alt = "PlayON";
        logo.loading = "lazy";
        logo.decoding = "async";
        logo.referrerPolicy = "no-referrer";

        const title = document.createElement("span");
        title.className = "channel-title";
        title.textContent = channel.name;

        const number = document.createElement("span");
        number.className = "channel-number";
        number.textContent = String(channelPosition + 1).padStart(2, "0");

        const heart = document.createElement("span");
        heart.className = "channel-heart";
        const favorite = isFavoriteChannel(channel);
        heart.classList.toggle("is-favorite", favorite);
        heart.textContent = favorite ? "♥" : "♡";
        heart.setAttribute("role", "button");
        heart.setAttribute("tabindex", "0");
        heart.setAttribute("aria-label", favorite ? "Remove from favourites" : "Add to favourites");
        heart.setAttribute("aria-pressed", String(favorite));
        heart.addEventListener("click", event => {
            event.preventDefault();
            event.stopPropagation();
            toggleFavoriteChannel(channel);
        });
        heart.addEventListener("keydown", event => {
            if (event.key !== "Enter" && event.key !== " ") return;
            event.preventDefault();
            event.stopPropagation();
            toggleFavoriteChannel(channel);
        });

        const server = document.createElement("small");
        server.className = "channel-server";
        server.textContent = channel.server;

        const meta = document.createElement("span");
        meta.className = "channel-meta";
        meta.append(number, title);
        item.append(heart, logo, meta, server);

        item.addEventListener("click", () => playChannel(channel.index));

        channelFragment.appendChild(item);
    });

    channelsBox.appendChild(channelFragment);

    if (!filtered.length) {
        const empty = document.createElement("div");
        empty.className = "empty-state";

        const heading = document.createElement("h3");
        heading.textContent = playONActiveCategory === "favorites"
            ? (query ? "No matching favourite channels" : "No favourite channels yet")
            : query ? "No matching channels" : "No channels loaded";

        const message = document.createElement("p");
        message.textContent = playONActiveCategory === "favorites"
            ? "Tap the heart on any channel to add it here."
            : query ? "Try another channel." : "Load a playlist to see channels.";

        empty.append(heading, message);
        channelsBox.appendChild(empty);
    }

    if (channelCount) {
        channelCount.textContent = favouritesView
            ? `${filtered.length} FAVOURITES`
            : `${getActiveChannels().length} CHANNELS`;
    }

    if (searchStatus) {
        searchStatus.textContent = favouritesView
            ? `${filtered.length} favourite channels`
            : query ? `${filtered.length} matching channels`
            : `${getActiveChannels().length} channels available`;
    }
}


/* ==========================================
   SEARCH
========================================== */

function updateClearButton() {
    clearSearchButton?.classList.toggle(
        "visible",
        !!searchInput?.value
    );
}

searchInput?.addEventListener("input", () => {
    updateClearButton();
    renderChannels();
});

clearSearchButton?.addEventListener("click", () => {
    searchInput.value = "";
    updateClearButton();
    renderChannels();
    searchInput.focus();
});

function focusChannelSearch() {
    $("channel-guide")?.scrollIntoView({ behavior: "smooth" });
    setTimeout(() => searchInput?.focus(), 350);
}

$("header-search-btn")?.addEventListener("click", focusChannelSearch);
$("mobile-search-btn")?.addEventListener("click", focusChannelSearch);


/* ==========================================
   SMART AUTO FALLBACK
========================================== */

function normalizeChannelName(name) {
    return String(name || "")
        .toLowerCase()
        .replace(/\b(hd|fhd|uhd|4k|sd|live)\b/g, "")
        .replace(/[^a-z0-9]/g, "")
        .trim();
}

function clearStartupTimer() {
    if (startupTimer) {
        clearTimeout(startupTimer);
        startupTimer = null;
    }
}

function cancelFallback() {
    playbackSession++;
    clearStartupTimer();
    fallbackQueue = [];
    networkRetryCount = 0;
    mediaRecoveryUsed = false;
    currentAttemptIndex = -1;

    // A new user-selected channel gets a fresh low-delay trial.
    lowDelayFallbackForSession = false;
    lowDelayStallCount = 0;
    lowDelayStallWindowStart = 0;
}

const STREAM_METRICS_KEY = "playon_stream_metrics_v1";
let currentAttemptURL = "";
let currentAttemptStartedAt = 0;
let currentAttemptDiagnostic = null;
let playONSelectionDiagnostic = null;

function streamMetricKey(url) {
    // Store only a stable hash, not signed stream URLs or access tokens.
    let hash = 2166136261;
    for (let i = 0; i < String(url).length; i++) {
        hash ^= String(url).charCodeAt(i);
        hash = Math.imul(hash, 16777619);
    }
    return (hash >>> 0).toString(36);
}

function readStreamMetrics() {
    try {
        const value = JSON.parse(localStorage.getItem(STREAM_METRICS_KEY) || "{}");
        return value && typeof value === "object" ? value : {};
    } catch {
        return {};
    }
}

function updateStreamMetric(url, patch) {
    if (!url) return;
    try {
        const metrics = readStreamMetrics();
        const key = streamMetricKey(url);
        const old = metrics[key] || {};
        metrics[key] = { ...old, ...patch, updatedAt: Date.now() };
        const entries = Object.entries(metrics)
            .sort((a, b) => (b[1].updatedAt || 0) - (a[1].updatedAt || 0))
            .slice(0, 300);
        localStorage.setItem(STREAM_METRICS_KEY, JSON.stringify(Object.fromEntries(entries)));
    } catch (_) {
        // Metrics are optional; storage failures must never affect playback.
    }
}

function getStreamMetric(url) {
    return readStreamMetrics()[streamMetricKey(url)] || null;
}

function rankStreamUrls(urls) {
    return [...new Set((urls || []).filter(Boolean))].sort((a, b) => {
        const ma = getStreamMetric(a);
        const mb = getStreamMetric(b);
        // Unknown streams retain playlist order until real playback data exists.
        const score = metric => {
            if (!metric) return 0;
            const speed = Math.log2(1 + Math.max(0, metric.throughputMbps || 0));
            const startup = Math.max(0, metric.startupMs || 0);
            const reliability = Math.max(0, Math.min(1, metric.reliability ?? 0.5));
            const hasPlaybackEvidence = (metric.successes || 0) > 0 || (metric.fragmentSamples || 0) > 0;
            if (!hasPlaybackEvidence) return -5 - (metric.failures || 0);
            return speed * 2 + reliability * 3 - Math.min(startup, 15000) / 5000;
        };
        return score(mb) - score(ma);
    });
}

function recordStreamPlaybackStarted(url, startedAt) {
    const previous = getStreamMetric(url) || {};
    const startupMs = Math.max(0, Date.now() - (startedAt || Date.now()));
    const oldReliability = Number.isFinite(previous.reliability) ? previous.reliability : 0.5;
    updateStreamMetric(url, {
        startupMs: previous.startupMs
            ? Math.round(previous.startupMs * 0.65 + startupMs * 0.35)
            : startupMs,
        reliability: Math.min(1, oldReliability * 0.75 + 0.25),
        successes: (previous.successes || 0) + 1
    });
}

function recordStreamFailure(url) {
    if (!url) return;
    const previous = getStreamMetric(url) || {};
    const reliability = Number.isFinite(previous.reliability) ? previous.reliability : 0.5;
    updateStreamMetric(url, {
        reliability: Math.max(0, reliability * 0.55),
        failures: (previous.failures || 0) + 1
    });
}

function recordHlsFragment(url, data) {
    const stats = data?.stats || data?.frag?.stats;
    const loaded = Number(stats?.loaded || stats?.total || 0);
    const started = Number(stats?.loading?.start || 0);
    const ended = Number(stats?.loading?.end || 0);
    const durationMs = ended - started;
    if (!url || loaded <= 0 || durationMs <= 0) return;

    const throughputMbps = (loaded * 8) / durationMs / 1000;
    if (!Number.isFinite(throughputMbps) || throughputMbps <= 0) return;

    const previous = getStreamMetric(url) || {};
    const old = Number(previous.throughputMbps || 0);
    updateStreamMetric(url, {
        throughputMbps: old ? old * 0.65 + throughputMbps * 0.35 : throughputMbps,
        fragmentSamples: (previous.fragmentSamples || 0) + 1
    });
}

function getChannelFallbackUrls(channel) {
    const urls = [...new Set((Array.isArray(channel?.streamUrls)
        ? channel.streamUrls
        : [channel?.url]).filter(Boolean))];
    const tierMap = channel?.sourceTierMap || {};
    const hasExplicitTiers = urls.some(url =>
        ["STRONG", "MEDIUM", "SLOW", "WEAK", "UNCERTAIN"].includes(
            String(tierMap[url] || "UNKNOWN").toUpperCase()
        )
    );

    // Legacy playlists keep their existing learned speed/reliability ranking.
    if (!hasExplicitTiers) return rankStreamUrls(urls);

    // Apply provider priority across all tiers: AynaOTT first, Akash Go
    // second, then other sources. Tier and performance rank within each provider.
    if (window.PlayONAutoTune?.rankSources) {
        return window.PlayONAutoTune.rankSources(
            urls,
            getStreamMetric,
            tierMap,
            channel?.sourceServerMap
        );
    }

    // Compatibility fallback for older cached Auto Tune engines.
    const ordered = [];
    for (const tier of ["STRONG", "MEDIUM", "SLOW", "WEAK", "UNCERTAIN", "UNKNOWN"]) {
        ordered.push(...urls.filter(url =>
            String(tierMap[url] || "UNKNOWN").toUpperCase() === tier
        ));
    }
    return ordered;
}

function buildFallbackQueue(originalIndex, selectedUrl = null) {
    const original = channelList[originalIndex];
    if (!original) return [];

    const queue = [];
    const usedURLs = new Set();
    const addUrl = (index, url) => {
        if (!url || usedURLs.has(url)) return;
        usedURLs.add(url);
        queue.push({ index, url });
    };

    // The current URL is always attempted first. Once it fails, use the
    // playlist's explicit Strong -> Medium -> Slow -> Uncertain sequence.
    const originalUrls = getChannelFallbackUrls(original);
    originalUrls.filter(url => url !== selectedUrl).forEach(url => addUrl(originalIndex, url));

    // Use only backup playlists that are already loaded. Other backup playlists
    // are fetched on demand after the Main Server sources have failed.
    const targetName = normalizeChannelName(original.name);
    channelList.forEach((channel, index) => {
        if (
            channel.serverId !== original.serverId &&
            normalizeChannelName(channel.name) === targetName
        ) {
            getChannelFallbackUrls(channel).forEach(url => addUrl(index, url));
        }
    });

    return queue;
}

function retryFirstPrimaryStartup(session, index, url) {
    const retry = firstPrimaryStartupRetry;
    if (!retry || retry.used || retry.session !== session ||
        retry.index !== index || retry.url !== url) return false;

    retry.used = true;
    sameUrlRetryUsed.add(url);
    console.info("PlayON: Retrying first Main Server channel after startup failure.");
    startChannelAttempt(index, session, url);
    return true;
}

function startFallbackTimer(session) {
    clearStartupTimer();

    // Only the first automatic Main Server channel gets one 5s retry,
    // giving it a maximum of 10s across the original attempt and same-URL retry.
    // Every other channel keeps the requested 3s startup window.
    // This watchdog does not change buffering or the live sync target.
    const isFirstAutomaticPrimaryStartup =
        firstPrimaryStartupRetry?.session === session &&
        firstPrimaryStartupRetry.index === currentAttemptIndex;

    const timeout = isFirstAutomaticPrimaryStartup ? 5000 : 3000;

    const watchedSession = session;
    const watchedIndex = currentAttemptIndex;
    const watchedUrl = currentAttemptURL;

    startupTimer = setTimeout(() => {
        if (
            watchedSession !== playbackSession ||
            watchedIndex !== currentAttemptIndex ||
            watchedUrl !== currentAttemptURL
        ) return;

        // Retry the original first Main Server URL once before using backups.
        if (retryFirstPrimaryStartup(watchedSession, watchedIndex, watchedUrl)) return;

        console.warn("PlayON: Stream startup window expired. Trying fallback.", {
            channel: channelList[watchedIndex]?.name || "Unknown",
            elapsedLimitMs: timeout
        });
        recordStreamFailure(watchedUrl);
        tryNextFallback(watchedSession);

    }, timeout);
}

function onPlaybackStarted(session, player) {
    if (session !== playbackSession) return;
    clearProlongedBufferTimer();
    recoveryTransitioning = false;
    if (player && hls !== player) return;

    clearStartupTimer();
    clearProlongedBufferTimer();
    if (firstPrimaryStartupRetry?.session === session) {
        firstPrimaryStartupRetry = null;
    }

    // Keep backup URLs available after startup for later fatal stalls.
    recordStreamPlaybackStarted(currentAttemptURL, currentAttemptStartedAt);
    if (currentAttemptDiagnostic && !currentAttemptDiagnostic.hasPlayed) {
        currentAttemptDiagnostic.hasPlayed = true;
        currentAttemptDiagnostic.startupMs = Math.max(0, Date.now() - currentAttemptStartedAt);
        savePlayONDiagnostic("playback-started", {
            startupMs: currentAttemptDiagnostic.startupMs,
            selectionElapsedMs: playONSelectionDiagnostic?.session === session
                ? Math.max(0, Math.round(performance.now() - playONSelectionDiagnostic.startedAt))
                : null,
            fallbackCount: playONDiagnosticSession?.fallbackCount || 0
        });
        const selection = playONSelectionDiagnostic;
        if (selection?.session === session && !selection.completed) {
            selection.completed = true;
            savePlayONDiagnostic("selection-playback-started", {
                selectionStartupMs: Math.max(0, Math.round(performance.now() - selection.startedAt)),
                selectedAt: selection.selectedAt,
                successfulProvider: currentAttemptDiagnostic.provider || "Unknown",
                fallbackCount: playONDiagnosticSession?.fallbackCount || 0
            });
        }
    }
    recordPlayONStall(session, "end");
    networkRetryCount = 0;
    mediaRecoveryUsed = false;

    hidePlayONDeadChannelFallback();

    // The requested channel can start from an equivalent channel on a backup
    // playlist. Keep the OSD's server label in sync with the source that
    // actually reached playback, not the originally selected playlist entry.
    const activeAttemptChannel = channelList[currentAttemptIndex];
    const channelOverlay = document.getElementById("playon-channel-overlay");
    if (channelOverlay && activeAttemptChannel) {
        channelOverlay.channelInfo = {
            ...activeAttemptChannel,
            server: activeAttemptChannel.sourceServerMap?.[currentAttemptURL] ||
                activeAttemptChannel.server,
            url: currentAttemptURL
        };
    }

    if (playONOfflineChannelIdentity) {
        const active = channelList[currentChannelIndex];
        if (active && active.url === playONOfflineChannelIdentity.url) {
            playONOfflineChannelIdentity = null;
            playONOfflineChannelIndex = -1;
        }
    }
    console.info("PlayON: Playback started successfully.");
    updateChannelInfoOverlay("PLAYING", 2600);

    // Prepare only the next HLS manifest after the current channel is live.
    prefetchNextChannelManifest(navigationChannelIndex);

    renderServerTabs();
    renderChannels();
}

async function tryNextFallback(session) {
    if (session !== playbackSession || recoveryTransitioning) return;
    recoveryTransitioning = true;
    clearProlongedBufferTimer();
    if (playONDiagnosticSession?.session === session) {
        playONDiagnosticSession.fallbackCount++;
        savePlayONDiagnostic("fallback", {
            fallbackCount: playONDiagnosticSession.fallbackCount
        });
    }

    // A network outage is not evidence that the channel is dead.
    if (!navigator.onLine) {
        if (currentChannelIndex >= 0) playONOfflineChannelIndex = currentChannelIndex;
        showPlayONNetworkOffline();
        return;
    }

    clearStartupTimer();

    // Retry the exact failing URL once before moving through alternate URLs
    // and equivalent channels from backup playlist servers.
    if (playONSettings.smartRecovery && currentAttemptIndex >= 0 &&
        currentAttemptURL && !sameUrlRetryUsed.has(currentAttemptURL)) {
        sameUrlRetryUsed.add(currentAttemptURL);
        console.info("PlayON: Smart recovery retrying the same stream once.", currentAttemptURL);
        startChannelAttempt(currentAttemptIndex, session, currentAttemptURL);
        return;
    }

    destroyPlaybackEngines();

    video.pause();
    video.removeAttribute("src");
    // Do not force an extra empty-media reload between fallback attempts.
    // The next playback engine will load its own source when attached.

    if (fallbackQueue.length > 0) {
        const nextAttempt = fallbackQueue.shift();
        const nextIndex = typeof nextAttempt === "number"
            ? nextAttempt
            : nextAttempt.index;
        const nextChannel = channelList[nextIndex];
        const nextUrl = typeof nextAttempt === "number"
            ? nextChannel?.url
            : nextAttempt.url;

        if (nextChannel && nextUrl) {
            console.info(
                "PlayON: Trying fallback:",
                nextChannel.name,
                nextChannel.server,
                nextUrl
            );

            startChannelAttempt(nextIndex, session, nextUrl);
            return;
        }
    }

    const requestedChannel = channelList[navigationChannelIndex] || channelList[currentAttemptIndex];

    // Lazy backup loading: do not download every secondary playlist on page
    // entry. Fetch backup playlists one at a time only after all currently
    // available sources for this channel have failed.
    if (requestedChannel) {
        const targetName = normalizeChannelName(requestedChannel.name);
        const backupServers = getAvailableServers().filter(server =>
            server.id !== requestedChannel.serverId &&
            server.type !== "file" &&
            !fallbackServersLoadedForSession.has(server.id)
        );

        for (const backupServer of backupServers) {
            if (session !== playbackSession) return;
            fallbackServersLoadedForSession.add(backupServer.id);
            console.info("PlayON: Loading backup playlist on demand:", backupServer.name);
            try {
                await loadOneServer(backupServer, false, true);
            } catch (error) {
                console.warn("PlayON: On-demand backup playlist failed:", backupServer.name, error);
                continue;
            }

            if (session !== playbackSession) return;

            const matchIndex = channelList.findIndex(channel =>
                channel.serverId === backupServer.id &&
                normalizeChannelName(channel.name) === targetName
            );
            if (matchIndex >= 0) {
                const attempted = new Set([
                    currentAttemptURL,
                    ...sameUrlRetryUsed
                ]);
                const backupUrls = getChannelFallbackUrls(channelList[matchIndex])
                    .filter(url => !attempted.has(url));
                if (backupUrls.length) {
                    fallbackQueue.push(...backupUrls.map(url => ({
                        index: matchIndex,
                        url
                    })));
                    const nextAttempt = fallbackQueue.shift();
                    const nextChannel = channelList[nextAttempt.index];
                    if (nextChannel && nextAttempt.url) {
                        console.info("PlayON: Trying on-demand backup:", nextChannel.server);
                        startChannelAttempt(nextAttempt.index, session, nextAttempt.url);
                        return;
                    }
                }
            }
        }
    }

    // If every URL and matching backup-server entry failed, move to the next
    // channel in the currently selected server instead of leaving the player
    // stuck on the unavailable-channel screen.
    if (playONSettings.smartRecovery) {
        const active = getActiveChannels();
        const position = active.findIndex(channel => channel.index === navigationChannelIndex);
        if (position >= 0 && position + 1 < active.length) {
            console.info("PlayON: All sources failed. Automatically opening the next channel.");
            recoveryTransitioning = false;
            navigateChannel(1);
            return;
        }
    }

    if (requestedChannel) channelName.textContent = requestedChannel.name;
    showPlayONDeadChannelFallback(requestedChannel);

    console.warn("PlayON: All fallback attempts failed.");

    renderChannels();
    renderServerTabs();
}

function destroyPlaybackEngines() {
    if (hls) {
        try { hls.destroy(); } catch (error) { console.warn("HLS cleanup:", error); }
        hls = null;
    }

    if (mpegtsPlayer) {
        try {
            mpegtsPlayer.pause();
            mpegtsPlayer.unload();
            mpegtsPlayer.detachMediaElement();
            mpegtsPlayer.destroy();
        } catch (error) {
            console.warn("MPEG-TS cleanup:", error);
        }
        mpegtsPlayer = null;
    }

    // DASH cleanup must run for every channel switch and fallback attempt.
    if (dashPlayer) {
        try { dashPlayer.reset(); } catch (error) { console.warn("DASH cleanup:", error); }
        dashPlayer = null;
    }
}

function getStreamFormat(url) {
    let path = "";
    try { path = new URL(url, window.location.href).pathname.toLowerCase(); }
    catch { path = String(url).split(/[?#]/)[0].toLowerCase(); }
    if (/\.(m3u8)$/.test(path)) return "hls";
    if (/\.(mpd)$/.test(path)) return "dash";
    if (/\.(ts|m2ts|mts|mp2t)$/.test(path)) return "mpegts";
    if (/\.(mp4|m4v|webm|ogv|mov|mp3|m4a|aac|ogg|oga|wav)$/.test(path)) return "native";
    return "hls"; // Keep extensionless IPTV URLs on the existing HLS path.
}
function isDirectTransportStream(url) {
    return getStreamFormat(url) === "mpegts";
}

function startNativeStream(channel, session) {
    video.src = channel.url;

    video.addEventListener("loadedmetadata", () => {
        if (session !== playbackSession) return;
        seekToLiveEdge();
    }, { once: true });

    video.addEventListener("playing", () => {
        onPlaybackStarted(session, null);
    }, { once: true });

    video.addEventListener("error", () => {
        if (session === playbackSession) {
            console.warn("PlayON: Native media playback failed.", video.error?.code);
            if (!retryFirstPrimaryStartup(session, currentAttemptIndex, currentAttemptURL)) {
                tryNextFallback(session);
            }
        }
    }, { once: true });

    video.play().catch(error => {
        console.warn("PlayON: Native playback request failed:", error);
        // The media error event or startup timer will move to the next option.
    });
}

function tryNativeEngineFallback(channel, session) {
    if (engineFallbackTried || session !== playbackSession) return false;

    const nativeHls = video.canPlayType("application/vnd.apple.mpegurl") ||
        video.canPlayType("application/x-mpegURL");

    // Direct TS may be natively supported by some browsers/devices.
    const nativeDirect = isDirectTransportStream(channel.url) &&
        video.canPlayType("video/mp2t");

    if (!nativeHls && !nativeDirect) return false;

    engineFallbackTried = true;
    console.info("PlayON: Trying browser-native playback engine.");

    destroyPlaybackEngines();
    video.pause();
    video.removeAttribute("src");
    video.load();
    startNativeStream(channel, session);
    return true;
}

const PLAYON_DIAGNOSTICS_KEY = "playon_playback_diagnostics_v1";
let playONDiagnosticSession = null;

function savePlayONDiagnostic(event, extra = {}) {
    const diagnostic = currentAttemptDiagnostic;
    if (!diagnostic) return;
    const entry = {
        at: Date.now(),
        session: diagnostic.session,
        channel: diagnostic.channel,
        provider: diagnostic.provider || "Unknown",
        event,
        elapsedMs: Math.max(0, Math.round(performance.now() - diagnostic.startedAt)),
        ...extra
    };
    try {
        const history = JSON.parse(localStorage.getItem(PLAYON_DIAGNOSTICS_KEY) || "[]");
        const safeHistory = Array.isArray(history) ? history : [];
        safeHistory.push(entry);
        localStorage.setItem(PLAYON_DIAGNOSTICS_KEY, JSON.stringify(safeHistory.slice(-80)));
    } catch (_) {
        // Diagnostics are optional and must never interrupt playback.
    }
}

function logPlaybackTiming(session, stage, details = "") {
    const diagnostic = currentAttemptDiagnostic;
    if (!diagnostic || diagnostic.session !== session) return;
    const elapsed = Math.round(performance.now() - diagnostic.startedAt);
    if (["attempt-start", "loadeddata", "playing"].includes(stage)) {
        const selection = playONSelectionDiagnostic;
        const selectionElapsedMs = selection?.session === session
            ? Math.max(0, Math.round(performance.now() - selection.startedAt))
            : null;
        savePlayONDiagnostic(stage, selectionElapsedMs === null ? {} : { selectionElapsedMs });
    }
    console.info(`PlayON timing [${diagnostic.channel}] ${stage}: ${elapsed}ms`, details);
}

function recordPlayONQualityChange(session, level, player) {
    if (session !== playbackSession || !currentAttemptDiagnostic) return;
    const rendition = Number.isFinite(level) && player?.levels ? player.levels[level] : null;
    savePlayONDiagnostic("quality-change", {
        level: Number.isFinite(level) ? level : -1,
        height: Number(rendition?.height) || null,
        bitrate: Number(rendition?.bitrate) || null
    });
}

function getPlayONDiagnosticBufferState(player = hls) {
    const bufferAheadSeconds = getChannelBufferAheadSeconds();
    const levels = player?.levels || [];
    const levelIndex = Number.isFinite(player?.currentLevel) ? player.currentLevel : -1;
    const level = levelIndex >= 0 ? levels[levelIndex] : null;
    const ranges = [];
    try {
        for (let i = 0; i < video.buffered.length && i < 4; i++) {
            ranges.push({
                start: Number(video.buffered.start(i).toFixed(2)),
                end: Number(video.buffered.end(i).toFixed(2))
            });
        }
    } catch (_) {}
    return {
        bufferAheadSeconds: Number(bufferAheadSeconds.toFixed(2)),
        currentTime: Number((video.currentTime || 0).toFixed(2)),
        readyState: Number(video.readyState),
        networkState: Number(video.networkState),
        paused: Boolean(video.paused),
        playbackRate: Number(video.playbackRate || 1),
        videoWidth: Number(video.videoWidth || 0),
        videoHeight: Number(video.videoHeight || 0),
        level: levelIndex,
        height: Number(level?.height) || null,
        bitrate: Number(level?.bitrate) || null,
        bufferedRanges: ranges
    };
}

function recordPlayONHlsError(session, data, player) {
    if (session !== playbackSession || !currentAttemptDiagnostic || !data) return;
    const response = data.response || {};
    savePlayONDiagnostic("hls-error", {
        type: String(data.type || "unknown").slice(0, 80),
        details: String(data.details || "unknown").slice(0, 120),
        fatal: Boolean(data.fatal),
        responseCode: Number(response.code || response.status || 0) || null,
        buffer: getPlayONDiagnosticBufferState(player)
    });
}

function recordPlayONFragmentDiagnostics(session, data, player) {
    if (session !== playbackSession || !currentAttemptDiagnostic || !data) return;
    const now = Date.now();
    if (now - (currentAttemptDiagnostic.lastFragmentDiagnosticAt || 0) < 10000) return;
    currentAttemptDiagnostic.lastFragmentDiagnosticAt = now;
    const stats = data.stats || data.frag?.stats || {};
    const loaded = Number(stats.loaded || 0);
    const total = Number(stats.total || 0);
    const started = Number(stats.loading?.start || 0);
    const ended = Number(stats.loading?.end || 0);
    const durationMs = started > 0 && ended >= started ? Math.round(ended - started) : 0;
    const throughputMbps = loaded > 0 && durationMs > 0
        ? Number((loaded * 8 / durationMs / 1000).toFixed(3))
        : null;
    const frag = data.frag || {};
    savePlayONDiagnostic("fragment-sample", {
        level: Number.isFinite(data.frag?.level) ? data.frag.level : -1,
        fragmentDurationSeconds: Number(frag.duration) || null,
        downloadMs: durationMs || null,
        loadedBytes: loaded || null,
        expectedBytes: total || null,
        throughputMbps,
        buffer: getPlayONDiagnosticBufferState(player)
    });
}

function finalizePlayONOpenStall() {
    const diagnostic = currentAttemptDiagnostic;
    if (!diagnostic?.stallStartedAt) return;
    const durationMs = Math.max(0, Math.round(performance.now() - diagnostic.stallStartedAt));
    diagnostic.stallStartedAt = 0;
    diagnostic.stallTotalMs = (diagnostic.stallTotalMs || 0) + durationMs;
    try {
        const history = JSON.parse(localStorage.getItem(PLAYON_DIAGNOSTICS_KEY) || "[]");
        const safeHistory = Array.isArray(history) ? history : [];
        safeHistory.push({
            at: Date.now(), session: diagnostic.session, channel: diagnostic.channel,
            provider: diagnostic.provider || "Unknown", event: "stall-end",
            elapsedMs: Math.max(0, Math.round(performance.now() - diagnostic.startedAt)),
            durationMs, stallTotalMs: diagnostic.stallTotalMs, closedBy: "channel-change"
        });
        localStorage.setItem(PLAYON_DIAGNOSTICS_KEY, JSON.stringify(safeHistory.slice(-80)));
    } catch (_) {}
}

window.PlayONDiagnostics = {
    getHistory() {
        try {
            const value = JSON.parse(localStorage.getItem(PLAYON_DIAGNOSTICS_KEY) || "[]");
            return Array.isArray(value) ? value : [];
        } catch (_) {
            return [];
        }
    },
    getReport() {
        const events = this.getHistory();
        return {
            generatedAt: new Date().toISOString(),
            eventCount: events.length,
            playbackStarts: events.filter(item => item.event === "playback-started").length,
            successfulStarts: events.filter(item => item.event === "playback-started").length,
            fallbackCount: events.filter(item => item.event === "fallback").length,
            stallCount: events.filter(item => item.event === "stall-start").length,
            openStallCount: Math.max(0,
                events.filter(item => item.event === "stall-start").length -
                events.filter(item => item.event === "stall-end").length),
            totalStallMs: events.filter(item => item.event === "stall-end")
                .reduce((sum, item) => sum + (item.durationMs || 0), 0),
            hlsErrorCount: events.filter(item => item.event === "hls-error").length,
            mediaErrorCount: events.filter(item => item.event === "media-error").length,
            fragmentSamples: events.filter(item => item.event === "fragment-sample").length,
            qualityChanges: events.filter(item => item.event === "quality-change").length,
            events
        };
    },
    clear() {
        try { localStorage.removeItem(PLAYON_DIAGNOSTICS_KEY); return true; }
        catch (_) { return false; }
    }
};

function recordPlayONStall(session, event) {
    if (session !== playbackSession || !currentAttemptDiagnostic || !currentAttemptDiagnostic.hasPlayed) return;
    const diagnostic = currentAttemptDiagnostic;
    if (event === "start") {
        if (diagnostic.stallStartedAt) return;
        diagnostic.stallStartedAt = performance.now();
        diagnostic.stallCount = (diagnostic.stallCount || 0) + 1;
        savePlayONDiagnostic("stall-start", {
            stallCount: diagnostic.stallCount,
            buffer: getPlayONDiagnosticBufferState()
        });
        return;
    }
    if (!diagnostic.stallStartedAt) return;
    const durationMs = Math.round(performance.now() - diagnostic.stallStartedAt);
    diagnostic.stallStartedAt = 0;
    diagnostic.stallTotalMs = (diagnostic.stallTotalMs || 0) + durationMs;
    savePlayONDiagnostic("stall-end", {
        durationMs, stallTotalMs: diagnostic.stallTotalMs,
        buffer: getPlayONDiagnosticBufferState()
    });
}

// Start HLS at no more than 720p. Allow higher renditions only after
// playback has remained stable and a healthy buffer has accumulated.
function getPlayONQualityLevel(levels, maxHeight) {
    const usable = (Array.isArray(levels) ? levels : [])
        .map((level, index) => ({
            index,
            height: Number(level.height) || 0,
            bitrate: Number(level.bitrate) || 0
        }));
    if (!usable.length) return null;
    const eligible = usable.filter(level => level.height > 0 && level.height <= maxHeight);
    if (eligible.length) {
        return eligible.reduce((best, item) =>
            item.height > best.height ||
            (item.height === best.height && item.bitrate > best.bitrate) ? item : best
        );
    }
    return usable.reduce((best, item) =>
        item.bitrate < best.bitrate ? item : best
    );
}

function applyPlayONHlsQualityMode(player, mode = playONSettings.qualityMode || "auto", maxAutoHeight = 0) {
    if (!player || !Array.isArray(player.levels) || !player.levels.length) return;
    // Auto mode always begins conservatively: never above 720p.
    const requestedHeight = mode === "480p" ? 480 : mode === "720p" ? 720 : mode === "1080p" ? 1080 : 720;
    const targetHeight = mode === "auto" && maxAutoHeight > 0 ? Math.min(requestedHeight, maxAutoHeight) : requestedHeight;
    const target = getPlayONQualityLevel(player.levels, targetHeight);
    if (!target) return;

    if (mode === "auto") {
        player.autoLevelEnabled = true;
        player.autoLevelCapping = target.index;
        console.info("PlayON: Auto quality starts at up to", target.height || "lowest available", "p.");
    } else {
        player.autoLevelEnabled = false;
        player.currentLevel = target.index;
        console.info("PlayON: Manual quality set to", target.height || "lowest available", "p.");
    }
}

// Auto quality upgrades require a sustained healthy buffer. Stalls immediately
// lower the ceiling and impose a recovery hold before any upgrade is considered.
function configureAdaptiveHlsQuality(player, session) {
    if (!player || !window.Hls) return;

    const activeChannel = channelList[currentAttemptIndex];
    const activeServer = activeChannel?.sourceServerMap?.[currentAttemptURL] || activeChannel?.server || "";
    const isAkashGo = Boolean(window.PlayONAutoTune?.isAkashGoSource?.(currentAttemptURL, activeServer));
    const autoQualityMaxHeight = isAkashGo ? 480 : 720;

    let qualityReady = false;
    let stallRecoveryTimer = null;
    let stableUpgradeTimer = null;
    let stableSince = 0;
    let qualityHoldUntil = 0;

    const clearQualityTimers = () => {
        if (stallRecoveryTimer) clearTimeout(stallRecoveryTimer);
        if (stableUpgradeTimer) clearInterval(stableUpgradeTimer);
        stallRecoveryTimer = null;
        stableUpgradeTimer = null;
    };

    const applyInitialQuality = () => {
        if (session !== playbackSession || hls !== player || qualityReady) return;
        if (!Array.isArray(player.levels) || !player.levels.length) return;
        qualityReady = true;
        applyPlayONHlsQualityMode(player, playONSettings.qualityMode || "auto", autoQualityMaxHeight);

        if ((playONSettings.qualityMode || "auto") !== "auto") return;

        const tuneQuality = () => {
            if (session !== playbackSession || hls !== player || video.paused) return;
            const buffer = getChannelBufferAheadSeconds();
            const now = Date.now();

            // A critically low buffer triggers a quality downgrade immediately.
            // Any buffer below the healthy threshold resets the upgrade window.
            if (buffer < 9) {
                stableSince = 0;
                if (buffer < 4) {
                    const metric = getStreamMetric(currentAttemptURL) || {};
                    const suggestedSafer = window.PlayONAutoTune?.recommendQualityCeiling(
                        player.levels,
                        "auto",
                        Number(metric.throughputMbps) || 0,
                        buffer
                    );
                    const safer = isAkashGo ? (getPlayONQualityLevel(player.levels, 480)?.index ?? suggestedSafer) : suggestedSafer;
                    const currentCap = Number.isInteger(player.autoLevelCapping)
                        ? player.autoLevelCapping
                        : player.currentLevel;
                    if (Number.isInteger(safer) && safer >= 0 &&
                        Number.isInteger(currentCap) && safer < currentCap) {
                        player.autoLevelEnabled = true;
                        player.autoLevelCapping = safer;
                        console.warn("PlayON Auto Tune: critically low buffer; lowering quality ceiling.");
                    }
                }
                return;
            }
            if (!stableSince) stableSince = now;

            // Do not raise the cap during the post-stall hold or before
            // 30 seconds of continuously healthy buffering.
            if (now < qualityHoldUntil || now - stableSince < 30000) return;

            const metric = getStreamMetric(currentAttemptURL) || {};
            const suggested = window.PlayONAutoTune?.recommendQualityCeiling(
                player.levels,
                "auto",
                Number(metric.throughputMbps) || 0,
                buffer
            );
            if (suggested < 0) return;
            const safeSuggested = isAkashGo ? (getPlayONQualityLevel(player.levels, 480)?.index ?? suggested) : suggested;

            const current = Number.isInteger(player.autoLevelCapping)
                ? player.autoLevelCapping
                : player.currentLevel;
            if (Number.isInteger(current) && safeSuggested > current && buffer >= 12) {
                player.autoLevelEnabled = true;
                player.autoLevelCapping = safeSuggested;
                console.info("PlayON Auto Tune: quality ceiling raised after 30s stable buffer.");
            } else if (Number.isInteger(current) && safeSuggested < current) {
                player.autoLevelEnabled = true;
                player.autoLevelCapping = safeSuggested;
                console.info("PlayON Auto Tune: quality reduced to protect buffer.");
            }
        };

        tuneQuality();
        stableUpgradeTimer = window.setInterval(tuneQuality, 5000);
    };

    const manifestEvent = Hls.Events.MANIFEST_PARSED;
    if (manifestEvent) player.on(manifestEvent, applyInitialQuality);

    const errorEvent = Hls.Events.ERROR;
    if (errorEvent) {
        player.on(errorEvent, (_event, data) => {
            if (session !== playbackSession || hls !== player ||
                (playONSettings.qualityMode || "auto") !== "auto" ||
                data.fatal || data.details !== Hls.ErrorDetails.BUFFER_STALLED_ERROR) return;

            stableSince = 0;
            qualityHoldUntil = Date.now() + 30000;
            if (stallRecoveryTimer) clearTimeout(stallRecoveryTimer);

            const levels = player.levels || [];
            const currentIndex = Number.isInteger(player.autoLevelCapping)
                ? player.autoLevelCapping
                : player.currentLevel;
            const current = levels[currentIndex] || levels[player.currentLevel];
            const currentHeight = Number(current?.height) || 1080;
            const lower = levels
                .map((level, index) => ({ index, height: Number(level.height) || 0, bitrate: Number(level.bitrate) || 0 }))
                .filter(level => level.height > 0 && level.height < currentHeight)
                .sort((a, b) => b.height - a.height || b.bitrate - a.bitrate)[0];

            if (lower) {
                player.autoLevelEnabled = true;
                player.autoLevelCapping = lower.index;
                console.warn("PlayON: Stall detected; immediately lowering quality ceiling to", lower.height, "p.");
            } else if (Number.isInteger(currentIndex)) {
                // Keep Auto ABR pinned at the current lowest known ceiling.
                player.autoLevelEnabled = true;
                player.autoLevelCapping = currentIndex;
            }

            stallRecoveryTimer = window.setTimeout(() => {
                if (session !== playbackSession || hls !== player || video.paused) return;
                const buffer = getChannelBufferAheadSeconds();
                if (buffer < 12) return;
                // Recovery never restores 1080p directly; the stable-window
                // tuner may raise the cap later after another 30s of health.
                const safe = getPlayONQualityLevel(player.levels, autoQualityMaxHeight);
                if (safe) player.autoLevelCapping = safe.index;
                stableSince = Date.now();
                console.info("PlayON: Buffer recovered; ceiling restored to at most", autoQualityMaxHeight, "p.");
            }, 30000);
        });
    }

    video.addEventListener("playing", () => {
        if (session === playbackSession && hls === player) applyInitialQuality();
    }, { once: true });
}

function startChannelAttempt(index, session, streamUrl = null) {
    if (session !== playbackSession) return;
    finalizePlayONOpenStall();
    recoveryTransitioning = false;

    const channel = channelList[index];

    if (!channel) {
        tryNextFallback(session);
        return;
    }

    const attemptChannel = streamUrl ? { ...channel, url: streamUrl } : channel;

    currentAttemptIndex = index;
    currentAttemptURL = attemptChannel.url;
    currentAttemptStartedAt = Date.now();
    currentAttemptDiagnostic = {
        session,
        channel: channel.name,
        provider: channel.sourceServerMap?.[attemptChannel.url] || channel.server || "Unknown",
        startedAt: performance.now(),
        hasPlayed: false,
        stallStartedAt: 0,
        stallCount: 0,
        stallTotalMs: 0
    };
    if (!playONDiagnosticSession || playONDiagnosticSession.session !== session) {
        playONDiagnosticSession = { session, fallbackCount: 0 };
    }
    if (playONSelectionDiagnostic?.session === session && !playONSelectionDiagnostic.logged) {
        playONSelectionDiagnostic.logged = true;
        savePlayONDiagnostic("channel-selected", {
            selectionElapsedMs: 0,
            selectionAt: playONSelectionDiagnostic.selectedAt
        });
    }
    logPlaybackTiming(session, "attempt-start");
    ["loadstart", "loadedmetadata", "loadeddata", "canplay", "playing"].forEach(eventName => {
        video.addEventListener(eventName, () => logPlaybackTiming(session, eventName), { once: true });
    });
    currentChannelIndex = index;
    networkRetryCount = 0;
    mediaRecoveryUsed = false;
    engineFallbackTried = false;
    const isMainServer = channel.serverId === servers[0]?.id;

    channelName.textContent = channel.name;

    renderServerTabs();
    renderChannels();
    updateChannelCount();

    destroyPlaybackEngines();
    video.pause();
    video.removeAttribute("src");
    // Avoid an unnecessary video.load() reset before attaching the next
    // HLS/MPEG-TS engine. The new source/engine performs its own load.

    startFallbackTimer(session);
    video.preload = "auto";

    // Direct MPEG-TS streams need an MPEG-TS demuxer in browsers that
    // do not natively understand the transport stream container.
    const streamFormat = getStreamFormat(attemptChannel.url);

    // Android TV/native builds use Media3 ExoPlayer; browsers retain the existing web engines.
    if (window.PlayONNative && typeof window.PlayONNative.play === "function") {
        nativePlaybackSession = session;
        video.style.visibility = "hidden";
        const rect = video.getBoundingClientRect();
        const bounds = JSON.stringify({ x: rect.left, y: rect.top, w: rect.width, h: rect.height });
        try {
            window.PlayONNative.play(attemptChannel.url, channel.name, bounds, currentVideoMode, streamFormat);
        } catch (error) {
            console.warn("PlayON native ExoPlayer launch failed:", error);
            video.style.visibility = "";
            nativePlaybackSession = -1;
            tryNextFallback(session);
        }
        return;
    }

    if (streamFormat === "dash" && window.dashjs) {
        try {
            const player = dashjs.MediaPlayer().create();
            dashPlayer = player;
            player.initialize(video, attemptChannel.url, true);
            player.on(dashjs.MediaPlayer.events.ERROR, event => {
                if (session !== playbackSession || dashPlayer !== player) return;
                console.warn("PlayON DASH error:", event);
                tryNextFallback(session);
            });
            video.addEventListener("playing", () => {
                if (session === playbackSession && dashPlayer === player) onPlaybackStarted(session, null);
            }, { once: true });
        } catch (error) {
            console.warn("PlayON: DASH engine could not start:", error);
            tryNextFallback(session);
        }
    } else if (streamFormat === "dash") {
        console.warn("PlayON: DASH.js unavailable.");
        tryNextFallback(session);
    } else if (streamFormat === "native") {
        startNativeStream(attemptChannel, session);
    } else if (streamFormat === "mpegts" &&
        window.mpegts &&
        mpegts.isSupported()) {

        try {
            const player = mpegts.createPlayer({
                type: "mpegts",
                isLive: true,
                url: attemptChannel.url
            }, {
                enableWorker: true,
                enableStashBuffer: true,
                stashInitialSize: isMainServer ? 128 * 1024 : 64 * 1024,
                autoCleanupSourceBuffer: true,
                lazyLoad: false
            });

            mpegtsPlayer = player;
            player.attachMediaElement(video);

            player.on(mpegts.Events.ERROR, (type, detail, info) => {
                if (session !== playbackSession || mpegtsPlayer !== player) return;
                console.warn("PlayON MPEG-TS error:", type, detail, info || "");
                if (!tryNativeEngineFallback(attemptChannel, session)) {
                    tryNextFallback(session);
                }
            });

            video.addEventListener("playing", () => {
                if (session === playbackSession && mpegtsPlayer === player) {
                    onPlaybackStarted(session, null);
                }
            }, { once: true });

            player.load();
            player.play().catch(error => {
                console.warn("PlayON MPEG-TS play request failed:", error);
            });
        } catch (error) {
            console.warn("PlayON: MPEG-TS engine could not start:", error);
            if (!tryNativeEngineFallback(attemptChannel, session)) {
                tryNextFallback(session);
            }
        }
    } else if (window.Hls && Hls.isSupported()) {

        const player = new Hls({
            startPosition: -1,
            // Start with the lowest available rendition so the first
            // frame can arrive sooner; hls.js ABR can upgrade quality afterward.
            startLevel: 0,

            // Keep Main Server's tuned buffer unchanged. Use a smaller
            // initial buffer for backup sources to reduce startup delay.
            // Start lean for fast channel changes; after repeated stalls,
            // retry with a deeper buffer to ride through network jitter.
            maxBufferLength: lowDelayFallbackForSession
                ? (isMainServer ? 10 : 6)
                : (isMainServer ? 6 : 3),
            maxMaxBufferLength: lowDelayFallbackForSession
                ? (isMainServer ? 20 : 12)
                : (isMainServer ? 12 : 8),
            maxBufferSize: lowDelayFallbackForSession
                ? (isMainServer ? 24 : 16) * 1000 * 1000
                : (isMainServer ? 15 : 10) * 1000 * 1000,
            backBufferLength: lowDelayFallbackForSession ? 5 : 3,
            lowLatencyMode: false,
            liveSyncDurationCount: lowDelayFallbackForSession ? 2 : 1.5,
            liveMaxLatencyDurationCount: lowDelayFallbackForSession ? 6 : 4,
            maxLiveSyncPlaybackRate: lowDelayFallbackForSession ? 1.2 : 1.08,

            // Keep Main Server retry behaviour unchanged. Backup streams
            // fail over sooner instead of waiting through long retry windows.
            manifestLoadingMaxRetry: 0,
            manifestLoadingRetryDelay: 0,
            manifestLoadingTimeOut: 2500,
            levelLoadingMaxRetry: 0,
            levelLoadingRetryDelay: 0,
            levelLoadingTimeOut: 2500,
            fragLoadingMaxRetry: 2,
            fragLoadingRetryDelay: 400,
            fragLoadingTimeOut: 5000,

            startFragPrefetch: true,
            initialLiveManifestSize: 1,
            enableWorker: true
        });

        hls = player;
        configureAdaptiveHlsQuality(player, session);

        // After a fallback, keep the decoder near the newest available HLS
        // live window instead of continuing from an old buffered position.
        if (Hls.Events.LEVEL_UPDATED) {
            player.on(Hls.Events.LEVEL_UPDATED, () => {
                catchUpHlsToLiveEdge(player, session);
            });
        }
        if (Hls.Events.FRAG_BUFFERED) {
            player.on(Hls.Events.FRAG_BUFFERED, () => {
                catchUpHlsToLiveEdge(player, session);
            });
        }

        // Diagnostic-only milestones: measure HLS startup without changing playback behaviour.
        ["MEDIA_ATTACHED", "MANIFEST_LOADING", "MANIFEST_LOADED", "MANIFEST_PARSED", "LEVEL_LOADED", "FRAG_LOADING", "FRAG_LOADED", "BUFFER_APPENDED"].forEach(eventName => {
            const eventKey = Hls.Events[eventName];
            if (!eventKey) return;
            player.on(eventKey, () => logPlaybackTiming(session, "hls:" + eventName));
        });

        if (Hls.Events.LEVEL_SWITCHED) {
            player.on(Hls.Events.LEVEL_SWITCHED, (_event, data) => {
                if (session === playbackSession && hls === player) {
                    recordPlayONQualityChange(session, data?.level, player);
                }
            });
        }

        if (Hls.Events.FRAG_LOADED) {
            player.on(Hls.Events.FRAG_LOADED, (_event, data) => {
                if (session !== playbackSession || hls !== player) return;
                recordHlsFragment(attemptChannel.url, data);
                recordPlayONFragmentDiagnostics(session, data, player);
            });
        }

        player.on(Hls.Events.MANIFEST_PARSED, () => {
            if (session !== playbackSession || hls !== player) return;

            video.play().catch(error => {
                console.warn("PlayON HLS play request failed:", error);
            });
        });

        player.on(Hls.Events.ERROR, (_event, data) => {
            if (session !== playbackSession || hls !== player) return;
            recordPlayONHlsError(session, data, player);

            if (
                !data.fatal &&
                !lowDelayFallbackForSession &&
                data.details === Hls.ErrorDetails.BUFFER_STALLED_ERROR
            ) {
                const now = Date.now();

                if (!lowDelayStallWindowStart || now - lowDelayStallWindowStart > 30000) {
                    lowDelayStallWindowStart = now;
                    lowDelayStallCount = 0;
                }

                lowDelayStallCount++;

                if (lowDelayStallCount >= 2) {
                    recordStreamFailure(attemptChannel.url);
                    lowDelayFallbackForSession = true;
                    lowDelayStallCount = 0;
                    lowDelayStallWindowStart = 0;

                    // Repeated HLS stalls mean this source is not keeping up.
                    // Skip the same-URL retry and move to the next tiered source.
                    sameUrlRetryUsed.add(attemptChannel.url);
                    console.warn("PlayON: Repeated stalls. Switching to the next available source.");
                    tryNextFallback(session);
                    return;
                }
            }

            if (!data.fatal) return;

            console.warn("PlayON HLS fatal error:", data.type, data.details);
            if (data.type === Hls.ErrorTypes.NETWORK_ERROR) {
                recordStreamFailure(attemptChannel.url);
            }

            if (data.type === Hls.ErrorTypes.NETWORK_ERROR &&
                networkRetryCount < MAX_NETWORK_RETRIES) {
                networkRetryCount++;
                setTimeout(() => {
                    if (session === playbackSession && hls === player) {
                        player.startLoad();
                    }
                }, NETWORK_RETRY_DELAY * networkRetryCount);
                return;
            }

            if (data.type === Hls.ErrorTypes.MEDIA_ERROR && !mediaRecoveryUsed) {
                mediaRecoveryUsed = true;
                player.recoverMediaError();
                return;
            }

            if (retryFirstPrimaryStartup(session, index, attemptChannel.url)) return;

            if (!tryNativeEngineFallback(attemptChannel, session)) {
                tryNextFallback(session);
            }
        });

        player.loadSource(attemptChannel.url);
        player.attachMedia(video);

        video.addEventListener("playing", () => {
            onPlaybackStarted(session, player);
        }, { once: true });

    } else if (streamFormat === "mpegts") {
        if (video.canPlayType("video/mp2t")) startNativeStream(attemptChannel, session);
        else {
            console.warn("PlayON: Browser cannot decode direct MPEG-TS.");
            tryNextFallback(session);
        }
    } else if (window.Hls && Hls.isSupported()) {
        // HLS playback for .m3u8 and extensionless IPTV endpoints.
        const player = new Hls({
            startPosition: -1, startLevel: 0,
            // Start lean for fast channel changes; after repeated stalls,
            // retry with a deeper buffer to ride through network jitter.
            maxBufferLength: lowDelayFallbackForSession
                ? (isMainServer ? 10 : 6)
                : (isMainServer ? 6 : 3),
            maxMaxBufferLength: lowDelayFallbackForSession
                ? (isMainServer ? 20 : 12)
                : (isMainServer ? 12 : 8),
            maxBufferSize: lowDelayFallbackForSession
                ? (isMainServer ? 24 : 16) * 1000 * 1000
                : (isMainServer ? 15 : 10) * 1000 * 1000,
            backBufferLength: lowDelayFallbackForSession ? 5 : 3, lowLatencyMode: false,
            liveSyncDurationCount: lowDelayFallbackForSession ? 2 : 1.5,
            liveMaxLatencyDurationCount: lowDelayFallbackForSession ? 6 : 4,
            maxLiveSyncPlaybackRate: lowDelayFallbackForSession ? 1.2 : 1.08,
            manifestLoadingMaxRetry: 0, manifestLoadingRetryDelay: 0,
            manifestLoadingTimeOut: 2500, levelLoadingMaxRetry: 0,
            levelLoadingRetryDelay: 0, levelLoadingTimeOut: 2500,
            fragLoadingMaxRetry: 2, fragLoadingRetryDelay: 400,
            fragLoadingTimeOut: 5000, startFragPrefetch: true,
            initialLiveManifestSize: 1, enableWorker: true
        });
        hls = player;
        ["MEDIA_ATTACHED", "MANIFEST_LOADING", "MANIFEST_LOADED", "MANIFEST_PARSED", "LEVEL_LOADED", "FRAG_LOADING", "FRAG_LOADED", "BUFFER_APPENDED"].forEach(eventName => {
            const eventKey = Hls.Events[eventName];
            if (eventKey) player.on(eventKey, () => logPlaybackTiming(session, "hls:" + eventName));
        });
        if (Hls.Events.FRAG_LOADED) player.on(Hls.Events.FRAG_LOADED, (_event, data) => {
            if (session === playbackSession && hls === player) {
                recordHlsFragment(attemptChannel.url, data);
                recordPlayONFragmentDiagnostics(session, data, player);
            }
        });
        player.on(Hls.Events.MANIFEST_PARSED, () => {
            if (session === playbackSession && hls === player) video.play().catch(error => console.warn("PlayON HLS play request failed:", error));
        });
        player.on(Hls.Events.ERROR, (_event, data) => {
            if (session !== playbackSession || hls !== player) return;
            recordPlayONHlsError(session, data, player);
            if (!data.fatal && !lowDelayFallbackForSession && data.details === Hls.ErrorDetails.BUFFER_STALLED_ERROR) {
                const now = Date.now();
                if (!lowDelayStallWindowStart || now - lowDelayStallWindowStart > 30000) {
                    lowDelayStallWindowStart = now; lowDelayStallCount = 0;
                }
                lowDelayStallCount++;
                if (lowDelayStallCount >= 2) {
                    recordStreamFailure(attemptChannel.url); lowDelayFallbackForSession = true;
                    lowDelayStallCount = 0; lowDelayStallWindowStart = 0;
                    destroyPlaybackEngines(); video.pause(); video.removeAttribute("src"); video.load();
                    startChannelAttempt(index, session, attemptChannel.url); return;
                }
            }
            if (!data.fatal) return;
            console.warn("PlayON HLS fatal error:", data.type, data.details);
            if (data.type === Hls.ErrorTypes.NETWORK_ERROR) recordStreamFailure(attemptChannel.url);
            if (data.type === Hls.ErrorTypes.NETWORK_ERROR && networkRetryCount < MAX_NETWORK_RETRIES) {
                networkRetryCount++;
                setTimeout(() => { if (session === playbackSession && hls === player) player.startLoad(); }, NETWORK_RETRY_DELAY * networkRetryCount);
                return;
            }
            if (data.type === Hls.ErrorTypes.MEDIA_ERROR && !mediaRecoveryUsed) {
                mediaRecoveryUsed = true; player.recoverMediaError(); return;
            }
            if (retryFirstPrimaryStartup(session, index, attemptChannel.url)) return;
            if (!tryNativeEngineFallback(attemptChannel, session)) tryNextFallback(session);
        });
        player.loadSource(attemptChannel.url);
        player.attachMedia(video);
        video.addEventListener("playing", () => onPlaybackStarted(session, player), { once: true });
    } else {
        startNativeStream(attemptChannel, session);
    }

    updateChannelInfoOverlay("CONNECTING", 0);
    showPlayerNavigation();

    if (window.matchMedia("(max-width: 700px)").matches) {
        $("watch").scrollIntoView({ behavior: "smooth" });
    }
}

/* ==========================================
   PLAYON PREMIUM CHANNEL NAME OVERLAY
========================================== */

function hidePlayONDeadChannelFallback() {
    const overlay = videoContainer?.querySelector("#playon-dead-channel-fallback");
    if (overlay) {
        overlay.classList.remove("is-visible");
        overlay.setAttribute("aria-hidden", "true");
    }
    videoContainer?.classList.remove("has-dead-channel");
}

function showPlayONDeadChannelFallback(channel) {
    if (!videoContainer) return;

    let overlay = videoContainer.querySelector("#playon-dead-channel-fallback");
    if (!overlay) {
        overlay = document.createElement("div");
        overlay.id = "playon-dead-channel-fallback";
        overlay.className = "playon-dead-channel-fallback";
        overlay.setAttribute("role", "status");
        overlay.setAttribute("aria-live", "polite");
        overlay.setAttribute("aria-hidden", "false");

        // Reuse the exact animated PlayON wordmark structure used in the page header.
        const logo = document.createElement("div");
        logo.className = "brand brand-wordmark playon-dead-channel-logo";
        logo.setAttribute("aria-label", "PlayON");
        const play = document.createElement("span");
        play.className = "brand-word";
        play.textContent = "Play";
        const orbit = document.createElement("span");
        orbit.className = "brand-orbit";
        orbit.setAttribute("aria-hidden", "true");
        const triangle = document.createElement("span");
        triangle.className = "brand-play-triangle";
        orbit.appendChild(triangle);
        const n = document.createElement("span");
        n.className = "brand-word brand-word-n";
        n.textContent = "N";
        logo.append(play, orbit, n);

        const message = document.createElement("span");
        message.className = "playon-dead-channel-message";
        message.textContent = "STREAM UNAVAILABLE";

        const detail = document.createElement("span");
        detail.className = "playon-dead-channel-detail";
        detail.textContent = "This channel could not be started";

        overlay.append(logo, message, detail);
        videoContainer.appendChild(overlay);
    }

    overlay.setAttribute("aria-hidden", "false");
    videoContainer.classList.add("has-dead-channel");
    overlay.classList.add("is-visible");
}

function hidePlayONNetworkOffline() {
    const overlay = videoContainer?.querySelector("#playon-network-offline");
    if (overlay) {
        overlay.classList.remove("is-visible");
        overlay.setAttribute("aria-hidden", "true");
    }
    videoContainer?.classList.remove("has-network-offline");
}

function showPlayONNetworkOffline() {
    if (!videoContainer) return;
    let overlay = videoContainer.querySelector("#playon-network-offline");
    if (!overlay) {
        overlay = document.createElement("div");
        overlay.id = "playon-network-offline";
        overlay.className = "playon-network-offline";
        overlay.setAttribute("role", "status");
        overlay.setAttribute("aria-live", "polite");

        const wifi = document.createElement("div");
        wifi.className = "playon-network-wifi";
        wifi.setAttribute("aria-label", "Wi-Fi disconnected");
        wifi.innerHTML = '<svg viewBox="0 0 64 64" aria-hidden="true"><path d="M5 22C20 8 44 8 59 22M14 32c10-9 26-9 36 0M23 42c5-5 13-5 18 0M32 53h.01" fill="none" stroke="currentColor" stroke-width="5" stroke-linecap="round"/><path d="M9 7l46 50" fill="none" stroke="currentColor" stroke-width="5" stroke-linecap="round"/></svg>';

        const headerLogo = document.querySelector(".brand.brand-wordmark");
        const logo = headerLogo ? headerLogo.cloneNode(true) : document.createElement("div");
        logo.removeAttribute("href");
        logo.removeAttribute("id");
        logo.classList.add("playon-network-logo");
        logo.setAttribute("aria-label", "PlayON");

        const message = document.createElement("p");
        message.className = "playon-network-message";
        message.textContent = "Your internet connection has been lost.";

        const status = document.createElement("div");
        status.className = "playon-network-status";
        status.textContent = "Network Offline";

        overlay.append(wifi, logo, message, status);
        videoContainer.appendChild(overlay);
    }

    overlay.setAttribute("aria-hidden", "false");
    videoContainer.classList.add("has-network-offline");
    overlay.classList.add("is-visible");
}

let playONOfflineChannelIndex = -1;
let playONOfflineChannelIdentity = null;
let playONNetworkListenersInstalled = false;
let playONReconnectTimer = null;

function capturePlayONCurrentChannel() {
    // navigationChannelIndex remains the originally selected channel even when
    // an engine fallback temporarily changes currentChannelIndex.
    const preferredIndex = navigationChannelIndex >= 0 &&
        navigationChannelIndex < channelList.length
        ? navigationChannelIndex
        : currentChannelIndex;
    const channel = preferredIndex >= 0 ? channelList[preferredIndex] : null;

    if (channel) {
        playONOfflineChannelIndex = preferredIndex;
        playONOfflineChannelIdentity = {
            serverId: channel.serverId || null,
            url: channel.url || "",
            name: channel.name || "",
            group: channel.group || ""
        };
        return true;
    }

    // Keep an earlier snapshot if the playlist UI has already refreshed.
    return !!playONOfflineChannelIdentity;
}

function resolvePlayONOfflineChannelIndex() {
    const saved = playONOfflineChannelIdentity;
    if (saved) {
        let index = -1;
        if (saved.serverId && saved.url) {
            index = channelList.findIndex(channel =>
                channel.serverId === saved.serverId && channel.url === saved.url
            );
        }
        if (index < 0 && saved.url) {
            index = channelList.findIndex(channel => channel.url === saved.url);
        }
        if (index < 0 && saved.serverId && saved.name) {
            index = channelList.findIndex(channel =>
                channel.serverId === saved.serverId && channel.name === saved.name
            );
        }
        if (index >= 0) return index;
    }

    return playONOfflineChannelIndex >= 0 &&
        playONOfflineChannelIndex < channelList.length
        ? playONOfflineChannelIndex
        : -1;
}

function setupPlayONNetworkDetection() {
    if (playONNetworkListenersInstalled) return;
    playONNetworkListenersInstalled = true;

    window.addEventListener("offline", () => {
        capturePlayONCurrentChannel();
        cancelFallback();
        destroyPlaybackEngines();
        video.pause();
        video.removeAttribute("src");
        showPlayONNetworkOffline();
    });

    window.addEventListener("online", () => {
        if (playONReconnectTimer) clearTimeout(playONReconnectTimer);

        // Resolve by stable channel identity, not the old array index.
        playONReconnectTimer = window.setTimeout(() => {
            playONReconnectTimer = null;
            if (!navigator.onLine) return;

            const resumeIndex = resolvePlayONOfflineChannelIndex();
            if (resumeIndex < 0) {
                // Do not replace the offline state with a false dead-channel message.
                showPlayONNetworkOffline();
                console.warn("PlayON: Could not resolve the previously playing channel after reconnect.");
                return;
            }

            hidePlayONNetworkOffline();
            hidePlayONDeadChannelFallback();
            playONOfflineChannelIndex = resumeIndex;
            // Keep the stable identity until playback actually starts.
            navigationChannelIndex = resumeIndex;
            playChannel(resumeIndex);
        }, 1400);
    });

    if (!navigator.onLine) {
        capturePlayONCurrentChannel();
        showPlayONNetworkOffline();
    }
}

function getChannelBufferAheadSeconds() {
    try {
        const time = video.currentTime;
        for (let i = 0; i < video.buffered.length; i++) {
            const start = video.buffered.start(i);
            const end = video.buffered.end(i);
            if (time >= start - 0.25 && time <= end + 0.25) return Math.max(0, end - time);
        }
    } catch (_) {}
    return 0;
}

function updateChannelInfoOverlay(status = "CONNECTING", visibleFor = 3200) {
    const overlay = document.getElementById("playon-channel-overlay");
    if (!overlay) return;
    const channel = overlay.channelInfo || getPlayingChannel();
    const statusNode = overlay.querySelector(".playon-channel-osd-status");
    const metaNode = overlay.querySelector(".playon-channel-osd-meta");
    if (!channel || !statusNode || !metaNode) return;

    const resolution = video.videoHeight
        ? (video.videoHeight >= 2160 ? "4K" : video.videoHeight >= 1080 ? "1080P" :
            video.videoHeight >= 720 ? "720P" : video.videoHeight + "P")
        : "QUALITY —";
    const buffer = getChannelBufferAheadSeconds();
    const bufferText = buffer > 0 ? "BUFFER " + buffer.toFixed(1) + "s" : "BUFFER —";
    const server = channel.server || "PLAYLIST";
    const elapsed = status === "PLAYING" && currentAttemptStartedAt
        ? " • START " + ((Date.now() - currentAttemptStartedAt) / 1000).toFixed(1) + "s" : "";

    statusNode.textContent = status;
    statusNode.classList.toggle("is-live", status === "PLAYING");
    statusNode.classList.toggle("is-buffering", status === "BUFFERING" || status === "RETRYING");
    metaNode.textContent = server + "  •  " + resolution + "  •  " + bufferText + elapsed;
    clearTimeout(overlay.hideTimer);
    overlay.classList.add("is-visible");
    if (visibleFor > 0) overlay.hideTimer = setTimeout(() => overlay.classList.remove("is-visible"), visibleFor);
}

function showChannelNameOverlay(channel) {
    const container = document.querySelector(".video-container");
    if (!container || !channel) return;
    let overlay = container.querySelector("#playon-channel-overlay");

    if (!overlay) {
        overlay = document.createElement("div");
        overlay.id = "playon-channel-overlay";
        overlay.className = "playon-channel-info-osd";
        overlay.setAttribute("role", "status");
        overlay.setAttribute("aria-live", "polite");

        const logo = document.createElement("img");
        logo.className = "playon-channel-osd-logo";
        logo.alt = "";
        logo.hidden = true;
        const fallback = document.createElement("span");
        fallback.className = "playon-channel-osd-logo-fallback";
        fallback.textContent = "▶";

        const details = document.createElement("div");
        details.className = "playon-channel-osd-details";
        const name = document.createElement("div");
        name.className = "playon-channel-osd-name";
        const meta = document.createElement("div");
        meta.className = "playon-channel-osd-meta";
        details.append(name, meta);

        const status = document.createElement("span");
        status.className = "playon-channel-osd-status";
        overlay.append(logo, fallback, details, status);
        container.appendChild(overlay);

        if (!video.dataset.channelInfoListeners) {
            video.dataset.channelInfoListeners = "1";
            video.addEventListener("waiting", () => updateChannelInfoOverlay("BUFFERING", 2600));
            video.addEventListener("stalled", () => updateChannelInfoOverlay("BUFFERING", 2600));
            video.addEventListener("playing", () => updateChannelInfoOverlay("PLAYING", 2200));
        }
    }

    overlay.channelInfo = channel;
    const nameNode = overlay.querySelector(".playon-channel-osd-name");
    const channelNumber = getActiveChannels().findIndex(item => item.id === channel.id) + 1;
    const numberNode = document.createElement("span");
    numberNode.className = "playon-channel-osd-number";
    numberNode.textContent = channelNumber > 0 ? String(channelNumber).padStart(2, "0") : "--";
    const titleNode = document.createElement("span");
    titleNode.className = "playon-channel-osd-title";
    titleNode.textContent = String(channel.name || channel.title || channel.channelName || "Channel");
    nameNode.replaceChildren(numberNode, titleNode);
    const logo = overlay.querySelector(".playon-channel-osd-logo");
    const fallback = overlay.querySelector(".playon-channel-osd-logo-fallback");
    let safeLogo = "";
    try {
        const parsed = new URL(String(channel.logo || ""), window.location.href);
        if (parsed.protocol === "https:" || parsed.protocol === "http:") safeLogo = parsed.href;
    } catch (_) {}
    logo.onerror = () => { logo.hidden = true; fallback.hidden = false; };
    if (safeLogo) {
        logo.src = safeLogo;
        logo.hidden = false;
        fallback.hidden = true;
    } else {
        logo.removeAttribute("src");
        logo.hidden = true;
        fallback.hidden = false;
    }
    updateChannelInfoOverlay("CONNECTING", 0);
}



function onPlayONNativePlaybackStarted() {
    if (nativePlaybackSession === playbackSession) {
        onPlaybackStarted(nativePlaybackSession, null);
    }
}
window.onPlayONNativePlaybackStarted = onPlayONNativePlaybackStarted;

window.onPlayONNativePlaybackError = function () {
    if (nativePlaybackSession === playbackSession) {
        video.style.visibility = "";
        nativePlaybackSession = -1;
        tryNextFallback(playbackSession);
    }
};

function updatePlayONNativePlayerBounds() {
    if (!window.PlayONNative || nativePlaybackSession !== playbackSession) return;
    const rect = video.getBoundingClientRect();
    try {
        window.PlayONNative.updateBounds(JSON.stringify({
            x: rect.left, y: rect.top, w: rect.width, h: rect.height
        }));
    } catch (_) {}
}
window.addEventListener("resize", updatePlayONNativePlayerBounds, { passive: true });
window.addEventListener("scroll", updatePlayONNativePlayerBounds, { passive: true, capture: true });

function playChannel(index) {
    if (index < 0 || index >= channelList.length) return;

    const channel = channelList[index];

    if (!channel) return;

    // Do not exhaust channel fallbacks while the device is offline.
    if (!navigator.onLine) {
        playONOfflineChannelIndex = index;
        showPlayONNetworkOffline();
        return;
    }

    hidePlayONNetworkOffline();
    hidePlayONDeadChannelFallback();

    // Show premium channel name overlay
    showChannelNameOverlay(channel);
    if (playONSettings.remember) { try { localStorage.setItem("playon_last_channel", JSON.stringify({ name: channel.name, serverId: channel.serverId })); } catch (_) {} }
    if (playONSettings.autoFullscreen && !isPlayerFullscreen()) enterPlayerFullscreen().catch(() => {});

    cancelFallback();
    clearProlongedBufferTimer();
    sameUrlRetryUsed = new Set();
    fallbackServersLoadedForSession = new Set();
    recoveryTransitioning = false;

    const session = playbackSession;
    playONSelectionDiagnostic = {
        session,
        channel: channel.name,
        startedAt: performance.now(),
        selectedAt: Date.now(),
        logged: false,
        completed: false
    };

    // Arm the one-time retry only for an automatic first-channel startup.
    if (firstPrimaryStartupRetryPending) {
        firstPrimaryStartupRetry = { session, index, url: null, used: false };
        firstPrimaryStartupRetryPending = false;
    } else {
        firstPrimaryStartupRetry = null;
    }

    // Remember the originally requested channel.
    // Fallback must not change Next/Previous navigation.
    navigationChannelIndex = index;
    clearNextChannelManifestPrefetch();
    warmNextChannelConnection(index);

    // For explicitly tiered PlayON master entries, start with the best
    // available tier (STRONG -> MEDIUM -> SLOW -> WEAK). Keep the original
    // playlist order for legacy playlists that have no tier metadata.
    const channelUrls = getChannelFallbackUrls(channel);
    const tierMap = channel.sourceTierMap || {};
    const hasExplicitTiers = channelUrls.some(url =>
        ["STRONG", "MEDIUM", "SLOW", "WEAK", "UNCERTAIN"].includes(
            String(tierMap[url] || "UNKNOWN").toUpperCase()
        )
    );
    const selectedUrl = hasExplicitTiers
        ? (channelUrls[0] || channel.url)
        : channel.url;
    fallbackQueue = buildFallbackQueue(index, selectedUrl);
    if (firstPrimaryStartupRetry?.session === session) {
        firstPrimaryStartupRetry.url = selectedUrl;
    }

    console.info(
        "PlayON: Fallback candidates:",
        fallbackQueue.length
    );

    startChannelAttempt(index, session, selectedUrl);
    setTimeout(publishPlayONRemoteState, 350);
}



/* ==========================================
   STOP PLAYER
========================================== */

function stopPlayer() {
    hidePlayONDeadChannelFallback();
    cancelFallback();
    if (window.PlayONNative && typeof window.PlayONNative.stop === "function") {
        try { window.PlayONNative.stop(); } catch (_) {}
    }
    nativePlaybackSession = -1;
    video.style.visibility = "";

    destroyPlaybackEngines();

    video.pause();
    video.removeAttribute("src");
    video.load();

    channelName.textContent = "Select a channel";

    hidePlayerNavigation();
}


/* ==========================================
   SEEK TO LIVE EDGE
========================================== */

function seekToLiveEdge() {
    try {
        if (video.seekable.length) {
            const end = video.seekable.end(video.seekable.length - 1);

            if (end > 0) {
                video.currentTime = Math.max(0, end - 1);
            }
        }
    } catch (error) {
        console.debug(error);
    }
}

/**
 * Keep HLS playback close to the current live window after source recovery.
 * Only jump when playback is materially behind; tiny live-window movement
 * is left to hls.js so normal playback is not interrupted.
 */
function catchUpHlsToLiveEdge(player, session) {
    if (
        session !== playbackSession ||
        !player ||
        hls !== player ||
        !Number.isFinite(player.liveSyncPosition) ||
        !video.seekable ||
        !video.seekable.length
    ) return;

    try {
        const seekableEnd = video.seekable.end(video.seekable.length - 1);
        const liveTarget = Math.min(player.liveSyncPosition, seekableEnd - 0.5);
        if (!Number.isFinite(liveTarget) || liveTarget <= 0) return;

        const behindBy = liveTarget - video.currentTime;
        if (behindBy > 8) {
            console.info("PlayON: HLS playback is behind live edge; catching up.", {
                behindBySeconds: Math.round(behindBy),
                target: liveTarget
            });
            video.currentTime = liveTarget;
        }
    } catch (error) {
        console.debug("PlayON: Could not catch HLS playback up to live edge.", error);
    }
}


/* ==========================================
   PREVIOUS / NEXT
========================================== */

function navigateChannel(direction) {
    const active = getActiveChannels();

    if (!active.length) return;

    const position = active.findIndex(
        c => c.index === navigationChannelIndex
    );

    let next = position === -1
        ? (direction > 0 ? 0 : active.length - 1)
        : position + direction;

    if (next < 0 || next >= active.length) return;

    playChannel(active[next].index);
}

function previousChannel() {
    navigateChannel(-1);
}

function nextChannel() {
    navigateChannel(1);
}

window.previousChannel = previousChannel;
window.nextChannel = nextChannel;


/* ==========================================
   VIDEO FIT / STRETCH
========================================== */

function setVideoMode(mode) {
    if (!["fit", "stretch"].includes(mode)) return;

    currentVideoMode = mode;
    if (typeof playONSettings !== "undefined") { playONSettings.videoMode = mode; savePlayONSettings(); }

    const fitValue = mode === "fit" ? "contain" : "fill";

    video.style.setProperty("--playon-video-fit", fitValue);
    video.style.setProperty("object-fit", fitValue, "important");

    $("fit-btn")?.classList.toggle("active", mode === "fit");
    $("stretch-btn")?.classList.toggle("active", mode === "stretch");
    if (window.PlayONNative && typeof window.PlayONNative.setVideoMode === "function") {
        try { window.PlayONNative.setVideoMode(mode); } catch (_) {}
    }
    updatePlayONNativePlayerBounds();
}
/* ==========================================
   CUSTOM PLAYER FULLSCREEN — FIXED
========================================== */

function isPlayerFullscreen() {
    return !!(
        document.fullscreenElement === playerShell ||
        document.webkitFullscreenElement === playerShell ||
        document.fullscreenElement === video ||
        document.webkitFullscreenElement === video ||
        playerShell.matches(":fullscreen") ||
        playerShell.matches(":-webkit-full-screen") ||
        video.matches(":fullscreen") ||
        video.matches(":-webkit-full-screen")
    );
}



function showFullscreenApproval() {
    document.getElementById("playon-fullscreen-approval")?.remove();

    const overlay = document.createElement("div");
    overlay.id = "playon-fullscreen-approval";

    Object.assign(overlay.style, {
        position: "fixed",
        inset: "0",
        zIndex: "999999",
        background: "rgba(0,0,0,0.92)",
        display: "flex",
        alignItems: "center",
        justifyContent: "center",
        flexDirection: "column",
        gap: "18px",
        padding: "20px"
    });

    const message = document.createElement("div");
    message.textContent = "PlayON Remote wants to enter fullscreen";

    Object.assign(message.style, {
        color: "#fff",
        fontSize: "18px",
        textAlign: "center"
    });

    const button = document.createElement("button");
    button.type = "button";
    button.textContent = "ENTER FULLSCREEN";

    Object.assign(button.style, {
        padding: "18px 32px",
        fontSize: "18px",
        fontWeight: "bold",
        color: "#fff",
        background: "#e50914",
        border: "none",
        borderRadius: "12px",
        cursor: "pointer",
        outline: "3px solid white",
        outlineOffset: "4px"
    });

    let started = false;

    function cleanup() {
        window.removeEventListener("keydown", handleKey, true);
        overlay.remove();
    }

    function approve() {
        if (started) return;
        started = true;

        cleanup();

        // Call immediately inside the user interaction
        enterPlayerFullscreen().then(() => {
            publishPlayONRemoteState();
        }).catch(error => {
            console.error("Fullscreen approval failed:", error);
        });
    }

    function handleKey(event) {
        if (event.key !== "Enter") return;

        if (event.target instanceof HTMLInputElement ||
            event.target instanceof HTMLTextAreaElement) return;

        event.preventDefault();
        event.stopPropagation();
        approve();
    }

    button.addEventListener("click", approve);
    window.addEventListener("keydown", handleKey, true);

    overlay.append(message, button);
    document.body.appendChild(overlay);

    button.focus();
}


async function enterPlayerFullscreen() {
    try {
        if (isPlayerFullscreen()) {
            if (document.exitFullscreen) {
                await document.exitFullscreen();
            } else if (document.webkitExitFullscreen) {
                document.webkitExitFullscreen();
            } else if (video.webkitExitFullscreen) {
                video.webkitExitFullscreen();
            }
            return;
        }

        let entered = false;

        // First try the complete player.
        if (playerShell.requestFullscreen) {
            try {
                await playerShell.requestFullscreen();
                entered = true;
            } catch (error) {
                console.warn("Player fullscreen failed:", error);
            }
        }

        // WebKit fallback for older browsers.
        if (!entered && playerShell.webkitRequestFullscreen) {
            try {
                playerShell.webkitRequestFullscreen();
                entered = true;
            } catch (error) {
                console.warn("WebKit player fullscreen failed:", error);
            }
        }

        // Final fallback: video fullscreen.
        if (!entered && video.requestFullscreen) {
            try {
                await video.requestFullscreen();
                entered = true;
            } catch (error) {
                console.warn("Video fullscreen failed:", error);
            }
        }

        if (!entered && video.webkitEnterFullscreen) {
            try {
                video.webkitEnterFullscreen();
                entered = true;
            } catch (error) {
                console.warn("Native video fullscreen failed:", error);
            }
        }

        if (!entered) {
            throw new Error("All fullscreen methods were rejected.");
        }

        showPlayerNavigation();

        if (screen.orientation?.lock) {
            screen.orientation.lock("landscape").catch(() => {});
        }

    } catch (error) {
        console.error("Fullscreen error:", error);
        alert("Fullscreen could not be started. Check your browser permissions.");
    }
}

function unlockScreenOrientation() {
    if (screen.orientation?.unlock) {
        try {
            screen.orientation.unlock();
        } catch (error) {
            console.warn(error);
        }
    }
}



/* ==========================================
   PLAYER NAVIGATION AUTO HIDE
========================================== */

function showPlayerNavigation() {
    if (!videoContainer) return;

    clearTimeout(navigationTimer);
    navigationTimer = null;

    videoContainer.classList.add("show-navigation");
    playerShell?.classList.add("show-navigation");

    // Automatically hide after 3 seconds of inactivity
    scheduleNavigationHide();
}

function scheduleNavigationHide() {
    clearTimeout(navigationTimer);

    navigationTimer = setTimeout(() => {
        hidePlayerNavigation();
    }, NAVIGATION_HIDE_DELAY);
}

function hidePlayerNavigation() {
    clearTimeout(navigationTimer);
    navigationTimer = null;

    videoContainer?.classList.remove("show-navigation");
    playerShell?.classList.remove("show-navigation");
}

function handleFullscreenChange() {
    updateFullscreenToggle();
    if (isPlayerFullscreen()) {
        showPlayerNavigation();
        if (screen.orientation?.lock) {
            screen.orientation.lock("landscape").catch(() => {});
        }
    } else {
        unlockScreenOrientation();
        hidePlayerNavigation();
    }
}




/* ==========================================
   CENTER PLAY / PAUSE BUTTON
========================================== */

function createCenterPlayButton() {
    const navigation = videoContainer.querySelector(".video-navigation");
    if (!navigation) return;

    let button = $("center-play-btn");

    if (!button) {
        button = document.createElement("button");

        button.type = "button";
        button.id = "center-play-btn";
        button.className = "center-play-btn";

        navigation.insertBefore(
            button,
            $("video-next-btn")
        );
    }

    button.setAttribute("aria-label", "Play");

    button.addEventListener("click", event => {
        event.preventDefault();
        event.stopPropagation();

        if (video.paused) {
            video.play().catch(console.warn);
        } else {
            video.pause();
        }

        showPlayerNavigation();
    });

    video.removeAttribute("controls");

    video.addEventListener("play", updateCenterPlayButton);
    video.addEventListener("pause", updateCenterPlayButton);

    updateCenterPlayButton();
}

function updateCenterPlayButton() {
    const button = $("center-play-btn");
    if (!button) return;

    button.textContent = video.paused ? "▶" : "Ⅱ";

    button.setAttribute(
        "aria-label",
        video.paused ? "Play" : "Pause"
    );
}


/* ==========================================
   FIND FULLSCREEN / FIT / STRETCH CONTROLS
========================================== */

function prepareScreenControls() {
    const fitButton = $("fit-btn");
    const stretchButton = $("stretch-btn");
    const fullscreenButton = $("fullscreen-btn");

    if (!fitButton || !stretchButton || !fullscreenButton || !videoContainer) {
        console.warn("PlayON: Player controls not found.");
        return;
    }

    // Fit and Stretch stay below the video. Fullscreen sits inside its bottom-right corner.
    fullscreenButton.classList.add("player-fullscreen-toggle");
    fullscreenButton.textContent = "⛶";
    fullscreenButton.setAttribute("aria-label", "Enter landscape full screen");
    fullscreenButton.title = "Full screen";
    if (fullscreenButton.parentElement !== videoContainer) {
        videoContainer.appendChild(fullscreenButton);
    }
}

function setupTouchVolumeGesture() {
    if (!videoContainer || $("playon-volume-hud")) return;

    const hud = document.createElement("div");
    hud.id = "playon-volume-hud";
    hud.className = "playon-volume-hud";
    hud.setAttribute("aria-live", "polite");
    hud.innerHTML = '<span class="playon-volume-hud-icon">🔊</span><strong class="playon-volume-hud-value">100%</strong><span class="playon-volume-hud-track"><span class="playon-volume-hud-fill"></span></span>';
    videoContainer.appendChild(hud);

    const icon = hud.querySelector(".playon-volume-hud-icon");
    const value = hud.querySelector(".playon-volume-hud-value");
    const fill = hud.querySelector(".playon-volume-hud-fill");
    let gesture = null;
    let hideTimer = null;
    let audioContext = null;
    let gainNode = null;
    let mediaSource = null;
    let audioGain = 1;

    const canUseAudioGraph = () => {
        // HLS.js and MPEG-TS fetch media through CORS-enabled requests.
        // Native cross-origin media is left untouched because Web Audio
        // would otherwise silence streams whose origin does not allow CORS.
        if (hls || mpegtsPlayer) return true;
        try {
            const channel = getPlayingChannel();
            return !!channel && new URL(channel.url, location.href).origin === location.origin;
        } catch (_) {
            return false;
        }
    };

    const ensureAudioGraph = () => {
        if (gainNode && audioContext) {
            if (audioContext.state === "suspended") audioContext.resume().catch(console.warn);
            return true;
        }
        if (!canUseAudioGraph()) return false;

        try {
            const AudioContextClass = window.AudioContext || window.webkitAudioContext;
            if (!AudioContextClass) return false;

            audioContext = new AudioContextClass();
            mediaSource = audioContext.createMediaElementSource(video);
            gainNode = audioContext.createGain();
            mediaSource.connect(gainNode);
            gainNode.connect(audioContext.destination);

            audioGain = video.muted ? 0 : Math.max(0, video.volume);
            gainNode.gain.value = audioGain;
            video.volume = 1;
            video.muted = false;

            if (audioContext.state === "suspended") {
                audioContext.resume().catch(error => console.warn("PlayON audio context resume failed:", error));
            }
            return true;
        } catch (error) {
            console.warn("PlayON touch volume audio graph unavailable:", error);
            try { mediaSource?.disconnect(); } catch (_) {}
            try { gainNode?.disconnect(); } catch (_) {}
            try { audioContext?.close(); } catch (_) {}
            audioContext = null;
            gainNode = null;
            mediaSource = null;
            return false;
        }
    };

    const applyGain = next => {
        audioGain = Math.max(0, Math.min(2.5, next));
        if (gainNode && audioContext) {
            gainNode.gain.setTargetAtTime(audioGain, audioContext.currentTime, 0.025);
            video.volume = 1;
            video.muted = false;
        }
        render();
    };

    const render = () => {
        const percent = Math.round(audioGain * 100);
        value.textContent = percent + "%";
        fill.style.width = Math.min(100, percent / 2.5 * 100) + "%";
        icon.textContent = percent === 0 ? "🔇" : percent < 50 ? "🔉" : "🔊";
    };

    const reveal = () => {
        clearTimeout(hideTimer);
        hud.classList.add("is-visible");
        render();
        hideTimer = setTimeout(() => hud.classList.remove("is-visible"), 1200);
    };

    video.addEventListener("volumechange", () => {
        if (!gainNode) {
            audioGain = video.muted ? 0 : video.volume;
            render();
        }
    });

    videoContainer.addEventListener("pointerdown", event => {
        if (event.pointerType !== "touch" || event.button !== 0) return;
        const rect = videoContainer.getBoundingClientRect();
        if (event.clientX < rect.right - rect.width * 0.22) return;
        if (event.target.closest("button, input, .playon-volume-hud")) return;

        // Initialize/resume Web Audio directly from the user's gesture.
        if (!ensureAudioGraph()) {
            hud.querySelector(".playon-volume-hud-value").textContent = "N/A";
            hud.classList.add("is-visible");
            clearTimeout(hideTimer);
            hideTimer = setTimeout(() => hud.classList.remove("is-visible"), 1600);
            return;
        }

        gesture = {
            id: event.pointerId,
            startY: event.clientY,
            startVolume: audioGain,
            active: false
        };
    }, { passive: true });

    videoContainer.addEventListener("pointermove", event => {
        if (!gesture || gesture.id !== event.pointerId) return;
        const deltaY = gesture.startY - event.clientY;
        if (!gesture.active && Math.abs(deltaY) < 12) return;

        gesture.active = true;
        event.preventDefault();

        const rect = videoContainer.getBoundingClientRect();
        const change = deltaY / Math.max(180, rect.height) * 1.8;
        applyGain(gesture.startVolume + change);
        reveal();
    }, { passive: false });

    const finish = event => {
        if (gesture && gesture.id === event.pointerId) {
            if (gesture.active) reveal();
            gesture = null;
        }
    };

    videoContainer.addEventListener("pointerup", finish, { passive: true });
    videoContainer.addEventListener("pointercancel", finish, { passive: true });
    render();
}

function updateFullscreenToggle() {
    const button = $("fullscreen-btn");
    if (!button) return;
    const active = isPlayerFullscreen();
    button.textContent = active ? "▣" : "⛶";
    button.setAttribute("aria-label", active ? "Return to normal window" : "Enter landscape full screen");
    button.title = active ? "Normal window" : "Full screen";
}


/* ==========================================
   NAVIGATION CSS
========================================== */

function installNavigationCSS() {
    if ($("playon-navigation-auto-hide-css")) return;

    const style = document.createElement("style");
    style.id = "playon-navigation-auto-hide-css";

    style.textContent = `
        #player-shell:fullscreen,
        #player-shell:-webkit-full-screen {
            width: 100% !important;
            height: 100% !important;
            max-width: none !important;
            max-height: none !important;
            margin: 0 !important;
            padding: 0 !important;
            background: #000 !important;
            overflow: hidden !important;
            display: flex !important;
            flex-direction: column !important;
        }

        #player-shell:fullscreen .player-top,
        #player-shell:-webkit-full-screen .player-top,
        #player-shell:fullscreen .player-details,
        #player-shell:-webkit-full-screen .player-details {
            display: none !important;
        }

        #player-shell:fullscreen .video-container,
        #player-shell:-webkit-full-screen .video-container {
            position: relative !important;
            flex: 1 1 0% !important;
            width: 100% !important;
            height: 100% !important;
            min-width: 0 !important;
            min-height: 0 !important;
            aspect-ratio: auto !important;
            background: #000 !important;
            overflow: hidden !important;
        }

        /* SCREEN CONTROLS */
        /* Fit and Stretch stay fixed below the player in normal mode. */
        #player-shell .screen-controls {
            display: flex !important;
            position: relative !important;
            z-index: 9999 !important;
            flex-shrink: 0 !important;
            opacity: 1 !important;
            visibility: visible !important;
            pointer-events: auto !important;
            transition: none !important;
        }

        /* Do not show Fit/Stretch in fullscreen mode. */
        #player-shell:fullscreen .screen-controls,
        #player-shell:-webkit-full-screen .screen-controls {
            display: none !important;
            opacity: 0 !important;
            visibility: hidden !important;
            pointer-events: none !important;
        }

        /* VIDEO NAVIGATION */
        #video-container {
            position: relative !important;
        }

        #video-container .video-navigation {
            position: absolute !important;
            top: 50% !important;
            left: 50% !important;
            transform: translate(-50%, -50%) !important;
            display: flex !important;
            flex-direction: row !important;
            align-items: center !important;
            justify-content: center !important;
            gap: 24px !important;
            width: auto !important;
            height: auto !important;
            z-index: 100 !important;
            opacity: 0 !important;
            visibility: hidden !important;
            pointer-events: none !important;
            transition: opacity .25s ease, visibility .25s ease !important;
        }

        #video-container.show-navigation .video-navigation {
            opacity: 1 !important;
            visibility: visible !important;
        }

        #video-container .video-navigation button {
            pointer-events: auto !important;
            display: flex !important;
            align-items: center !important;
            justify-content: center !important;
            border-radius: 50% !important;
            cursor: pointer !important;
            flex-shrink: 0 !important;
        }

        #video-container .video-navigation .center-play-btn {
            width: 82px !important;
            height: 82px !important;
            font-size: 34px !important;
            background: #ffb900 !important;
            color: #111 !important;
            border: 3px solid rgba(255,255,255,.7) !important;
            box-shadow: 0 4px 18px rgba(0,0,0,.4) !important;
        }

        #video-container .video-navigation #video-previous-btn,
        #video-container .video-navigation #video-next-btn {
            width: 58px !important;
            height: 58px !important;
            font-size: 30px !important;
            background: rgba(10,20,38,.92) !important;
            color: #20c9e8 !important;
            border: 2px solid #20c9e8 !important;
        }

        @media (max-width: 700px) {
            #player-shell:fullscreen .screen-controls,
            #player-shell:-webkit-full-screen .screen-controls {
                right: 10px !important;
                bottom: 10px !important;
                padding: 6px !important;
            }

            #video-container .video-navigation {
                gap: 15px !important;
            }

            #video-container .video-navigation .center-play-btn {
                width: 68px !important;
                height: 68px !important;
                font-size: 29px !important;
            }

            #video-container .video-navigation #video-previous-btn,
            #video-container .video-navigation #video-next-btn {
                width: 48px !important;
                height: 48px !important;
                font-size: 25px !important;
            }
        }

        @media (max-width: 420px) {
            #video-container .video-navigation {
                gap: 12px !important;
            }

            #video-container .video-navigation .center-play-btn {
                width: 60px !important;
                height: 60px !important;
            }

            #video-container .video-navigation #video-previous-btn,
            #video-container .video-navigation #video-next-btn {
                width: 44px !important;
                height: 44px !important;
                font-size: 23px !important;
            }
        }
    `;
    document.head.appendChild(style);
}

function setupSoundToggle() {
    const button = $("sound-toggle-btn");
    if (!button) return;

    // Start muted so autoplay can begin without waiting for a user gesture.
    // Video playback must never depend on the user enabling sound.
    video.muted = true;
    button.type = "button";
    button.tabIndex = 0;
    button.textContent = "Press OK to Enable Sound";
    button.setAttribute("aria-label", "Press OK to enable sound");
    button.style.cssText = `
        position: absolute;
        top: 14px;
        right: 14px;
        z-index: 220;
        display: none;
        opacity: 1;
        visibility: visible;
        pointer-events: auto;
        padding: 10px 16px;
        border: 1px solid rgba(34,211,238,.55);
        border-radius: 8px;
        background: rgba(3,15,25,.92);
        color: #e6fbff;
        font-size: 14px;
        font-weight: 700;
        cursor: pointer;
    `;

    let fallbackUsed = false;

    const hideFallback = () => {
        button.style.opacity = "0";
        button.style.visibility = "hidden";
        button.style.pointerEvents = "none";
        button.style.display = "none";
        button.tabIndex = -1;
    };

    const showFallback = () => {
        if (fallbackUsed) return;
        button.style.display = "block";
        button.style.opacity = "1";
        button.style.visibility = "visible";
        button.style.pointerEvents = "auto";
        button.tabIndex = 0;
        // Keep the prompt visible until the user presses OK or clicks it.
    };

    const enableSoundFromUserGesture = () => {
        fallbackUsed = true;
        video.muted = false;
        if (video.volume === 0) {
            video.volume = Math.max(0.7, Number(playONSettings?.volume || 70) / 100);
        }
        // Only unmute. Never start, pause, or restart video from this button.
        hideFallback();
        showPlayerNavigation();
    };

    button.addEventListener("click", event => {
        event.preventDefault();
        event.stopPropagation();
        enableSoundFromUserGesture();
    });

    video.addEventListener("playing", () => {
        // Leave the stream running silently. Sound is optional; enabling it
        // must never be required for video playback to continue.
        showFallback();
    });

    // Preserve hardware volume-key support without offering a mute toggle.
    document.addEventListener("keydown", event => {
        const key = String(event.key || "");
        const keyCode = Number(event.keyCode || event.which || 0);
        const playerHasFocus = !!event.target?.closest?.("#player-shell") ||
            document.activeElement === videoContainer ||
            document.activeElement === playerShell ||
            document.activeElement === button;
        const volumeUpKeys = ["AudioVolumeUp", "VolumeUp", "XF86AudioRaiseVolume"];
        const volumeDownKeys = ["AudioVolumeDown", "VolumeDown", "XF86AudioLowerVolume"];

        if (volumeUpKeys.includes(key) || keyCode === 175) {
            event.preventDefault();
            video.muted = false;
            video.volume = Math.min(1, Math.max(0.1, video.volume + 0.1));
            showPlayerNavigation();
            return;
        }
        if (volumeDownKeys.includes(key) || keyCode === 174) {
            event.preventDefault();
            video.muted = false;
            video.volume = Math.max(0, video.volume - 0.1);
            showPlayerNavigation();
            return;
        }
        if (playerHasFocus && (key === "Enter" || key === "NumpadEnter" || keyCode === 23 || keyCode === 66) &&
            document.activeElement === button) {
            event.preventDefault();
            event.stopImmediatePropagation();
            enableSoundFromUserGesture();
        }
    }, true);
}

/* ==========================================
   BUTTON EVENTS
========================================== */

$("fit-btn").addEventListener("click", () => {
    setVideoMode("fit");
    showPlayerNavigation();
});

$("stretch-btn").addEventListener("click", () => {
    setVideoMode("stretch");
    showPlayerNavigation();
});

$("fullscreen-btn").addEventListener("click", () => {
    enterPlayerFullscreen();
    showPlayerNavigation();
});

$("video-previous-btn").addEventListener("click", event => {
    event.stopPropagation();
    previousChannel();
    showPlayerNavigation();
});

$("video-next-btn").addEventListener("click", event => {
    event.stopPropagation();
    nextChannel();
    showPlayerNavigation();
});

$("details-previous-btn").addEventListener("click", previousChannel);
$("details-next-btn").addEventListener("click", nextChannel);


/* ==========================================
   PLAYER INTERACTION
========================================== */

// Desktop mouse and pen interaction.
playerShell.addEventListener("pointerenter", event => {
    if (event.pointerType !== "touch") {
        showPlayerNavigation();
    }
});

playerShell.addEventListener("pointermove", event => {
    if (event.pointerType !== "touch") {
        showPlayerNavigation();
    }
}, { passive: true });

// Hide only after leaving the complete player area.
playerShell.addEventListener("pointerleave", event => {
    if (event.pointerType !== "touch") {
        scheduleNavigationHide();
    }
});

// Mobile touch interaction.
playerShell.addEventListener("touchstart", () => {
    showPlayerNavigation();
}, { passive: true });

playerShell.addEventListener("touchend", () => {
    scheduleNavigationHide();
}, { passive: true });

playerShell.addEventListener("touchcancel", () => {
    scheduleNavigationHide();
}, { passive: true });

// Keyboard accessibility.
playerShell.addEventListener("focusin", () => {
    showPlayerNavigation();
});

playerShell.addEventListener("focusout", event => {
    if (!playerShell.contains(event.relatedTarget)) {
        scheduleNavigationHide();
    }
});

// Clicking the video also reveals the controls.
videoContainer.addEventListener("click", event => {
    if (!event.target.closest(".video-navigation button")) {
        showPlayerNavigation();
    }
});


/* ==========================================
   FULLSCREEN EVENTS
========================================== */

document.addEventListener("fullscreenchange", handleFullscreenChange);
document.addEventListener("webkitfullscreenchange", handleFullscreenChange);



/* ==========================================
   PLAYON REMOTE CONTROL
   Cloudflare Durable Object WebSocket relay
========================================== */

const PLAYON_REMOTE_WORKER_URL = "https://playon2remote.playon2.workers.dev";
let playONRemoteSocket = null;
let playONRemoteRoom = null;
let playONRemoteHostToken = null;
let playONRemoteModal = null;
let playONRemoteHeartbeat = null;

function playONRemoteWorkerReady() {
    return /^https:\/\/[a-z0-9.-]+\.workers\.dev$/i.test(PLAYON_REMOTE_WORKER_URL);
}

function playONRemoteSend(payload) {
    if (playONRemoteSocket?.readyState === WebSocket.OPEN) {
        playONRemoteSocket.send(JSON.stringify(payload));
        return true;
    }
    return false;
}

function playONRemoteState() {
    const channel = navigationChannelIndex >= 0
        ? channelList[navigationChannelIndex]
        : getPlayingChannel();

    return {
        type: "state",
        connected: true,
        channel: channel?.name || channelName?.textContent || "No channel",
        server: channel?.server || "",
        paused: !!video.paused,
        muted: !!video.muted,
        volume: Number(video.volume || 0),
        fullscreen: isPlayerFullscreen()
    };
}

function publishPlayONRemoteState() {
    playONRemoteSend(playONRemoteState());
}

function playONRemoteToast(message) {
    let toast = $("playon-remote-toast");
    if (!toast) {
        toast = document.createElement("div");
        toast.id = "playon-remote-toast";
        document.body.appendChild(toast);
    }
    toast.textContent = message;
    toast.classList.add("visible");
    clearTimeout(toast._hideTimer);
    toast._hideTimer = setTimeout(() => toast.classList.remove("visible"), 3500);
}

function closePlayONRemoteModal() {
    playONRemoteModal?.remove();
    playONRemoteModal = null;
}

function playONRemoteDisconnect() {
    try {
        clearInterval(playONRemoteHeartbeat);
        playONRemoteHeartbeat = null;
        playONRemoteSend({ type: "host", action: "disconnect" });
        playONRemoteSocket?.close(1000, "Host disconnected");
    } catch (_) {}
    playONRemoteSocket = null;
    playONRemoteRoom = null;
    playONRemoteHostToken = null;
    closePlayONRemoteModal();
    playONRemoteToast("Remote disconnected");
}

function showPlayONRemoteModal(room, pin, remoteUrl) {
    closePlayONRemoteModal();

    const modal = document.createElement("div");
    modal.id = "playon-remote-modal";
    modal.innerHTML = `
      <div class="playon-remote-card" role="dialog" aria-modal="true" aria-labelledby="playon-remote-title">
        <button type="button" class="playon-remote-close" aria-label="Close">×</button>
        <div class="playon-remote-eyebrow">PLAYON CONNECT</div>
        <h2 id="playon-remote-title">Connect your phone</h2>
        <p class="playon-remote-help">Scan this QR code with your phone. Both devices need an Internet connection.</p>
        <div id="playon-remote-qr" class="playon-remote-qr"></div>
        <div class="playon-remote-pin-label">PAIRING CODE</div>
        <div class="playon-remote-pin">${pin}</div>
        <div class="playon-remote-status" id="playon-remote-status">Waiting for your phone…</div>
        <button type="button" class="playon-remote-stop" id="playon-remote-stop">Disconnect remote</button>
        <p class="playon-remote-security">Keep this code private. Anyone with the active QR/code may control this player.</p>
      </div>`;
    document.body.appendChild(modal);
    playONRemoteModal = modal;

    modal.querySelector(".playon-remote-close").addEventListener("click", closePlayONRemoteModal);
    modal.querySelector("#playon-remote-stop").addEventListener("click", playONRemoteDisconnect);
    modal.addEventListener("click", event => {
        if (event.target === modal) closePlayONRemoteModal();
    });

    if (window.QRCode) {
        new QRCode(modal.querySelector("#playon-remote-qr"), {
            text: remoteUrl,
            width: 190,
            height: 190,
            colorDark: "#111111",
            colorLight: "#ffffff",
            correctLevel: QRCode.CorrectLevel.M
        });
    } else {
        modal.querySelector("#playon-remote-qr").innerHTML =
            `<a href="${remoteUrl}" target="_blank" rel="noopener">Open remote pairing link</a>`;
    }
}

async function startPlayONRemote() {
    playONRemoteToast("Connecting to PlayON Remote…");
    if (!playONRemoteWorkerReady()) {
        playONRemoteToast("Set your deployed Remote Worker URL in script.js first");
        return;
    }

    try {
        const response = await fetch(`${PLAYON_REMOTE_WORKER_URL}/api/create`, {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ client: "playon-player" })
        });
        const result = await response.json();
        if (!response.ok) throw new Error(result.error || `HTTP ${response.status}`);

        playONRemoteRoom = result.room;
        playONRemoteHostToken = result.hostToken;

        const remoteUrl = new URL("remote.html", window.location.href);
        remoteUrl.searchParams.set("room", result.room);
        remoteUrl.searchParams.set("pin", result.pin);

        showPlayONRemoteModal(result.room, result.pin, remoteUrl.href);

        const wsUrl = PLAYON_REMOTE_WORKER_URL.replace(/^https:/, "wss:") +
            `/ws?room=${encodeURIComponent(result.room)}&role=host&token=${encodeURIComponent(result.hostToken)}`;
        playONRemoteSocket = new WebSocket(wsUrl);

        playONRemoteSocket.addEventListener("open", () => {
            playONRemoteSend({ type: "host", action: "ready" });
            clearInterval(playONRemoteHeartbeat);
            playONRemoteHeartbeat = setInterval(() => {
                playONRemoteSend({ type: "ping" });
            }, 25000);
        });

        playONRemoteSocket.addEventListener("message", event => {
            let message;
            try { message = JSON.parse(event.data); } catch (_) { return; }

if (message.type === "remoteConnected") {
    playONRemoteSend(playONRemoteState());

    // Automatically close QR pairing window
    closePlayONRemoteModal();

    playONRemoteToast("Phone connected ✓");
    return;
}

            if (message.type === "remoteDisconnected") {
                const status = $("playon-remote-status");
                if (status) status.textContent = "Phone disconnected";
                return;
            }

            if (message.type === "command") {
                handlePlayONRemoteCommand(message);
            }
        });

        playONRemoteSocket.addEventListener("close", () => {
            clearInterval(playONRemoteHeartbeat);
            playONRemoteHeartbeat = null;
            const status = $("playon-remote-status");
            if (status) status.textContent = "Connection closed. Create a new pairing.";
        });

        playONRemoteSocket.addEventListener("error", () => {
            playONRemoteToast("Remote connection error");
        });

    } catch (error) {
        console.error("PlayON Remote setup failed:", error);
        playONRemoteToast(`Could not create remote: ${error.message}`);
    }
}


function handlePlayONRemoteCommand(message) {
    const action = message.action;

    switch (action) {
        case "next":
            nextChannel();
            break;

        case "previous":
            previousChannel();
            break;

        case "play":
            video.play().catch(() =>
                playONRemoteToast("Press Play on the player once")
            );
            break;

        case "pause":
            video.pause();
            break;

        case "toggle":
            if (video.paused) {
                video.play().catch(() => {});
            } else {
                video.pause();
            }
            break;

        case "mute":
            video.muted = true;
            break;

        case "unmute":
            video.muted = false;
            break;

        case "volumeUp":
            video.volume = Math.min(
                1,
                Math.round((video.volume + 0.05) * 100) / 100
            );
            break;

        case "volumeDown":
            video.volume = Math.max(
                0,
                Math.round((video.volume - 0.05) * 100) / 100
            );
            break;

        case "setVolume":
            if (Number.isFinite(message.value)) {
                video.volume = Math.max(
                    0,
                    Math.min(1, message.value)
                );
            }
            break;

        case "playIndex":
            if (
                Number.isInteger(message.index) &&
                message.index >= 0 &&
                message.index < channelList.length
            ) {
                playChannel(message.index);
            }
            break;

        case "jumpChannel": {
            const active = getActiveChannels();
            const channelNumber = Number(message.channelNumber);
            if (!Number.isInteger(channelNumber) || channelNumber < 1 || channelNumber > active.length) {
                playONRemoteToast("Channel " + message.channelNumber + " not found. Available: 1–" + active.length);
                return;
            }
            playChannel(active[channelNumber - 1].index);
            break;
        }

        case "searchChannels": {
            const query = String(message.query || "")
                .trim()
                .toLowerCase()
                .slice(0, 80);

            const results = getActiveChannels()
                .filter(item =>
                    item.name.toLowerCase().includes(query)
                )
                .slice(0, 40)
                .map(item => ({
                    index: item.index,
                    name: item.name
                }));

            playONRemoteSend({
                type: "channelResults",
                results,
                query
            });
            return;
        }

        case "fullscreen":
            if (isPlayerFullscreen()) {
                enterPlayerFullscreen().catch(() => {});
            } else {
                showFullscreenApproval();
            }
            break;

        case "disconnect":
            playONRemoteSocket?.close(
                1000,
                "Remote requested disconnect"
            );
            break;

        default:
            return;
    }

    showPlayerNavigation();
    setTimeout(publishPlayONRemoteState, 250);
}


function setupPlayONRemote() {
    const topbar = document.querySelector(".topbar");
    if (!topbar || $("playon-remote-connect")) return;

    const button = document.createElement("button");
    button.type = "button";
    button.id = "playon-remote-connect";
    button.textContent = "📱 Remote";
    button.type = "button";
    button.style.pointerEvents = "auto";
    button.disabled = false;
    button.addEventListener("click", event => {
        event.preventDefault();
        event.stopPropagation();
        startPlayONRemote();
    });

    const live = topbar.querySelector(".header-live");
    topbar.insertBefore(button, live || null);

    video.addEventListener("play", publishPlayONRemoteState);
    video.addEventListener("pause", publishPlayONRemoteState);
    video.addEventListener("volumechange", publishPlayONRemoteState);
    document.addEventListener("fullscreenchange", publishPlayONRemoteState);
    window.addEventListener("beforeunload", () => {
        try { playONRemoteSocket?.close(); } catch (_) {}
    });
}



/* Category strip for the card-style channel home. */
function setupPlayONCategoryTabs() {
    document.querySelectorAll(".category-tab").forEach(tab => {
        tab.addEventListener("click", () => {
            document.querySelectorAll(".category-tab").forEach(item => item.classList.remove("active"));
            tab.classList.add("active");
            playONActiveCategory = tab.dataset.category || "all";
            renderChannels();
        });
    });
}

/* ==========================================
   INITIALIZATION
========================================== */

function setupPlaylistDrawer() {
    const button = $("playlist-menu-btn");
    const menu = $("playon-menu");
    const backdrop = $("playon-menu-backdrop");
    const closeButton = $("playon-menu-close");
    const aboutBackdrop = $("playon-about-backdrop");
    const aboutClose = $("playon-about-close");
    const streamBackdrop = $("playon-stream-backdrop");
    const settingsBackdrop = $("playon-settings-backdrop");
    const playlistPanel = $("playlist-panel");
    // The drawer must be a direct body child. Its old parent is inside the
    // fixed, overflow-clipped channel layout and can trap it beneath the blur layer.
    if (playlistPanel && playlistPanel.parentElement !== document.body) {
        document.body.appendChild(playlistPanel);
    }
    if (!button || !menu || !backdrop || button.dataset.ready === "true") return;
    button.dataset.ready = "true";

    const closeMenu = () => {
        document.body.classList.remove("playon-menu-open");
        button.setAttribute("aria-expanded", "false");
        button.setAttribute("aria-label", "Open main menu");
        menu.setAttribute("aria-hidden", "true");
        backdrop.setAttribute("aria-hidden", "true");
        backdrop.style.display = "none";
        backdrop.style.opacity = "0";
        backdrop.style.visibility = "hidden";
        backdrop.style.pointerEvents = "none";
    };
    const openMenu = () => {
        backdrop.style.display = "";
        backdrop.style.opacity = "";
        backdrop.style.visibility = "";
        backdrop.style.pointerEvents = "";
        document.body.classList.add("playon-menu-open");
        button.setAttribute("aria-expanded", "true");
        button.setAttribute("aria-label", "Close main menu");
        menu.setAttribute("aria-hidden", "false");
        backdrop.setAttribute("aria-hidden", "false");
    };
    const closePlaylistDrawer = () => {
        document.body.classList.remove("playlist-drawer-open");
    };
    const openPlaylistDrawer = () => {
        closeMenu();
        document.body.classList.remove("playon-menu-open");
        backdrop.style.display = "none";
        backdrop.style.opacity = "0";
        backdrop.style.visibility = "hidden";
        backdrop.style.pointerEvents = "none";
        if (playlistPanel) {
            document.body.classList.add("playlist-drawer-open");
            playlistPanel.style.zIndex = "2147483000";
            playlistPanel.style.visibility = "visible";
            playlistPanel.style.opacity = "1";
            playlistPanel.style.pointerEvents = "auto";
            playlistPanel.style.transform = "translateX(0)";
        }
    };
    const closeAbout = () => {
        aboutBackdrop?.classList.remove("is-open");
        aboutBackdrop?.setAttribute("aria-hidden", "true");
    };

    button.addEventListener("click", () => {
        if (document.body.classList.contains("playon-menu-open")) closeMenu();
        else openMenu();
    });
    backdrop.addEventListener("click", closeMenu);
    document.addEventListener("pointerdown", event => {
        if (!document.body.classList.contains("playlist-drawer-open")) return;
        if (!playlistPanel?.contains(event.target)) closePlaylistDrawer();
    });
    closeButton?.addEventListener("click", closeMenu);
    aboutClose?.addEventListener("click", closeAbout);
    aboutBackdrop?.addEventListener("click", event => {
        if (event.target === aboutBackdrop) closeAbout();
    });
    aboutBackdrop?.querySelectorAll("[data-about-toggle]").forEach(trigger => {
        trigger.addEventListener("click", () => {
            const key = trigger.dataset.aboutToggle;
            const panel = aboutBackdrop.querySelector('[data-about-panel="' + key + '"]');
            if (!panel) return;
            const willOpen = panel.hidden;
            panel.hidden = !willOpen;
            trigger.classList.toggle("is-active", willOpen);
            trigger.setAttribute("aria-expanded", String(willOpen));
            const indicator = trigger.querySelector("b");
            if (indicator) indicator.textContent = willOpen ? "−" : "+";
        });
    });
    const closeTool = backdrop => {
        backdrop?.classList.remove("is-open");
        backdrop?.setAttribute("aria-hidden", "true");
    };
    const formatMonitorTime = value => {
        const seconds = Math.max(0, Math.floor(value || 0));
        return String(Math.floor(seconds / 60)).padStart(2, "0") + ":" +
            String(seconds % 60).padStart(2, "0");
    };
    const updateStreamMonitor = () => {
        const channel = getPlayingChannel();
        const active = !!channel && !video.paused && video.readyState >= 2;
        $("monitor-dot")?.classList.toggle("is-live", active);
        $("monitor-status").textContent = !channel ? "No stream selected" :
            active ? "Streaming" : video.paused ? "Paused / Buffering" : "Connecting";
        $("monitor-channel").textContent = channel?.name || "—";
        $("monitor-playback").textContent = video.paused ? "Paused" :
            video.readyState >= 3 ? "Playing" : channel ? "Loading" : "Idle";
        $("monitor-resolution").textContent = video.videoWidth && video.videoHeight
            ? video.videoWidth + " × " + video.videoHeight : "Not available";
        $("monitor-time").textContent = formatMonitorTime(video.currentTime);
        $("monitor-volume").textContent = Math.round(video.volume * 100) + (video.muted ? "% (Muted)" : "%");
        $("monitor-network").textContent = ["Empty", "Idle", "Loading", "No source", "Ready"][video.networkState] || "Unknown";
    };
    let monitorTimer = null;
    const openStreamMonitor = () => {
        streamBackdrop?.classList.add("is-open");
        streamBackdrop?.setAttribute("aria-hidden", "false");
        updateStreamMonitor();
        if (monitorTimer) clearInterval(monitorTimer);
        monitorTimer = setInterval(updateStreamMonitor, 1000);
    };
    const openSettings = () => {
        settingsBackdrop?.classList.add("is-open");
        settingsBackdrop?.setAttribute("aria-hidden", "false");
        const values = {
            "settings-volume": playONSettings.volume,
            "settings-quality": playONSettings.qualityMode || "auto",
            "settings-remember": playONSettings.remember,
            "settings-autofullscreen": playONSettings.autoFullscreen,
            "settings-reconnect": playONSettings.reconnect,
            "settings-smart-recovery": playONSettings.smartRecovery,
            "settings-shortcuts": playONSettings.shortcuts,
            "settings-theme": playONSettings.lightTheme,
            "settings-amoled": playONSettings.amoledTheme,
            "settings-autonext": playONSettings.autoNext,
            "settings-compact": playONSettings.compactList
        };
        Object.entries(values).forEach(([id,value]) => { const control = $(id); if (control) control.type === "checkbox" ? control.checked = !!value : control.value = value; });
        $("settings-volume-value").textContent = playONSettings.volume + "%";
        settingsBackdrop?.querySelectorAll("[data-video-mode]").forEach(option => {
            option.classList.toggle("active", option.dataset.videoMode === currentVideoMode);
        });
    };
    [streamBackdrop, settingsBackdrop].forEach(backdrop => {
        backdrop?.querySelector("[data-tool-close]")?.addEventListener("click", () => {
            closeTool(backdrop);
            if (backdrop === streamBackdrop && monitorTimer) {
                clearInterval(monitorTimer);
                monitorTimer = null;
            }
        });
        backdrop?.addEventListener("click", event => {
            if (event.target === backdrop) {
                closeTool(backdrop);
                if (backdrop === streamBackdrop && monitorTimer) {
                    clearInterval(monitorTimer);
                    monitorTimer = null;
                }
            }
        });
    });
    // Bind settings controls once, rather than adding duplicate listeners every time the panel opens.
    $("settings-quality")?.addEventListener("change", event => {
        const allowed = ["auto", "480p", "720p", "1080p"];
        playONSettings.qualityMode = allowed.includes(event.target.value) ? event.target.value : "auto";
        savePlayONSettings();
        if (hls) {
            const activePlayer = hls;
            const activeSession = playbackSession;
            applyPlayONHlsQualityMode(activePlayer, playONSettings.qualityMode);
            if (playONSettings.qualityMode === "auto") {
                window.setTimeout(() => {
                    if (activeSession !== playbackSession || hls !== activePlayer || video.paused ||
                        playONSettings.qualityMode !== "auto" || getChannelBufferAheadSeconds() < 10) return;
                    const medium = getPlayONQualityLevel(activePlayer.levels, 720);
                    if (medium) activePlayer.autoLevelCapping = medium.index;
                }, 25000);
                window.setTimeout(() => {
                    if (activeSession !== playbackSession || hls !== activePlayer || video.paused ||
                        playONSettings.qualityMode !== "auto" || getChannelBufferAheadSeconds() < 12) return;
                    const high = getPlayONQualityLevel(activePlayer.levels, 1080);
                    if (high) activePlayer.autoLevelCapping = high.index;
                }, 55000);
            }
        }
    });
    $("settings-volume")?.addEventListener("input", event => {
        playONSettings.volume = Number(event.target.value);
        $("settings-volume-value").textContent = playONSettings.volume + "%";
        video.volume = playONSettings.volume / 100;
        savePlayONSettings();
    });
    [["settings-remember","remember"],["settings-autofullscreen","autoFullscreen"],["settings-reconnect","reconnect"],["settings-smart-recovery","smartRecovery"],["settings-shortcuts","shortcuts"],["settings-theme","lightTheme"],["settings-amoled","amoledTheme"],["settings-autonext","autoNext"],["settings-compact","compactList"]].forEach(([id,key]) => {
        $(id)?.addEventListener("change", event => {
            playONSettings[key] = event.target.checked;
            if (key === "lightTheme" && event.target.checked) playONSettings.amoledTheme = false;
            if (key === "amoledTheme" && event.target.checked) playONSettings.lightTheme = false;
            savePlayONSettings();
            applyPlayONTheme();
            applyPlayONAmoledTheme();
            document.body.classList.toggle("playon-compact-channels", !!playONSettings.compactList);
            if (key === "lightTheme" || key === "amoledTheme") {
                const light = $("settings-theme"), amoled = $("settings-amoled");
                if (light) light.checked = !!playONSettings.lightTheme;
                if (amoled) amoled.checked = !!playONSettings.amoledTheme;
            }
        });
    });
    $("settings-export")?.addEventListener("click", () => {
        const blob = new Blob([JSON.stringify({ app:"PlayON", version:1, preferences:playONSettings }, null, 2)], {type:"application/json"});
        const url = URL.createObjectURL(blob);
        const link = document.createElement("a");
        link.href = url; link.download = "playon-settings-backup.json"; link.click();
        setTimeout(() => URL.revokeObjectURL(url), 1000);
    });
    $("settings-import-trigger")?.addEventListener("click", () => $("settings-import-file")?.click());
    $("settings-import-file")?.addEventListener("change", async event => {
        const file = event.target.files?.[0];
        if (!file) return;
        try {
            const backup = JSON.parse(await file.text());
            const imported = backup?.preferences;
            if (!imported || typeof imported !== "object" || Array.isArray(imported)) throw new Error("Invalid PlayON settings backup");
            playONSettings = { ...playONSettingsDefaults, ...imported };
            savePlayONSettings();
            video.volume = Math.max(0, Math.min(1, Number(playONSettings.volume) / 100));
            currentVideoMode = playONSettings.videoMode === "fit" ? "fit" : "stretch";
            setVideoMode(currentVideoMode);
            applyPlayONTheme();
            applyPlayONAmoledTheme();
            document.body.classList.toggle("playon-compact-channels", !!playONSettings.compactList);
            openSettings();
            if (typeof playONRemoteToast === "function") playONRemoteToast("Settings restored");
        } catch (error) {
            console.warn("PlayON settings import failed:", error);
            if (typeof playONRemoteToast === "function") playONRemoteToast("Invalid settings backup");
        }
        event.target.value = "";
    });
    video.addEventListener("ended", () => {
        if (playONSettings.autoNext) nextChannel();
    });

    $("monitor-reload")?.addEventListener("click", () => {
        const channel = getPlayingChannel();
        if (channel) playChannel(currentChannelIndex);
        else if (typeof playONRemoteToast === "function") playONRemoteToast("Select a channel first");
        updateStreamMonitor();
    });
    settingsBackdrop?.querySelectorAll("[data-video-mode]").forEach(option => {
        option.addEventListener("click", () => {
            setVideoMode(option.dataset.videoMode);
            settingsBackdrop.querySelectorAll("[data-video-mode]").forEach(button => {
                button.classList.toggle("active", button === option);
            });
        });
    });


    menu.querySelectorAll('a[href^="#"]').forEach(link => {
        link.addEventListener("click", () => {
            closeMenu();
            closePlaylistDrawer();
        });
    });

    menu.querySelectorAll("[data-menu-action]").forEach(item => {
        item.addEventListener("click", async () => {
            const action = item.dataset.menuAction;
            closeMenu();

            if (action === "favorites") {
                playONActiveCategory = "favorites";
                if (searchInput) searchInput.value = "";
                updateClearButton();
                document.querySelectorAll(".category-tab").forEach(tab => tab.classList.remove("active"));
                renderChannels();
                if (channelsBox) channelsBox.scrollTop = 0;
                return;
            }
            if (action === "tv-mode") {
                const enabled = !document.body.classList.contains("playon-tv-mode");
                document.body.classList.toggle("playon-tv-mode", enabled);
                try { localStorage.setItem("playon_tv_mode", enabled ? "1" : "0"); } catch (_) {}
                if (typeof playONRemoteToast === "function") playONRemoteToast(enabled ? "TV Mode enabled · use arrows and OK" : "TV Mode disabled");
                const target = document.querySelector("#channels .channel.selected") || document.querySelector("#channels .channel");
                if (enabled) target?.focus();
                return;
            }
            if (action === "servers" || action === "my-playlists") {
                openPlaylistDrawer();
                return;
            }
            if (action === "refresh") {
                closePlaylistDrawer();
                if (typeof loadAllServers === "function") {
                    try {
                        await loadAllServers();
                        if (typeof playONRemoteToast === "function") {
                            playONRemoteToast("Playlist refresh requested");
                        }
                    } catch (error) {
                        console.error("Playlist refresh failed:", error);
                        if (typeof playONRemoteToast === "function") {
                            playONRemoteToast("Could not refresh playlist");
                        }
                    }
                }
                return;
            }
            if (action === "remote") {
                const remoteButton = $("playon-remote-connect");
                if (remoteButton) remoteButton.click();
                else if (typeof playONRemoteToast === "function") {
                    playONRemoteToast("PlayON Remote is not ready yet");
                }
                return;
            }
            if (action === "stream-monitor") {
                openStreamMonitor();
                return;
            }
            if (action === "settings") {
                openSettings();
                return;
            }
            if (action === "about") {
                aboutBackdrop?.classList.add("is-open");
                aboutBackdrop?.setAttribute("aria-hidden", "false");
            }
        });
    });

    document.addEventListener("keydown", event => {
        if (event.key === "Escape") {
            closeMenu();
            closePlaylistDrawer();
            closeAbout();
            closeTool(streamBackdrop);
            closeTool(settingsBackdrop);
            if (monitorTimer) { clearInterval(monitorTimer); monitorTimer = null; }
        }
    });
}

function initializePlayOn() {
    // Route every All Channels navigation entry to the Main server playlist.
    document.querySelectorAll('a[href="#channel-guide"]').forEach(link => {
        link.addEventListener("click", () => {
            void showMainServerChannels();
        });
    });

    setupPlayONNetworkDetection();

    setupPlaylistDrawer();
setupPlayONCategoryTabs();
    prepareScreenControls();
    setupTouchVolumeGesture();
    updateFullscreenToggle();

    installNavigationCSS();

    video.removeAttribute("controls");

createCenterPlayButton();

setupSoundToggle();
setupPlayONRemote();

loadSavedServers();

    createServerManager();
    createServerTabs();

    renderServerList();
    renderServerTabs();

    currentVideoMode = playONSettings.videoMode || currentVideoMode;
    video.volume = Math.max(0, Math.min(1, Number(playONSettings.volume) / 100));
    applyPlayONTheme();
    applyPlayONAmoledTheme();
    document.body.classList.toggle("playon-compact-channels", !!playONSettings.compactList);
    setVideoMode(currentVideoMode);
    updateClearButton();

    hidePlayerNavigation();

    loadAllServers();
}


/* ==========================================
   ANDROID TV REMOTE / D-PAD NAVIGATION
========================================== */

function getTVChannelButtons() {
    return [...channelsBox.querySelectorAll("button.channel")];
}

function focusTVChannel(direction = 0) {
    const buttons = getTVChannelButtons();

    if (!buttons.length) return;

    const focusedIndex = buttons.indexOf(document.activeElement);

    const selectedIndex = buttons.findIndex(button =>
        button.classList.contains("selected")
    );

    let index = focusedIndex >= 0
        ? focusedIndex
        : selectedIndex >= 0
            ? selectedIndex
            : 0;

    if (focusedIndex >= 0) {
        index += direction;
    }

    index = Math.max(0, Math.min(index, buttons.length - 1));

    buttons[index].focus({ preventScroll: true });

    buttons[index].scrollIntoView({
        block: "nearest",
        behavior: "smooth"
    });
}

function focusTVPlayer() {
    const target =
        $("sound-toggle-btn") ||
        $("fullscreen-btn") ||
        $("fit-btn") ||
        videoContainer;

    if (!target) return;

    target.focus({ preventScroll: true });
    showPlayerNavigation();
}

function isTVChannelFocused(element) {
    return !!element?.closest("#channels .channel");
}

function isTVPlayerFocused(element) {
    return !!element?.closest("#player-shell");
}

function isTextInputFocused(element) {
    return (
        element?.tagName === "INPUT" ||
        element?.tagName === "TEXTAREA" ||
        element?.tagName === "SELECT" ||
        element?.isContentEditable
    );
}

function showFullscreenVolumeOSD() {
    if (!isPlayerFullscreen()) return;

    let osd = document.getElementById("playon-volume-osd");
    if (!osd) {
        osd = document.createElement("div");
        osd.id = "playon-volume-osd";
        osd.setAttribute("role", "status");
        osd.setAttribute("aria-live", "polite");
        Object.assign(osd.style, {
            position: "fixed",
            left: "50%",
            bottom: "8%",
            transform: "translateX(-50%)",
            zIndex: "2147483647",
            display: "flex",
            alignItems: "center",
            gap: "14px",
            minWidth: "220px",
            padding: "13px 18px",
            borderRadius: "14px",
            background: "rgba(12, 16, 24, 0.88)",
            border: "1px solid rgba(255,255,255,0.16)",
            boxShadow: "0 8px 30px rgba(0,0,0,0.35)",
            color: "#fff",
            font: "600 15px/1.2 system-ui, sans-serif",
            opacity: "0",
            transition: "opacity 160ms ease",
            pointerEvents: "none",
            backdropFilter: "blur(12px)"
        });

        const icon = document.createElement("span");
        icon.id = "playon-volume-osd-icon";
        icon.style.fontSize = "21px";
        const details = document.createElement("div");
        details.style.flex = "1";
        const value = document.createElement("div");
        value.id = "playon-volume-osd-value";
        value.style.marginBottom = "8px";
        const track = document.createElement("div");
        Object.assign(track.style, {
            height: "5px",
            borderRadius: "99px",
            overflow: "hidden",
            background: "rgba(255,255,255,0.22)"
        });
        const fill = document.createElement("div");
        fill.id = "playon-volume-osd-fill";
        Object.assign(fill.style, {
            height: "100%",
            width: "0%",
            borderRadius: "99px",
            background: "#fff",
            transition: "width 100ms ease"
        });
        track.appendChild(fill);
        details.append(value, track);
        osd.append(icon, details);
        document.body.appendChild(osd);
    }

    const percent = Math.round(video.volume * 100);
    osd.querySelector("#playon-volume-osd-icon").textContent =
        video.muted || percent === 0 ? "🔇" : percent < 50 ? "🔉" : "🔊";
    osd.querySelector("#playon-volume-osd-value").textContent =
        video.muted ? "Muted" : "Volume " + percent + "%";
    osd.querySelector("#playon-volume-osd-fill").style.width =
        (video.muted ? 0 : percent) + "%";
    osd.style.opacity = "1";

    if (window.playONVolumeOSDTimer) clearTimeout(window.playONVolumeOSDTimer);
    window.playONVolumeOSDTimer = setTimeout(() => {
        osd.style.opacity = "0";
    }, 1500);
}

document.addEventListener("keydown", event => {
    const key = event.key;
    const active = document.activeElement;

    // Do not interfere with typing in search or other inputs.
    if (isTextInputFocused(active)) return;
    if (typeof playONSettings !== "undefined" && !playONSettings.shortcuts) return;

    const channelFocused = isTVChannelFocused(active);
    const playerFocused = isTVPlayerFocused(active);

    // F: Toggle between fullscreen and the normal embedded (mini) player.
    if (key.toLowerCase() === "f") {
        event.preventDefault();
        event.stopPropagation();
        enterPlayerFullscreen();
        return;
    }

    // FULLSCREEN: Space toggles playback; arrows control channels and volume.
    if (isPlayerFullscreen() && (key === " " || key === "Space" || event.code === "Space")) {
        event.preventDefault();
        event.stopPropagation();
        if (video.paused) {
            video.play().catch(error => console.warn("PlayON: playback could not resume", error));
        } else {
            video.pause();
        }
        showPlayerNavigation();
        return;
    }

    // FULLSCREEN: Left/Right changes channel; Up/Down adjusts volume.
    if (isPlayerFullscreen()) {
        if (
            key === "ArrowLeft" ||
            key === "ArrowRight" ||
            key === "ArrowUp" ||
            key === "ArrowDown"
        ) {
            event.preventDefault();
            event.stopPropagation();

            if (key === "ArrowLeft") {
                previousChannel();
            } else if (key === "ArrowRight") {
                nextChannel();
            } else if (key === "ArrowUp") {
                video.muted = false;
                video.volume = Math.min(1, video.volume + 0.1);
                showFullscreenVolumeOSD();
            } else if (key === "ArrowDown") {
                video.muted = false;
                video.volume = Math.max(0, video.volume - 0.1);
                showFullscreenVolumeOSD();
            }

            showPlayerNavigation();
            return;
        }
    }

// NORMAL SCREEN: Move through channel list.
if (key === "ArrowDown" || key === "ArrowUp") {
    if (channelFocused) {
        event.preventDefault();

        focusTVChannel(
            key === "ArrowDown" ? 1 : -1
        );

        return;
    }

    if (!playerFocused) {
        event.preventDefault();
        focusTVChannel(0);
        return;
    }
}

    // RIGHT: Move from channel list to player.
    if (key === "ArrowRight" && channelFocused) {
        event.preventDefault();
        focusTVPlayer();
        return;
    }

    // LEFT: Move from player to channel list.
    if (key === "ArrowLeft" && playerFocused) {
        event.preventDefault();
        focusTVChannel(0);
        return;
    }

    // ENTER / OK: Native button activation handles channel selection.
    if (key === "Enter" || key === "NumpadEnter") {
        if (channelFocused || playerFocused) {
            showPlayerNavigation();
        }
        return;
    }

    // PLAY / PAUSE remote keys.
    if (
        key === "MediaPlayPause" ||
        key === "MediaPlay" ||
        key === "MediaPause"
    ) {
        event.preventDefault();

        if (key === "MediaPause") {
            video.pause();
        } else if (key === "MediaPlay") {
            video.play().catch(console.warn);
        } else if (video.paused) {
            video.play().catch(console.warn);
        } else {
            video.pause();
        }

        showPlayerNavigation();
    }
});

// Keep player controls visible while using the TV remote.
document.addEventListener("focusin", event => {
    if (isTVPlayerFocused(event.target)) {
        showPlayerNavigation();
    }
});

// Make the player area available for keyboard focus.
if (videoContainer) {
    videoContainer.tabIndex = 0;
}

if (playerShell) {
    playerShell.tabIndex = -1;
}


if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", initializePlayOn);
} else {
    initializePlayOn();
                  }
