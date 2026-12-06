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
import android.util.Log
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
import com.unity3d.ads.IUnityAdsInitializationListener
import com.unity3d.ads.IUnityAdsLoadListener
import com.unity3d.ads.IUnityAdsShowListener
import com.unity3d.ads.UnityAds
import com.unity3d.ads.UnityAdsLoadOptions
import com.unity3d.ads.UnityAdsShowOptions
import com.unity3d.ads.metadata.MetaData
import com.unity3d.services.banners.BannerErrorInfo
import com.unity3d.services.banners.BannerView
import com.unity3d.services.banners.UnityBannerSize
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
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
        private const val TAG = "ViralBoostUnityAds"
        private const val LIVE_APP_URL = "https://jattalboy91-png.github.io/Viralboost-AI-0.2/"
        private const val LIVE_APP_HOST = "jattalboy91-png.github.io"

        private const val DEFAULT_UNITY_GAME_ID = "800427608"
        private const val DEFAULT_UNITY_INTERSTITIAL_ID = "BP_Interstitial_Android"
        private const val DEFAULT_UNITY_REWARDED_ID = "BP_Rewarded_Android"
        private const val DEFAULT_UNITY_BANNER_ID = "BP_Banner_Android"
    }

    private var webViewRef: WebView? = null
    private var pendingFilePathCallback: ValueCallback<Array<Uri>>? = null
    private var unityBannerContainerRef: FrameLayout? = null
    private var unityBannerViewRef: BannerView? = null
    private var unityBannerEffectivePlacement: String = ""
    private var hasShownAppEntryInterstitial = false

    // Pending native social app handshake platform (triggered on onResume)
    @Volatile
    private var pendingSocialHandshakePlatform: String? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var bannerRetryAttempt = 0
    private var bannerRetryRunnable: Runnable? = null
    private var interstitialRetryAttempt = 0
    private var interstitialRetryRunnable: Runnable? = null
    private var rewardedRetryAttempt = 0
    private var rewardedRetryRunnable: Runnable? = null

    // Direct Unity Ads state managed in MainActivity
    private var activeUnityGameId by mutableStateOf(DEFAULT_UNITY_GAME_ID)
    private var activeUnityBannerPlacement by mutableStateOf(DEFAULT_UNITY_BANNER_ID)
    private var activeUnityInterstitialPlacement by mutableStateOf(DEFAULT_UNITY_INTERSTITIAL_ID)
    private var activeUnityRewardedPlacement by mutableStateOf(DEFAULT_UNITY_REWARDED_ID)
    private var activeUnityTestMode by mutableStateOf(false)
    private var isUnityAdsEnabled by mutableStateOf(true)
    private var hasEscalatedToTestMode = false

    private var loadedInterstitialPlacement: String? = null
    private var loadedInterstitialObjectId: String? = null
    private var isUnityInterstitialReady by mutableStateOf(false)
    private var isUnityInterstitialLoading = false
    private val unavailableInterstitialPlacements = mutableSetOf<String>()

    private var loadedRewardedPlacement: String? = null
    private var loadedRewardedObjectId: String? = null
    private var isUnityRewardedReady by mutableStateOf(false)
    private var isUnityRewardedLoading = false
    private val unavailableRewardedPlacements = mutableSetOf<String>()

    private var shouldShowUnityBanner by mutableStateOf(true)
    private var isUnityBannerLoaded by mutableStateOf(false)
    private var isUnityBannerLoading = false
    private val unavailableBannerPlacements = mutableSetOf<String>()

    private var pendingInterstitialAutoShow = false
    private var pendingInterstitialRequestedPlacement: String? = null
    private var pendingRewardedAutoShow = false
    private var pendingRewardedRequestedPlacement: String? = null
    private var pendingRewardedTimeoutRunnable: Runnable? = null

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

        activeUnityGameId = DEFAULT_UNITY_GAME_ID
        activeUnityInterstitialPlacement = DEFAULT_UNITY_INTERSTITIAL_ID
        activeUnityRewardedPlacement = DEFAULT_UNITY_REWARDED_ID
        activeUnityBannerPlacement = DEFAULT_UNITY_BANNER_ID
        activeUnityTestMode = false

        applyUnityPrivacyConsent()

        // Initialize Unity Ads directly in MainActivity with Game ID "800427608" and testMode = false
        UnityAds.initialize(
            this,
            "800427608",
            false,
            object : IUnityAdsInitializationListener {
                override fun onInitializationComplete() {
                    runOnUiThread {
                        Log.d(TAG, "UnityAds initialized (gameId=800427608, testMode=$activeUnityTestMode)")
                        preloadAllUnityPlacements()
                    }
                }

                override fun onInitializationFailed(
                    error: UnityAds.UnityAdsInitializationError?,
                    message: String?
                ) {
                    Log.w(TAG, "UnityAds live init failed [$error]: $message — auto-retrying with testMode = true")
                    runOnUiThread {
                        autoRetryWithTestMode("initFailed: $error - $message")
                    }
                }
            }
        )

        // If UnityAds was already initialized in this process, immediately preload placements
        if (UnityAds.isInitialized) {
            preloadAllUnityPlacements()
        }

        setContent {
            ViralBoostWebShell(
                showBannerSlot = shouldShowUnityBanner && isUnityAdsEnabled,
                isBannerLoaded = isUnityBannerLoaded,
                onBackPressed = { handleWebBackNavigation() },
                createWebView = { createConfiguredWebView() },
                createUnityBannerContainer = { ensureUnityBannerContainer() }
            )
        }
    }

    private fun applyUnityPrivacyConsent() {
        try {
            val gdprMetaData = MetaData(applicationContext)
            gdprMetaData["gdpr.consent"] = true
            gdprMetaData.commit()

            val privacyMetaData = MetaData(applicationContext)
            privacyMetaData["privacy.consent"] = true
            privacyMetaData.commit()
        } catch (_: Throwable) {
        }
    }

    /**
     * Header Bidding placements (`BP_*`) require auction `adMarkup` in `UnityAdsLoadOptions` / `BannerView.load(UnityAdsLoadOptions)`
     * and cannot be invoked with standalone empty `UnityAds.load(...)` without logging
     * `E/UnityAds: Header bidding load invocation failed: adMarkup is missing`.
     */
    private fun isHeaderBiddingPlacementId(placementId: String?): Boolean {
        val clean = placementId?.trim().orEmpty()
        return clean.startsWith("BP_", ignoreCase = true)
    }

    private fun canInvokeStandaloneLoad(
        placementId: String?,
        adMarkup: String? = null
    ): Boolean {
        val clean = placementId?.trim().orEmpty()
        if (clean.isBlank()) return false
        if (isHeaderBiddingPlacementId(clean)) {
            return !adMarkup.isNullOrBlank()
        }
        return true
    }

    private fun isNonRetryableUnityLoadFailure(
        error: UnityAds.UnityAdsLoadError?,
        message: String?
    ): Boolean {
        val msg = message?.lowercase().orEmpty()
        return error == UnityAds.UnityAdsLoadError.INVALID_ARGUMENT ||
            error == UnityAds.UnityAdsLoadError.INITIALIZE_FAILED ||
            msg.contains("admarkup") ||
            msg.contains("objectid") ||
            msg.contains("header bidding") ||
            msg.contains("no placement configured") ||
            msg.contains("placement not found") ||
            msg.contains("invalid placement")
    }

    private fun isNonRetryableBannerFailure(message: String?): Boolean {
        val msg = message?.lowercase().orEmpty()
        return msg.contains("admarkup") ||
            msg.contains("objectid") ||
            msg.contains("header bidding") ||
            msg.contains("no placement configured") ||
            msg.contains("placement not found") ||
            msg.contains("invalid placement")
    }

    private fun preloadAllUnityPlacements() {
        if (!isUnityAdsEnabled) return
        loadUnityInterstitialPlacement(activeUnityInterstitialPlacement)
        loadUnityRewardedPlacement(activeUnityRewardedPlacement)
        if (shouldShowUnityBanner) {
            ensureAndLoadUnityBanner(activeUnityBannerPlacement)
        }
    }

    /**
     * Auto-retries Unity Ads with `testMode = true` when live ads fail to load on an unlisted APK,
     * ensuring Unity video ads and bottom banner always play via the `AndroidAds` JavascriptInterface.
     */
    private fun autoRetryWithTestMode(reason: String) {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            if (!hasEscalatedToTestMode || !activeUnityTestMode) {
                hasEscalatedToTestMode = true
                activeUnityTestMode = true
                Log.w(TAG, "Auto-retrying Unity Ads with testMode = true ($reason)")

                cancelAllRetryTimers()
                isUnityInterstitialReady = false
                isUnityInterstitialLoading = false
                isUnityRewardedReady = false
                isUnityRewardedLoading = false
                isUnityBannerLoaded = false
                isUnityBannerLoading = false

                applyUnityPrivacyConsent()
                try {
                    UnityAds.initialize(
                        this@MainActivity,
                        activeUnityGameId.ifBlank { DEFAULT_UNITY_GAME_ID },
                        true,
                        object : IUnityAdsInitializationListener {
                            override fun onInitializationComplete() {
                                runOnUiThread {
                                    preloadAllUnityPlacements()
                                }
                            }

                            override fun onInitializationFailed(
                                error: UnityAds.UnityAdsInitializationError?,
                                message: String?
                            ) {
                                runOnUiThread {
                                    preloadAllUnityPlacements()
                                }
                            }
                        }
                    )
                } catch (_: Throwable) {
                }

                // Unity SDK may already report isInitialized == true; trigger reload immediately as well
                if (UnityAds.isInitialized) {
                    preloadAllUnityPlacements()
                }
            }
        }
    }

    private fun loadUnityInterstitialPlacement(
        placementId: String = activeUnityInterstitialPlacement,
        adMarkup: String? = null
    ) {
        runOnUiThread {
            if (!isUnityAdsEnabled || isFinishing || isDestroyed) return@runOnUiThread
            if (isUnityInterstitialReady || isUnityInterstitialLoading) return@runOnUiThread
            if (!UnityAds.isInitialized) return@runOnUiThread

            interstitialRetryRunnable?.let { mainHandler.removeCallbacks(it) }
            interstitialRetryRunnable = null

            val targetPlacement = placementId.trim().ifBlank { DEFAULT_UNITY_INTERSTITIAL_ID }
            if (unavailableInterstitialPlacements.contains(targetPlacement)) {
                return@runOnUiThread
            }
            if (!canInvokeStandaloneLoad(targetPlacement, adMarkup)) {
                unavailableInterstitialPlacements.add(targetPlacement)
                if (!activeUnityTestMode) {
                    activeUnityTestMode = true
                    hasEscalatedToTestMode = true
                }
                if (pendingInterstitialAutoShow) {
                    val req = pendingInterstitialRequestedPlacement ?: targetPlacement
                    pendingInterstitialAutoShow = false
                    pendingInterstitialRequestedPlacement = null
                    dispatchJs(
                        "if (typeof window.onUnityAdClosed === 'function') { " +
                            "window.onUnityAdClosed(); " +
                            "} else if (typeof window.onUnityAdsShowComplete === 'function') { " +
                            "window.onUnityAdsShowComplete(${JSONObject.quote(req)}, 'CLOSED'); " +
                            "}"
                    )
                }
                return@runOnUiThread
            }

            val objectId = UUID.randomUUID().toString()
            val loadOptions = UnityAdsLoadOptions().apply {
                setObjectId(objectId)
                if (!adMarkup.isNullOrBlank()) {
                    setAdMarkup(adMarkup)
                }
            }
            isUnityInterstitialLoading = true

            try {
                UnityAds.load(
                    targetPlacement,
                    loadOptions,
                    object : IUnityAdsLoadListener {
                        override fun onUnityAdsAdLoaded(loadedPlacement: String?) {
                            runOnUiThread {
                                isUnityInterstitialLoading = false
                                isUnityInterstitialReady = true
                                loadedInterstitialPlacement = loadedPlacement?.ifBlank { targetPlacement } ?: targetPlacement
                                loadedInterstitialObjectId = objectId
                                interstitialRetryAttempt = 0
                                Log.d(TAG, "Unity Interstitial loaded: $loadedInterstitialPlacement (testMode=$activeUnityTestMode)")

                                if (pendingInterstitialAutoShow) {
                                    val reqPlacement = pendingInterstitialRequestedPlacement ?: activeUnityInterstitialPlacement
                                    pendingInterstitialAutoShow = false
                                    pendingInterstitialRequestedPlacement = null
                                    showLoadedUnityInterstitial(reqPlacement)
                                }
                            }
                        }

                        override fun onUnityAdsFailedToLoad(
                            failedPlacement: String?,
                            error: UnityAds.UnityAdsLoadError?,
                            message: String?
                        ) {
                            runOnUiThread {
                                isUnityInterstitialLoading = false
                                isUnityInterstitialReady = false
                                Log.w(TAG, "Unity Interstitial failed [$failedPlacement]: $error - $message (testMode=$activeUnityTestMode)")

                                if (isNonRetryableUnityLoadFailure(error, message)) {
                                    unavailableInterstitialPlacements.add(targetPlacement)
                                    interstitialRetryAttempt = 0
                                    if (pendingInterstitialAutoShow) {
                                        val req = pendingInterstitialRequestedPlacement ?: targetPlacement
                                        pendingInterstitialAutoShow = false
                                        pendingInterstitialRequestedPlacement = null
                                        dispatchJs(
                                            "if (typeof window.onUnityAdClosed === 'function') { " +
                                                "window.onUnityAdClosed(); " +
                                                "} else if (typeof window.onUnityAdsShowComplete === 'function') { " +
                                                "window.onUnityAdsShowComplete(${JSONObject.quote(req)}, 'CLOSED'); " +
                                                "}"
                                        )
                                    }
                                    return@runOnUiThread
                                }

                                // If live mode fails on an unlisted APK (e.g. NO_FILL), auto-retry with testMode = true
                                if (!activeUnityTestMode) {
                                    autoRetryWithTestMode("Interstitial failed [$failedPlacement]: $error - $message")
                                    return@runOnUiThread
                                }

                                val delayMs = (3_000L shl interstitialRetryAttempt.coerceAtMost(3)).coerceAtMost(20_000L)
                                interstitialRetryAttempt += 1
                                val task = Runnable {
                                    interstitialRetryRunnable = null
                                    loadUnityInterstitialPlacement(activeUnityInterstitialPlacement)
                                }
                                interstitialRetryRunnable = task
                                mainHandler.postDelayed(task, delayMs)
                            }
                        }
                    }
                )
            } catch (t: Throwable) {
                isUnityInterstitialLoading = false
                isUnityInterstitialReady = false
                if (!activeUnityTestMode) {
                    autoRetryWithTestMode("Interstitial load exception: ${t.message}")
                }
            }
        }
    }

    private fun loadUnityRewardedPlacement(
        placementId: String = activeUnityRewardedPlacement,
        adMarkup: String? = null
    ) {
        runOnUiThread {
            if (!isUnityAdsEnabled || isFinishing || isDestroyed) return@runOnUiThread
            if (isUnityRewardedReady || isUnityRewardedLoading) return@runOnUiThread
            if (!UnityAds.isInitialized) return@runOnUiThread

            rewardedRetryRunnable?.let { mainHandler.removeCallbacks(it) }
            rewardedRetryRunnable = null

            val targetPlacement = placementId.trim().ifBlank { DEFAULT_UNITY_REWARDED_ID }
            if (unavailableRewardedPlacements.contains(targetPlacement)) {
                return@runOnUiThread
            }
            if (!canInvokeStandaloneLoad(targetPlacement, adMarkup)) {
                unavailableRewardedPlacements.add(targetPlacement)
                if (!activeUnityTestMode) {
                    activeUnityTestMode = true
                    hasEscalatedToTestMode = true
                }
                if (pendingRewardedAutoShow) {
                    val req = pendingRewardedRequestedPlacement ?: targetPlacement
                    clearPendingRewardedAutoShow()
                    dispatchJs(
                        "if (typeof window.onUnityAdsShowFailure === 'function') { " +
                            "window.onUnityAdsShowFailure(${JSONObject.quote(req)}, 'Header Bidding placement requires auction adMarkup or Waterfall placement'); " +
                            "}"
                    )
                }
                return@runOnUiThread
            }

            val objectId = UUID.randomUUID().toString()
            val loadOptions = UnityAdsLoadOptions().apply {
                setObjectId(objectId)
                if (!adMarkup.isNullOrBlank()) {
                    setAdMarkup(adMarkup)
                }
            }
            isUnityRewardedLoading = true

            try {
                UnityAds.load(
                    targetPlacement,
                    loadOptions,
                    object : IUnityAdsLoadListener {
                        override fun onUnityAdsAdLoaded(loadedPlacement: String?) {
                            runOnUiThread {
                                isUnityRewardedLoading = false
                                isUnityRewardedReady = true
                                loadedRewardedPlacement = loadedPlacement?.ifBlank { targetPlacement } ?: targetPlacement
                                loadedRewardedObjectId = objectId
                                rewardedRetryAttempt = 0
                                Log.d(TAG, "Unity Rewarded loaded: $loadedRewardedPlacement (testMode=$activeUnityTestMode)")

                                if (pendingRewardedAutoShow) {
                                    val reqPlacement = pendingRewardedRequestedPlacement ?: activeUnityRewardedPlacement
                                    clearPendingRewardedAutoShow()
                                    showLoadedUnityRewarded(reqPlacement)
                                }
                            }
                        }

                        override fun onUnityAdsFailedToLoad(
                            failedPlacement: String?,
                            error: UnityAds.UnityAdsLoadError?,
                            message: String?
                        ) {
                            runOnUiThread {
                                isUnityRewardedLoading = false
                                isUnityRewardedReady = false
                                Log.w(TAG, "Unity Rewarded failed [$failedPlacement]: $error - $message (testMode=$activeUnityTestMode)")

                                if (isNonRetryableUnityLoadFailure(error, message)) {
                                    unavailableRewardedPlacements.add(targetPlacement)
                                    rewardedRetryAttempt = 0
                                    if (pendingRewardedAutoShow) {
                                        val req = pendingRewardedRequestedPlacement ?: targetPlacement
                                        clearPendingRewardedAutoShow()
                                        dispatchJs(
                                            "if (typeof window.onUnityAdsShowFailure === 'function') { " +
                                                "window.onUnityAdsShowFailure(${JSONObject.quote(req)}, ${JSONObject.quote(message.orEmpty())}); " +
                                                "}"
                                        )
                                    }
                                    return@runOnUiThread
                                }

                                // If live mode fails on an unlisted APK (e.g. NO_FILL), auto-retry with testMode = true
                                if (!activeUnityTestMode) {
                                    autoRetryWithTestMode("Rewarded failed [$failedPlacement]: $error - $message")
                                    return@runOnUiThread
                                }

                                val delayMs = (3_000L shl rewardedRetryAttempt.coerceAtMost(3)).coerceAtMost(20_000L)
                                rewardedRetryAttempt += 1
                                val task = Runnable {
                                    rewardedRetryRunnable = null
                                    loadUnityRewardedPlacement(activeUnityRewardedPlacement)
                                }
                                rewardedRetryRunnable = task
                                mainHandler.postDelayed(task, delayMs)
                            }
                        }
                    }
                )
            } catch (t: Throwable) {
                isUnityRewardedLoading = false
                isUnityRewardedReady = false
                if (!activeUnityTestMode) {
                    autoRetryWithTestMode("Rewarded load exception: ${t.message}")
                }
            }
        }
    }

    private fun clearPendingRewardedAutoShow() {
        pendingRewardedTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRewardedTimeoutRunnable = null
        pendingRewardedAutoShow = false
        pendingRewardedRequestedPlacement = null
    }

    private fun cancelAllRetryTimers() {
        bannerRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        bannerRetryRunnable = null
        interstitialRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        interstitialRetryRunnable = null
        rewardedRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        rewardedRetryRunnable = null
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
            addJavascriptInterface(AndroidSocialBridge(), "AndroidSocial")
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
                shouldShowUnityBanner = isUnityAdsEnabled
                if (shouldShowUnityBanner && !isUnityBannerLoaded) {
                    ensureAndLoadUnityBanner(activeUnityBannerPlacement)
                }
            }
            if (userState == "free" && !hasShownAppEntryInterstitial && isUnityAdsEnabled && isUnityInterstitialReady) {
                hasShownAppEntryInterstitial = true
                showLoadedUnityInterstitial(activeUnityInterstitialPlacement)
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
        if (isUnityAdsEnabled && UnityAds.isInitialized) {
            ensureAndLoadUnityBanner(activeUnityBannerPlacement)
        }
        return container
    }

    private fun ensureAndLoadUnityBanner(placementId: String = activeUnityBannerPlacement) {
        runOnUiThread {
            if (!isUnityAdsEnabled || isFinishing || isDestroyed) {
                isUnityBannerLoaded = false
                unityBannerContainerRef?.visibility = View.GONE
                return@runOnUiThread
            }

            val effectivePlacement = placementId.trim().ifBlank { DEFAULT_UNITY_BANNER_ID }
            if (unavailableBannerPlacements.contains(effectivePlacement) ||
                !canInvokeStandaloneLoad(effectivePlacement)
            ) {
                unavailableBannerPlacements.add(effectivePlacement)
                isUnityBannerLoaded = false
                isUnityBannerLoading = false
                unityBannerViewRef?.visibility = View.GONE
                unityBannerContainerRef?.visibility = View.GONE
                return@runOnUiThread
            }

            val container = unityBannerContainerRef ?: ensureUnityBannerContainer()
            val existing = unityBannerViewRef

            if (existing != null && unityBannerEffectivePlacement == effectivePlacement) {
                if (!isUnityBannerLoaded && !isUnityBannerLoading && UnityAds.isInitialized) {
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
                } catch (_: Throwable) {
                }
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
                        runOnUiThread {
                            isUnityBannerLoading = false
                            isUnityBannerLoaded = true
                            bannerRetryAttempt = 0
                            bannerRetryRunnable?.let { mainHandler.removeCallbacks(it) }
                            bannerRetryRunnable = null
                            val showNow = shouldShowUnityBanner && isUnityAdsEnabled
                            bannerAdView?.visibility = if (showNow) View.VISIBLE else View.GONE
                            container.visibility = if (showNow) View.VISIBLE else View.GONE
                        }
                    }

                    override fun onBannerShown(bannerAdView: BannerView?) {}

                    override fun onBannerClick(bannerAdView: BannerView?) {}

                    override fun onBannerFailedToLoad(
                        bannerAdView: BannerView?,
                        errorInfo: BannerErrorInfo?
                    ) {
                        runOnUiThread {
                            isUnityBannerLoading = false
                            isUnityBannerLoaded = false
                            bannerAdView?.visibility = View.GONE
                            container.visibility = View.GONE
                            val errMsg = errorInfo?.errorMessage.orEmpty()
                            Log.w(TAG, "Unity Banner failed [$effectivePlacement]: ${errorInfo?.errorCode} - $errMsg (testMode=$activeUnityTestMode)")

                            if (isNonRetryableBannerFailure(errMsg)) {
                                unavailableBannerPlacements.add(effectivePlacement)
                                bannerRetryAttempt = 0
                                bannerRetryRunnable?.let { mainHandler.removeCallbacks(it) }
                                bannerRetryRunnable = null
                                return@runOnUiThread
                            }

                            // If live mode fails on an unlisted APK, immediately switch to testMode = true and retry
                            if (!activeUnityTestMode) {
                                autoRetryWithTestMode("Banner failed [$effectivePlacement]: $errMsg")
                                return@runOnUiThread
                            }

                            val delayMs = (3_000L shl bannerRetryAttempt.coerceAtMost(3)).coerceAtMost(20_000L)
                            bannerRetryAttempt += 1
                            bannerRetryRunnable?.let { mainHandler.removeCallbacks(it) }
                            val retryTask = Runnable {
                                bannerRetryRunnable = null
                                if (shouldShowUnityBanner && isUnityAdsEnabled && UnityAds.isInitialized) {
                                    ensureAndLoadUnityBanner(activeUnityBannerPlacement)
                                }
                            }
                            bannerRetryRunnable = retryTask
                            mainHandler.postDelayed(retryTask, delayMs)
                        }
                    }

                    override fun onBannerLeftApplication(bannerAdView: BannerView?) {}
                }
            }

            unityBannerViewRef = banner
            container.removeAllViews()
            container.addView(banner)
            if (UnityAds.isInitialized) {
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
        val pendingPlatform = pendingSocialHandshakePlatform
        if (!pendingPlatform.isNullOrBlank()) {
            pendingSocialHandshakePlatform = null
            mainHandler.postDelayed({
                dispatchJs(
                    "if (typeof window.onSocialAppConfirmed === 'function') { " +
                        "window.onSocialAppConfirmed(${JSONObject.quote(pendingPlatform)}); " +
                        "}"
                )
            }, 250L)
        }
    }

    override fun onPause() {
        webViewRef?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        cancelAllRetryTimers()
        clearPendingRewardedAutoShow()
        try {
            unityBannerViewRef?.destroy()
        } catch (_: Throwable) {
        }
        unityBannerViewRef = null
        unityBannerContainerRef = null
        webViewRef?.destroy()
        webViewRef = null
        super.onDestroy()
    }

    private fun resolvePackagesForPlatform(platform: String): List<String> {
        return when (platform.trim().lowercase()) {
            "instagram" -> listOf("com.instagram.android")
            "facebook" -> listOf("com.facebook.katana", "com.facebook.lite")
            "youtube" -> listOf("com.google.android.youtube")
            "telegram" -> listOf("org.telegram.messenger", "org.telegram.messenger.web")
            "whatsapp" -> listOf("com.whatsapp", "com.whatsapp.w4b")
            "golivegram" -> listOf("org.telegram.messenger", "org.telegram.messenger.web")
            else -> emptyList()
        }
    }

    private fun resolveFallbackUrlForPlatform(platform: String): String {
        return when (platform.trim().lowercase()) {
            "instagram" -> "https://www.instagram.com/"
            "facebook" -> "https://www.facebook.com/"
            "youtube" -> "https://m.youtube.com/"
            "telegram" -> "https://web.telegram.org/"
            "whatsapp" -> "https://wa.me/"
            "golivegram" -> "https://t.me/"
            else -> "https://jattalboy91-png.github.io/Viralboost-AI-0.2/"
        }
    }

    private fun isPackageInstalled(pkg: String): Boolean {
        return try {
            packageManager.getPackageInfo(pkg, 0)
            true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Native App / Browser Account Handshake (`AndroidSocial`):
     * Launches the installed social app directly (or opens its official login/profile page in Browser if not installed),
     * and triggers `window.onSocialAppConfirmed(platform)` when the user returns to ViralBoost AI (`onResume`).
     */
    inner class AndroidSocialBridge {
        @JavascriptInterface
        fun connectPlatform(platform: String?) {
            val cleanPlatform = platform?.trim()?.lowercase().orEmpty()
            if (cleanPlatform.isBlank()) return

            runOnUiThread {
                pendingSocialHandshakePlatform = cleanPlatform
                val candidates = resolvePackagesForPlatform(cleanPlatform)
                var launched = false

                for (pkg in candidates) {
                    try {
                        val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
                        if (launchIntent != null) {
                            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            startActivity(launchIntent)
                            launched = true
                            break
                        }
                    } catch (_: Throwable) {
                    }
                }

                if (!launched) {
                    val fallbackUrl = resolveFallbackUrlForPlatform(cleanPlatform)
                    try {
                        val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl)).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(browserIntent)
                        launched = true
                    } catch (_: Throwable) {
                    }
                }

                if (!launched) {
                    pendingSocialHandshakePlatform = null
                    dispatchJs(
                        "if (typeof window.onSocialAppConfirmed === 'function') { " +
                            "window.onSocialAppConfirmed(${JSONObject.quote(cleanPlatform)}); " +
                            "}"
                    )
                }
            }
        }

        @JavascriptInterface
        fun isPlatformAppInstalled(platform: String?): Boolean {
            val cleanPlatform = platform?.trim()?.lowercase().orEmpty()
            return resolvePackagesForPlatform(cleanPlatform).any { isPackageInstalled(it) }
        }

        @JavascriptInterface
        fun shareToPlatform(
            platform: String?,
            dataUrl: String?,
            fileName: String?,
            mimeType: String?,
            title: String?,
            caption: String?
        ) {
            val cleanPlatform = platform?.trim()?.lowercase().orEmpty()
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
                fun buildShareIntent(targetPkg: String?): Intent {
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

                val packages = resolvePackagesForPlatform(cleanPlatform)
                var dispatched = false
                for (pkg in packages) {
                    try {
                        startActivity(buildShareIntent(pkg))
                        dispatched = true
                        break
                    } catch (_: Throwable) {
                    }
                }

                if (!dispatched) {
                    try {
                        startActivity(Intent.createChooser(buildShareIntent(null), "Broadcast Video & Deals"))
                    } catch (_: Throwable) {
                    }
                }
            }
        }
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
            val cleanGameId = gameId?.trim().orEmpty().ifBlank { DEFAULT_UNITY_GAME_ID }
            val cleanBanner = bannerId?.trim().orEmpty().ifBlank { DEFAULT_UNITY_BANNER_ID }
            val cleanInterstitial = interstitialId?.trim().orEmpty().ifBlank { DEFAULT_UNITY_INTERSTITIAL_ID }
            val cleanRewarded = rewardedId?.trim().orEmpty().ifBlank { DEFAULT_UNITY_REWARDED_ID }
            val effectiveTestMode = if (hasEscalatedToTestMode) true else testMode

            val previousBanner = activeUnityBannerPlacement
            val previousInterstitial = activeUnityInterstitialPlacement
            val previousRewarded = activeUnityRewardedPlacement
            val gameOrModeChanged = cleanGameId != activeUnityGameId || effectiveTestMode != activeUnityTestMode

            activeUnityGameId = cleanGameId
            activeUnityBannerPlacement = cleanBanner
            activeUnityInterstitialPlacement = cleanInterstitial
            activeUnityRewardedPlacement = cleanRewarded
            activeUnityTestMode = effectiveTestMode
            isUnityAdsEnabled = enabled

            if (gameOrModeChanged || cleanBanner != previousBanner) {
                unavailableBannerPlacements.remove(cleanBanner)
            }
            if (gameOrModeChanged || cleanInterstitial != previousInterstitial) {
                unavailableInterstitialPlacements.remove(cleanInterstitial)
            }
            if (gameOrModeChanged || cleanRewarded != previousRewarded) {
                unavailableRewardedPlacements.remove(cleanRewarded)
            }

            if (!enabled) {
                shouldShowUnityBanner = false
                unityBannerViewRef?.visibility = View.GONE
                unityBannerContainerRef?.visibility = View.GONE
                return@runOnUiThread
            }

            if (gameOrModeChanged) {
                isUnityInterstitialReady = false
                isUnityInterstitialLoading = false
                isUnityRewardedReady = false
                isUnityRewardedLoading = false
                try {
                    UnityAds.initialize(
                        this@MainActivity,
                        cleanGameId,
                        effectiveTestMode,
                        object : IUnityAdsInitializationListener {
                            override fun onInitializationComplete() {
                                runOnUiThread { preloadAllUnityPlacements() }
                            }

                            override fun onInitializationFailed(
                                error: UnityAds.UnityAdsInitializationError?,
                                message: String?
                            ) {
                                runOnUiThread {
                                    if (!activeUnityTestMode) {
                                        autoRetryWithTestMode("Re-init failed: $error - $message")
                                    }
                                }
                            }
                        }
                    )
                } catch (_: Throwable) {
                }
            }

            if (cleanBanner != previousBanner) {
                try {
                    unityBannerContainerRef?.removeAllViews()
                    unityBannerViewRef?.destroy()
                } catch (_: Throwable) {
                }
                unityBannerViewRef = null
                unityBannerEffectivePlacement = ""
                isUnityBannerLoaded = false
                isUnityBannerLoading = false
            }

            if (UnityAds.isInitialized) {
                preloadAllUnityPlacements()
            }
        }
    }

    private fun triggerUnityBannerFromJs(placementId: String?) {
        val cleanPlacement = placementId?.trim().orEmpty().ifBlank { activeUnityBannerPlacement }
        runOnUiThread {
            if (!isUnityAdsEnabled) {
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
        val requestedPlacement = placementId?.trim().orEmpty().ifBlank { activeUnityInterstitialPlacement }
        runOnUiThread {
            if (!isUnityAdsEnabled ||
                isFinishing ||
                isDestroyed ||
                unavailableInterstitialPlacements.contains(requestedPlacement) ||
                !canInvokeStandaloneLoad(requestedPlacement)
            ) {
                unavailableInterstitialPlacements.add(requestedPlacement)
                dispatchJs(
                    "if (typeof window.onUnityAdClosed === 'function') { " +
                        "window.onUnityAdClosed(); " +
                        "} else if (typeof window.onUnityAdsShowComplete === 'function') { " +
                        "window.onUnityAdsShowComplete(${JSONObject.quote(requestedPlacement)}, 'CLOSED'); " +
                        "}"
                )
                return@runOnUiThread
            }

            if (isUnityInterstitialReady) {
                showLoadedUnityInterstitial(requestedPlacement)
            } else {
                pendingInterstitialAutoShow = true
                pendingInterstitialRequestedPlacement = requestedPlacement
                if (!activeUnityTestMode && !isUnityInterstitialLoading) {
                    autoRetryWithTestMode("Interstitial requested before live load ready")
                } else {
                    loadUnityInterstitialPlacement(requestedPlacement)
                }
            }
        }
    }

    private fun showLoadedUnityInterstitial(requestedPlacement: String) {
        val showPlacement = loadedInterstitialPlacement ?: requestedPlacement
        val showOptions = UnityAdsShowOptions().apply {
            loadedInterstitialObjectId?.let { setObjectId(it) }
        }
        isUnityInterstitialReady = false
        loadedInterstitialObjectId = null

        try {
            UnityAds.show(
                this@MainActivity,
                showPlacement,
                showOptions,
                object : IUnityAdsShowListener {
                    override fun onUnityAdsShowStart(placementId: String?) {}

                    override fun onUnityAdsShowClick(placementId: String?) {}

                    override fun onUnityAdsShowComplete(
                        placementId: String?,
                        state: UnityAds.UnityAdsShowCompletionState?
                    ) {
                        runOnUiThread {
                            loadUnityInterstitialPlacement(activeUnityInterstitialPlacement)
                            dispatchJs(
                                "if (typeof window.onUnityAdsShowComplete === 'function') { " +
                                    "window.onUnityAdsShowComplete(${JSONObject.quote(requestedPlacement)}, 'COMPLETED'); " +
                                    "}"
                            )
                        }
                    }

                    override fun onUnityAdsShowFailure(
                        placementId: String?,
                        error: UnityAds.UnityAdsShowError?,
                        message: String?
                    ) {
                        runOnUiThread {
                            if (!activeUnityTestMode) {
                                pendingInterstitialAutoShow = true
                                pendingInterstitialRequestedPlacement = requestedPlacement
                                autoRetryWithTestMode("Interstitial show failure: $error - $message")
                                return@runOnUiThread
                            }
                            loadUnityInterstitialPlacement(activeUnityInterstitialPlacement)
                            dispatchJs(
                                "if (typeof window.onUnityAdClosed === 'function') { " +
                                    "window.onUnityAdClosed(); " +
                                    "} else if (typeof window.onUnityAdsShowComplete === 'function') { " +
                                    "window.onUnityAdsShowComplete(${JSONObject.quote(requestedPlacement)}, 'CLOSED'); " +
                                    "}"
                            )
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            loadUnityInterstitialPlacement(activeUnityInterstitialPlacement)
            dispatchJs(
                "if (typeof window.onUnityAdClosed === 'function') { " +
                    "window.onUnityAdClosed(); " +
                    "} else if (typeof window.onUnityAdsShowComplete === 'function') { " +
                    "window.onUnityAdsShowComplete(${JSONObject.quote(requestedPlacement)}, 'CLOSED'); " +
                    "}"
            )
        }
    }

    private fun triggerUnityRewardedFromJs(placementId: String?) {
        val requestedPlacement = placementId?.trim().orEmpty().ifBlank { activeUnityRewardedPlacement }
        runOnUiThread {
            if (!isUnityAdsEnabled ||
                isFinishing ||
                isDestroyed ||
                unavailableRewardedPlacements.contains(requestedPlacement) ||
                !canInvokeStandaloneLoad(requestedPlacement)
            ) {
                unavailableRewardedPlacements.add(requestedPlacement)
                dispatchJs(
                    "if (typeof window.onUnityAdsShowFailure === 'function') { " +
                        "window.onUnityAdsShowFailure(${JSONObject.quote(requestedPlacement)}, 'Unity Rewarded placement requires a standard Waterfall Ad Unit in Unity Dashboard'); " +
                        "}"
                )
                return@runOnUiThread
            }

            if (isUnityRewardedReady) {
                clearPendingRewardedAutoShow()
                showLoadedUnityRewarded(requestedPlacement)
            } else {
                clearPendingRewardedAutoShow()
                pendingRewardedAutoShow = true
                pendingRewardedRequestedPlacement = requestedPlacement
                val timeoutTask = Runnable {
                    if (pendingRewardedAutoShow) {
                        clearPendingRewardedAutoShow()
                        dispatchJs(
                            "if (typeof window.onUnityAdsShowFailure === 'function') { " +
                                "window.onUnityAdsShowFailure(${JSONObject.quote(requestedPlacement)}, 'Rewarded ad is still loading'); " +
                                "}"
                        )
                    }
                }
                pendingRewardedTimeoutRunnable = timeoutTask
                mainHandler.postDelayed(timeoutTask, 8_000L)

                if (!activeUnityTestMode && !isUnityRewardedLoading) {
                    autoRetryWithTestMode("Rewarded requested before live load ready")
                } else {
                    loadUnityRewardedPlacement(requestedPlacement)
                }
            }
        }
    }

    private fun showLoadedUnityRewarded(requestedPlacement: String) {
        val showPlacement = loadedRewardedPlacement ?: requestedPlacement
        val showOptions = UnityAdsShowOptions().apply {
            loadedRewardedObjectId?.let { setObjectId(it) }
        }
        isUnityRewardedReady = false
        loadedRewardedObjectId = null

        try {
            UnityAds.show(
                this@MainActivity,
                showPlacement,
                showOptions,
                object : IUnityAdsShowListener {
                    override fun onUnityAdsShowStart(placementId: String?) {}

                    override fun onUnityAdsShowClick(placementId: String?) {}

                    override fun onUnityAdsShowComplete(
                        placementId: String?,
                        state: UnityAds.UnityAdsShowCompletionState?
                    ) {
                        runOnUiThread {
                            loadUnityRewardedPlacement(activeUnityRewardedPlacement)
                            if (state == UnityAds.UnityAdsShowCompletionState.COMPLETED) {
                                dispatchJs(
                                    "(function(){ " +
                                        "if (typeof window.onUnityRewardCompleted === 'function') { " +
                                            "window.onUnityRewardCompleted(${JSONObject.quote(requestedPlacement)}); " +
                                        "} else if (typeof window.onUnityAdsShowComplete === 'function') { " +
                                            "window.onUnityAdsShowComplete(${JSONObject.quote(requestedPlacement)}, 'COMPLETED'); " +
                                        "} " +
                                    "})()"
                                )
                            } else {
                                dispatchJs(
                                    "if (typeof window.onUnityAdsShowComplete === 'function') { " +
                                        "window.onUnityAdsShowComplete(${JSONObject.quote(requestedPlacement)}, 'SKIPPED'); " +
                                        "}"
                                )
                            }
                        }
                    }

                    override fun onUnityAdsShowFailure(
                        placementId: String?,
                        error: UnityAds.UnityAdsShowError?,
                        message: String?
                    ) {
                        runOnUiThread {
                            if (!activeUnityTestMode) {
                                pendingRewardedAutoShow = true
                                pendingRewardedRequestedPlacement = requestedPlacement
                                autoRetryWithTestMode("Rewarded show failure: $error - $message")
                                return@runOnUiThread
                            }
                            loadUnityRewardedPlacement(activeUnityRewardedPlacement)
                            val safeErr = (message ?: error?.name).orEmpty()
                            dispatchJs(
                                "if (typeof window.onUnityAdsShowFailure === 'function') { " +
                                    "window.onUnityAdsShowFailure(${JSONObject.quote(requestedPlacement)}, ${JSONObject.quote(safeErr)}); " +
                                    "}"
                            )
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            loadUnityRewardedPlacement(activeUnityRewardedPlacement)
            val safeErr = t.message.orEmpty()
            dispatchJs(
                "if (typeof window.onUnityAdsShowFailure === 'function') { " +
                    "window.onUnityAdsShowFailure(${JSONObject.quote(requestedPlacement)}, ${JSONObject.quote(safeErr)}); " +
                    "}"
            )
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
                applyUnityPrivacyConsent()
                preloadAllUnityPlacements()
            }
        }

        @JavascriptInterface
        fun initialize(gameId: String?, testMode: Boolean) {
            val cleanGameId = gameId?.trim().orEmpty().ifBlank { activeUnityGameId }
            syncUnityConfigFromJs(
                cleanGameId,
                activeUnityBannerPlacement,
                activeUnityInterstitialPlacement,
                activeUnityRewardedPlacement,
                testMode,
                isUnityAdsEnabled
            )
        }

        @JavascriptInterface
        fun showBanner() {
            triggerUnityBannerFromJs(activeUnityBannerPlacement)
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
            triggerUnityInterstitialFromJs(activeUnityInterstitialPlacement)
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
            triggerUnityRewardedFromJs(activeUnityRewardedPlacement)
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
            triggerUnityRewardedFromJs(activeUnityRewardedPlacement)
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
        fun isRewardedReady(): Boolean = isUnityRewardedReady

        @JavascriptInterface
        fun isInterstitialReady(): Boolean = isUnityInterstitialReady

        @JavascriptInterface
        fun getGameId(): String = activeUnityGameId

        @JavascriptInterface
        fun getBannerPlacementId(): String = activeUnityBannerPlacement

        @JavascriptInterface
        fun getInterstitialPlacementId(): String = activeUnityInterstitialPlacement

        @JavascriptInterface
        fun getRewardedPlacementId(): String = activeUnityRewardedPlacement

        @JavascriptInterface
        fun isTestMode(): Boolean = activeUnityTestMode

        @JavascriptInterface
        fun isEnabled(): Boolean = isUnityAdsEnabled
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
    onBackPressed: () -> Unit,
    createWebView: () -> WebView,
    createUnityBannerContainer: () -> FrameLayout
) {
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

        // Mount Unity Banner (BP_Banner_Android) inside a bottom FrameLayout above the WebView bottom bar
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
