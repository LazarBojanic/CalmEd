package com.calmed.calmedtics.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import calmedtics.shared.generated.resources.Res
import calmedtics.shared.generated.resources.no_internet_connection
import calmedtics.shared.generated.resources.retry
import calmedtics.shared.generated.resources.service_unavailable_error
import calmedtics.shared.generated.resources.use_offline_mode
import org.jetbrains.compose.resources.stringResource

@Composable
fun VideoErrorOverlay(
	offline: Boolean,
	onRetry: () -> Unit,
	modifier: Modifier = Modifier,
	onOpenOffline: (() -> Unit)? = null,
) {
	Box(
		modifier = modifier
			.fillMaxSize()
			.background(Color.Black.copy(alpha = 0.82f))
			.padding(24.dp),
		contentAlignment = Alignment.Center,
	) {
		Column(
			modifier = Modifier.fillMaxWidth(),
			horizontalAlignment = Alignment.CenterHorizontally,
			verticalArrangement = Arrangement.spacedBy(12.dp),
		) {
			Icon(
				imageVector = Icons.Default.ErrorOutline,
				contentDescription = null,
				tint = Color.White,
				modifier = Modifier.size(40.dp),
			)
			Text(
				text = if (offline) {
					stringResource(Res.string.no_internet_connection)
				} else {
					stringResource(Res.string.service_unavailable_error)
				},
				color = Color.White,
				textAlign = TextAlign.Center,
				fontSize = 15.sp,
			)
			AppButton(
				text = stringResource(Res.string.retry),
				onClick = onRetry,
			)
			if (offline && onOpenOffline != null) {
				SecondaryButton(
					text = stringResource(Res.string.use_offline_mode),
					onClick = onOpenOffline,
				)
			}
		}
	}
}
