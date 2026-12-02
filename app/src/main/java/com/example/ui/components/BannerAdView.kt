package com.example.ui.components

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.monetization.AdFormat
import com.example.monetization.AdManager
import com.example.monetization.AdNetwork
import com.example.monetization.MonetizationConstants
import com.example.monetization.findActivity
import com.example.ui.theme.GoldAccent
import com.example.ui.theme.NeonCyan
import com.unity3d.services.banners.BannerErrorInfo
import com.unity3d.services.banners.BannerView
import com.unity3d.services.banners.UnityBannerSize

@Composable
fun BannerAdView(
    isVip: Boolean,
    unityBannerPlacementId: String = AdManager.activeUnityBannerPlacementId,
    unityGameId: String = AdManager.activeUnityGameId,
    modifier: Modifier = Modifier
) {
    val mediationState by AdManager.mediationState.collectAsState()
    // 100% Ad-Free for VIP Creators or when disabled or placement unavailable
    if (isVip || !mediationState.isUnityAdsActive || AdManager.isPlacementUnavailable(AdFormat.BANNER)) return

    val context = LocalContext.current
    val isPreview = LocalInspectionMode.current

    val resolvedUnityGameId = unityGameId.trim().ifBlank {
        mediationState.unityGameId.ifBlank { MonetizationConstants.UNITY_GAME_ID }
    }
    val resolvedUnityBannerPlacement = AdManager.resolveEffectivePlacement(
        AdFormat.BANNER,
        unityBannerPlacementId.ifBlank { mediationState.unityBannerPlacementId }
    )
    if (!AdManager.canInvokeStandaloneLoad(resolvedUnityBannerPlacement)) {
        AdManager.markPlacementUnavailable(
            AdFormat.BANNER,
            "$resolvedUnityBannerPlacement requires Header Bidding adMarkup/objectId or a Waterfall placement"
        )
        return
    }

    var reloadTick by remember { mutableIntStateOf(0) }
    var unityBannerLoaded by remember { mutableStateOf(false) }

    LaunchedEffect(resolvedUnityGameId, mediationState.unityTestMode) {
        if (!isPreview) {
            AdManager.initialize(context, resolvedUnityGameId, mediationState.unityTestMode)
        }
    }

    val activity = context.findActivity()
    Box(
        modifier = modifier
            .fillMaxWidth()
            .testTag("unity_banner_container")
            .padding(horizontal = 12.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        if (isPreview || activity == null) {
            UnityBannerPlaceholderBox(
                unityPlacementId = resolvedUnityBannerPlacement,
                unityGameId = resolvedUnityGameId,
                onReload = { reloadTick++ }
            )
        } else {
            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (unityBannerLoaded) 50.dp else 0.dp)
                    .testTag("unity_banner_android_view"),
                factory = { ctx ->
                    val hostActivity = ctx.findActivity() ?: activity
                    BannerView(
                        hostActivity,
                        resolvedUnityBannerPlacement,
                        UnityBannerSize(320, 50)
                    ).apply {
                        visibility = View.GONE
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                        listener = object : BannerView.IListener {
                            override fun onBannerLoaded(bannerAdView: BannerView?) {
                                unityBannerLoaded = true
                                bannerAdView?.visibility = View.VISIBLE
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
                                unityBannerLoaded = false
                                bannerAdView?.visibility = View.GONE
                                val errMsg = errorInfo?.errorMessage.orEmpty()
                                AdManager.reportNetworkFailure(
                                    AdNetwork.UNITY_ADS,
                                    AdFormat.BANNER,
                                    errMsg.ifBlank { "Unity Banner load failed" }
                                )
                                if (AdManager.isNonRetryablePlacementMessage(errMsg)) {
                                    AdManager.markPlacementUnavailable(AdFormat.BANNER, errMsg)
                                } else if (errMsg.contains("NO_FILL", ignoreCase = true)) {
                                    AdManager.recordNoFillAndMaybeActivateSessionTestMode(context.applicationContext)
                                }
                            }

                            override fun onBannerLeftApplication(bannerAdView: BannerView?) {}
                        }
                        try {
                            load()
                        } catch (e: Throwable) {
                            unityBannerLoaded = false
                            visibility = View.GONE
                            AdManager.reportNetworkFailure(AdNetwork.UNITY_ADS, AdFormat.BANNER, e.message ?: "load exception")
                        }
                    }
                },
                update = { banner ->
                    banner.visibility = if (unityBannerLoaded) View.VISIBLE else View.GONE
                }
            )
        }
    }
}

@Composable
private fun UnityBannerPlaceholderBox(
    unityPlacementId: String = MonetizationConstants.UNITY_BANNER_PLACEMENT_ID,
    unityGameId: String = MonetizationConstants.UNITY_GAME_ID,
    onReload: () -> Unit = {}
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
            .testTag("fallback_banner_box")
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, NeonCyan.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
            .clickable { onReload() }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = "Unity Ads Banner",
                tint = GoldAccent,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.padding(start = 8.dp)) {
                Text(
                    text = "SPONSORED • Unity Ads ($unityPlacementId)",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Unity Ads [$unityGameId] • Placement: $unityPlacementId",
                    fontSize = 9.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(modifier = Modifier.width(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Default.Sync,
                contentDescription = "Refresh Banner",
                tint = NeonCyan,
                modifier = Modifier.size(13.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color(0xFF00C853))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = "Unity Ad",
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
        }
    }
}
