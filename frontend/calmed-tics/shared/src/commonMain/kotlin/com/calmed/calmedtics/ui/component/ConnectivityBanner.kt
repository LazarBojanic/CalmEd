package com.calmed.calmedtics.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import calmedtics.shared.generated.resources.Res
import calmedtics.shared.generated.resources.no_internet_short
import com.calmed.calmedtics.util.ConnectivityMonitor
import com.calmed.calmedtics.util.NetworkType
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

private const val BANNER_VISIBLE_MS = 4_000L
private const val BANNER_DELAY_MS = 2_000L
@Composable
fun ConnectivityBanner(
	modifier: Modifier = Modifier,
	monitor: ConnectivityMonitor = koinInject(),
) {
	val network by monitor.network.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
	var visible by remember { mutableStateOf(false) }

	LaunchedEffect(network) {
		visible = false

		if (network == NetworkType.None) {
			delay(BANNER_DELAY_MS)

			visible = true
			delay(BANNER_VISIBLE_MS)
			visible = false
		}
	}

	AnimatedVisibility(
		visible = visible && network == NetworkType.None,
		modifier = modifier,
	) {
		Surface(
			modifier = Modifier
				.clip(RoundedCornerShape(50))
				.clickable { visible = false },
			color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.96f),
			contentColor = MaterialTheme.colorScheme.onErrorContainer,
			tonalElevation = 4.dp,
			shadowElevation = 4.dp,
		) {
			Row(
				modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
				verticalAlignment = Alignment.CenterVertically,
			) {
				Icon(
					imageVector = Icons.Default.CloudOff,
					contentDescription = null,
					modifier = Modifier.size(18.dp),
				)
				Spacer(modifier = Modifier.width(8.dp))
				Text(
					text = stringResource(Res.string.no_internet_short),
					fontSize = 13.sp,
					fontWeight = FontWeight.Medium,
				)
			}
		}
	}
}
