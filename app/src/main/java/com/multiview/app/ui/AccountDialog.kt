@file:OptIn(ExperimentalMaterial3Api::class)

package com.multiview.app.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.multiview.app.data.BiliApiRepository
import com.multiview.app.data.Platform

/**
 * Dual-platform Account Login Dialog (Bilibili + Google/YouTube).
 * Uses standard desktop Chrome UA so Google/YouTube does not block embedded login,
 * and flushes CookieManager immediately so all playback WebViews & OkHttp share the login session.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AccountDialog(
    biliLoggedIn: Boolean,
    ytLoggedIn: Boolean,
    onLoginStateUpdated: () -> Unit,
    onDismiss: () -> Unit
) {
    var activePlatform by remember { mutableStateOf(Platform.BILIBILI) }
    val targetUrl = remember(activePlatform) {
        when (activePlatform) {
            Platform.BILIBILI -> "https://passport.bilibili.com/login"
            Platform.YOUTUBE -> "https://accounts.google.com/ServiceLogin?service=youtube"
        }
    }

    var loginWebView by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            CookieManager.getInstance().flush()
            onLoginStateUpdated()
            loginWebView?.apply {
                stopLoading()
                loadUrl("about:blank")
                removeAllViews()
                destroy()
            }
            loginWebView = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .fillMaxHeight(0.88f),
            color = Color(0xFF141821)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF1C2230))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "账号管理与 Cookie 同步",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                        Button(
                            onClick = { activePlatform = Platform.BILIBILI },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (activePlatform == Platform.BILIBILI) Color(0xFFFB7299) else Color(0xFF2B3242)
                            )
                        ) {
                            Text(if (biliLoggedIn) "B站 (已登录)" else "B站登录", fontSize = 12.sp)
                        }
                        Button(
                            onClick = { activePlatform = Platform.YOUTUBE },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (activePlatform == Platform.YOUTUBE) Color(0xFFE53935) else Color(0xFF2B3242)
                            )
                        ) {
                            Text(if (ytLoggedIn) "YouTube (已登录)" else "Google/YT 登录", fontSize = 12.sp)
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                CookieManager.getInstance().flush()
                                onLoginStateUpdated()
                            }
                        ) {
                            Text("刷新同步状态", fontSize = 12.sp)
                        }
                        Button(
                            onClick = {
                                CookieManager.getInstance().flush()
                                onLoginStateUpdated()
                                onDismiss()
                            }
                        ) {
                            Text("完成", fontSize = 12.sp)
                        }
                    }
                }

                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                databaseEnabled = true
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                userAgentString = BiliApiRepository.DESKTOP_UA
                            }
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val url = request?.url?.toString().orEmpty()
                                    return !(url.startsWith("http://") || url.startsWith("https://"))
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    CookieManager.getInstance().flush()
                                    onLoginStateUpdated()
                                }
                            }
                            loadUrl(targetUrl)
                            loginWebView = this
                        }
                    },
                    update = { webView ->
                        if (webView.url != targetUrl &&
                            ((activePlatform == Platform.BILIBILI && webView.url?.contains("google.com") == true) ||
                                (activePlatform == Platform.YOUTUBE && webView.url?.contains("bilibili.com") == true))
                        ) {
                            webView.loadUrl(targetUrl)
                        }
                    }
                )
            }
        }
    }
}
