package com.example.ui.components

import android.app.Activity
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CardGiftcard
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.monetization.AdManager

/**
 * Pure Unity Ads Dock (Game ID: 800427608, testMode = false):
 * 1) Rewarded Ad Trigger Strip (BP_Rewarded_Android)
 * 2) Native Unity Banner Ad (BP_Banner_Android)
 */
@Composable
fun UniversalMediatedAdDock(
    isVip: Boolean,
    unityBannerPlacementId: String = AdManager.activeUnityBannerPlacementId.ifBlank { AdManager.DEFAULT_UNITY_BANNER_PLACEMENT_ID },
    unityRewardedPlacementId: String = AdManager.activeUnityRewardedPlacementId.ifBlank { AdManager.DEFAULT_UNITY_REWARDED_PLACEMENT_ID },
    featureLabel: String = "ViralBoost AI",
    onRewardEarned: (diamonds: Int, coins: Int) -> Unit = { _, _ -> },
    onUpgradeClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val mediationState by AdManager.mediationState.collectAsState()
    if (isVip || !mediationState.isUnityAdsActive) return

    val context = LocalContext.current
    val resolvedUnityGameId = mediationState.unityGameId.ifBlank { AdManager.DEFAULT_UNITY_GAME_ID }
    val resolvedUnityRewardedId = unityRewardedPlacementId.ifBlank { AdManager.DEFAULT_UNITY_REWARDED_PLACEMENT_ID }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xFF080C18))
            .testTag("universal_mediated_ad_dock")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(
                    Brush.horizontalGradient(
                        listOf(Color(0xFF141E38), Color(0xFF1E1438))
                    )
                )
                .border(1.dp, Color(0xFF10B981).copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                .clickable {
                    val activity = context as? Activity
                    if (activity != null) {
                        AdManager.showUnityPrimaryRewarded(
                            activity = activity,
                            placementId = resolvedUnityRewardedId
                        ) { completed, skipped, err ->
                            when {
                                completed -> {
                                    DiamondRewardParticleController.triggerDiamondRewardBurst(
                                        diamondsEarned = 5,
                                        coinsEarned = 15,
                                        taskLabel = "$featureLabel Rewarded Ad"
                                    )
                                    onRewardEarned(5, 15)
                                    Toast.makeText(
                                        context,
                                        "🎉 +5 💎 Diamonds & +15 🪙 Coins Credited! ($featureLabel)",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                                skipped -> {
                                    Toast.makeText(
                                        context,
                                        "Watch the full Unity Ad to earn +5 💎 Diamonds.",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                                else -> {
                                    Toast.makeText(
                                        context,
                                        err ?: "Unity Rewarded Ad loading, please try again shortly.",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    }
                }
                .padding(horizontal = 10.dp, vertical = 6.dp)
                .testTag("universal_rewarded_ad_trigger_bar"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.CardGiftcard,
                    contentDescription = "Rewarded Ad Bonus",
                    tint = Color(0xFF10B981),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Column {
                    Text(
                        text = "🎁 Watch Rewarded Ad • Earn +5 💎 & +15 🪙",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Unity Ads ($resolvedUnityRewardedId) • Game ID: $resolvedUnityGameId",
                        color = Color(0xFF94A3B8),
                        fontSize = 9.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            Surface(
                color = Color(0xFF10B981),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.testTag("universal_rewarded_ad_trigger_button")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayCircle,
                        contentDescription = null,
                        tint = Color(0xFF052E16),
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "WATCH AD",
                        color = Color(0xFF052E16),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Black
                    )
                }
            }
        }

        BannerAdView(
            isVip = isVip,
            unityBannerPlacementId = unityBannerPlacementId,
            unityGameId = resolvedUnityGameId
        )
    }
}

@Composable
fun rememberMediatedInterstitialTrigger(
    isVip: Boolean,
    unityInterstitialPlacementId: String = AdManager.activeUnityInterstitialPlacementId.ifBlank { AdManager.DEFAULT_UNITY_INTERSTITIAL_PLACEMENT_ID }
): (actionName: String, onComplete: () -> Unit) -> Unit {
    val context = LocalContext.current
    return remember(context, isVip, unityInterstitialPlacementId) {
        { actionName: String, onComplete: () -> Unit ->
            if (isVip) {
                onComplete()
            } else {
                AdManager.triggerMilestoneInterstitial(
                    context = context,
                    isVip = false,
                    milestoneName = actionName,
                    unityPlacementId = unityInterstitialPlacementId,
                    onComplete = onComplete
                )
            }
        }
    }
}
