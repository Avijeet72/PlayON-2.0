/* PlayON Smart Auto Tune Engine
 * Deterministic, local-first decision engine. No network probes or remote telemetry.
 * It only ranks known sources and recommends HLS quality ceilings from playback evidence.
 */
(function (root) {
    "use strict";

    const VERSION = "1.1.0";
    const clamp = (value, min, max) => Math.max(min, Math.min(max, value));
    const number = (value, fallback = 0) => {
        const parsed = Number(value);
        return Number.isFinite(parsed) ? parsed : fallback;
    };

    function getNetworkSnapshot() {
        const connection = navigator.connection ||
            navigator.mozConnection || navigator.webkitConnection || null;
        return {
            effectiveType: String(connection?.effectiveType || "unknown").toLowerCase(),
            downlinkMbps: number(connection?.downlink, 0),
            rttMs: number(connection?.rtt, 0),
            saveData: Boolean(connection?.saveData)
        };
    }

    function isAynaSource(url, serverName) {
        return /ayna/i.test(String(serverName || "")) ||
            /aynaott|ayna/i.test(String(url || ""));
    }

    function isAkashGoSource(url, serverName) {
        return /akash\\s*[-_]?\\s*go/i.test(String(serverName || "")) || /akash[-_]?go/i.test(String(url || ""));
    }

    function sourceScore(metric) {
        if (!metric) return 0;
        const successes = number(metric.successes);
        const failures = number(metric.failures);
        const samples = number(metric.fragmentSamples);
        const reliability = clamp(number(metric.reliability, 0.5), 0, 1);
        const startup = clamp(number(metric.startupMs, 5000), 0, 30000);
        const throughput = clamp(number(metric.throughputMbps), 0, 100);
        const evidence = successes > 0 || samples > 0;
        if (!evidence) return -8 - failures * 2;
        const confidence = clamp((successes + samples / 4) / 5, 0.15, 1);
        const freshnessAge = Math.max(0, Date.now() - number(metric.updatedAt, Date.now()));
        const freshness = freshnessAge > 7 * 86400000 ? 0.7 : 1;
        return (
            Math.log2(1 + throughput) * 2.2 +
            reliability * 4.2 -
            startup / 6500 -
            failures * 1.7
        ) * confidence * freshness;
    }

    function rankSources(urls, getMetric, tierMap, serverMap) {
        const unique = [...new Set((urls || []).filter(Boolean))];
        const tiers = tierMap || {};
        const servers = serverMap || {};
        return unique.map((url, index) => {
            const tier = String(tiers[url] || "UNKNOWN").toUpperCase();
            const metric = typeof getMetric === "function" ? getMetric(url) : null;
            const ayna = isAynaSource(url, servers[url]);
            const akashGo = isAkashGoSource(url, servers[url]);
            return { url, index, tier, ayna, akashGo, score: sourceScore(metric) };
        }).sort((a, b) => {
            // AynaOTT is primary; Akash Go is the designated backup. Dead stays last.
            const providerRank = item => item.tier === "DEAD" ? 3 : item.ayna ? 0 : item.akashGo ? 1 : 2;
            const providerDelta = providerRank(a) - providerRank(b);
            if (providerDelta !== 0) return providerDelta;
            const tierOrder = ["STRONG", "MEDIUM", "SLOW", "WEAK", "UNCERTAIN", "UNKNOWN", "DEAD"];
            const tierDelta = tierOrder.indexOf(a.tier) - tierOrder.indexOf(b.tier);
            if (tierDelta !== 0) return (tierDelta < 0 ? -1 : 1);
            const scoreDelta = b.score - a.score;
            return Math.abs(scoreDelta) > 0.08 ? scoreDelta : a.index - b.index;
        }).map(item => item.url);
    }

    function recommendQualityCeiling(levels, mode, throughputMbps, bufferSeconds) {
        if (!Array.isArray(levels) || !levels.length) return -1;
        if (mode && mode !== "auto") return -1;
        const usable = levels.map((level, index) => ({
            index,
            height: number(level.height),
            bitrate: number(level.bitrate)
        })).filter(level => level.height > 0)
          .sort((a, b) => a.height - b.height || a.bitrate - b.bitrate);
        if (!usable.length) return -1;

        const network = getNetworkSnapshot();
        let estimatedMbps = number(throughputMbps);
        // Browser network estimates are a weak prior only; measured HLS fragments win.
        if (estimatedMbps <= 0 && network.downlinkMbps > 0) {
            estimatedMbps = network.downlinkMbps * 0.65;
        }
        if (estimatedMbps <= 0) {
            if (network.saveData || ["slow-2g", "2g"].includes(network.effectiveType)) {
                return usable[0].index;
            }
            return usable.find(level => level.height <= 720)?.index ?? usable[0].index;
        }

        const buffer = number(bufferSeconds);
        const safetyFactor = buffer < 4 ? 0.42 : buffer < 8 ? 0.58 : 0.72;
        const safeBitrate = estimatedMbps * 1000000 * safetyFactor;
        let selected = usable[0];
        for (const level of usable) {
            if (level.bitrate <= safeBitrate) selected = level;
        }
        return selected.index;
    }

    root.PlayONAutoTune = Object.freeze({
        version: VERSION,
        getNetworkSnapshot,
        rankSources,
        isAkashGoSource,
        recommendQualityCeiling
    });
})(window);
