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
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.view.Gravity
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
import android.widget.FrameLayout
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
import com.unity3d.services.banners.BannerErrorCode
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
    private var unityBannerContainerRef: FrameLayout? = null
    private var unityBannerViewRef: BannerView? = null
    private var unityBannerEffectivePlacement: String = ""
    private var hasShownAppEntryInterstitial = false
    private var isUnityBannerLoading = false
    private var bannerRetryAttempt = 0
    private val bannerRetryHandler = Handler(Looper.getMainLooper())
    private var bannerRetryRunnable: Runnable? = null

    private var shouldShowUnityBanner by mutableStateOf(true)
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

        // Load persisted Unity Ads config (Game ID: 800427608, testMode = false, BP_* placements)
        AdManager.loadSavedConfig(applicationContext)
        activeUnityBannerPlacement = AdManager.activeUnityBannerPlacementId
        AdManager.setOnUnityInitializedListener {
            runOnUiThread {
                if (shouldShowUnityBanner && AdManager.isUnityAdsActive) {
                    ensureAndLoadUnityBanner(activeUnityBannerPlacement)
                }
            }
        }
        AdManager.applyUnityPrivacyMetadata(applicationContext)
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
                        ensureAndLoadUnityBanner(activeUnityBannerPlacement)
                    }
                },
                createWebView = { createConfiguredWebView() },
                createUnityBannerContainer = { ensureUnityBannerContainer() }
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

            val unifiedAdsBridge = UnifiedUnityAdsBridge()
            addJavascriptInterface(unifiedAdsBridge, "AndroidAds")
            addJavascriptInterface(unifiedAdsBridge, "UnityBridge")
            addJavascriptInterface(unifiedAdsBridge, "AndroidUnityAds")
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
        if (view == null) return
        view.evaluateJavascript(
            "(function(){ try { var raw = localStorage.getItem('viralboost_web_state_v2'); if (!raw) return 'guest'; var parsed = JSON.parse(raw); var p = parsed && parsed.profile ? parsed.profile : {}; if (!p.isLoggedIn || !p.hasAgreedToTerms) return 'onboarding'; return p.isVip ? 'vip' : 'free'; } catch(e) { return 'free'; } })()"
        ) { stateRaw ->
            val userState = stateRaw?.trim('"').orEmpty()
            if (userState == "vip") {
                shouldShowUnityBanner = false
                unityBannerContainerRef?.visibility = View.GONE
            } else {
                shouldShowUnityBanner = AdManager.isUnityAdsActive
            }
            if (userState == "free" && !hasShownAppEntryInterstitial && AdManager.isUnityAdsActive && AdManager.isUnityInterstitialReady()) {
                hasShownAppEntryInterstitial = true
                AdManager.showUnityPrimaryInterstitial(
                    activity = this@MainActivity,
                    placementId = AdManager.activeUnityInterstitialPlacementId
                ) { _, _ -> }
            }
        }
    }

    private fun ensureUnityBannerContainer(): FrameLayout {
        unityBannerContainerRef?.let { return it }
        val container = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            visibility = View.GONE
        }
        unityBannerContainerRef = container
        if (AdManager.isUnityAdsActive && com.unity3d.ads.UnityAds.isInitialized) {
            ensureAndLoadUnityBanner(activeUnityBannerPlacement)
        }
        return container
    }

    private fun ensureAndLoadUnityBanner(placementId: String) {
        runOnUiThread {
            if (!AdManager.isUnityAdsActive || AdManager.isPlacementUnavailable(AdFormat.BANNER) || isFinishing || isDestroyed) {
                isUnityBannerLoaded = false
                unityBannerContainerRef?.visibility = View.GONE
                return@runOnUiThread
            }
            val effectivePlacement = AdManager.resolveEffectivePlacement(AdFormat.BANNER, placementId)
            if (!AdManager.canInvokeStandaloneLoad(effectivePlacement)) {
                AdManager.markPlacementUnavailable(
                    AdFormat.BANNER,
                    "$effectivePlacement requires Header Bidding adMarkup/objectId or a Waterfall placement"
                )
                isUnityBannerLoaded = false
                isUnityBannerLoading = false
                unityBannerViewRef?.visibility = View.GONE
                unityBannerContainerRef?.visibility = View.GONE
                return@runOnUiThread
            }
            val container = unityBannerContainerRef ?: ensureUnityBannerContainer()
            val existing = unityBannerViewRef
            if (existing != null && unityBannerEffectivePlacement == effectivePlacement) {
                if (!isUnityBannerLoaded && !isUnityBannerLoading && com.unity3d.ads.UnityAds.isInitialized) {
                    try {
                        isUnityBannerLoading = true
                        existing.load()
                    } catch (_: Throwable) {
                        isUnityBannerLoading = false
                    }
                }
                return@runOnUiThread
            }

            if (existing != null) {
                try {
                    container.removeView(existing)
                    existing.destroy()
                } catch (_: Throwable) {}
                unityBannerViewRef = null
                isUnityBannerLoaded = false
                isUnityBannerLoading = false
            }

            unityBannerEffectivePlacement = effectivePlacement
            val banner = BannerView(
                this@MainActivity,
                effectivePlacement,
                UnityBannerSize(320, 50)
            ).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
                visibility = View.GONE
                listener = object : BannerView.IListener {
                    override fun onBannerLoaded(bannerAdView: BannerView?) {
                        isUnityBannerLoading = false
                        isUnityBannerLoaded = true
                        bannerRetryAttempt = 0
                        bannerRetryRunnable?.let { bannerRetryHandler.removeCallbacks(it) }
                        bannerRetryRunnable = null
                        val showNow = shouldShowUnityBanner && AdManager.isUnityAdsActive
                        bannerAdView?.visibility = if (showNow) View.VISIBLE else View.GONE
                        container.visibility = if (showNow) View.VISIBLE else View.GONE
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
                        bannerAdView?.visibility = View.GONE
                        container.visibility = View.GONE
                        val errMsg = errorInfo?.errorMessage.orEmpty()
                        AdManager.reportNetworkFailure(
                            AdNetwork.UNITY_ADS,
                            AdFormat.BANNER,
                            errMsg.ifBlank { "Unity banner failed" }
                        )

                        if (AdManager.isNonRetryablePlacementMessage(errMsg)) {
                            AdManager.markPlacementUnavailable(
                                AdFormat.BANNER,
                                "$effectivePlacement failed ($errMsg)"
                            )
                            bannerRetryRunnable?.let { bannerRetryHandler.removeCallbacks(it) }
                            bannerRetryRunnable = null
                            bannerRetryAttempt = 0
                            return
                        }

                        if (errorInfo?.errorCode == BannerErrorCode.NO_FILL || errMsg.contains("NO_FILL", ignoreCase = true)) {
                            AdManager.recordNoFillAndMaybeActivateSessionTestMode(applicationContext)
                        }

                        val delayMs = (3_000L shl bannerRetryAttempt.coerceAtMost(3)).coerceAtMost(24_000L)
                        bannerRetryAttempt += 1
                        bannerRetryRunnable?.let { bannerRetryHandler.removeCallbacks(it) }
                        val retryTask = Runnable {
                            bannerRetryRunnable = null
                            if (shouldShowUnityBanner &&
                                AdManager.isUnityAdsActive &&
                                !AdManager.isPlacementUnavailable(AdFormat.BANNER) &&
                                com.unity3d.ads.UnityAds.isInitialized
                            ) {
                                ensureAndLoadUnityBanner(activeUnityBannerPlacement)
                            }
                        }
                        bannerRetryRunnable = retryTask
                        bannerRetryHandler.postDelayed(retryTask, delayMs)
                    }

                    override fun onBannerLeftApplication(bannerAdView: BannerView?) {}
                }
            }
            unityBannerViewRef = banner
            container.removeAllViews()
            container.addView(banner)
            if (com.unity3d.ads.UnityAds.isInitialized) {
                try {
                    isUnityBannerLoading = true
                    banner.load()
                } catch (_: Throwable) {
                    isUnityBannerLoading = false
                    isUnityBannerLoaded = false
                }
            }
        }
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
        bannerRetryRunnable?.let { bannerRetryHandler.removeCallbacks(it) }
        bannerRetryRunnable = null
        AdManager.setOnUnityInitializedListener(null)
        try {
            unityBannerViewRef?.destroy()
        } catch (_: Throwable) {}
        unityBannerViewRef = null
        unityBannerContainerRef = null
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
                unityBannerContainerRef?.visibility = View.GONE
            } else if (updatedBanner != previousBanner) {
                try {
                    unityBannerContainerRef?.removeAllViews()
                    unityBannerViewRef?.destroy()
                } catch (_: Throwable) {}
                unityBannerViewRef = null
                unityBannerEffectivePlacement = ""
                isUnityBannerLoaded = false
                isUnityBannerLoading = false
                activeUnityBannerPlacement = updatedBanner
                if (shouldShowUnityBanner && com.unity3d.ads.UnityAds.isInitialized) {
                    ensureAndLoadUnityBanner(updatedBanner)
                }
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
                unityBannerContainerRef?.visibility = View.GONE
                return@runOnUiThread
            }
            activeUnityBannerPlacement = cleanPlacement
            shouldShowUnityBanner = true
            ensureAndLoadUnityBanner(cleanPlacement)
            if (isUnityBannerLoaded) {
                unityBannerViewRef?.visibility = View.VISIBLE
                unityBannerContainerRef?.visibility = View.VISIBLE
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
                        "(function(){ " +
                            "if (typeof window.onUnityRewardCompleted === 'function') { " +
                                "window.onUnityRewardCompleted(${JSONObject.quote(cleanPlacement)}); " +
                            "} else if (typeof window.onUnityAdsShowComplete === 'function') { " +
                                "window.onUnityAdsShowComplete(${JSONObject.quote(cleanPlacement)}, 'COMPLETED'); " +
                            "} " +
                        "})()"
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

    /**
     * Unified @JavascriptInterface exposed to WebView as `AndroidAds`, `UnityBridge`,
     * and `AndroidUnityAds`, routing every UnityAds call safely on the UI thread.
     */
    inner class UnifiedUnityAdsBridge {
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
        fun initialize() {
            runOnUiThread {
                AdManager.applyUnityPrivacyMetadata(applicationContext)
                AdManager.initialize(applicationContext, AdManager.activeUnityGameId, AdManager.activeUnityTestMode)
            }
        }

        @JavascriptInterface
        fun initialize(gameId: String?, testMode: Boolean) {
            val cleanGameId = gameId?.trim().orEmpty().ifBlank { AdManager.activeUnityGameId }
            runOnUiThread {
                AdManager.applyUnityPrivacyMetadata(applicationContext)
                AdManager.initialize(applicationContext, cleanGameId, testMode)
            }
        }

        @JavascriptInterface
        fun showBanner() {
            triggerUnityBannerFromJs(AdManager.activeUnityBannerPlacementId)
        }

        @JavascriptInterface
        fun showBanner(placementId: String?) {
            triggerUnityBannerFromJs(placementId)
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
                unityBannerContainerRef?.visibility = View.GONE
            }
        }

        @JavascriptInterface
        fun showInterstitial() {
            triggerUnityInterstitialFromJs(AdManager.activeUnityInterstitialPlacementId)
        }

        @JavascriptInterface
        fun showInterstitial(placementId: String?) {
            triggerUnityInterstitialFromJs(placementId)
        }

        @JavascriptInterface
        fun showInterstitial(placementId: String?, gameId: String?) {
            triggerUnityInterstitialFromJs(placementId)
        }

        @JavascriptInterface
        fun showRewardedAd() {
            triggerUnityRewardedFromJs(AdManager.activeUnityRewardedPlacementId)
        }

        @JavascriptInterface
        fun showRewardedAd(placementId: String?) {
            triggerUnityRewardedFromJs(placementId)
        }

        @JavascriptInterface
        fun showRewardedAd(placementId: String?, gameId: String?) {
            triggerUnityRewardedFromJs(placementId)
        }

        @JavascriptInterface
        fun showRewarded() {
            triggerUnityRewardedFromJs(AdManager.activeUnityRewardedPlacementId)
        }

        @JavascriptInterface
        fun showRewarded(placementId: String?) {
            triggerUnityRewardedFromJs(placementId)
        }

        @JavascriptInterface
        fun showRewarded(placementId: String?, gameId: String?) {
            triggerUnityRewardedFromJs(placementId)
        }

        @JavascriptInterface
        fun isRewardedReady(): Boolean = AdManager.isUnityRewardedReady()

        @JavascriptInterface
        fun isInterstitialReady(): Boolean = AdManager.isUnityInterstitialReady()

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

        @JavascriptInterface
        fun shareVideoToWhatsApp(
            dataUrl: String?,
            fileName: String?,
            mimeType: String?,
            title: String?,
            caption: String?
        ) {
            val raw = dataUrl?.trim().orEmpty()
            val safeName = fileName?.replace(Regex("[^a-zA-Z0-9._-]"), "_")?.ifBlank { "viralboost-reel.mp4" } ?: "viralboost-reel.mp4"
            val safeMime = mimeType?.ifBlank { "video/mp4" } ?: "video/mp4"
            val safeCaption = caption.orEmpty()
            val safeTitle = title?.ifBlank { "ViralBoost AI Video" } ?: "ViralBoost AI Video"

            var contentUri: Uri? = null
            if (raw.isNotBlank()) {
                try {
                    val base64Body = raw.substringAfter("base64,", raw)
                    val bytes = Base64.decode(base64Body, Base64.DEFAULT)
                    if (bytes.isNotEmpty()) {
                        val shareDir = File(cacheDir, "shared_videos").apply { if (!exists()) mkdirs() }
                        val outFile = File(shareDir, safeName)
                        FileOutputStream(outFile).use { out ->
                            out.write(bytes)
                            out.flush()
                        }
                        contentUri = FileProvider.getUriForFile(
                            this@MainActivity,
                            "${packageName}.fileprovider",
                            outFile
                        )
                    }
                } catch (_: Throwable) {
                    contentUri = null
                }
            }

            runOnUiThread {
                fun buildIntent(targetPkg: String?): Intent {
                    return Intent(Intent.ACTION_SEND).apply {
                        if (contentUri != null) {
                            type = safeMime
                            putExtra(Intent.EXTRA_STREAM, contentUri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        } else {
                            type = "text/plain"
                        }
                        putExtra(Intent.EXTRA_SUBJECT, safeTitle)
                        putExtra(Intent.EXTRA_TEXT, safeCaption)
                        if (!targetPkg.isNullOrBlank()) {
                            setPackage(targetPkg)
                        }
                    }
                }

                try {
                    startActivity(buildIntent("com.whatsapp"))
                } catch (_: Throwable) {
                    try {
                        startActivity(buildIntent("com.whatsapp.w4b"))
                    } catch (_: Throwable) {
                        try {
                            startActivity(Intent.createChooser(buildIntent(null), "Share Video via WhatsApp"))
                        } catch (_: Throwable) {
                            shareText(safeTitle, safeCaption)
                        }
                    }
                }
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
    createUnityBannerContainer: () -> FrameLayout
) {
    val mediationState by AdManager.mediationState.collectAsState()

    LaunchedEffect(mediationState.isUnityAdsInitialized, showBannerSlot, bannerPlacementId) {
        if (mediationState.isUnityAdsInitialized && showBannerSlot && !AdManager.isPlacementUnavailable(AdFormat.BANNER)) {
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

        // Mount Unity Banner (BP_Banner_Android) inside a FrameLayout right above the WebView bottom bar
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 66.dp)
                .fillMaxWidth()
                .height(if (showBannerSlot && isBannerLoaded) 50.dp else 0.dp)
                .background(if (showBannerSlot && isBannerLoaded) Color(0xFF070712) else Color.Transparent),
            contentAlignment = Alignment.Center
        ) {
            AndroidView(
                modifier = Modifier.fillMaxWidth(),
                factory = { createUnityBannerContainer() },
                update = { container ->
                    container.visibility = if (isBannerLoaded && showBannerSlot) View.VISIBLE else View.GONE
                }
            )
        }
    }
}
