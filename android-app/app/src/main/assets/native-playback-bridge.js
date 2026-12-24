(function installPlayONNativeBridge() {
  if (window.__playonNativeInstalled) return;

  const video = document.getElementById("video");
  const container = document.getElementById("video-container");
  const bridge = window.PlayONNative;
  if (!video || !bridge) {
    window.setTimeout(installPlayONNativeBridge, 250);
    return;
  }

  window.__playonNativeInstalled = true;
  const state = {
    active: false, paused: true, ready: false, currentTime: 0,
    duration: Infinity, width: 0, height: 0, volume: 0.70,
    muted: false, url: "", hls: null
  };

  const proto = HTMLMediaElement.prototype;
  const descriptors = {};
  ["paused", "currentTime", "duration", "readyState", "videoWidth",
    "videoHeight", "volume", "muted", "currentSrc"].forEach(function (key) {
    descriptors[key] = Object.getOwnPropertyDescriptor(proto, key);
  });

  const dispatch = function (name) {
    try { video.dispatchEvent(new Event(name)); } catch (_) {}
  };

  const syncBounds = function () {
    if (!state.active) return;
    const rect = video.getBoundingClientRect();
    bridge.updateBounds(rect.left, rect.top, rect.width, rect.height);
  };

  const setSurface = function (enabled) {
    state.active = enabled;
    video.style.opacity = enabled ? "0" : "";
    video.style.backgroundColor = enabled ? "transparent" : "";
    if (container) container.style.backgroundColor = enabled ? "transparent" : "";
    if (enabled) syncBounds();
  };

  const nativePlay = function (url) {
    if (!url || !bridge.play(String(url))) return false;
    state.url = String(url);
    state.paused = false;
    state.ready = false;
    state.currentTime = 0;
    state.width = 0;
    state.height = 0;
    setSurface(true);
    return true;
  };

  if (descriptors.paused) Object.defineProperty(video, "paused", {
    configurable: true,
    get: function () { return state.active ? state.paused : descriptors.paused.get.call(video); }
  });
  if (descriptors.currentTime) Object.defineProperty(video, "currentTime", {
    configurable: true,
    get: function () { return state.active ? state.currentTime : descriptors.currentTime.get.call(video); },
    set: function (value) {
      if (state.active) {
        state.currentTime = Number(value) || 0;
        bridge.seekTo(state.currentTime);
      } else descriptors.currentTime.set.call(video, value);
    }
  });
  if (descriptors.duration) Object.defineProperty(video, "duration", {
    configurable: true,
    get: function () { return state.active ? state.duration : descriptors.duration.get.call(video); }
  });
  if (descriptors.readyState) Object.defineProperty(video, "readyState", {
    configurable: true,
    get: function () { return state.active ? (state.ready ? 4 : 1) : descriptors.readyState.get.call(video); }
  });
  if (descriptors.videoWidth) Object.defineProperty(video, "videoWidth", {
    configurable: true,
    get: function () { return state.active ? state.width : descriptors.videoWidth.get.call(video); }
  });
  if (descriptors.videoHeight) Object.defineProperty(video, "videoHeight", {
    configurable: true,
    get: function () { return state.active ? state.height : descriptors.videoHeight.get.call(video); }
  });
  if (descriptors.volume) Object.defineProperty(video, "volume", {
    configurable: true,
    get: function () { return state.active ? state.volume : descriptors.volume.get.call(video); },
    set: function (value) {
      if (state.active) {
        state.volume = Math.max(0, Math.min(1, Number(value)));
        bridge.setVolume(state.volume);
      } else descriptors.volume.set.call(video, value);
    }
  });
  if (descriptors.muted) Object.defineProperty(video, "muted", {
    configurable: true,
    get: function () { return state.active ? state.muted : descriptors.muted.get.call(video); },
    set: function (value) {
      if (state.active) {
        state.muted = !!value;
        bridge.setMuted(state.muted);
      } else descriptors.muted.set.call(video, value);
    }
  });
  if (descriptors.currentSrc) Object.defineProperty(video, "currentSrc", {
    configurable: true,
    get: function () { return state.active ? state.url : descriptors.currentSrc.get.call(video); }
  });

  const originalPlay = video.play.bind(video);
  const originalPause = video.pause.bind(video);
  const originalLoad = video.load.bind(video);
  const originalRemoveAttribute = video.removeAttribute.bind(video);
  const srcDescriptor = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, "src");

  video.play = function () {
    if (state.active) {
      state.paused = false;
      bridge.resume();
      return Promise.resolve();
    }
    return originalPlay();
  };
  video.pause = function () {
    if (state.active) {
      state.paused = true;
      bridge.pause();
      dispatch("pause");
      return;
    }
    return originalPause();
  };
  video.load = function () {
    if (state.active) return;
    return originalLoad();
  };
  video.removeAttribute = function (name) {
    if (String(name).toLowerCase() === "src" && state.active) {
      setSurface(false);
      state.paused = true;
      state.ready = false;
      state.url = "";
      state.hls = null;
      window.__playonNativeHls = null;
      window.__playonNativeActive = false;
      bridge.stop();
    }
    return originalRemoveAttribute(name);
  };

  if (srcDescriptor && srcDescriptor.get && srcDescriptor.set) {
    Object.defineProperty(video, "src", {
      configurable: true,
      get: function () { return state.active ? state.url : srcDescriptor.get.call(video); },
      set: function (value) {
        if (!nativePlay(String(value))) srcDescriptor.set.call(video, value);
      }
    });
  }

  if (window.Hls && window.Hls.prototype) {
    const hlsPrototype = window.Hls.prototype;
    const originalLoadSource = hlsPrototype.loadSource;
    const originalAttachMedia = hlsPrototype.attachMedia;
    const originalDestroy = hlsPrototype.destroy;
    const originalStartLoad = hlsPrototype.startLoad;
    const originalStopLoad = hlsPrototype.stopLoad;
    const originalRecoverMediaError = hlsPrototype.recoverMediaError;

    hlsPrototype.loadSource = function (url) {
      if (nativePlay(String(url))) {
        this.__playonNative = true;
        this.__playonNativeUrl = String(url);
        state.hls = this;
        window.__playonNativeHls = this;
        window.__playonNativeActive = true;
        return;
      }
      return originalLoadSource.call(this, url);
    };
    hlsPrototype.attachMedia = function (media) {
      if (this.__playonNative) {
        syncBounds();
        return;
      }
      return originalAttachMedia.call(this, media);
    };
    hlsPrototype.destroy = function () {
      if (this.__playonNative) {
        setSurface(false);
        state.hls = null;
        window.__playonNativeHls = null;
        window.__playonNativeActive = false;
        bridge.stop();
        this.__playonNative = false;
        return;
      }
      return originalDestroy.call(this);
    };
    hlsPrototype.startLoad = function () {
      if (this.__playonNative) return;
      return originalStartLoad.apply(this, arguments);
    };
    hlsPrototype.stopLoad = function () {
      if (this.__playonNative) return;
      return originalStopLoad.apply(this, arguments);
    };
    hlsPrototype.recoverMediaError = function () {
      if (this.__playonNative) return;
      return originalRecoverMediaError.apply(this, arguments);
    };
  }

  window.__PlayONNativeEvent = function (type, payload) {
    payload = payload || {};
    if (type === "ready") {
      state.ready = true;
      dispatch("loadedmetadata");
      if (state.hls && window.Hls && window.Hls.Events && window.Hls.Events.MANIFEST_PARSED) {
        try { state.hls.trigger(window.Hls.Events.MANIFEST_PARSED, { levels: [] }); } catch (_) {}
      }
    } else if (type === "playing") {
      state.paused = false;
      dispatch("playing");
    } else if (type === "paused") {
      state.paused = true;
      dispatch("pause");
    } else if (type === "waiting") {
      dispatch("waiting");
      dispatch("stalled");
    } else if (type === "time") {
      state.currentTime = Number(payload.positionMs || 0) / 1000;
      state.duration = payload.durationMs >= 0 ? payload.durationMs / 1000 : Infinity;
      dispatch("timeupdate");
    } else if (type === "videoSize") {
      state.width = Number(payload.width || 0);
      state.height = Number(payload.height || 0);
      dispatch("resize");
    } else if (type === "ended") {
      state.paused = true;
      dispatch("ended");
    } else if (type === "error") {
      if (state.hls && window.Hls && window.Hls.Events && window.Hls.Events.ERROR) {
        try {
          state.hls.trigger(window.Hls.Events.ERROR, {
            fatal: true,
            type: window.Hls.ErrorTypes.NETWORK_ERROR,
            details: window.Hls.ErrorDetails.NETWORK_ERROR,
            reason: payload.message || "Native playback error"
          });
        } catch (_) { dispatch("error"); }
      } else {
        dispatch("error");
      }
    }
  };

  if (window.applyPlayONHlsQualityMode) {
    const originalQualityMode = window.applyPlayONHlsQualityMode;
    window.applyPlayONHlsQualityMode = function (player, mode) {
      if (window.__playonNativeActive) {
        bridge.setQuality(String(mode || "auto"));
        return;
      }
      return originalQualityMode.apply(this, arguments);
    };
  }

  // The web page background becomes transparent only in its video viewport;
  // the native TextureView is visible through that area and web controls stay above it.
  const style = document.createElement("style");
  style.textContent = "html,body{background:transparent!important}#video-container{background:transparent!important}";
  document.head.appendChild(style);

  if (window.ResizeObserver) {
    const observer = new ResizeObserver(syncBounds);
    observer.observe(video);
    if (container) observer.observe(container);
  }
  window.addEventListener("resize", syncBounds, { passive: true });
  window.addEventListener("scroll", syncBounds, { passive: true, capture: true });
  setTimeout(syncBounds, 100);
  setTimeout(syncBounds, 500);
  console.info("PlayON: Native Media3 bridge ready.");
})();