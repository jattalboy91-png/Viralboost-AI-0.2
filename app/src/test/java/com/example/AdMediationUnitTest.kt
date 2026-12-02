package com.example

import com.example.monetization.AdFormat
import com.example.monetization.AdManager
import com.example.monetization.AdNetwork
import com.example.monetization.MonetizationConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdMediationUnitTest {

    @Test
    fun verifyPureUnityAdsCredentialsAndLiveConfig() {
        // 1. Verify exact Unity Ads Live Production credentials (BP_* placements)
        assertEquals("800427608", MonetizationConstants.UNITY_GAME_ID)
        assertEquals("BP_Banner_Android", MonetizationConstants.UNITY_BANNER_PLACEMENT_ID)
        assertEquals("BP_Interstitial_Android", MonetizationConstants.UNITY_INTERSTITIAL_PLACEMENT_ID)
        assertEquals("BP_Rewarded_Android", MonetizationConstants.UNITY_REWARDED_PLACEMENT_ID)
        assertEquals(false, MonetizationConstants.UNITY_TEST_MODE)
        assertTrue(MonetizationConstants.UNITY_ADS_ENABLED)

        // 1b. Verify blank placements default to BP_* primary placements while explicit Waterfall IDs are preserved
        assertEquals("BP_Banner_Android", AdManager.normalizeStandalonePlacement("", AdFormat.BANNER))
        assertEquals("BP_Interstitial_Android", AdManager.normalizeStandalonePlacement(null, AdFormat.INTERSTITIAL))
        assertEquals("BP_Rewarded_Android", AdManager.normalizeStandalonePlacement("   ", AdFormat.REWARDED))
        assertEquals("Banner_Android", AdManager.normalizeStandalonePlacement("Banner_Android", AdFormat.BANNER))
        assertEquals("Interstitial_Android", AdManager.normalizeStandalonePlacement("Interstitial_Android", AdFormat.INTERSTITIAL))
        assertEquals("Rewarded_Android", AdManager.normalizeStandalonePlacement("Rewarded_Android", AdFormat.REWARDED))

        // 2. Reset telemetry counters and verify Unity Ads is exclusively active
        AdManager.resetMediationCounters()
        assertTrue(AdManager.isUnityAdsActive)
        assertEquals(false, AdManager.activeUnityTestMode)

        // 3. Banner, Interstitial, and Rewarded decisions strictly select Unity Ads
        val bannerDecision = AdManager.selectNextMediatedAd(AdFormat.BANNER)
        assertEquals(AdNetwork.UNITY_ADS, bannerDecision.network)
        assertEquals("800427608", bannerDecision.unityGameId)
        assertEquals("BP_Banner_Android", bannerDecision.unitOrPlacementId)

        val interstitialDecision = AdManager.selectNextMediatedAd(AdFormat.INTERSTITIAL)
        assertEquals(AdNetwork.UNITY_ADS, interstitialDecision.network)
        assertEquals("800427608", interstitialDecision.unityGameId)
        assertEquals("BP_Interstitial_Android", interstitialDecision.unitOrPlacementId)

        val rewardedDecision = AdManager.selectNextMediatedAd(AdFormat.REWARDED)
        assertEquals(AdNetwork.UNITY_ADS, rewardedDecision.network)
        assertEquals("800427608", rewardedDecision.unityGameId)
        assertEquals("BP_Rewarded_Android", rewardedDecision.unitOrPlacementId)

        // 4. Pausing Unity Ads updates live state cleanly and restoring resumes active state
        AdManager.setUnityAdsEnabled(false)
        assertEquals(false, AdManager.isUnityAdsActive)
        AdManager.setUnityAdsEnabled(true)
        assertTrue(AdManager.isUnityAdsActive)

        AdManager.resetMediationCounters()
    }

    @Test
    fun verifyDynamicRoomDbUnityConfigSyncAndFallback() {
        val defaultConfig = com.example.data.local.AppConfig()
        assertEquals("800427608", defaultConfig.unityGameId)
        assertEquals("BP_Banner_Android", defaultConfig.unityBannerPlacementId)
        assertEquals("BP_Interstitial_Android", defaultConfig.unityInterstitialPlacementId)
        assertEquals("BP_Rewarded_Android", defaultConfig.unityRewardedPlacementId)
        assertEquals(false, defaultConfig.unityTestMode)
        assertTrue(defaultConfig.unityAdsEnabled)

        // Simulate owner editing and saving custom Unity Ads credentials in Admin Panel -> Room DB
        val customConfig = defaultConfig.copy(
            unityGameId = "900555111",
            unityBannerPlacementId = "Custom_Banner_Placement",
            unityInterstitialPlacementId = "Custom_Interstitial_Placement",
            unityRewardedPlacementId = "Custom_Rewarded_Placement",
            unityTestMode = false,
            unityAdsEnabled = true
        )
        AdManager.syncCredentialsFromConfig(customConfig, null)
        AdManager.resetMediationCounters()

        assertEquals("900555111", AdManager.activeUnityGameId)
        assertEquals("Custom_Banner_Placement", AdManager.activeUnityBannerPlacementId)
        assertEquals("Custom_Interstitial_Placement", AdManager.activeUnityInterstitialPlacementId)
        assertEquals("Custom_Rewarded_Placement", AdManager.activeUnityRewardedPlacementId)

        val unityBannerDecision = AdManager.selectNextMediatedAd(AdFormat.BANNER)
        assertEquals(AdNetwork.UNITY_ADS, unityBannerDecision.network)
        assertEquals("900555111", unityBannerDecision.unityGameId)
        assertEquals("Custom_Banner_Placement", unityBannerDecision.unitOrPlacementId)

        val unityInterstitialDecision = AdManager.selectNextMediatedAd(AdFormat.INTERSTITIAL)
        assertEquals(AdNetwork.UNITY_ADS, unityInterstitialDecision.network)
        assertEquals("900555111", unityInterstitialDecision.unityGameId)
        assertEquals("Custom_Interstitial_Placement", unityInterstitialDecision.unitOrPlacementId)

        val unityRewardedDecision = AdManager.selectNextMediatedAd(AdFormat.REWARDED)
        assertEquals(AdNetwork.UNITY_ADS, unityRewardedDecision.network)
        assertEquals("900555111", unityRewardedDecision.unityGameId)
        assertEquals("Custom_Rewarded_Placement", unityRewardedDecision.unitOrPlacementId)

        // Restore default config
        AdManager.syncCredentialsFromConfig(defaultConfig, null)
        AdManager.resetMediationCounters()
    }

    @Test
    fun verifyMaterial3DynamicThemeSwitcherTogglesDarkAndLightMode() {
        // Default theme mode is Dark
        com.example.ui.theme.ThemeController.setDarkMode(true, null)
        assertTrue(com.example.ui.theme.ThemeController.isDarkMode)
        assertTrue(com.example.ui.theme.ThemeController.isDarkModeFlow.value)
        assertEquals(com.example.ui.theme.AppThemeMode.DARK, com.example.ui.theme.ThemeController.currentMode)
        assertEquals(com.example.ui.theme.PureDarkBackground, com.example.ui.theme.DarkBackground)

        // Toggle to Light mode
        com.example.ui.theme.ThemeController.toggleTheme(null)
        assertEquals(false, com.example.ui.theme.ThemeController.isDarkMode)
        assertEquals(false, com.example.ui.theme.ThemeController.isDarkModeFlow.value)
        assertEquals(com.example.ui.theme.AppThemeMode.LIGHT, com.example.ui.theme.ThemeController.currentMode)
        assertEquals(com.example.ui.theme.LightBackground, com.example.ui.theme.DarkBackground)

        // Toggle back to Dark mode
        com.example.ui.theme.ThemeController.toggleTheme(null)
        assertTrue(com.example.ui.theme.ThemeController.isDarkMode)
        assertTrue(com.example.ui.theme.ThemeController.isDarkModeFlow.value)
        assertEquals(com.example.ui.theme.AppThemeMode.DARK, com.example.ui.theme.ThemeController.currentMode)
        assertEquals(com.example.ui.theme.PureDarkBackground, com.example.ui.theme.DarkBackground)
    }

    @Test
    fun verifyUnityAdsRewardedDiamondGrantFlow() {
        val initialWatched = AdManager.totalUnityRewardedAdsWatched.value
        val initialDiamonds = AdManager.totalUnityRewardedDiamondsEarned.value

        AdManager.recordUnityRewardedDiamondGrant(5)

        assertEquals(initialWatched + 1, AdManager.totalUnityRewardedAdsWatched.value)
        assertEquals(initialDiamonds + 5, AdManager.totalUnityRewardedDiamondsEarned.value)
        assertEquals(
            com.example.monetization.UnityRewardedAdStatus.REWARD_GRANTED,
            AdManager.unityRewardedStatus.value
        )
    }

    @Test
    fun verifySocialShareHelperPayloads() {
        val aiShareText = com.example.util.SocialShareHelper.buildAiContentShareText(
            platform = "Instagram Reels",
            format = "Viral 60s Script",
            hook = "Stop scrolling right now!",
            bodyCaption = "Here is the 3-step blueprint.",
            callToAction = "Comment VIRAL below!",
            hashtags = listOf("#ViralBoostAI", "#ReelsGrowth")
        )
        assertTrue(aiShareText.contains("Instagram Reels"))
        assertTrue(aiShareText.contains("Stop scrolling right now!"))
        assertTrue(aiShareText.contains("#ViralBoostAI #ReelsGrowth"))

        val streakShareText = com.example.util.SocialShareHelper.buildStreakMilestoneShareText(
            streakDays = 7,
            nextMilestone = 14,
            milestoneBonus = 20,
            dailyReward = 2,
            username = "CreatorPro"
        )
        assertTrue(streakShareText.contains("7-Day Creator Streak Unlocked"))
        assertTrue(streakShareText.contains("CreatorPro"))
        assertTrue(streakShareText.contains("Next Milestone: Day 14 (+20 💎 Bonus)"))
    }

    @Test
    fun verifyNonRetryablePlacementErrorGuardAndConfigReset() {
        val defaultConfig = com.example.data.local.AppConfig()
        AdManager.syncCredentialsFromConfig(defaultConfig, null)

        // Verify header bidding & unconfigured placement error detection
        assertTrue(AdManager.isHeaderBiddingPlacementId("BP_Banner_Android"))
        assertTrue(AdManager.isHeaderBiddingPlacementId("BP_Interstitial_Android"))
        assertTrue(AdManager.isHeaderBiddingPlacementId("BP_Rewarded_Android"))
        assertEquals(false, AdManager.isHeaderBiddingPlacementId("Waterfall_Rewarded_Android"))
        assertEquals(false, AdManager.canInvokeStandaloneLoad("BP_Rewarded_Android", null, null))
        assertTrue(AdManager.canInvokeStandaloneLoad("BP_Rewarded_Android", "markup_payload", "obj_123"))
        assertTrue(AdManager.canInvokeStandaloneLoad("Waterfall_Rewarded_Android", null, null))

        assertTrue(
            AdManager.isNonRetryablePlacementMessage(
                "Header bidding load invocation failed: adMarkup is missing; objectId is missing"
            )
        )
        assertTrue(
            AdManager.isNonRetryableLoadError(
                com.unity3d.ads.UnityAds.UnityAdsLoadError.INVALID_ARGUMENT,
                "Load invocation failed: No placement configured for id: Interstitial_Android"
            )
        )
        assertEquals(
            false,
            AdManager.isNonRetryableLoadError(
                com.unity3d.ads.UnityAds.UnityAdsLoadError.NO_FILL,
                "No fill"
            )
        )

        // Marking a placement unavailable halts retries for that format
        AdManager.markPlacementUnavailable(AdFormat.INTERSTITIAL, "No placement configured")
        AdManager.markPlacementUnavailable(AdFormat.REWARDED, "No placement configured")
        AdManager.markPlacementUnavailable(AdFormat.BANNER, "No placement configured")
        assertTrue(AdManager.isPlacementUnavailable(AdFormat.INTERSTITIAL))
        assertTrue(AdManager.isPlacementUnavailable(AdFormat.REWARDED))
        assertTrue(AdManager.isPlacementUnavailable(AdFormat.BANNER))

        // Updating placement IDs in config clears the unavailable guard for that format
        val updatedConfig = defaultConfig.copy(
            unityBannerPlacementId = "Waterfall_Banner_Android",
            unityInterstitialPlacementId = "Waterfall_Interstitial_Android",
            unityRewardedPlacementId = "Waterfall_Rewarded_Android"
        )
        AdManager.syncCredentialsFromConfig(updatedConfig, null)
        assertEquals(false, AdManager.isPlacementUnavailable(AdFormat.INTERSTITIAL))
        assertEquals(false, AdManager.isPlacementUnavailable(AdFormat.REWARDED))
        assertEquals(false, AdManager.isPlacementUnavailable(AdFormat.BANNER))

        // Restore defaults
        AdManager.syncCredentialsFromConfig(defaultConfig, null)
    }
}
