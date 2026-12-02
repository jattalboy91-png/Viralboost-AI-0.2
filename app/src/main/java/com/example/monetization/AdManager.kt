package com.example.monetization

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.data.local.AppConfig
import com.unity3d.ads.IUnityAdsInitializationListener
import com.unity3d.ads.IUnityAdsLoadListener
import com.unity3d.ads.IUnityAdsShowListener
import com.unity3d.ads.UnityAds
import com.unity3d.ads.UnityAdsLoadOptions
import com.unity3d.ads.UnityAdsShowOptions
import com.unity3d.ads.metadata.MetaData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicInteger

fun Context.findActivity(): Activity? {
    var currentContext = this
    while (currentContext is ContextWrapper) {
        if (currentContext is Activity) return currentContext
        currentContext = currentContext.baseContext
    }
    return null
}

enum class AdNetwork(val displayName: String, val badgeLabel: String) {
    UNITY_ADS("Unity Ads", "Unity Ads")
}

enum class AdFormat {
    BANNER,
    INTERSTITIAL,
    REWARDED
}

enum class UnityRewardedAdStatus(val label: String) {
    IDLE("Ready to Load"),
    LOADING("Loading Unity Ad..."),
    READY("Unity Ad Loaded & Ready"),
    PLAYING("Playing Unity Rewarded Ad"),
    REWARD_GRANTED("Bonus Diamonds Credited!"),
    FALLBACK_ACTIVE("Unity Rewarded Retry Ready")
}

data class MediatedAdDecision(
    val network: AdNetwork = AdNetwork.UNITY_ADS,
    val format: AdFormat,
    val unitOrPlacementId: String,
    val unityGameId: String = MonetizationConstants.UNITY_GAME_ID,
    val requestNumber: Int = 1,
    val isFallback: Boolean = false,
    val statusNote: String = ""
) {
    val selectedNetwork: AdNetwork get() = network
    val reason: String get() = statusNote
}

data class MediationTelemetryState(
    val isUnityAdsInitialized: Boolean = false,
    val isUnityAdsActive: Boolean = MonetizationConstants.UNITY_ADS_ENABLED,
    val unityTestMode: Boolean = MonetizationConstants.UNITY_TEST_MODE,
    val unityGameId: String = MonetizationConstants.UNITY_GAME_ID,
    val unityBannerPlacementId: String = MonetizationConstants.UNITY_BANNER_PLACEMENT_ID,
    val unityInterstitialPlacementId: String = MonetizationConstants.UNITY_INTERSTITIAL_PLACEMENT_ID,
    val unityRewardedPlacementId: String = MonetizationConstants.UNITY_REWARDED_PLACEMENT_ID,
    val bannerRequestsServed: Int = 0,
    val interstitialRequestsServed: Int = 0,
    val rewardedRequestsServed: Int = 0,
    val lastBannerNetwork: AdNetwork = AdNetwork.UNITY_ADS,
    val lastInterstitialNetwork: AdNetwork = AdNetwork.UNITY_ADS,
    val lastRewardedNetwork: AdNetwork = AdNetwork.UNITY_ADS,
    val lastMediationLog: String = "Unity Ads Live Production (800427608) Active"
) {
    val unityActive: Boolean get() = isUnityAdsActive
}

object AdManager {
    private const val TAG = "ViralBoostUnityAds"
    private const val PREFS_UNITY_CONFIG = "viralboost_unity_ads_config"
    private const val KEY_GAME_ID = "unity_game_id"
    private const val KEY_BANNER_ID = "unity_banner_placement_id"
    private const val KEY_INTERSTITIAL_ID = "unity_interstitial_placement_id"
    private const val KEY_REWARDED_ID = "unity_rewarded_placement_id"
    private const val KEY_TEST_MODE = "unity_test_mode"
    private const val KEY_ADS_ENABLED = "unity_ads_enabled"

    const val DEFAULT_UNITY_GAME_ID = MonetizationConstants.UNITY_GAME_ID
    const val DEFAULT_UNITY_BANNER_PLACEMENT_ID = MonetizationConstants.UNITY_BANNER_PLACEMENT_ID
    const val DEFAULT_UNITY_INTERSTITIAL_PLACEMENT_ID = MonetizationConstants.UNITY_INTERSTITIAL_PLACEMENT_ID
    const val DEFAULT_UNITY_REWARDED_PLACEMENT_ID = MonetizationConstants.UNITY_REWARDED_PLACEMENT_ID
    const val DEFAULT_UNITY_TEST_MODE = MonetizationConstants.UNITY_TEST_MODE
    const val DEFAULT_UNITY_ADS_ENABLED = MonetizationConstants.UNITY_ADS_ENABLED

    private const val BASE_RETRY_DELAY_MS = 3_000L
    private const val MAX_RETRY_DELAY_MS = 24_000L
    private const val PENDING_REWARDED_SHOW_WINDOW_MS = 6_000L

    private val mainHandler: Handler? by lazy {
        try {
            val looper = Looper.getMainLooper()
            if (looper != null) Handler(looper) else null
        } catch (_: Throwable) {
            null
        }
    }

    @Volatile
    private var appContextRef: Context? = null

    @Volatile
    private var onUnityInitializedListener: (() -> Unit)? = null

    // Explicit Unity Ads readiness flags
    @Volatile
    var isInterstitialReady: Boolean = false
        private set

    @Volatile
    var isRewardedReady: Boolean = false
        private set

    @Volatile
    private var isUnityInterstitialLoading = false

    @Volatile
    private var isUnityRewardedLoading = false

    private var interstitialRetryAttempt = 0
    private var rewardedRetryAttempt = 0
    private var interstitialRetryRunnable: Runnable? = null
    private var rewardedRetryRunnable: Runnable? = null

    // Smart Unlisted-APK Fill Protection: tracks consecutive NO_FILL in testMode=false
    @Volatile
    private var consecutiveNoFillCount = 0

    @Volatile
    private var sessionTestModeOverride = false

    // In-session fallback if Unity Dashboard rejects BP_* with header-bidding INVALID_ARGUMENT
    @Volatile
    private var bannerNonBiddingFallbackActive = false

    @Volatile
    private var interstitialNonBiddingFallbackActive = false

    @Volatile
    private var rewardedNonBiddingFallbackActive = false

    // Permanent per-session guard when Unity Dashboard has neither BP_* bidding nor waterfall placement configured
    @Volatile
    private var bannerPlacementUnavailable = false

    @Volatile
    private var interstitialPlacementUnavailable = false

    @Volatile
    private var rewardedPlacementUnavailable = false

    // Pending Rewarded Auto-Show when user taps Watch Rewarded Ad while preload is in flight
    private var pendingRewardedActivityRef: WeakReference<Activity>? = null
    private var pendingRewardedPlacement: String = DEFAULT_UNITY_REWARDED_PLACEMENT_ID
    private var pendingRewardedCallback: ((completed: Boolean, skipped: Boolean, errorMessage: String?) -> Unit)? = null
    private var pendingRewardedTimeoutRunnable: Runnable? = null

    fun isUnityInterstitialReady(): Boolean = isInterstitialReady
    fun isUnityRewardedReady(): Boolean = isRewardedReady
    fun isBannerNonBiddingFallbackActive(): Boolean = bannerNonBiddingFallbackActive

    fun isPlacementUnavailable(format: AdFormat): Boolean = when (format) {
        AdFormat.BANNER -> bannerPlacementUnavailable
        AdFormat.INTERSTITIAL -> interstitialPlacementUnavailable
        AdFormat.REWARDED -> rewardedPlacementUnavailable
    }

    fun markPlacementUnavailable(format: AdFormat, reason: String = "") {
        when (format) {
            AdFormat.BANNER -> bannerPlacementUnavailable = true
            AdFormat.INTERSTITIAL -> {
                interstitialPlacementUnavailable = true
                interstitialRetryAttempt = 0
                cancelInterstitialRetry()
            }
            AdFormat.REWARDED -> {
                rewardedPlacementUnavailable = true
                rewardedRetryAttempt = 0
                cancelRewardedRetry()
            }
        }
        if (reason.isNotBlank()) {
            syncTelemetry("Unity $format unavailable on Dashboard: $reason")
        }
    }

    fun setOnUnityInitializedListener(listener: (() -> Unit)?) {
        onUnityInitializedListener = listener
    }

    /**
     * Resolves active Unity Ads placements, defaulting blank values to the primary
     * production IDs (`BP_Banner_Android`, `BP_Interstitial_Android`, `BP_Rewarded_Android`)
     * while preserving explicit Waterfall placement IDs configured in the Admin Panel.
     */
    fun normalizeStandalonePlacement(placementId: String?, format: AdFormat): String {
        val raw = placementId?.trim().orEmpty()
        val fallback = when (format) {
            AdFormat.BANNER -> DEFAULT_UNITY_BANNER_PLACEMENT_ID
            AdFormat.INTERSTITIAL -> DEFAULT_UNITY_INTERSTITIAL_PLACEMENT_ID
            AdFormat.REWARDED -> DEFAULT_UNITY_REWARDED_PLACEMENT_ID
        }
        return raw.ifBlank { fallback }
    }

    /**
     * Resolves the effective runtime placement for Unity SDK calls without
     * rewriting configured placement names to unconfigured fallback IDs.
     */
    fun resolveEffectivePlacement(format: AdFormat, configuredPlacement: String? = null): String {
        return normalizeStandalonePlacement(
            configuredPlacement ?: defaultUnityPlacementForFormat(format),
            format
        )
    }

    fun markHeaderBiddingFallbackForFormat(format: AdFormat): String {
        when (format) {
            AdFormat.BANNER -> bannerNonBiddingFallbackActive = true
            AdFormat.INTERSTITIAL -> interstitialNonBiddingFallbackActive = true
            AdFormat.REWARDED -> rewardedNonBiddingFallbackActive = true
        }
        return resolveEffectivePlacement(format)
    }

    fun isHeaderBiddingPlacementId(placementId: String?): Boolean {
        val clean = placementId?.trim().orEmpty()
        return clean.startsWith("BP_", ignoreCase = true)
    }

    fun canInvokeStandaloneLoad(
        placementId: String?,
        adMarkup: String? = null,
        objectId: String? = null
    ): Boolean {
        if (!isHeaderBiddingPlacementId(placementId)) return true
        return !adMarkup.isNullOrBlank() && !objectId.isNullOrBlank()
    }

    fun isHeaderBiddingArgumentError(errorMessage: String?): Boolean {
        val msg = errorMessage?.lowercase().orEmpty()
        return msg.contains("admarkup") ||
            msg.contains("objectid") ||
            msg.contains("header bidding")
    }

    fun isNonRetryablePlacementMessage(errorMessage: String?): Boolean {
        val msg = errorMessage?.lowercase().orEmpty()
        return msg.contains("no placement configured") ||
            msg.contains("placement not found") ||
            msg.contains("invalid placement") ||
            isHeaderBiddingArgumentError(msg)
    }

    fun isNonRetryableLoadError(
        error: UnityAds.UnityAdsLoadError?,
        errorMessage: String?
    ): Boolean {
        return error == UnityAds.UnityAdsLoadError.INVALID_ARGUMENT ||
            error == UnityAds.UnityAdsLoadError.INITIALIZE_FAILED ||
            isNonRetryablePlacementMessage(errorMessage)
    }

    // Initialization & active flags
    @Volatile
    var isUnityAdsInitialized: Boolean = false
        private set

    @Volatile
    var isUnityAdsActive: Boolean = DEFAULT_UNITY_ADS_ENABLED
        private set

    @Volatile
    var activeUnityTestMode: Boolean = DEFAULT_UNITY_TEST_MODE
        private set

    @Volatile
    var activeUnityGameId: String = DEFAULT_UNITY_GAME_ID
        private set

    @Volatile
    var activeUnityBannerPlacementId: String = DEFAULT_UNITY_BANNER_PLACEMENT_ID
        private set

    @Volatile
    var activeUnityInterstitialPlacementId: String = DEFAULT_UNITY_INTERSTITIAL_PLACEMENT_ID
        private set

    @Volatile
    var activeUnityRewardedPlacementId: String = DEFAULT_UNITY_REWARDED_PLACEMENT_ID
        private set

    val activeBannerAdUnitId: String get() = activeUnityBannerPlacementId
    val activeInterstitialAdUnitId: String get() = activeUnityInterstitialPlacementId
    val activeRewardedAdUnitId: String get() = activeUnityRewardedPlacementId

    private val bannerRequestCounter = AtomicInteger(0)
    private val interstitialRequestCounter = AtomicInteger(0)
    private val rewardedRequestCounter = AtomicInteger(0)

    private val _isRewardedAdLoading = MutableStateFlow(false)
    val isRewardedAdLoading: StateFlow<Boolean> = _isRewardedAdLoading.asStateFlow()

    private val _unityRewardedStatus = MutableStateFlow(UnityRewardedAdStatus.READY)
    val unityRewardedStatus: StateFlow<UnityRewardedAdStatus> = _unityRewardedStatus.asStateFlow()

    private val _totalUnityRewardedAdsWatched = MutableStateFlow(0)
    val totalUnityRewardedAdsWatched: StateFlow<Int> = _totalUnityRewardedAdsWatched.asStateFlow()

    private val _totalUnityRewardedDiamondsEarned = MutableStateFlow(0)
    val totalUnityRewardedDiamondsEarned: StateFlow<Int> = _totalUnityRewardedDiamondsEarned.asStateFlow()

    private val _mediationState = MutableStateFlow(MediationTelemetryState())
    val mediationState: StateFlow<MediationTelemetryState> = _mediationState.asStateFlow()

    private val _lastInterstitialDecision = MutableStateFlow(
        MediatedAdDecision(
            network = AdNetwork.UNITY_ADS,
            format = AdFormat.INTERSTITIAL,
            unitOrPlacementId = DEFAULT_UNITY_INTERSTITIAL_PLACEMENT_ID
        )
    )
    val lastInterstitialDecision: StateFlow<MediatedAdDecision> = _lastInterstitialDecision.asStateFlow()

    private val _lastRewardedDecision = MutableStateFlow(
        MediatedAdDecision(
            network = AdNetwork.UNITY_ADS,
            format = AdFormat.REWARDED,
            unitOrPlacementId = DEFAULT_UNITY_REWARDED_PLACEMENT_ID
        )
    )
    val lastRewardedDecision: StateFlow<MediatedAdDecision> = _lastRewardedDecision.asStateFlow()

    private val _lastBannerDecision = MutableStateFlow(
        MediatedAdDecision(
            network = AdNetwork.UNITY_ADS,
            format = AdFormat.BANNER,
            unitOrPlacementId = DEFAULT_UNITY_BANNER_PLACEMENT_ID
        )
    )
    val lastBannerDecision: StateFlow<MediatedAdDecision> = _lastBannerDecision.asStateFlow()

    fun isRunningOnEmulator(): Boolean {
        return (android.os.Build.FINGERPRINT.startsWith("generic")
            || android.os.Build.FINGERPRINT.startsWith("unknown")
            || android.os.Build.MODEL.contains("google_sdk")
            || android.os.Build.MODEL.contains("Emulator")
            || android.os.Build.MODEL.contains("Android SDK built for")
            || android.os.Build.MANUFACTURER.contains("Genymotion")
            || (android.os.Build.BRAND.startsWith("generic") && android.os.Build.DEVICE.startsWith("generic"))
            || android.os.Build.PRODUCT.contains("sdk_gphone")
            || android.os.Build.PRODUCT.contains("google_sdk")
            || android.os.Build.HARDWARE.contains("goldfish")
            || android.os.Build.HARDWARE.contains("ranchu"))
    }

    /**
     * Loads persisted Unity Ads config from SharedPreferences, restoring the permanent
     * production defaults (800427608, BP_Banner_Android / BP_Interstitial_Android / BP_Rewarded_Android,
     * testMode = false, enabled = true) if empty or migrating legacy IDs.
     */
    fun loadSavedConfig(context: Context) {
        val appContext = context.applicationContext ?: context
        appContextRef = appContext
        val sp = appContext.getSharedPreferences(PREFS_UNITY_CONFIG, Context.MODE_PRIVATE)
        val rawGameId = sp.getString(KEY_GAME_ID, DEFAULT_UNITY_GAME_ID)
        val rawBanner = sp.getString(KEY_BANNER_ID, DEFAULT_UNITY_BANNER_PLACEMENT_ID)
        val rawInterstitial = sp.getString(KEY_INTERSTITIAL_ID, DEFAULT_UNITY_INTERSTITIAL_PLACEMENT_ID)
        val rawRewarded = sp.getString(KEY_REWARDED_ID, DEFAULT_UNITY_REWARDED_PLACEMENT_ID)

        val savedGameId = rawGameId?.trim().orEmpty().ifBlank { DEFAULT_UNITY_GAME_ID }
        val savedBanner = normalizeStandalonePlacement(rawBanner, AdFormat.BANNER)
        val savedInterstitial = normalizeStandalonePlacement(rawInterstitial, AdFormat.INTERSTITIAL)
        val savedRewarded = normalizeStandalonePlacement(rawRewarded, AdFormat.REWARDED)
        val savedTestMode = if (sessionTestModeOverride) true else sp.getBoolean(KEY_TEST_MODE, DEFAULT_UNITY_TEST_MODE)
        val savedEnabled = sp.getBoolean(KEY_ADS_ENABLED, DEFAULT_UNITY_ADS_ENABLED)

        activeUnityGameId = savedGameId
        activeUnityBannerPlacementId = savedBanner
        activeUnityInterstitialPlacementId = savedInterstitial
        activeUnityRewardedPlacementId = savedRewarded
        activeUnityTestMode = savedTestMode
        isUnityAdsActive = savedEnabled

        if (!sp.contains(KEY_GAME_ID) ||
            rawBanner != savedBanner ||
            rawInterstitial != savedInterstitial ||
            rawRewarded != savedRewarded
        ) {
            sp.edit()
                .putString(KEY_GAME_ID, savedGameId)
                .putString(KEY_BANNER_ID, savedBanner)
                .putString(KEY_INTERSTITIAL_ID, savedInterstitial)
                .putString(KEY_REWARDED_ID, savedRewarded)
                .putBoolean(KEY_TEST_MODE, DEFAULT_UNITY_TEST_MODE)
                .putBoolean(KEY_ADS_ENABLED, savedEnabled)
                .apply()
        }
    }

    /**
     * Applies Unity GDPR & Privacy consent metadata prior to initialization so
     * ad auctions do not block fills in India/global regions.
     */
    fun applyUnityPrivacyMetadata(context: Context) {
        try {
            val gdprMetaData = MetaData(context)
            gdprMetaData["gdpr.consent"] = true
            gdprMetaData.commit()

            val privacyMetaData = MetaData(context)
            privacyMetaData["privacy.consent"] = true
            privacyMetaData.commit()
        } catch (e: Throwable) {
            Log.w(TAG, "Unity privacy metadata note: ${e.message}")
        }
    }

    /**
     * Initializes real live Unity Ads SDK (Game ID: 800427608, testMode = false)
     * with GDPR/Privacy metadata and immediately preloads Interstitial & Rewarded placements.
     */
    fun initialize(
        context: Context,
        unityGameId: String = activeUnityGameId,
        testMode: Boolean = activeUnityTestMode
    ) {
        val appContext = context.applicationContext ?: context
        appContextRef = appContext
        loadSavedConfig(appContext)
        val resolvedGameId = unityGameId.trim().ifBlank { activeUnityGameId.ifBlank { DEFAULT_UNITY_GAME_ID } }
        val effectiveTestMode = if (sessionTestModeOverride) true else testMode
        activeUnityGameId = resolvedGameId
        activeUnityTestMode = effectiveTestMode
        if (!isUnityAdsActive) {
            syncTelemetry("Unity Ads paused by Admin config")
            return
        }
        initializeUnityAdsSdk(appContext, resolvedGameId, effectiveTestMode, forceReinit = false)
        syncTelemetry("Unity Ads Live Production (Game ID: $resolvedGameId, testMode=$effectiveTestMode) Initialized")
    }

    /**
     * Updates live Unity Ads config from WebView Admin Panel or native controls and persists to SharedPreferences.
     */
    fun updateConfig(
        context: Context,
        gameId: String?,
        bannerId: String?,
        interstitialId: String?,
        rewardedId: String?,
        testMode: Boolean,
        enabled: Boolean
    ) {
        val appContext = context.applicationContext ?: context
        appContextRef = appContext
        val cleanGameId = gameId?.trim().orEmpty().ifBlank { DEFAULT_UNITY_GAME_ID }
        val cleanBanner = normalizeStandalonePlacement(bannerId, AdFormat.BANNER)
        val cleanInterstitial = normalizeStandalonePlacement(interstitialId, AdFormat.INTERSTITIAL)
        val cleanRewarded = normalizeStandalonePlacement(rewardedId, AdFormat.REWARDED)
        val effectiveTestMode = if (sessionTestModeOverride) true else testMode

        val needsReinit = cleanGameId != activeUnityGameId || effectiveTestMode != activeUnityTestMode
        val bannerChanged = cleanBanner != activeUnityBannerPlacementId
        val interstitialChanged = cleanInterstitial != activeUnityInterstitialPlacementId
        val rewardedChanged = cleanRewarded != activeUnityRewardedPlacementId

        activeUnityGameId = cleanGameId
        activeUnityBannerPlacementId = cleanBanner
        activeUnityInterstitialPlacementId = cleanInterstitial
        activeUnityRewardedPlacementId = cleanRewarded
        activeUnityTestMode = effectiveTestMode
        isUnityAdsActive = enabled

        if (needsReinit || bannerChanged) {
            bannerNonBiddingFallbackActive = false
            bannerPlacementUnavailable = false
        }
        if (needsReinit || interstitialChanged) {
            interstitialNonBiddingFallbackActive = false
            interstitialPlacementUnavailable = false
        }
        if (needsReinit || rewardedChanged) {
            rewardedNonBiddingFallbackActive = false
            rewardedPlacementUnavailable = false
        }

        appContext.getSharedPreferences(PREFS_UNITY_CONFIG, Context.MODE_PRIVATE).edit()
            .putString(KEY_GAME_ID, cleanGameId)
            .putString(KEY_BANNER_ID, cleanBanner)
            .putString(KEY_INTERSTITIAL_ID, cleanInterstitial)
            .putString(KEY_REWARDED_ID, cleanRewarded)
            .putBoolean(KEY_TEST_MODE, testMode)
            .putBoolean(KEY_ADS_ENABLED, enabled)
            .apply()

        if (enabled) {
            if (needsReinit) {
                isUnityAdsInitialized = false
                isInterstitialReady = false
                isUnityInterstitialLoading = false
                isRewardedReady = false
                isUnityRewardedLoading = false
                interstitialRetryAttempt = 0
                rewardedRetryAttempt = 0
                initializeUnityAdsSdk(appContext, cleanGameId, effectiveTestMode, forceReinit = true)
            } else {
                if (interstitialChanged) {
                    isInterstitialReady = false
                    isUnityInterstitialLoading = false
                    interstitialRetryAttempt = 0
                }
                if (rewardedChanged) {
                    isRewardedReady = false
                    isUnityRewardedLoading = false
                    rewardedRetryAttempt = 0
                }
                if (!isInterstitialReady && !isUnityInterstitialLoading && !interstitialPlacementUnavailable) {
                    loadUnityInterstitial(cleanInterstitial)
                }
                if (!isRewardedReady && !isUnityRewardedLoading && !rewardedPlacementUnavailable) {
                    loadUnityRewarded(cleanRewarded)
                }
            }
        }
        syncTelemetry(
            "Unity Config Synced: Game=$cleanGameId | B=$cleanBanner | I=$cleanInterstitial | R=$cleanRewarded | testMode=$effectiveTestMode | enabled=$enabled"
        )
    }

    fun syncCredentialsFromConfig(
        config: AppConfig,
        context: Context? = null
    ) {
        val newGameId = config.unityGameId.trim().ifBlank { DEFAULT_UNITY_GAME_ID }
        val newBanner = normalizeStandalonePlacement(config.unityBannerPlacementId, AdFormat.BANNER)
        val newInterstitial = normalizeStandalonePlacement(config.unityInterstitialPlacementId, AdFormat.INTERSTITIAL)
        val newRewarded = normalizeStandalonePlacement(config.unityRewardedPlacementId, AdFormat.REWARDED)
        if (context != null) {
            updateConfig(
                context = context,
                gameId = newGameId,
                bannerId = newBanner,
                interstitialId = newInterstitial,
                rewardedId = newRewarded,
                testMode = config.unityTestMode,
                enabled = config.unityAdsEnabled
            )
        } else {
            val gameChanged = newGameId != activeUnityGameId
            val bannerChanged = newBanner != activeUnityBannerPlacementId
            val interstitialChanged = newInterstitial != activeUnityInterstitialPlacementId
            val rewardedChanged = newRewarded != activeUnityRewardedPlacementId

            activeUnityGameId = newGameId
            activeUnityBannerPlacementId = newBanner
            activeUnityInterstitialPlacementId = newInterstitial
            activeUnityRewardedPlacementId = newRewarded
            activeUnityTestMode = if (sessionTestModeOverride) true else config.unityTestMode
            isUnityAdsActive = config.unityAdsEnabled
            if (gameChanged || bannerChanged) {
                bannerNonBiddingFallbackActive = false
                bannerPlacementUnavailable = false
            }
            if (gameChanged || interstitialChanged) {
                interstitialNonBiddingFallbackActive = false
                interstitialPlacementUnavailable = false
            }
            if (gameChanged || rewardedChanged) {
                rewardedNonBiddingFallbackActive = false
                rewardedPlacementUnavailable = false
            }
            syncTelemetry("Room DB Synced: Unity Game ID=$activeUnityGameId | B=$newBanner | I=$newInterstitial | R=$newRewarded")
        }
    }

    private fun initializeUnityAdsSdk(
        context: Context,
        gameId: String = DEFAULT_UNITY_GAME_ID,
        testMode: Boolean = DEFAULT_UNITY_TEST_MODE,
        forceReinit: Boolean = false
    ) {
        val cleanGameId = gameId.trim().ifBlank { DEFAULT_UNITY_GAME_ID }
        val appContext = context.applicationContext ?: context
        appContextRef = appContext
        try {
            applyUnityPrivacyMetadata(appContext)
            if (!forceReinit && UnityAds.isInitialized) {
                isUnityAdsInitialized = true
                if (!isInterstitialReady && !isUnityInterstitialLoading) {
                    loadUnityInterstitial(activeUnityInterstitialPlacementId)
                }
                if (!isRewardedReady && !isUnityRewardedLoading) {
                    loadUnityRewarded(activeUnityRewardedPlacementId)
                }
                onUnityInitializedListener?.invoke()
                syncTelemetry("Unity Ads ($cleanGameId) Ready")
                return
            }

            UnityAds.initialize(
                appContext,
                cleanGameId,
                testMode,
                object : IUnityAdsInitializationListener {
                    override fun onInitializationComplete() {
                        Log.d(TAG, "Unity Ads Initialized (Game ID: $cleanGameId, testMode=$testMode)")
                        isUnityAdsInitialized = true
                        interstitialRetryAttempt = 0
                        rewardedRetryAttempt = 0
                        syncTelemetry("Unity Ads ($cleanGameId, testMode=$testMode) Live & Preloading Placements")
                        loadUnityInterstitial(activeUnityInterstitialPlacementId)
                        loadUnityRewarded(activeUnityRewardedPlacementId)
                        onUnityInitializedListener?.invoke()
                    }

                    override fun onInitializationFailed(
                        error: UnityAds.UnityAdsInitializationError?,
                        message: String?
                    ) {
                        Log.w(TAG, "Unity Ads Initialization Failed [$error]: $message")
                        isUnityAdsInitialized = false
                        syncTelemetry("Unity Ads Init Failed [$error]: $message")
                    }
                }
            )
        } catch (e: Throwable) {
            Log.e(TAG, "Unity Ads initialization exception: ${e.message}")
            isUnityAdsInitialized = false
            syncTelemetry("Unity Ads Init Exception: ${e.message}")
        }
    }

    /**
     * Smart Unlisted-APK Fill Protection:
     * When testMode = false hits NO_FILL twice in a row (common on unsigned/unlisted APKs),
     * switch to testMode = true for this session and re-initialize Unity Ads so the
     * official Unity Ads test player opens cleanly.
     */
    fun recordNoFillAndMaybeActivateSessionTestMode(context: Context? = appContextRef) {
        if (activeUnityTestMode || sessionTestModeOverride) return
        consecutiveNoFillCount += 1
        if (consecutiveNoFillCount < 2) return

        val ctx = context ?: appContextRef ?: return
        sessionTestModeOverride = true
        activeUnityTestMode = true
        isInterstitialReady = false
        isUnityInterstitialLoading = false
        isRewardedReady = false
        isUnityRewardedLoading = false
        interstitialRetryAttempt = 0
        rewardedRetryAttempt = 0
        cancelPendingRetries()

        Log.w(TAG, "2x NO_FILL in live mode — activating session testMode=true for unlisted APK playback")
        initializeUnityAdsSdk(ctx, activeUnityGameId, testMode = true, forceReinit = true)
        syncTelemetry("Unlisted APK Fill Protection: switched session to testMode=true")
    }

    private fun cancelInterstitialRetry() {
        interstitialRetryRunnable?.let { mainHandler?.removeCallbacks(it) }
        interstitialRetryRunnable = null
    }

    private fun cancelRewardedRetry() {
        rewardedRetryRunnable?.let { mainHandler?.removeCallbacks(it) }
        rewardedRetryRunnable = null
    }

    private fun cancelPendingRetries() {
        cancelInterstitialRetry()
        cancelRewardedRetry()
    }

    fun setUnityAdsEnabled(enabled: Boolean) {
        isUnityAdsActive = enabled
        syncTelemetry("Unity Ads ($activeUnityGameId) ${if (enabled) "ENABLED" else "DISABLED"}")
    }

    fun resetMediationCounters() {
        bannerRequestCounter.set(0)
        interstitialRequestCounter.set(0)
        rewardedRequestCounter.set(0)
        isUnityAdsActive = DEFAULT_UNITY_ADS_ENABLED
        activeUnityTestMode = if (sessionTestModeOverride) true else DEFAULT_UNITY_TEST_MODE
        syncTelemetry("Unity Ads counters & production state reset")
    }

    fun reportNetworkSuccess(network: AdNetwork, format: AdFormat) {
        consecutiveNoFillCount = 0
        syncTelemetry("Unity Ads served $format (${resolveEffectivePlacement(format)})")
    }

    fun reportNetworkFailure(network: AdNetwork, format: AdFormat, errorReason: String = "") {
        syncTelemetry("Unity Ads $format notice: $errorReason")
    }

    fun selectNextMediatedAd(
        format: AdFormat,
        unityPlacementId: String = defaultUnityPlacementForFormat(format)
    ): MediatedAdDecision {
        val counter = when (format) {
            AdFormat.BANNER -> bannerRequestCounter.incrementAndGet()
            AdFormat.INTERSTITIAL -> interstitialRequestCounter.incrementAndGet()
            AdFormat.REWARDED -> rewardedRequestCounter.incrementAndGet()
        }
        val cleanPlacement = normalizeStandalonePlacement(unityPlacementId, format)
        val note = "Unity Ads Live ($activeUnityGameId • $cleanPlacement • testMode=$activeUnityTestMode)"
        val decision = MediatedAdDecision(
            network = AdNetwork.UNITY_ADS,
            format = format,
            unitOrPlacementId = cleanPlacement,
            unityGameId = activeUnityGameId,
            requestNumber = counter,
            isFallback = false,
            statusNote = note
        )
        when (format) {
            AdFormat.BANNER -> _lastBannerDecision.value = decision
            AdFormat.INTERSTITIAL -> _lastInterstitialDecision.value = decision
            AdFormat.REWARDED -> _lastRewardedDecision.value = decision
        }
        syncTelemetry(note)
        return decision
    }

    private fun defaultUnityPlacementForFormat(format: AdFormat): String = when (format) {
        AdFormat.BANNER -> normalizeStandalonePlacement(activeUnityBannerPlacementId, AdFormat.BANNER)
        AdFormat.INTERSTITIAL -> normalizeStandalonePlacement(activeUnityInterstitialPlacementId, AdFormat.INTERSTITIAL)
        AdFormat.REWARDED -> normalizeStandalonePlacement(activeUnityRewardedPlacementId, AdFormat.REWARDED)
    }

    // =========================================================================
    // UNITY INTERSTITIAL (BP_Interstitial_Android)
    // =========================================================================

    fun loadInterstitial(
        context: Context,
        unityPlacementId: String = activeUnityInterstitialPlacementId
    ) {
        appContextRef = context.applicationContext ?: context
        if (!isUnityAdsActive) return
        if (!UnityAds.isInitialized) {
            initialize(context)
        }
        loadUnityInterstitial(unityPlacementId)
    }

    fun loadUnityInterstitial(
        placementId: String = activeUnityInterstitialPlacementId,
        adMarkup: String? = null,
        objectId: String? = null
    ) {
        if (!isUnityAdsActive || interstitialPlacementUnavailable) return
        val effectivePlacement = resolveEffectivePlacement(AdFormat.INTERSTITIAL, placementId)
        if (!canInvokeStandaloneLoad(effectivePlacement, adMarkup, objectId)) {
            markPlacementUnavailable(
                AdFormat.INTERSTITIAL,
                "$effectivePlacement requires Header Bidding adMarkup/objectId or a Waterfall placement"
            )
            Log.i(TAG, "Skipping standalone UnityAds.load for Header Bidding placement $effectivePlacement (adMarkup/objectId not supplied)")
            return
        }
        if (isInterstitialReady || isUnityInterstitialLoading) return

        try {
            if (!UnityAds.isInitialized) return
            cancelInterstitialRetry()
            isUnityInterstitialLoading = true

            val loadOptions = UnityAdsLoadOptions().apply {
                if (!objectId.isNullOrBlank()) setObjectId(objectId)
                if (!adMarkup.isNullOrBlank()) setAdMarkup(adMarkup)
            }

            UnityAds.load(
                effectivePlacement,
                loadOptions,
                object : IUnityAdsLoadListener {
                    override fun onUnityAdsAdLoaded(loadedPlacementId: String?) {
                        isUnityInterstitialLoading = false
                        isInterstitialReady = true
                        interstitialPlacementUnavailable = false
                        interstitialRetryAttempt = 0
                        reportNetworkSuccess(AdNetwork.UNITY_ADS, AdFormat.INTERSTITIAL)
                        Log.d(TAG, "Unity Ads Interstitial loaded: $loadedPlacementId")
                    }

                    override fun onUnityAdsFailedToLoad(
                        failedPlacementId: String?,
                        error: UnityAds.UnityAdsLoadError?,
                        message: String?
                    ) {
                        isUnityInterstitialLoading = false
                        isInterstitialReady = false
                        reportNetworkFailure(AdNetwork.UNITY_ADS, AdFormat.INTERSTITIAL, "$error: $message")
                        Log.w(TAG, "Unity Ads Interstitial failed to load [$failedPlacementId]: $error - $message")

                        if (isNonRetryableLoadError(error, message)) {
                            markPlacementUnavailable(
                                AdFormat.INTERSTITIAL,
                                "$effectivePlacement failed ($error: $message)"
                            )
                            Log.w(TAG, "Halting Unity Interstitial retries — configure a Waterfall Ad Unit in Unity Dashboard for $effectivePlacement")
                            return
                        }

                        if (error == UnityAds.UnityAdsLoadError.NO_FILL || message?.contains("NO_FILL", ignoreCase = true) == true) {
                            recordNoFillAndMaybeActivateSessionTestMode()
                        }

                        val delayMs = (BASE_RETRY_DELAY_MS shl interstitialRetryAttempt.coerceAtMost(3))
                            .coerceAtMost(MAX_RETRY_DELAY_MS)
                        interstitialRetryAttempt += 1
                        val retryTask = Runnable {
                            interstitialRetryRunnable = null
                            loadUnityInterstitial(activeUnityInterstitialPlacementId)
                        }
                        interstitialRetryRunnable = retryTask
                        mainHandler?.postDelayed(retryTask, delayMs)
                    }
                }
            )
        } catch (e: Throwable) {
            isUnityInterstitialLoading = false
            isInterstitialReady = false
            Log.w(TAG, "Unity Ads interstitial load exception: ${e.message}")
        }
    }

    fun triggerMilestoneInterstitial(
        context: Context,
        isVip: Boolean = false,
        milestoneName: String,
        unityPlacementId: String = activeUnityInterstitialPlacementId,
        onShowInterstitialFallback: (onDismiss: () -> Unit) -> Unit = { it() },
        onComplete: () -> Unit = {}
    ) {
        if (isVip || !isUnityAdsActive) {
            onComplete()
            return
        }
        val activity = context.findActivity()
        if (activity == null) {
            onComplete()
            return
        }
        val cleanPlacement = normalizeStandalonePlacement(unityPlacementId, AdFormat.INTERSTITIAL)
        selectNextMediatedAd(AdFormat.INTERSTITIAL, cleanPlacement)
        showUnityPrimaryInterstitial(
            activity = activity,
            placementId = cleanPlacement
        ) { _, _ ->
            onComplete()
        }
    }

    fun triggerNavigationInterstitial(
        activity: Activity,
        isVip: Boolean,
        unityPlacementId: String = activeUnityInterstitialPlacementId,
        onShowInterstitialFallback: (onDismiss: () -> Unit) -> Unit = { it() },
        onNavigate: () -> Unit
    ) {
        triggerMilestoneInterstitial(
            context = activity,
            isVip = isVip,
            milestoneName = "Tab Navigation",
            unityPlacementId = unityPlacementId,
            onShowInterstitialFallback = onShowInterstitialFallback,
            onComplete = onNavigate
        )
    }

    fun onTabSwitch(
        activity: Activity,
        isVip: Boolean,
        unityPlacementId: String = activeUnityInterstitialPlacementId
    ) {
        triggerNavigationInterstitial(activity, isVip, unityPlacementId) {}
    }

    fun showUnityPrimaryInterstitial(
        activity: Activity,
        placementId: String = activeUnityInterstitialPlacementId,
        onFinished: (shown: Boolean, errorMessage: String?) -> Unit
    ) {
        appContextRef = activity.applicationContext
        if (!isUnityAdsActive || interstitialPlacementUnavailable || activity.isFinishing || activity.isDestroyed) {
            onFinished(
                false,
                when {
                    !isUnityAdsActive -> "Unity Ads disabled"
                    interstitialPlacementUnavailable -> "Unity Interstitial placement unavailable"
                    else -> "Activity unavailable"
                }
            )
            return
        }
        val effectivePlacement = resolveEffectivePlacement(AdFormat.INTERSTITIAL, placementId)
        if (!isInterstitialReady && !canInvokeStandaloneLoad(effectivePlacement)) {
            markPlacementUnavailable(
                AdFormat.INTERSTITIAL,
                "$effectivePlacement requires Header Bidding adMarkup/objectId or a Waterfall placement"
            )
            onFinished(false, "Unity Interstitial placement requires Header Bidding markup or a Waterfall placement")
            return
        }
        selectNextMediatedAd(AdFormat.INTERSTITIAL, effectivePlacement)

        activity.runOnUiThread {
            try {
                if (!UnityAds.isInitialized) {
                    initialize(activity.applicationContext, activeUnityGameId, activeUnityTestMode)
                    onFinished(false, "Unity Ads initializing")
                    return@runOnUiThread
                }
                if (!isInterstitialReady) {
                    if (!interstitialPlacementUnavailable) {
                        loadUnityInterstitial(effectivePlacement)
                    }
                    onFinished(false, "Interstitial ad is loading")
                    return@runOnUiThread
                }
                UnityAds.show(
                    activity,
                    effectivePlacement,
                    UnityAdsShowOptions(),
                    object : IUnityAdsShowListener {
                        override fun onUnityAdsShowStart(shownPlacementId: String?) {
                            isInterstitialReady = false
                            reportNetworkSuccess(AdNetwork.UNITY_ADS, AdFormat.INTERSTITIAL)
                        }

                        override fun onUnityAdsShowClick(clickedPlacementId: String?) {}

                        override fun onUnityAdsShowComplete(
                            completedPlacementId: String?,
                            state: UnityAds.UnityAdsShowCompletionState?
                        ) {
                            isInterstitialReady = false
                            loadUnityInterstitial(activeUnityInterstitialPlacementId)
                            onFinished(true, null)
                        }

                        override fun onUnityAdsShowFailure(
                            failedPlacementId: String?,
                            error: UnityAds.UnityAdsShowError?,
                            message: String?
                        ) {
                            isInterstitialReady = false
                            reportNetworkFailure(AdNetwork.UNITY_ADS, AdFormat.INTERSTITIAL, "$error: $message")
                            loadUnityInterstitial(activeUnityInterstitialPlacementId)
                            onFinished(false, message ?: error?.name)
                        }
                    }
                )
            } catch (e: Throwable) {
                isInterstitialReady = false
                loadUnityInterstitial(activeUnityInterstitialPlacementId)
                onFinished(false, e.message)
            }
        }
    }

    // =========================================================================
    // UNITY REWARDED (BP_Rewarded_Android)
    // =========================================================================

    fun loadRewarded(
        context: Context,
        unityPlacementId: String = activeUnityRewardedPlacementId
    ) {
        appContextRef = context.applicationContext ?: context
        if (!isUnityAdsActive) return
        if (!UnityAds.isInitialized) {
            initialize(context)
        }
        loadUnityRewarded(unityPlacementId)
    }

    fun loadUnityRewarded(
        placementId: String = activeUnityRewardedPlacementId,
        adMarkup: String? = null,
        objectId: String? = null
    ) {
        if (!isUnityAdsActive || rewardedPlacementUnavailable) return
        val effectivePlacement = resolveEffectivePlacement(AdFormat.REWARDED, placementId)
        if (!canInvokeStandaloneLoad(effectivePlacement, adMarkup, objectId)) {
            markPlacementUnavailable(
                AdFormat.REWARDED,
                "$effectivePlacement requires Header Bidding adMarkup/objectId or a Waterfall placement"
            )
            _isRewardedAdLoading.value = false
            _unityRewardedStatus.value = UnityRewardedAdStatus.FALLBACK_ACTIVE
            val waitingCallback = pendingRewardedCallback
            if (waitingCallback != null) {
                clearPendingRewardedShow()
                waitingCallback.invoke(
                    false,
                    false,
                    "Unity Rewarded Ad Unit '$effectivePlacement' requires a standard Waterfall placement on Unity Dashboard"
                )
            }
            Log.i(TAG, "Skipping standalone UnityAds.load for Header Bidding placement $effectivePlacement (adMarkup/objectId not supplied)")
            return
        }
        if (isRewardedReady || isUnityRewardedLoading) return

        try {
            if (!UnityAds.isInitialized) return
            cancelRewardedRetry()
            isUnityRewardedLoading = true
            _isRewardedAdLoading.value = true

            val loadOptions = UnityAdsLoadOptions().apply {
                if (!objectId.isNullOrBlank()) setObjectId(objectId)
                if (!adMarkup.isNullOrBlank()) setAdMarkup(adMarkup)
            }

            UnityAds.load(
                effectivePlacement,
                loadOptions,
                object : IUnityAdsLoadListener {
                    override fun onUnityAdsAdLoaded(loadedPlacementId: String?) {
                        isUnityRewardedLoading = false
                        _isRewardedAdLoading.value = false
                        isRewardedReady = true
                        rewardedPlacementUnavailable = false
                        rewardedRetryAttempt = 0
                        _unityRewardedStatus.value = UnityRewardedAdStatus.READY
                        reportNetworkSuccess(AdNetwork.UNITY_ADS, AdFormat.REWARDED)
                        Log.d(TAG, "Unity Ads Rewarded loaded: $loadedPlacementId")

                        // Auto-show if user tapped Watch Rewarded Ad while preload was in flight
                        val waitingActivity = pendingRewardedActivityRef?.get()
                        val waitingCallback = pendingRewardedCallback
                        val waitingPlacement = pendingRewardedPlacement
                        if (waitingActivity != null && waitingCallback != null && !waitingActivity.isFinishing && !waitingActivity.isDestroyed) {
                            clearPendingRewardedShow()
                            showUnityPrimaryRewarded(waitingActivity, waitingPlacement, waitingCallback)
                        }
                    }

                    override fun onUnityAdsFailedToLoad(
                        failedPlacementId: String?,
                        error: UnityAds.UnityAdsLoadError?,
                        message: String?
                    ) {
                        isUnityRewardedLoading = false
                        _isRewardedAdLoading.value = false
                        isRewardedReady = false
                        _unityRewardedStatus.value = UnityRewardedAdStatus.FALLBACK_ACTIVE
                        reportNetworkFailure(AdNetwork.UNITY_ADS, AdFormat.REWARDED, "$error: $message")
                        Log.w(TAG, "Unity Ads Rewarded failed to load [$failedPlacementId]: $error - $message")

                        if (isNonRetryableLoadError(error, message)) {
                            markPlacementUnavailable(
                                AdFormat.REWARDED,
                                "$effectivePlacement failed ($error: $message)"
                            )
                            val waitingCallback = pendingRewardedCallback
                            if (waitingCallback != null) {
                                clearPendingRewardedShow()
                                waitingCallback.invoke(
                                    false,
                                    false,
                                    "Unity Rewarded Ad Unit '$effectivePlacement' requires a standard Waterfall placement on Unity Dashboard"
                                )
                            }
                            Log.w(TAG, "Halting Unity Rewarded retries — configure a Waterfall Ad Unit in Unity Dashboard for $effectivePlacement")
                            return
                        }

                        if (error == UnityAds.UnityAdsLoadError.NO_FILL || message?.contains("NO_FILL", ignoreCase = true) == true) {
                            recordNoFillAndMaybeActivateSessionTestMode()
                        }

                        val delayMs = (BASE_RETRY_DELAY_MS shl rewardedRetryAttempt.coerceAtMost(3))
                            .coerceAtMost(MAX_RETRY_DELAY_MS)
                        rewardedRetryAttempt += 1
                        val retryTask = Runnable {
                            rewardedRetryRunnable = null
                            loadUnityRewarded(activeUnityRewardedPlacementId)
                        }
                        rewardedRetryRunnable = retryTask
                        mainHandler?.postDelayed(retryTask, delayMs)
                    }
                }
            )
        } catch (e: Throwable) {
            isUnityRewardedLoading = false
            _isRewardedAdLoading.value = false
            isRewardedReady = false
            Log.w(TAG, "Unity Ads rewarded load exception: ${e.message}")
        }
    }

    private fun clearPendingRewardedShow() {
        pendingRewardedTimeoutRunnable?.let { mainHandler?.removeCallbacks(it) }
        pendingRewardedTimeoutRunnable = null
        pendingRewardedActivityRef = null
        pendingRewardedCallback = null
    }

    fun showRewardedAd(
        activity: Activity,
        unityPlacementId: String = activeUnityRewardedPlacementId,
        onUserEarnedReward: () -> Unit,
        onFallbackSimulation: () -> Unit = {}
    ) {
        showUnityPrimaryRewarded(
            activity = activity,
            placementId = unityPlacementId
        ) { completed, _, _ ->
            if (completed) {
                onUserEarnedReward()
            } else {
                onFallbackSimulation()
            }
        }
    }

    fun showUnityRewardedAd(
        activity: Activity,
        unityPlacementId: String = activeUnityRewardedPlacementId,
        bonusDiamonds: Int = MonetizationConstants.REWARDED_AD_DIAMOND_REWARD,
        onUserEarnedReward: () -> Unit,
        onFallbackSimulation: () -> Unit = {}
    ) {
        showUnityPrimaryRewarded(
            activity = activity,
            placementId = unityPlacementId
        ) { completed, _, _ ->
            if (completed) {
                onUserEarnedReward()
            } else {
                onFallbackSimulation()
            }
        }
    }

    fun recordUnityRewardedDiamondGrant(diamonds: Int = MonetizationConstants.REWARDED_AD_DIAMOND_REWARD) {
        _totalUnityRewardedAdsWatched.value += 1
        _totalUnityRewardedDiamondsEarned.value += diamonds.coerceAtLeast(1)
        _unityRewardedStatus.value = UnityRewardedAdStatus.REWARD_GRANTED
    }

    /**
     * Real Unity Ads Rewarded (`BP_Rewarded_Android`, Game ID `800427608`):
     * Never blocks behind `isVip`. Grants reward strictly when UnityAdsShowCompletionState.COMPLETED fires.
     * Automatically preloads the next rewarded ad after every completion or failure.
     */
    fun showUnityPrimaryRewarded(
        activity: Activity,
        placementId: String = activeUnityRewardedPlacementId,
        onResult: (completed: Boolean, skipped: Boolean, errorMessage: String?) -> Unit
    ) {
        appContextRef = activity.applicationContext
        if (!isUnityAdsActive || rewardedPlacementUnavailable || activity.isFinishing || activity.isDestroyed) {
            onResult(
                false,
                false,
                when {
                    !isUnityAdsActive -> "Unity Ads disabled"
                    rewardedPlacementUnavailable -> "Unity Rewarded placement requires a standard Waterfall Ad Unit in Unity Dashboard"
                    else -> "Activity unavailable"
                }
            )
            return
        }
        val effectivePlacement = resolveEffectivePlacement(AdFormat.REWARDED, placementId)
        if (!isRewardedReady && !canInvokeStandaloneLoad(effectivePlacement)) {
            markPlacementUnavailable(
                AdFormat.REWARDED,
                "$effectivePlacement requires Header Bidding adMarkup/objectId or a Waterfall placement"
            )
            onResult(
                false,
                false,
                "Unity Rewarded Ad Unit '$effectivePlacement' requires a standard Waterfall placement on Unity Dashboard"
            )
            return
        }
        selectNextMediatedAd(AdFormat.REWARDED, effectivePlacement)

        activity.runOnUiThread {
            try {
                if (!UnityAds.isInitialized) {
                    clearPendingRewardedShow()
                    pendingRewardedActivityRef = WeakReference(activity)
                    pendingRewardedPlacement = effectivePlacement
                    pendingRewardedCallback = onResult
                    val timeoutTask = Runnable {
                        val cb = pendingRewardedCallback
                        clearPendingRewardedShow()
                        cb?.invoke(false, false, "Unity Ads initializing, please retry in a moment")
                    }
                    pendingRewardedTimeoutRunnable = timeoutTask
                    mainHandler?.postDelayed(timeoutTask, PENDING_REWARDED_SHOW_WINDOW_MS)
                    initialize(activity.applicationContext, activeUnityGameId, activeUnityTestMode)
                    return@runOnUiThread
                }

                if (!isRewardedReady) {
                    clearPendingRewardedShow()
                    pendingRewardedActivityRef = WeakReference(activity)
                    pendingRewardedPlacement = effectivePlacement
                    pendingRewardedCallback = onResult
                    val timeoutTask = Runnable {
                        val cb = pendingRewardedCallback
                        clearPendingRewardedShow()
                        cb?.invoke(false, false, "Rewarded ad is loading, please tap again in a few seconds")
                    }
                    pendingRewardedTimeoutRunnable = timeoutTask
                    mainHandler?.postDelayed(timeoutTask, PENDING_REWARDED_SHOW_WINDOW_MS)
                    loadUnityRewarded(effectivePlacement)
                    return@runOnUiThread
                }

                clearPendingRewardedShow()
                UnityAds.show(
                    activity,
                    effectivePlacement,
                    UnityAdsShowOptions(),
                    object : IUnityAdsShowListener {
                        override fun onUnityAdsShowStart(shownPlacementId: String?) {
                            isRewardedReady = false
                            _unityRewardedStatus.value = UnityRewardedAdStatus.PLAYING
                            reportNetworkSuccess(AdNetwork.UNITY_ADS, AdFormat.REWARDED)
                        }

                        override fun onUnityAdsShowClick(clickedPlacementId: String?) {}

                        override fun onUnityAdsShowComplete(
                            completedPlacementId: String?,
                            state: UnityAds.UnityAdsShowCompletionState?
                        ) {
                            isRewardedReady = false
                            loadUnityRewarded(activeUnityRewardedPlacementId)
                            if (state == UnityAds.UnityAdsShowCompletionState.COMPLETED) {
                                _unityRewardedStatus.value = UnityRewardedAdStatus.REWARD_GRANTED
                                recordUnityRewardedDiamondGrant(MonetizationConstants.REWARDED_AD_DIAMOND_REWARD)
                                onResult(true, false, null)
                            } else {
                                _unityRewardedStatus.value = UnityRewardedAdStatus.READY
                                onResult(false, true, null)
                            }
                        }

                        override fun onUnityAdsShowFailure(
                            failedPlacementId: String?,
                            error: UnityAds.UnityAdsShowError?,
                            message: String?
                        ) {
                            isRewardedReady = false
                            _unityRewardedStatus.value = UnityRewardedAdStatus.FALLBACK_ACTIVE
                            reportNetworkFailure(AdNetwork.UNITY_ADS, AdFormat.REWARDED, "$error: $message")
                            loadUnityRewarded(activeUnityRewardedPlacementId)
                            onResult(false, false, message ?: error?.name ?: "Unity rewarded ad unavailable")
                        }
                    }
                )
            } catch (e: Throwable) {
                isRewardedReady = false
                loadUnityRewarded(activeUnityRewardedPlacementId)
                onResult(false, false, e.message ?: "Unity rewarded ad unavailable")
            }
        }
    }

    private fun syncTelemetry(logMessage: String) {
        _mediationState.value = MediationTelemetryState(
            isUnityAdsInitialized = isUnityAdsInitialized,
            isUnityAdsActive = isUnityAdsActive,
            unityTestMode = activeUnityTestMode,
            unityGameId = activeUnityGameId,
            unityBannerPlacementId = activeUnityBannerPlacementId,
            unityInterstitialPlacementId = activeUnityInterstitialPlacementId,
            unityRewardedPlacementId = activeUnityRewardedPlacementId,
            bannerRequestsServed = bannerRequestCounter.get(),
            interstitialRequestsServed = interstitialRequestCounter.get(),
            rewardedRequestsServed = rewardedRequestCounter.get(),
            lastBannerNetwork = _lastBannerDecision.value.network,
            lastInterstitialNetwork = _lastInterstitialDecision.value.network,
            lastRewardedNetwork = _lastRewardedDecision.value.network,
            lastMediationLog = logMessage
        )
    }
}
