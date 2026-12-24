package com.multiview.app.player

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView

interface PlayerBridgeCallbacks {
    fun onTimeUpdate(
        slotId: String,
        currentSec: Int,
        durationSec: Int,
        isPaused: Boolean,
        isMuted: Boolean
    )

    fun onVideoEnded(slotId: String)
    fun onMuteChanged(slotId: String, isMuted: Boolean)
    fun onFallbackNeeded(slotId: String)
}

class AndroidPlayerBridge(
    private val slotId: String,
    private val callbacks: PlayerBridgeCallbacks
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun onTimeUpdate(currentSec: Int, durationSec: Int, isPaused: Boolean, isMuted: Boolean) {
        mainHandler.post {
            callbacks.onTimeUpdate(slotId, currentSec, durationSec, isPaused, isMuted)
        }
    }

    @JavascriptInterface
    fun onVideoEnded() {
        mainHandler.post {
            callbacks.onVideoEnded(slotId)
        }
    }

    @JavascriptInterface
    fun onMuteChanged(isMuted: Boolean) {
        mainHandler.post {
            callbacks.onMuteChanged(slotId, isMuted)
        }
    }

    @JavascriptInterface
    fun onFallbackNeeded() {
        mainHandler.post {
            callbacks.onFallbackNeeded(slotId)
        }
    }
}

object PlayerJsBridge {

    const val BRIDGE_NAME = "AndroidPlayerBridge"

    /**
     * Unified injection script for Bilibili (<video>, <bwp-video>) and YouTube (video.html5-main-video).
     * Includes:
     * 1. Page Visibility override so YouTube never pauses when unfocused or sidebar collapsed.
     * 2. Direct <video> control API: __mvSeekDelta, __mvSeekTo, __mvSetMuted, __mvTogglePlay, __mvReplay.
     * 3. Native ended & volumechange listeners + 1s progress ticker.
     * 4. Fallback notification when no accessible <video> element is found after 6s.
     */
    fun buildUnifiedControlScript(
        lockedMuted: Boolean,
        isGridPurePlayer: Boolean,
        isYouTube: Boolean,
        isBilibiliVideo: Boolean,
        ecoMode: Boolean
    ): String {
        val pureCss = when {
            isGridPurePlayer && isYouTube -> YOUTUBE_GRID_PURE_CSS
            isGridPurePlayer && isBilibiliVideo -> BILIBILI_GRID_PURE_CSS
            else -> ""
        }
        val escapedCss = pureCss
            .replace("\\", "\\\\")
            .replace("`", "\\`")
            .replace("$", "\\$")

        return """
            (function() {
              try {
                // 1. Page Visibility override (prevents YouTube background auto-pause)
                if (!window.__mvVisPatched) {
                  window.__mvVisPatched = true;
                  try {
                    Object.defineProperty(document, 'hidden', { get: function() { return false; }, configurable: true });
                    Object.defineProperty(document, 'webkitHidden', { get: function() { return false; }, configurable: true });
                    Object.defineProperty(document, 'visibilityState', { get: function() { return 'visible'; }, configurable: true });
                    document.addEventListener('visibilitychange', function(e) {
                      e.stopImmediatePropagation();
                    }, true);
                    window.addEventListener('blur', function(e) {
                      e.stopImmediatePropagation();
                    }, true);
                  } catch (e) {}
                }

                // 2. Grid Pure-Player CSS (keeps logged-in quality while hiding chrome/comments/recommendations)
                var pureCss = `$escapedCss`;
                if (pureCss) {
                  var st = document.getElementById('__mv_pure_css');
                  if (!st) {
                    st = document.createElement('style');
                    st.id = '__mv_pure_css';
                    (document.head || document.documentElement).appendChild(st);
                  }
                  st.textContent = pureCss;
                }

                // 3. Unified video element finder (Bilibili <video>/<bwp-video> + YouTube html5-main-video)
                window.__mvFindVideo = function() {
                  var v = document.querySelector('video.html5-main-video')
                    || document.querySelector('video')
                    || document.querySelector('bwp-video');
                  return v || null;
                };

                window.__mvLockedMuted = ${if (lockedMuted) "true" else "false"};
                window.__mvEcoMode = ${if (ecoMode) "true" else "false"};

                window.__mvSeekDelta = function(delta) {
                  var v = window.__mvFindVideo();
                  if (!v || typeof v.currentTime !== 'number') return false;
                  var dur = isFinite(v.duration) && v.duration > 0 ? v.duration : 999999;
                  var target = Math.max(0, Math.min(dur - 0.5, v.currentTime + delta));
                  v.currentTime = target;
                  return true;
                };

                window.__mvSeekTo = function(sec) {
                  var v = window.__mvFindVideo();
                  if (!v || typeof v.currentTime !== 'number') return false;
                  v.currentTime = Math.max(0, sec);
                  return true;
                };

                window.__mvSetMuted = function(muted) {
                  window.__mvLockedMuted = !!muted;
                  var v = window.__mvFindVideo();
                  if (v) {
                    v.muted = !!muted;
                    if (!muted && v.volume === 0) v.volume = 0.8;
                  }
                  var allMedia = document.querySelectorAll('video, audio, bwp-video');
                  allMedia.forEach(function(m) {
                    try { m.muted = !!muted; } catch(e) {}
                  });
                  return true;
                };

                window.__mvTogglePlay = function() {
                  var v = window.__mvFindVideo();
                  if (!v) return false;
                  if (v.paused) { v.play().catch(function(){}); }
                  else { v.pause(); }
                  return true;
                };

                window.__mvReplay = function() {
                  var v = window.__mvFindVideo();
                  if (!v) return false;
                  v.currentTime = 0;
                  v.play().catch(function(){});
                  return true;
                };

                // 4. Bind video events & 1s reporter
                if (window.__mvTimer) clearInterval(window.__mvTimer);
                var missTicks = 0;
                var fallbackReported = false;
                var lastEndedAt = 0;

                function bindVideo(v) {
                  if (!v || v.__mvBound) return;
                  v.__mvBound = true;
                  if (window.__mvLockedMuted) {
                    v.muted = true;
                  }
                  v.addEventListener('ended', function() {
                    var now = Date.now();
                    if (now - lastEndedAt < 1500) return;
                    lastEndedAt = now;
                    if (window.$BRIDGE_NAME) {
                      window.$BRIDGE_NAME.onVideoEnded();
                    }
                  });
                  v.addEventListener('volumechange', function() {
                    if (window.$BRIDGE_NAME) {
                      var m = !!(v.muted || v.volume === 0);
                      window.$BRIDGE_NAME.onMuteChanged(m);
                    }
                  });
                }

                window.__mvTimer = setInterval(function() {
                  var v = window.__mvFindVideo();
                  if (!v) {
                    missTicks++;
                    if (missTicks >= 6 && !fallbackReported) {
                      fallbackReported = true;
                      if (window.$BRIDGE_NAME) window.$BRIDGE_NAME.onFallbackNeeded();
                    }
                    return;
                  }
                  missTicks = 0;
                  bindVideo(v);
                  if (window.__mvLockedMuted && !v.muted) {
                    v.muted = true;
                  }
                  var cur = Math.floor(v.currentTime || 0);
                  var dur = (isFinite(v.duration) && v.duration > 0) ? Math.floor(v.duration) : 0;
                  var paused = !!v.paused;
                  var muted = !!(v.muted || v.volume === 0);
                  if (window.$BRIDGE_NAME) {
                    window.$BRIDGE_NAME.onTimeUpdate(cur, dur, paused, muted);
                  }
                }, 1000);
              } catch (err) {}
            })();
        """.trimIndent()
    }

    /**
     * Mode B Anti-Occlusion CSS (`防遮挡`):
     * Removes desktop min-width locks, stacks right recommendation/playlist panels below the player,
     * forces overflow-x: hidden !important (zero horizontal scrollbar), and dispatches window.resize.
     */
    fun buildAntiOcclusionScript(enabled: Boolean): String {
        if (!enabled) {
            return """
                (function() {
                  var st = document.getElementById('__mv_anti_occlusion_css');
                  if (st) st.remove();
                  window.dispatchEvent(new Event('resize'));
                })();
            """.trimIndent()
        }
        val escaped = ANTI_OCCLUSION_CSS
            .replace("\\", "\\\\")
            .replace("`", "\\`")
            .replace("$", "\\$")
        return """
            (function() {
              var st = document.getElementById('__mv_anti_occlusion_css');
              if (!st) {
                st = document.createElement('style');
                st.id = '__mv_anti_occlusion_css';
                (document.head || document.documentElement).appendChild(st);
              }
              st.textContent = `$escaped`;
              window.dispatchEvent(new Event('resize'));
              setTimeout(function() { window.dispatchEvent(new Event('resize')); }, 300);
            })();
        """.trimIndent()
    }

    fun evaluateSeekDelta(webView: WebView?, deltaSec: Int, onResult: (Boolean) -> Unit) {
        if (webView == null) {
            onResult(false)
            return
        }
        webView.evaluateJavascript("window.__mvSeekDelta && window.__mvSeekDelta($deltaSec)") { raw ->
            onResult(raw == "true")
        }
    }

    fun evaluateSeekTo(webView: WebView?, targetSec: Int, onResult: (Boolean) -> Unit) {
        if (webView == null) {
            onResult(false)
            return
        }
        webView.evaluateJavascript("window.__mvSeekTo && window.__mvSeekTo($targetSec)") { raw ->
            onResult(raw == "true")
        }
    }

    fun evaluateSetMuted(webView: WebView?, muted: Boolean) {
        webView?.evaluateJavascript("window.__mvSetMuted && window.__mvSetMuted($muted)", null)
    }

    fun evaluateTogglePlay(webView: WebView?) {
        webView?.evaluateJavascript("window.__mvTogglePlay && window.__mvTogglePlay()", null)
    }

    fun evaluateReplay(webView: WebView?, onResult: (Boolean) -> Unit) {
        if (webView == null) {
            onResult(false)
            return
        }
        webView.evaluateJavascript("window.__mvReplay && window.__mvReplay()") { raw ->
            onResult(raw == "true")
        }
    }

    private const val BILIBILI_GRID_PURE_CSS = """
        html, body {
          margin: 0 !important;
          padding: 0 !important;
          overflow: hidden !important;
          background: #000 !important;
          min-width: 0 !important;
        }
        #biliMainHeader, .bili-header, .right-container, .left-container-under-player,
        #commentapp, .video-info-container, .video-toolbar-container, .ad-report,
        .fixed-sidenav-storage, .palette-button-wrap, .bili-mini-mask {
          display: none !important;
        }
        #bilibili-player, .player-wrap, .bpx-player-container {
          position: fixed !important;
          top: 0 !important;
          left: 0 !important;
          width: 100vw !important;
          height: 100vh !important;
          max-width: 100vw !important;
          max-height: 100vh !important;
          z-index: 99999 !important;
        }
    """

    private const val YOUTUBE_GRID_PURE_CSS = """
        html, body {
          margin: 0 !important;
          padding: 0 !important;
          overflow: hidden !important;
          background: #000 !important;
          min-width: 0 !important;
        }
        #masthead-container, ytd-masthead, #secondary, #below, #comments, #chat,
        ytd-mini-guide-renderer, tp-yt-app-drawer, .ytp-chrome-top-buttons {
          display: none !important;
        }
        #player, #player-container-outer, #player-container-inner, #player-container,
        #movie_player, .html5-video-player {
          position: fixed !important;
          top: 0 !important;
          left: 0 !important;
          width: 100vw !important;
          height: 100vh !important;
          max-width: 100vw !important;
          max-height: 100vh !important;
          z-index: 99999 !important;
        }
        video.html5-main-video {
          width: 100vw !important;
          height: 100vh !important;
          left: 0 !important;
          top: 0 !important;
          object-fit: contain !important;
        }
    """

    private const val ANTI_OCCLUSION_CSS = """
        html, body {
          overflow-x: hidden !important;
          max-width: 100% !important;
          min-width: 0 !important;
          box-sizing: border-box !important;
        }
        /* Bilibili desktop reflow */
        .video-container-v1, #app, .bili-layout {
          min-width: 0 !important;
          width: 100% !important;
          max-width: 100% !important;
          display: flex !important;
          flex-direction: column !important;
          padding-left: 6px !important;
          padding-right: 6px !important;
          box-sizing: border-box !important;
        }
        .left-container, .right-container, .left-container-under-player {
          width: 100% !important;
          max-width: 100% !important;
          min-width: 0 !important;
          margin-left: 0 !important;
          margin-right: 0 !important;
        }
        #bilibili-player, .player-wrap {
          width: 100% !important;
          max-width: 100% !important;
          min-width: 0 !important;
        }
        /* YouTube desktop reflow */
        ytd-watch-flexy[flexy] #columns.ytd-watch-flexy {
          display: flex !important;
          flex-direction: column !important;
          min-width: 0 !important;
          max-width: 100% !important;
          width: 100% !important;
        }
        ytd-watch-flexy #primary.ytd-watch-flexy,
        ytd-watch-flexy #secondary.ytd-watch-flexy {
          width: 100% !important;
          max-width: 100% !important;
          min-width: 0 !important;
          margin-left: 0 !important;
          padding-right: 0 !important;
        }
        ytd-watch-flexy #player-container-outer {
          max-width: 100% !important;
          min-width: 0 !important;
        }
    """
}
