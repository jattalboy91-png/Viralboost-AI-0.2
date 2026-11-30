package com.example.monetization

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import com.example.data.local.AppConfig
import com.unity3d.ads.IUnityAdsInitializationListener
import com.unity3d.ads.IUnityAdsLoadListener
import com.unity3d.ads.IUnityAdsShowListener
import com.unity3d.ads.UnityAds
import com.unity3d.ads.UnityAdsShowOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    // Unity Ads placement readiness & loading guards
    @Volatile
    private var isUnityInterstitialLoaded = false

    @Volatile
    private var isUnityInterstitialLoading = false

    @Volatile
    private var lastInterstitialFailedAtMs = 0L

    @Volatile
    private var isUnityRewardedLoaded = false

    @Volatile
    private var isUnityRewardedLoading = false

    @Volatile
    private var lastRewardedFailedAtMs = 0L

    private const val LOAD_FAILURE_BACKOFF_MS = 10_000L

    fun isUnityInterstitialReady(): Boolean = isUnityInterstitialLoaded
    fun isUnityRewardedReady(): Boolean = isUnityRewardedLoaded

    /**
     * Header-bidding placements (prefixed with `BP_`) require server-side auction `adMarkup` + `objectId`
     * from a mediation SDK (e.g. LevelPlay/MAX). Standalone UnityAds SDK calls without `adMarkup`
     * fail with `Header bidding load invocation failed: adMarkup is missing; objectId is missing`.
     * Normalize `BP_*` values to standard standalone non-bidding placements automatically.
     */
    fun normalizeStandalonePlacement(placementId: String?, format: AdFormat): String {
        val raw = placementId?.trim().orEmpty()
        val fallback = when (format) {
            AdFormat.BANNER -> DEFAULT_UNITY_BANNER_PLACEMENT_ID
            AdFormat.INTERSTITIAL -> DEFAULT_UNITY_INTERSTITIAL_PLACEMENT_ID
            AdFormat.REWARDED -> DEFAULT_UNITY_REWARDED_PLACEMENT_ID
        }
        if (raw.isBlank()) return fallback
        return when {
            raw.equals("BP_Banner_Android", ignoreCase = true) -> DEFAULT_UNITY_BANNER_PLACEMENT_ID
            raw.equals("BP_Interstitial_Android", ignoreCase = true) -> DEFAULT_UNITY_INTERSTITIAL_PLACEMENT_ID
            raw.equals("BP_Rewarded_Android", ignoreCase = true) -> DEFAULT_UNITY_REWARDED_PLACEMENT_ID
            raw.startsWith("BP_", ignoreCase = true) -> raw.substring(3).trim().ifBlank { fallback }
            else -> raw
        }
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

    // Live production Unity Ads credentials (persisted in SharedPreferences & Room DB with permanent fallbacks)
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
     * production defaults (800427608, Banner_Android / Interstitial_Android / Rewarded_Android,
     * testMode = false, enabled = true) if empty or migrating legacy BP_* bidding IDs.
     */
    fun loadSavedConfig(context: Context) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_UNITY_CONFIG, Context.MODE_PRIVATE)
        val rawGameId = sp.getString(KEY_GAME_ID, DEFAULT_UNITY_GAME_ID)
        val rawBanner = sp.getString(KEY_BANNER_ID, DEFAULT_UNITY_BANNER_PLACEMENT_ID)
        val rawInterstitial = sp.getString(KEY_INTERSTITIAL_ID, DEFAULT_UNITY_INTERSTITIAL_PLACEMENT_ID)
        val rawRewarded = sp.getString(KEY_REWARDED_ID, DEFAULT_UNITY_REWARDED_PLACEMENT_ID)

        val savedGameId = rawGameId?.trim().orEmpty().ifBlank { DEFAULT_UNITY_GAME_ID }
        val savedBanner = normalizeStandalonePlacement(rawBanner, AdFormat.BANNER)
        val savedInterstitial = normalizeStandalonePlacement(rawInterstitial, AdFormat.INTERSTITIAL)
        val savedRewarded = normalizeStandalonePlacement(rawRewarded, AdFormat.REWARDED)
        val savedTestMode = sp.getBoolean(KEY_TEST_MODE, DEFAULT_UNITY_TEST_MODE)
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
                .putBoolean(KEY_TEST_MODE, savedTestMode)
                .putBoolean(KEY_ADS_ENABLED, savedEnabled)
                .apply()
        }
    }

    /**
     * Initializes real live Unity Ads SDK (Game ID: 800427608, testMode = false)
     * and immediately preloads Interstitial & Rewarded placements.
     */
    fun initialize(
        context: Context,
        unityGameId: String = activeUnityGameId,
        testMode: Boolean = activeUnityTestMode
    ) {
        val appContext = context.applicationContext ?: context
        loadSavedConfig(appContext)
        val resolvedGameId = unityGameId.trim().ifBlank { activeUnityGameId.ifBlank { DEFAULT_UNITY_GAME_ID } }
        activeUnityGameId = resolvedGameId
        activeUnityTestMode = testMode
        if (!isUnityAdsActive) {
            syncTelemetry("Unity Ads paused by Admin config")
            return
        }
        initializeUnityAdsSdk(appContext, resolvedGameId, testMode)
        syncTelemetry("Unity Ads Live Production (Game ID: $resolvedGameId, testMode=$testMode) Initialized")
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
        val cleanGameId = gameId?.trim().orEmpty().ifBlank { DEFAULT_UNITY_GAME_ID }
        val cleanBanner = normalizeStandalonePlacement(bannerId, AdFormat.BANNER)
        val cleanInterstitial = normalizeStandalonePlacement(interstitialId, AdFormat.INTERSTITIAL)
        val cleanRewarded = normalizeStandalonePlacement(rewardedId, AdFormat.REWARDED)

        val needsReinit = cleanGameId != activeUnityGameId || testMode != activeUnityTestMode
        val interstitialChanged = cleanInterstitial != activeUnityInterstitialPlacementId
        val rewardedChanged = cleanRewarded != activeUnityRewardedPlacementId

        activeUnityGameId = cleanGameId
        activeUnityBannerPlacementId = cleanBanner
        activeUnityInterstitialPlacementId = cleanInterstitial
        activeUnityRewardedPlacementId = cleanRewarded
        activeUnityTestMode = testMode
        isUnityAdsActive = enabled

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
                isUnityInterstitialLoaded = false
                isUnityInterstitialLoading = false
                isUnityRewardedLoaded = false
                isUnityRewardedLoading = false
                initializeUnityAdsSdk(appContext, cleanGameId, testMode)
            } else {
                if (interstitialChanged) {
                    isUnityInterstitialLoaded = false
                    isUnityInterstitialLoading = false
                    lastInterstitialFailedAtMs = 0L
                }
                if (rewardedChanged) {
                    isUnityRewardedLoaded = false
                    isUnityRewardedLoading = false
                    lastRewardedFailedAtMs = 0L
                }
                if (!isUnityInterstitialLoaded && !isUnityInterstitialLoading) {
                    loadUnityInterstitial(cleanInterstitial)
                }
                if (!isUnityRewardedLoaded && !isUnityRewardedLoading) {
                    loadUnityRewarded(cleanRewarded)
                }
            }
        }
        syncTelemetry(
            "Unity Config Synced: Game=$cleanGameId | B=$cleanBanner | I=$cleanInterstitial | R=$cleanRewarded | testMode=$testMode | enabled=$enabled"
        )
    }

    /**
     * Dynamically syncs Unity Ads credentials stored in the local Room Database (AppConfig).
     */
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
            activeUnityGameId = newGameId
            activeUnityBannerPlacementId = newBanner
            activeUnityInterstitialPlacementId = newInterstitial
            activeUnityRewardedPlacementId = newRewarded
            activeUnityTestMode = config.unityTestMode
            isUnityAdsActive = config.unityAdsEnabled
            syncTelemetry("Room DB Synced: Unity Game ID=$activeUnityGameId | B=$newBanner | I=$newInterstitial | R=$newRewarded")
        }
    }

    private fun initializeUnityAdsSdk(
        context: Context,
        gameId: String = DEFAULT_UNITY_GAME_ID,
        testMode: Boolean = DEFAULT_UNITY_TEST_MODE
    ) {
        val cleanGameId = gameId.trim().ifBlank { DEFAULT_UNITY_GAME_ID }
        try {
            if (UnityAds.isInitialized) {
                isUnityAdsInitialized = true
                if (!isUnityInterstitialLoaded && !isUnityInterstitialLoading) {
                    loadUnityInterstitial(activeUnityInterstitialPlacementId)
                }
                if (!isUnityRewardedLoaded && !isUnityRewardedLoading) {
                    loadUnityRewarded(activeUnityRewardedPlacementId)
                }
                syncTelemetry("Unity Ads ($cleanGameId) Ready")
                return
            }

            UnityAds.initialize(
                context,
                cleanGameId,
                testMode,
                object : IUnityAdsInitializationListener {
                    override fun onInitializationComplete() {
                        Log.d(TAG, "Unity Ads Initialized (Game ID: $cleanGameId, testMode=$testMode)")
                        isUnityAdsInitialized = true
                        syncTelemetry("Unity Ads ($cleanGameId) Live & Preloading Placements")
                        loadUnityInterstitial(activeUnityInterstitialPlacementId)
                        loadUnityRewarded(activeUnityRewardedPlacementId)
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

    fun setUnityAdsEnabled(enabled: Boolean) {
        isUnityAdsActive = enabled
        syncTelemetry("Unity Ads ($activeUnityGameId) ${if (enabled) "ENABLED" else "DISABLED"}")
    }

    fun resetMediationCounters() {
        bannerRequestCounter.set(0)
        interstitialRequestCounter.set(0)
        rewardedRequestCounter.set(0)
        isUnityAdsActive = DEFAULT_UNITY_ADS_ENABLED
        activeUnityTestMode = DEFAULT_UNITY_TEST_MODE
        syncTelemetry("Unity Ads counters & production state reset")
    }

    fun reportNetworkSuccess(network: AdNetwork, format: AdFormat) {
        syncTelemetry("Unity Ads served $format (${defaultUnityPlacementForFormat(format)})")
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
    // UNITY INTERSTITIAL (Interstitial_Android)
    // =========================================================================

    fun loadInterstitial(
        context: Context,
        unityPlacementId: String = activeUnityInterstitialPlacementId
    ) {
        if (!isUnityAdsActive) return
        if (!UnityAds.isInitialized) {
            initialize(context)
        }
        loadUnityInterstitial(unityPlacementId)
    }

    fun loadUnityInterstitial(
        placementId: String = activeUnityInterstitialPlacementId
    ) {
        if (!isUnityAdsActive) return
        val cleanPlacement = normalizeStandalonePlacement(placementId, AdFormat.INTERSTITIAL)
        val now = System.currentTimeMillis()
        if (isUnityInterstitialLoaded || isUnityInterstitialLoading) return
        if (lastInterstitialFailedAtMs > 0L && now - lastInterstitialFailedAtMs < LOAD_FAILURE_BACKOFF_MS) return

        try {
            if (!UnityAds.isInitialized) return
            isUnityInterstitialLoading = true
            UnityAds.load(
                cleanPlacement,
                com.unity3d.ads.UnityAdsLoadOptions(),
                object : IUnityAdsLoadListener {
                    override fun onUnityAdsAdLoaded(placementId: String?) {
                        isUnityInterstitialLoading = false
                        isUnityInterstitialLoaded = true
                        lastInterstitialFailedAtMs = 0L
                        reportNetworkSuccess(AdNetwork.UNITY_ADS, AdFormat.INTERSTITIAL)
                        Log.d(TAG, "Unity Ads Interstitial loaded: $placementId")
                    }

                    override fun onUnityAdsFailedToLoad(
                        placementId: String?,
                        error: UnityAds.UnityAdsLoadError?,
                        message: String?
                    ) {
                        isUnityInterstitialLoading = false
                        isUnityInterstitialLoaded = false
                        lastInterstitialFailedAtMs = System.currentTimeMillis()
                        reportNetworkFailure(AdNetwork.UNITY_ADS, AdFormat.INTERSTITIAL, "$error: $message")
                        Log.w(TAG, "Unity Ads Interstitial failed to load [$placementId]: $error - $message")
                    }
                }
            )
        } catch (e: Throwable) {
            isUnityInterstitialLoading = false
            lastInterstitialFailedAtMs = System.currentTimeMillis()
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
        if (!isUnityAdsActive || activity.isFinishing || activity.isDestroyed) {
            onFinished(false, if (!isUnityAdsActive) "Unity Ads disabled" else "Activity unavailable")
            return
        }
        val cleanPlacement = normalizeStandalonePlacement(placementId, AdFormat.INTERSTITIAL)
        selectNextMediatedAd(AdFormat.INTERSTITIAL, cleanPlacement)

        activity.runOnUiThread {
            try {
                if (!UnityAds.isInitialized) {
                    initialize(activity.applicationContext, activeUnityGameId, activeUnityTestMode)
                    onFinished(false, "Unity Ads initializing")
                    return@runOnUiThread
                }
                if (!isUnityInterstitialLoaded) {
                    loadUnityInterstitial(cleanPlacement)
                    onFinished(false, "Interstitial ad is loading")
                    return@runOnUiThread
                }
                UnityAds.show(
                    activity,
                    cleanPlacement,
                    UnityAdsShowOptions(),
                    object : IUnityAdsShowListener {
                        override fun onUnityAdsShowStart(placementId: String?) {
                            isUnityInterstitialLoaded = false
                            reportNetworkSuccess(AdNetwork.UNITY_ADS, AdFormat.INTERSTITIAL)
                        }

                        override fun onUnityAdsShowClick(placementId: String?) {}

                        override fun onUnityAdsShowComplete(
                            placementId: String?,
                            state: UnityAds.UnityAdsShowCompletionState?
                        ) {
                            isUnityInterstitialLoaded = false
                            loadUnityInterstitial(cleanPlacement)
                            onFinished(true, null)
                        }

                        override fun onUnityAdsShowFailure(
                            placementId: String?,
                            error: UnityAds.UnityAdsShowError?,
                            message: String?
                        ) {
                            isUnityInterstitialLoaded = false
                            reportNetworkFailure(AdNetwork.UNITY_ADS, AdFormat.INTERSTITIAL, "$error: $message")
                            loadUnityInterstitial(cleanPlacement)
                            onFinished(false, message ?: error?.name)
                        }
                    }
                )
            } catch (e: Throwable) {
                isUnityInterstitialLoaded = false
                loadUnityInterstitial(cleanPlacement)
                onFinished(false, e.message)
            }
        }
    }

    // =========================================================================
    // UNITY REWARDED (Rewarded_Android)
    // =========================================================================

    fun loadRewarded(
        context: Context,
        unityPlacementId: String = activeUnityRewardedPlacementId
    ) {
        if (!isUnityAdsActive) return
        if (!UnityAds.isInitialized) {
            initialize(context)
        }
        loadUnityRewarded(unityPlacementId)
    }

    fun loadUnityRewarded(
        placementId: String = activeUnityRewardedPlacementId
    ) {
        if (!isUnityAdsActive) return
        val cleanPlacement = normalizeStandalonePlacement(placementId, AdFormat.REWARDED)
        val now = System.currentTimeMillis()
        if (isUnityRewardedLoaded || isUnityRewardedLoading) return
        if (lastRewardedFailedAtMs > 0L && now - lastRewardedFailedAtMs < LOAD_FAILURE_BACKOFF_MS) return

        try {
            if (!UnityAds.isInitialized) return
            isUnityRewardedLoading = true
            _isRewardedAdLoading.value = true
            UnityAds.load(
                cleanPlacement,
                com.unity3d.ads.UnityAdsLoadOptions(),
                object : IUnityAdsLoadListener {
                    override fun onUnityAdsAdLoaded(placementId: String?) {
                        isUnityRewardedLoading = false
                        _isRewardedAdLoading.value = false
                        isUnityRewardedLoaded = true
                        lastRewardedFailedAtMs = 0L
                        _unityRewardedStatus.value = UnityRewardedAdStatus.READY
                        reportNetworkSuccess(AdNetwork.UNITY_ADS, AdFormat.REWARDED)
                        Log.d(TAG, "Unity Ads Rewarded loaded: $placementId")
                    }

                    override fun onUnityAdsFailedToLoad(
                        placementId: String?,
                        error: UnityAds.UnityAdsLoadError?,
                        message: String?
                    ) {
                        isUnityRewardedLoading = false
                        _isRewardedAdLoading.value = false
                        isUnityRewardedLoaded = false
                        lastRewardedFailedAtMs = System.currentTimeMillis()
                        _unityRewardedStatus.value = UnityRewardedAdStatus.FALLBACK_ACTIVE
                        reportNetworkFailure(AdNetwork.UNITY_ADS, AdFormat.REWARDED, "$error: $message")
                        Log.w(TAG, "Unity Ads Rewarded failed to load [$placementId]: $error - $message")
                    }
                }
            )
        } catch (e: Throwable) {
            isUnityRewardedLoading = false
            _isRewardedAdLoading.value = false
            lastRewardedFailedAtMs = System.currentTimeMillis()
            Log.w(TAG, "Unity Ads rewarded load exception: ${e.message}")
        }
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
     * Real Unity Ads Rewarded (`Rewarded_Android`, Game ID `800427608`, testMode = false):
     * Grants reward strictly when UnityAdsShowCompletionState.COMPLETED fires.
     * Automatically preloads the next rewarded ad after every completion or failure.
     */
    fun showUnityPrimaryRewarded(
        activity: Activity,
        placementId: String = activeUnityRewardedPlacementId,
        onResult: (completed: Boolean, skipped: Boolean, errorMessage: String?) -> Unit
    ) {
        if (!isUnityAdsActive || activity.isFinishing || activity.isDestroyed) {
            onResult(false, false, if (!isUnityAdsActive) "Unity Ads disabled" else "Activity unavailable")
            return
        }
        val cleanPlacement = normalizeStandalonePlacement(placementId, AdFormat.REWARDED)
        selectNextMediatedAd(AdFormat.REWARDED, cleanPlacement)

        activity.runOnUiThread {
            try {
                if (!UnityAds.isInitialized) {
                    initialize(activity.applicationContext, activeUnityGameId, activeUnityTestMode)
                    onResult(false, false, "Unity Ads initializing, please retry in a moment")
                    return@runOnUiThread
                }
                if (!isUnityRewardedLoaded) {
                    loadUnityRewarded(cleanPlacement)
                    onResult(false, false, "Rewarded ad is loading, please tap again in a few seconds")
                    return@runOnUiThread
                }
                UnityAds.show(
                    activity,
                    cleanPlacement,
                    UnityAdsShowOptions(),
                    object : IUnityAdsShowListener {
                        override fun onUnityAdsShowStart(placementId: String?) {
                            isUnityRewardedLoaded = false
                            _unityRewardedStatus.value = UnityRewardedAdStatus.PLAYING
                            reportNetworkSuccess(AdNetwork.UNITY_ADS, AdFormat.REWARDED)
                        }

                        override fun onUnityAdsShowClick(placementId: String?) {}

                        override fun onUnityAdsShowComplete(
                            placementId: String?,
                            state: UnityAds.UnityAdsShowCompletionState?
                        ) {
                            isUnityRewardedLoaded = false
                            loadUnityRewarded(cleanPlacement)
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
                            placementId: String?,
                            error: UnityAds.UnityAdsShowError?,
                            message: String?
                        ) {
                            isUnityRewardedLoaded = false
                            _unityRewardedStatus.value = UnityRewardedAdStatus.FALLBACK_ACTIVE
                            reportNetworkFailure(AdNetwork.UNITY_ADS, AdFormat.REWARDED, "$error: $message")
                            loadUnityRewarded(cleanPlacement)
                            onResult(false, false, message ?: error?.name ?: "Unity rewarded ad unavailable")
                        }
                    }
                )
            } catch (e: Throwable) {
                isUnityRewardedLoaded = false
                loadUnityRewarded(cleanPlacement)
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
