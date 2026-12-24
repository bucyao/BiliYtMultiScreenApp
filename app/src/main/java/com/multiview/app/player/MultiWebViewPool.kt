package com.multiview.app.player

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.multiview.app.data.BiliApiRepository
import com.multiview.app.data.Platform

data class WebViewSlotConfig(
    val slotId: String,
    val platform: Platform,
    val isGridPurePlayer: Boolean,
    val isBilibiliVideo: Boolean,
    val lockedMuted: Boolean,
    val antiOcclusion: Boolean = false,
    val ecoMode: Boolean = false
)

/**
 * Manages independent hardware-accelerated WebView instances per slot.
 * - Never requests exclusive AUDIOFOCUS_GAIN, enabling simultaneous multi-stream audio mixing.
 * - Supports re-parenting the exact same WebView into fullscreen zoom without recreation or reload.
 * - Enforces strict ordered teardown to release tablet hardware video decoders cleanly.
 */
class MultiWebViewPool(
    private val context: Context,
    private val callbacks: PlayerBridgeCallbacks
) {
    private val pool = LinkedHashMap<String, WebView>()
    private val loadedUrls = HashMap<String, String>()
    private val loadedReloadTokens = HashMap<String, Long>()
    private val configs = HashMap<String, WebViewSlotConfig>()

    init {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun getOrCreate(
        config: WebViewSlotConfig,
        url: String,
        reloadToken: Long = 0L,
        onUrlChanged: ((String) -> Unit)? = null
    ): WebView {
        configs[config.slotId] = config
        val existing = pool[config.slotId]
        if (existing != null) {
            val prevUrl = loadedUrls[config.slotId]
            val prevToken = loadedReloadTokens[config.slotId] ?: -1L
            if (url.isNotBlank() && (prevUrl != url || prevToken != reloadToken)) {
                loadedUrls[config.slotId] = url
                loadedReloadTokens[config.slotId] = reloadToken
                existing.loadUrl(url)
            }
            return existing
        }

        val webView = WebView(context).apply {
            setBackgroundColor(Color.BLACK)
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(true)
                builtInZoomControls = false
                displayZoomControls = false
                userAgentString = BiliApiRepository.DESKTOP_UA
                cacheMode = WebSettings.LOAD_DEFAULT
            }

            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(this, true)

            addJavascriptInterface(
                AndroidPlayerBridge(config.slotId, callbacks),
                PlayerJsBridge.BRIDGE_NAME
            )

            webChromeClient = object : WebChromeClient() {}

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val target = request?.url?.toString().orEmpty()
                    // Block external app scheme hijacks (bilibili://, vnd.youtube://, intent://)
                    return !(target.startsWith("http://") || target.startsWith("https://") || target == "about:blank")
                }

                override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                    super.onPageFinished(view, finishedUrl)
                    val curCfg = configs[config.slotId] ?: config
                    val safeUrl = finishedUrl.orEmpty()
                    if (safeUrl.isNotBlank() && safeUrl != "about:blank") {
                        onUrlChanged?.invoke(safeUrl)
                        val isYt = safeUrl.contains("youtube.com", ignoreCase = true) ||
                            curCfg.platform == Platform.YOUTUBE
                        val isBiliVid = safeUrl.contains("bilibili.com/video", ignoreCase = true) ||
                            curCfg.isBilibiliVideo
                        val script = PlayerJsBridge.buildUnifiedControlScript(
                            lockedMuted = curCfg.lockedMuted,
                            isGridPurePlayer = curCfg.isGridPurePlayer,
                            isYouTube = isYt,
                            isBilibiliVideo = isBiliVid,
                            ecoMode = curCfg.ecoMode
                        )
                        view?.evaluateJavascript(script, null)
                        if (curCfg.antiOcclusion) {
                            view?.evaluateJavascript(
                                PlayerJsBridge.buildAntiOcclusionScript(true),
                                null
                            )
                        }
                    }
                    CookieManager.getInstance().flush()
                }
            }
        }

        pool[config.slotId] = webView
        if (url.isNotBlank()) {
            loadedUrls[config.slotId] = url
            loadedReloadTokens[config.slotId] = reloadToken
            webView.loadUrl(url)
        }
        return webView
    }

    fun get(slotId: String): WebView? = pool[slotId]

    fun updateMuted(slotId: String, muted: Boolean) {
        configs[slotId]?.let { cfg ->
            configs[slotId] = cfg.copy(lockedMuted = muted)
        }
        PlayerJsBridge.evaluateSetMuted(pool[slotId], muted)
    }

    fun updateAntiOcclusion(slotId: String, enabled: Boolean) {
        configs[slotId]?.let { cfg ->
            configs[slotId] = cfg.copy(antiOcclusion = enabled)
        }
        pool[slotId]?.evaluateJavascript(PlayerJsBridge.buildAntiOcclusionScript(enabled), null)
    }

    fun navigate(slotId: String, url: String) {
        val wv = pool[slotId] ?: return
        loadedUrls[slotId] = url
        wv.loadUrl(url)
    }

    /**
     * Re-parents a WebView safely into a target container (used for in-place fullscreen zoom
     * without destroying or refreshing the stream).
     */
    fun attachToContainer(webView: WebView, container: ViewGroup) {
        val currentParent = webView.parent as? ViewGroup
        if (currentParent === container) return
        currentParent?.removeView(webView)
        container.removeAllViews()
        container.addView(
            webView,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    /**
     * Strict ordered teardown to free hardware video decoders & memory:
     * saveProgress -> stopLoading -> loadUrl("about:blank") -> clearHistory -> detach -> removeAllViews -> destroy.
     */
    fun destroySlot(slotId: String, onBeforeDestroySave: (() -> Unit)? = null) {
        onBeforeDestroySave?.invoke()
        val wv = pool.remove(slotId) ?: return
        loadedUrls.remove(slotId)
        loadedReloadTokens.remove(slotId)
        configs.remove(slotId)
        try {
            wv.stopLoading()
            wv.loadUrl("about:blank")
            wv.clearHistory()
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.removeAllViews()
            wv.destroy()
        } catch (_: Throwable) {
        }
    }

    fun destroyAll(onBeforeDestroyAll: (() -> Unit)? = null) {
        onBeforeDestroyAll?.invoke()
        val ids = pool.keys.toList()
        for (id in ids) {
            destroySlot(id, null)
        }
    }
}
