package com.example

import android.accounts.AccountManager
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import com.example.data.service.GoogleAuthManager
import com.example.monetization.AdFormat
import com.example.monetization.AdManager
import com.example.monetization.AdNetwork
import com.example.monetization.MonetizationConstants
import com.unity3d.services.banners.BannerErrorInfo
import com.unity3d.services.banners.BannerView
import com.unity3d.services.banners.UnityBannerSize
import java.io.File
import java.io.FileOutputStream
import org.json.JSONObject

enum class ScreenTab {
    HOME,
    AI_TOOLS,
    VIP_PAYWALL,
    AFFILIATE,
    CROSS_POSTER,
    LEADERBOARD,
    SUPPORT,
    ADMIN_PANEL,
    AUTH,
    DAILY_REWARD,
    REELS_HUB
}

fun logLegalAgreementToAdminPanel(name: String, contact: String, timestamp: String) {
    val legalProofRecord = "ADMIN_LEGAL_LOG: User=$name, Contact/Email=$contact, Time=$timestamp, Status=AGREED_AND_VERIFIED"
    println(legalProofRecord)
}

class MainActivity : ComponentActivity() {

    companion object {
        private const val LIVE_APP_URL = "https://jattalboy91-png.github.io/Viralboost-AI-0.2/"
        private const val LIVE_APP_HOST = "jattalboy91-png.github.io"
    }

    private var webViewRef: WebView? = null
    private var pendingFilePathCallback: ValueCallback<Array<Uri>>? = null
    private var unityBannerViewRef: BannerView? = null
    private var hasShownAppEntryInterstitial = false
    private var isUnityBannerLoading = false
    private var lastBannerLoadFailedAtMs = 0L

    private var shouldShowUnityBanner by mutableStateOf(false)
    private var isUnityBannerLoaded by mutableStateOf(false)
    private var activeUnityBannerPlacement by mutableStateOf(MonetizationConstants.UNITY_BANNER_PLACEMENT_ID)

    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        val callback = pendingFilePathCallback
        pendingFilePathCallback = null
        if (uri != null) {
            callback?.onReceiveValue(arrayOf(uri))
        } else {
            callback?.onReceiveValue(null)
        }
    }

    private val googleAccountPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val selectedEmail = if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)?.trim().orEmpty()
        } else {
            ""
        }
        if (selectedEmail.isNotEmpty()) {
            val derivedName = GoogleAuthManager.deriveDisplayNameFromEmail(selectedEmail)
            dispatchJs(
                "if (typeof window.onGoogleAccountSelected === 'function') { " +
                    "window.onGoogleAccountSelected(${JSONObject.quote(selectedEmail)}, ${JSONObject.quote(derivedName)}); " +
                    "}"
            )
        } else {
            // Cancelled without picking: reset button silently without any error message
            dispatchJs(
                "if (typeof window.onGoogleAccountSelected === 'function') { " +
                    "window.onGoogleAccountSelected('', ''); " +
                    "}"
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure App Check prior to WebView or Firebase operations
        com.example.util.configureAppCheck(this, intent)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )

        ensureWebViewCacheDirs()
        com.example.util.DailyStreakReminderScheduler.ensureDefaultReminderScheduled(applicationContext)

        // Load persisted Unity Ads config (defaults: Game ID 800427608, testMode = false, BP_* placements)
        AdManager.loadSavedConfig(applicationContext)
        activeUnityBannerPlacement = AdManager.activeUnityBannerPlacementId
        AdManager.initialize(
            context = applicationContext,
            unityGameId = AdManager.activeUnityGameId,
            testMode = AdManager.activeUnityTestMode
        )

        setContent {
            ViralBoostWebShell(
                showBannerSlot = shouldShowUnityBanner,
                isBannerLoaded = isUnityBannerLoaded,
                bannerPlacementId = activeUnityBannerPlacement,
                onBackPressed = { handleWebBackNavigation() },
                onSdkReadyForBanner = {
                    if (shouldShowUnityBanner && !isUnityBannerLoaded) {
                        triggerUnityBannerFromJs(activeUnityBannerPlacement)
                    }
                },
                createWebView = { createConfiguredWebView() },
                createUnityBannerView = { placement -> createNativeUnityBannerView(placement) }
            )
        }
    }

    private fun ensureWebViewCacheDirs() {
        try {
            val codeCacheDir = File(cacheDir, "WebView/Default/HTTP Cache/Code Cache")
            File(codeCacheDir, "js").mkdirs()
            File(codeCacheDir, "wasm").mkdirs()
        } catch (_: Throwable) {
        }
    }

    private fun dispatchJs(script: String) {
        runOnUiThread {
            webViewRef?.evaluateJavascript(script, null)
        }
    }

    private fun handleWebBackNavigation() {
        val wv = webViewRef
        if (wv == null) {
            finish()
            return
        }
        wv.evaluateJavascript(
            "(function(){ if (typeof window.handleAndroidBackPress === 'function') { return window.handleAndroidBackPress(); } return 'exit'; })()"
        ) { rawResult ->
            val cleaned = rawResult?.trim('"')
            if (cleaned != "handled") {
                if (wv.canGoBack()) {
                    wv.goBack()
                } else {
                    finish()
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createConfiguredWebView(): WebView {
        webViewRef?.let { return it }
        val wv = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(AndroidColor.parseColor("#070712"))
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                setSupportMultipleWindows(false)
                useWideViewPort = true
                loadWithOverviewMode = true
                cacheMode = WebSettings.LOAD_DEFAULT
            }

            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            addJavascriptInterface(AndroidUnityAdsBridge(), "AndroidUnityAds")
            addJavascriptInterface(AndroidAdsBridge(), "AndroidAds")
            addJavascriptInterface(AndroidGoogleAuthBridge(), "AndroidGoogleAuth")
            addJavascriptInterface(AndroidMediaBridge(), "AndroidMediaBridge")

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val uri = request?.url ?: return null
                    if (uri.host.equals(LIVE_APP_HOST, ignoreCase = true)) {
                        val path = uri.path.orEmpty()
                        if (path == "/Viralboost-AI-0.2/" ||
                            path == "/Viralboost-AI-0.2" ||
                            path == "/Viralboost-AI-0.2/index.html" ||
                            path == "/" ||
                            path == "/index.html"
                        ) {
                            return try {
                                val stream = assets.open("index.html")
                                WebResourceResponse("text/html", "UTF-8", stream)
                            } catch (_: Throwable) {
                                null
                            }
                        }
                        if (path.endsWith("/viralboost-icon.jpg")) {
                            return try {
                                val stream = assets.open("public/viralboost-icon.jpg")
                                WebResourceResponse("image/jpeg", null, stream)
                            } catch (_: Throwable) {
                                null
                            }
                        }
                    }
                    return null
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase().orEmpty()
                    val host = uri.host?.lowercase().orEmpty()
                    val path = uri.path.orEmpty()

                    // Keep the primary app page inside WebView
                    if ((scheme == "https" || scheme == "http") &&
                        host == LIVE_APP_HOST &&
                        path.startsWith("/Viralboost-AI-0.2")
                    ) {
                        return false
                    }

                    // Keep Firebase Auth popup/redirect helpers inside WebView if navigated
                    if ((scheme == "https") &&
                        (host.endsWith("firebaseapp.com") || host == "accounts.google.com")
                    ) {
                        return false
                    }

                    // Open UPI, affiliate shopping links, WhatsApp, Telegram, social channels, or APK download externally
                    return try {
                        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(intent)
                        true
                    } catch (_: Throwable) {
                        true
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    maybeTriggerAppEntryInterstitial(view)
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    pendingFilePathCallback?.onReceiveValue(null)
                    pendingFilePathCallback = filePathCallback

                    val accepts = fileChooserParams?.acceptTypes.orEmpty().joinToString(",").lowercase()
                    val mimeType = when {
                        accepts.contains("video") && !accepts.contains("image") -> "video/*"
                        accepts.contains("image") && !accepts.contains("video") -> "image/*"
                        else -> "*/*"
                    }
                    return try {
                        filePickerLauncher.launch(mimeType)
                        true
                    } catch (_: Throwable) {
                        pendingFilePathCallback?.onReceiveValue(null)
                        pendingFilePathCallback = null
                        false
                    }
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                    request?.let { req ->
                        runOnUiThread {
                            try {
                                req.grant(req.resources)
                            } catch (_: Throwable) {
                                req.deny()
                            }
                        }
                    }
                }
            }

            loadUrl(LIVE_APP_URL)
        }
        webViewRef = wv
        return wv
    }

    private fun maybeTriggerAppEntryInterstitial(view: WebView?) {
        if (hasShownAppEntryInterstitial || view == null || !AdManager.isUnityAdsActive) return
        if (!AdManager.isUnityInterstitialReady()) return
        view.evaluateJavascript(
            "(function(){ try { var raw = localStorage.getItem('viralboost_web_state_v2'); if (!raw) return 'guest'; var parsed = JSON.parse(raw); var p = parsed && parsed.profile ? parsed.profile : {}; if (!p.isLoggedIn || !p.hasAgreedToTerms) return 'onboarding'; return p.isVip ? 'vip' : 'free'; } catch(e) { return 'free'; } })()"
        ) { stateRaw ->
            val userState = stateRaw?.trim('"').orEmpty()
            if (userState == "free" && !hasShownAppEntryInterstitial && AdManager.isUnityAdsActive && AdManager.isUnityInterstitialReady()) {
                hasShownAppEntryInterstitial = true
                AdManager.showUnityPrimaryInterstitial(
                    activity = this@MainActivity,
                    placementId = AdManager.activeUnityInterstitialPlacementId
                ) { _, _ -> }
            }
        }
    }

    private fun createNativeUnityBannerView(placementId: String): BannerView {
        val cleanPlacement = AdManager.normalizeStandalonePlacement(placementId, AdFormat.BANNER)
        unityBannerViewRef?.let { existing ->
            if (existing.placementId == cleanPlacement) {
                return existing
            }
            try {
                existing.destroy()
            } catch (_: Throwable) {}
            unityBannerViewRef = null
            isUnityBannerLoading = false
        }
        val banner = BannerView(
            this,
            cleanPlacement,
            UnityBannerSize(320, 50)
        ).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            listener = object : BannerView.IListener {
                override fun onBannerLoaded(bannerAdView: BannerView?) {
                    isUnityBannerLoading = false
                    isUnityBannerLoaded = true
                    lastBannerLoadFailedAtMs = 0L
                    bannerAdView?.visibility = if (shouldShowUnityBanner && AdManager.isUnityAdsActive) View.VISIBLE else View.GONE
                    AdManager.reportNetworkSuccess(AdNetwork.UNITY_ADS, AdFormat.BANNER)
                }

                override fun onBannerShown(bannerAdView: BannerView?) {
                    AdManager.reportNetworkSuccess(AdNetwork.UNITY_ADS, AdFormat.BANNER)
                }

                override fun onBannerClick(bannerAdView: BannerView?) {}

                override fun onBannerFailedToLoad(
                    bannerAdView: BannerView?,
                    errorInfo: BannerErrorInfo?
                ) {
                    isUnityBannerLoading = false
                    isUnityBannerLoaded = false
                    lastBannerLoadFailedAtMs = System.currentTimeMillis()
                    bannerAdView?.visibility = View.GONE
                    AdManager.reportNetworkFailure(
                        AdNetwork.UNITY_ADS,
                        AdFormat.BANNER,
                        errorInfo?.errorMessage ?: "Unity banner failed"
                    )
                }

                override fun onBannerLeftApplication(bannerAdView: BannerView?) {}
            }
            if (AdManager.isUnityAdsActive && com.unity3d.ads.UnityAds.isInitialized) {
                try {
                    isUnityBannerLoading = true
                    load()
                } catch (_: Throwable) {
                    isUnityBannerLoading = false
                    visibility = View.GONE
                    isUnityBannerLoaded = false
                }
            }
        }
        unityBannerViewRef = banner
        return banner
    }

    override fun onResume() {
        super.onResume()
        webViewRef?.onResume()
    }

    override fun onPause() {
        webViewRef?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        unityBannerViewRef?.destroy()
        unityBannerViewRef = null
        webViewRef?.destroy()
        webViewRef = null
        super.onDestroy()
    }

    private fun syncUnityConfigFromJs(
        gameId: String?,
        bannerId: String?,
        interstitialId: String?,
        rewardedId: String?,
        testMode: Boolean,
        enabled: Boolean
    ) {
        runOnUiThread {
            val previousBanner = activeUnityBannerPlacement
            AdManager.updateConfig(
                context = applicationContext,
                gameId = gameId,
                bannerId = bannerId,
                interstitialId = interstitialId,
                rewardedId = rewardedId,
                testMode = testMode,
                enabled = enabled
            )
            val updatedBanner = AdManager.activeUnityBannerPlacementId
            if (!enabled) {
                shouldShowUnityBanner = false
                unityBannerViewRef?.visibility = View.GONE
            } else if (updatedBanner != previousBanner) {
                try {
                    unityBannerViewRef?.destroy()
                } catch (_: Throwable) {}
                unityBannerViewRef = null
                isUnityBannerLoaded = false
                activeUnityBannerPlacement = updatedBanner
            }
        }
    }

    private fun triggerUnityBannerFromJs(placementId: String?) {
        val cleanPlacement = AdManager.normalizeStandalonePlacement(
            placementId ?: AdManager.activeUnityBannerPlacementId,
            AdFormat.BANNER
        )
        runOnUiThread {
            if (!AdManager.isUnityAdsActive) {
                shouldShowUnityBanner = false
                unityBannerViewRef?.visibility = View.GONE
                return@runOnUiThread
            }
            if (activeUnityBannerPlacement != cleanPlacement) {
                try {
                    unityBannerViewRef?.destroy()
                } catch (_: Throwable) {}
                unityBannerViewRef = null
                isUnityBannerLoaded = false
                isUnityBannerLoading = false
                lastBannerLoadFailedAtMs = 0L
            }
            activeUnityBannerPlacement = cleanPlacement
            shouldShowUnityBanner = true
            val existing = unityBannerViewRef
            if (existing != null) {
                existing.visibility = if (isUnityBannerLoaded) View.VISIBLE else View.GONE
                val now = System.currentTimeMillis()
                val cooledDown = lastBannerLoadFailedAtMs == 0L || (now - lastBannerLoadFailedAtMs >= 10_000L)
                if (!isUnityBannerLoaded && !isUnityBannerLoading && cooledDown && com.unity3d.ads.UnityAds.isInitialized) {
                    try {
                        isUnityBannerLoading = true
                        existing.load()
                    } catch (_: Throwable) {
                        isUnityBannerLoading = false
                    }
                }
            }
        }
    }

    private fun triggerUnityInterstitialFromJs(placementId: String?) {
        val cleanPlacement = AdManager.normalizeStandalonePlacement(
            placementId ?: AdManager.activeUnityInterstitialPlacementId,
            AdFormat.INTERSTITIAL
        )
        AdManager.showUnityPrimaryInterstitial(
            activity = this@MainActivity,
            placementId = cleanPlacement
        ) { shown, _ ->
            if (shown) {
                dispatchJs(
                    "if (typeof window.onUnityAdsShowComplete === 'function') { " +
                        "window.onUnityAdsShowComplete(${JSONObject.quote(cleanPlacement)}, 'COMPLETED'); " +
                        "}"
                )
            } else {
                // Silently finish navigation/action while background UnityAds.load() runs without debug error toasts
                dispatchJs(
                    "if (typeof window.onUnityAdClosed === 'function') { " +
                        "window.onUnityAdClosed(); " +
                        "} else if (typeof window.onUnityAdsShowComplete === 'function') { " +
                        "window.onUnityAdsShowComplete(${JSONObject.quote(cleanPlacement)}, 'CLOSED'); " +
                        "}"
                )
            }
        }
    }

    private fun triggerUnityRewardedFromJs(placementId: String?) {
        val cleanPlacement = AdManager.normalizeStandalonePlacement(
            placementId ?: AdManager.activeUnityRewardedPlacementId,
            AdFormat.REWARDED
        )
        AdManager.showUnityPrimaryRewarded(
            activity = this@MainActivity,
            placementId = cleanPlacement
        ) { completed, skipped, err ->
            when {
                completed -> {
                    dispatchJs(
                        "if (typeof window.onUnityAdsShowComplete === 'function') { " +
                            "window.onUnityAdsShowComplete(${JSONObject.quote(cleanPlacement)}, 'COMPLETED'); " +
                            "}"
                    )
                }
                skipped -> {
                    dispatchJs(
                        "if (typeof window.onUnityAdsShowComplete === 'function') { " +
                            "window.onUnityAdsShowComplete(${JSONObject.quote(cleanPlacement)}, 'SKIPPED'); " +
                            "}"
                    )
                }
                else -> {
                    val safeErr = err.orEmpty()
                    dispatchJs(
                        "if (typeof window.onUnityAdsShowFailure === 'function') { " +
                            "window.onUnityAdsShowFailure(${JSONObject.quote(cleanPlacement)}, ${JSONObject.quote(safeErr)}); " +
                            "}"
                    )
                }
            }
        }
    }

    inner class AndroidAdsBridge {
        @JavascriptInterface
        fun updateConfig(
            gameId: String?,
            bannerId: String?,
            interstitialId: String?,
            rewardedId: String?,
            testMode: Boolean,
            enabled: Boolean
        ) {
            syncUnityConfigFromJs(gameId, bannerId, interstitialId, rewardedId, testMode, enabled)
        }

        @JavascriptInterface
        fun initialize(gameId: String?, testMode: Boolean) {
            val cleanGameId = gameId?.trim().orEmpty().ifBlank { AdManager.activeUnityGameId }
            runOnUiThread {
                AdManager.initialize(applicationContext, cleanGameId, testMode)
            }
        }

        @JavascriptInterface
        fun showBanner(placementId: String?, gameId: String?) {
            triggerUnityBannerFromJs(placementId)
        }

        @JavascriptInterface
        fun hideBanner() {
            runOnUiThread {
                shouldShowUnityBanner = false
                unityBannerViewRef?.visibility = View.GONE
            }
        }

        @JavascriptInterface
        fun showInterstitial(placementId: String?, gameId: String?) {
            triggerUnityInterstitialFromJs(placementId)
        }

        @JavascriptInterface
        fun showRewarded(placementId: String?, gameId: String?) {
            triggerUnityRewardedFromJs(placementId)
        }

        @JavascriptInterface
        fun getGameId(): String = AdManager.activeUnityGameId

        @JavascriptInterface
        fun getBannerPlacementId(): String = AdManager.activeUnityBannerPlacementId

        @JavascriptInterface
        fun getInterstitialPlacementId(): String = AdManager.activeUnityInterstitialPlacementId

        @JavascriptInterface
        fun getRewardedPlacementId(): String = AdManager.activeUnityRewardedPlacementId

        @JavascriptInterface
        fun isTestMode(): Boolean = AdManager.activeUnityTestMode

        @JavascriptInterface
        fun isEnabled(): Boolean = AdManager.isUnityAdsActive
    }

    inner class AndroidUnityAdsBridge {
        @JavascriptInterface
        fun updateConfig(
            gameId: String?,
            bannerId: String?,
            interstitialId: String?,
            rewardedId: String?,
            testMode: Boolean,
            enabled: Boolean
        ) {
            syncUnityConfigFromJs(gameId, bannerId, interstitialId, rewardedId, testMode, enabled)
        }

        @JavascriptInterface
        fun initialize(gameId: String?, testMode: Boolean) {
            val cleanGameId = gameId?.trim().orEmpty().ifBlank { AdManager.activeUnityGameId }
            runOnUiThread {
                AdManager.initialize(applicationContext, cleanGameId, testMode)
            }
        }

        @JavascriptInterface
        fun showBanner(placementId: String?, gameId: String?) {
            triggerUnityBannerFromJs(placementId)
        }

        @JavascriptInterface
        fun hideBanner() {
            runOnUiThread {
                shouldShowUnityBanner = false
                unityBannerViewRef?.visibility = View.GONE
            }
        }

        @JavascriptInterface
        fun showInterstitial(placementId: String?, gameId: String?) {
            triggerUnityInterstitialFromJs(placementId)
        }

        @JavascriptInterface
        fun showRewarded(placementId: String?, gameId: String?) {
            triggerUnityRewardedFromJs(placementId)
        }
    }

    inner class AndroidGoogleAuthBridge {
        @JavascriptInterface
        fun pickGoogleAccount() {
            runOnUiThread {
                try {
                    googleAccountPickerLauncher.launch(GoogleAuthManager.createChooseGoogleAccountIntent())
                } catch (_: Throwable) {
                    dispatchJs(
                        "if (typeof window.onGoogleAccountSelected === 'function') { " +
                            "window.onGoogleAccountSelected('', ''); " +
                            "}"
                    )
                }
            }
        }

        @JavascriptInterface
        fun chooseGoogleAccount() {
            pickGoogleAccount()
        }
    }

    inner class AndroidMediaBridge {
        @JavascriptInterface
        fun shareText(title: String?, text: String?) {
            val safeTitle = title?.trim().orEmpty().ifBlank { "ViralBoost AI" }
            val safeText = text?.trim().orEmpty()
            runOnUiThread {
                try {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, safeTitle)
                        putExtra(Intent.EXTRA_TEXT, safeText)
                    }
                    startActivity(Intent.createChooser(shareIntent, "Share via"))
                } catch (_: Throwable) {
                    Toast.makeText(this@MainActivity, "Copied for sharing!", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun saveVideoBase64(dataUrl: String?, fileName: String?, mimeType: String?) {
            val raw = dataUrl.orEmpty()
            val safeName = fileName?.replace(Regex("[^a-zA-Z0-9._-]"), "_")?.ifBlank { "viralboost-reel.webm" } ?: "viralboost-reel.webm"
            val safeMime = mimeType?.ifBlank { "video/webm" } ?: "video/webm"
            try {
                val base64Body = raw.substringAfter("base64,", raw)
                val bytes = Base64.decode(base64Body, Base64.DEFAULT)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                        put(MediaStore.Downloads.MIME_TYPE, safeMime)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    }
                    val resolver = contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        resolver.openOutputStream(uri)?.use { out ->
                            out.write(bytes)
                            out.flush()
                        }
                    }
                } else {
                    val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: cacheDir
                    if (!dir.exists()) dir.mkdirs()
                    FileOutputStream(File(dir, safeName)).use { out ->
                        out.write(bytes)
                        out.flush()
                    }
                }
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "✅ Video saved to Downloads ($safeName)", Toast.LENGTH_LONG).show()
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "Could not save video: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun shareVideoBase64(
            dataUrl: String?,
            fileName: String?,
            mimeType: String?,
            title: String?,
            caption: String?
        ) {
            val raw = dataUrl.orEmpty()
            val safeName = fileName?.replace(Regex("[^a-zA-Z0-9._-]"), "_")?.ifBlank { "viralboost-reel.webm" } ?: "viralboost-reel.webm"
            val safeMime = mimeType?.ifBlank { "video/webm" } ?: "video/webm"
            try {
                val base64Body = raw.substringAfter("base64,", raw)
                val bytes = Base64.decode(base64Body, Base64.DEFAULT)
                val shareDir = File(cacheDir, "shared_videos").apply { if (!exists()) mkdirs() }
                val outFile = File(shareDir, safeName)
                FileOutputStream(outFile).use { out ->
                    out.write(bytes)
                    out.flush()
                }
                val contentUri = FileProvider.getUriForFile(
                    this@MainActivity,
                    "${packageName}.fileprovider",
                    outFile
                )
                runOnUiThread {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = safeMime
                        putExtra(Intent.EXTRA_STREAM, contentUri)
                        putExtra(Intent.EXTRA_SUBJECT, title?.ifBlank { "ViralBoost AI Reel" } ?: "ViralBoost AI Reel")
                        putExtra(Intent.EXTRA_TEXT, caption.orEmpty())
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(shareIntent, "Share AI Reel"))
                }
            } catch (_: Throwable) {
                shareText(title, caption)
            }
        }
    }
}

@Composable
private fun ViralBoostWebShell(
    showBannerSlot: Boolean,
    isBannerLoaded: Boolean,
    bannerPlacementId: String,
    onBackPressed: () -> Unit,
    onSdkReadyForBanner: () -> Unit,
    createWebView: () -> WebView,
    createUnityBannerView: (String) -> BannerView
) {
    val mediationState by AdManager.mediationState.collectAsState()

    LaunchedEffect(mediationState.isUnityAdsInitialized, showBannerSlot, bannerPlacementId) {
        if (mediationState.isUnityAdsInitialized && showBannerSlot) {
            onSdkReadyForBanner()
        }
    }

    BackHandler {
        onBackPressed()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF070712))
            .windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { createWebView() }
        )

        // Mount Unity Banner (BP_Banner_Android) directly above the bottom navigation bar for Free-Tier users
        if (showBannerSlot) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 66.dp)
                    .fillMaxWidth()
                    .height(if (isBannerLoaded) 50.dp else 0.dp)
                    .background(if (isBannerLoaded) Color(0xFF070712) else Color.Transparent),
                contentAlignment = Alignment.Center
            ) {
                androidx.compose.runtime.key(bannerPlacementId) {
                    AndroidView(
                        modifier = Modifier.fillMaxWidth(),
                        factory = { createUnityBannerView(bannerPlacementId) },
                        update = { banner ->
                            banner.visibility = if (isBannerLoaded && showBannerSlot) View.VISIBLE else View.GONE
                        }
                    )
                }
            }
        }
    }
}
