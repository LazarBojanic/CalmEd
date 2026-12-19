package com.calmed.calmedtics.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import com.calmed.calmedtics.theme.appBackgroundGradient
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.calmed.calmedtics.appBaseUrl
import com.calmed.calmedtics.model.dto.request.UserInfoTicsUpdateDto
import com.calmed.calmedtics.model.joined.UserInfoTicsJoined
import com.calmed.calmedtics.model.joined.UserJoined
import com.calmed.calmedtics.model.raw.TicFrequency
import com.calmed.calmedtics.model.raw.TicType
import com.calmed.calmedtics.ui.component.AppButton
import com.calmed.calmedtics.ui.component.TextField
import com.calmed.calmedtics.ui.component.TimeSlider
import com.calmed.calmedtics.util.decodeImage
import com.calmed.calmedtics.viewmodel.SessionViewModel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import calmedtics.shared.generated.resources.Res
import calmedtics.shared.generated.resources.account_info
import calmedtics.shared.generated.resources.age
import calmedtics.shared.generated.resources.cancel
import calmedtics.shared.generated.resources.tic_duration_question
import calmedtics.shared.generated.resources.tic_duration_0_1
import calmedtics.shared.generated.resources.tic_duration_1_3
import calmedtics.shared.generated.resources.tic_duration_3_plus
import calmedtics.shared.generated.resources.danger_zone
import calmedtics.shared.generated.resources.delete_account
import calmedtics.shared.generated.resources.delete_account_message
import calmedtics.shared.generated.resources.delete_confirm_hint
import calmedtics.shared.generated.resources.delete_confirm_word
import calmedtics.shared.generated.resources.deleting
import calmedtics.shared.generated.resources.delete
import calmedtics.shared.generated.resources.refund_policy
import calmedtics.shared.generated.resources.selected_profile_photo
import calmedtics.shared.generated.resources.choose_profile_photo
import calmedtics.shared.generated.resources.session_delete_account_failed
import calmedtics.shared.generated.resources.condition_info
import calmedtics.shared.generated.resources.download_quality
import calmedtics.shared.generated.resources.download_quality_description
import calmedtics.shared.generated.resources.edit_condition_info
import calmedtics.shared.generated.resources.edit_personal_details
import calmedtics.shared.generated.resources.edit_profile
import calmedtics.shared.generated.resources.email_label
import calmedtics.shared.generated.resources.error_prefix
import calmedtics.shared.generated.resources.evening_reminder_label
import calmedtics.shared.generated.resources.frequency_daily
import calmedtics.shared.generated.resources.frequency_moderate
import calmedtics.shared.generated.resources.frequency_rare
import calmedtics.shared.generated.resources.goal
import calmedtics.shared.generated.resources.goal_label
import calmedtics.shared.generated.resources.help_support
import calmedtics.shared.generated.resources.loading
import calmedtics.shared.generated.resources.logout
import calmedtics.shared.generated.resources.morning_evening
import calmedtics.shared.generated.resources.morning_reminder_label
import calmedtics.shared.generated.resources.personal_details
import calmedtics.shared.generated.resources.preferred_name
import calmedtics.shared.generated.resources.privacy_policy
import calmedtics.shared.generated.resources.profile_error
import calmedtics.shared.generated.resources.reminders
import calmedtics.shared.generated.resources.retry
import calmedtics.shared.generated.resources.save
import calmedtics.shared.generated.resources.saving
import calmedtics.shared.generated.resources.stress_level
import calmedtics.shared.generated.resources.stress_value
import calmedtics.shared.generated.resources.support
import calmedtics.shared.generated.resources.terms
import calmedtics.shared.generated.resources.tics_both
import calmedtics.shared.generated.resources.tics_frequency
import calmedtics.shared.generated.resources.tics_motor
import calmedtics.shared.generated.resources.tics_type
import calmedtics.shared.generated.resources.tics_vocal
import calmedtics.shared.generated.resources.username
import calmedtics.shared.generated.resources.video_settings
import calmedtics.shared.generated.resources.keep_screen_awake
import calmedtics.shared.generated.resources.download_wifi_only
import calmedtics.shared.generated.resources.download_wifi_only_description
import com.calmed.calmedtics.model.raw.TicDuration
import com.calmed.calmedtics.ui.component.profile.InfoRow
import com.calmed.calmedtics.ui.component.profile.InfoSection
import com.calmed.calmedtics.ui.component.profile.ProfileHeader
import com.calmed.calmedtics.ui.component.profile.ProfileRadioOptionRow
import com.calmed.calmedtics.ui.component.profile.SettingsRow
import com.calmed.calmedtics.video.VideoQuality
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.calmed.calmedtics.reminders.ReminderAccess
import com.calmed.calmedtics.reminders.ReminderAccessController
import com.calmed.calmedtics.reminders.rememberReminderPermissionRequest
import calmedtics.shared.generated.resources.keep_reminders_off
import calmedtics.shared.generated.resources.notifications_disabled_warning
import calmedtics.shared.generated.resources.open_notification_settings
import com.calmed.calmedtics.repository.ProgressRepository
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.flowOf
import calmedtics.shared.generated.resources.pending_progress_logout_info

@Composable
fun ProfileScreen(
	user: UserJoined?,
	userInfo: UserInfoTicsJoined?,
	onLogout: () -> Unit,
	onAccountDeleted: () -> Unit = {},
	onHelpSupportClick: () -> Unit = {},
	onPrivacyPolicyClick: () -> Unit = {},
	onTermsClick: () -> Unit = {},
	onRefundPolicyClick: () -> Unit = {},
	appSettings: com.calmed.calmedtics.settings.AppSettings = koinInject(),
	sessionViewModel: SessionViewModel,
	reminderManager: com.calmed.calmedtics.reminders.ReminderManager = koinInject(),
	imagePickerProvider: com.calmed.calmedtics.util.ImagePickerProvider = koinInject()
){
	val scope = rememberCoroutineScope()

	val progressRepository: ProgressRepository = koinInject()

	val pendingProgressCount by remember(
		user?.id,
		progressRepository
	) {
		user?.id?.let { userId ->
			progressRepository.observePendingCount(userId)
		} ?: flowOf(0)
	}.collectAsStateWithLifecycle(initialValue = 0)
	val reminderUser = user?.id?.takeIf { it.isNotBlank() }
	val prefs = appSettings.reminders
	val access = remember(reminderUser, prefs, reminderManager) {
		ReminderAccessController(reminderUser, prefs, reminderManager)
	}
	var reminderState by remember(access) { mutableStateOf<ReminderAccess?>(null) }
	var notificationsEnabled by remember(access) { mutableStateOf(false) }
	var permissionRevision by remember(access) { mutableStateOf(0) }
	val requestNotifications = rememberReminderPermissionRequest { permissionRevision++ }
	val lifecycleOwner = LocalLifecycleOwner.current
	DisposableEffect(lifecycleOwner, access) {
		val observer = LifecycleEventObserver { _, event ->
			if (event == Lifecycle.Event.ON_RESUME) permissionRevision++
		}
		lifecycleOwner.lifecycle.addObserver(observer)
		onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
	}
	LaunchedEffect(access, permissionRevision) {
		val allowed = reminderManager.readNotificationAccess()
		notificationsEnabled = allowed
		reminderState = access.update(allowed)
	}
	val remindersEnabled = reminderState == ReminderAccess.Active
	var downloadResolution by remember { mutableStateOf(appSettings.getDownloadResolution()) }
	var keepScreenAwake by remember { mutableStateOf(appSettings.isKeepScreenAwake()) }
	var downloadWifiOnly by remember { mutableStateOf(appSettings.isDownloadWifiOnly()) }

	val loading by sessionViewModel.loading.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
	val error by sessionViewModel.error.collectAsStateWithLifecycle(LocalLifecycleOwner.current)

	var isEditing by remember { mutableStateOf(false) }
	var showDeleteDialog by remember { mutableStateOf(false) }
	var isDeleting by remember { mutableStateOf(false) }
	var deleteError by remember { mutableStateOf<String?>(null) }
	var deleteConfirmText by remember { mutableStateOf("") }
	val imagePicker = remember { imagePickerProvider.create() }

	var profileImageBytes by remember {
		mutableStateOf<ByteArray?>(null)
	}
	val profileImageBitmap =
		remember(profileImageBytes) {
			profileImageBytes?.let { decodeImage(it) }
		}
	val preferredName = remember { mutableStateOf(userInfo?.preferredName ?: "") }
	val age = remember { mutableIntStateOf(userInfo?.age ?: 18) }
	val stress = remember { mutableIntStateOf(userInfo?.stressLevel ?: 5) }
	val ticType = remember { mutableStateOf(userInfo?.ticType ?: TicType.BOTH) }
	val ticFrequency = remember { mutableStateOf(userInfo?.ticFrequency ?: TicFrequency.MODERATE) }
	val ticDuration = remember { mutableStateOf(userInfo?.ticDuration ?: TicDuration.ZERO_TO_ONE_YEAR) }
	val goal = remember { mutableStateOf(userInfo?.goal ?: "") }
	val ageText = remember { mutableStateOf(age.intValue.toString()) }

	LaunchedEffect(userInfo?.id) {
		preferredName.value = userInfo?.preferredName ?: ""
		age.intValue = userInfo?.age ?: 18
		stress.intValue = userInfo?.stressLevel ?: 5
		ticType.value = userInfo?.ticType ?: TicType.BOTH
		ticFrequency.value = userInfo?.ticFrequency ?: TicFrequency.MODERATE
		ticDuration.value = userInfo?.ticDuration ?: TicDuration.ZERO_TO_ONE_YEAR
		goal.value = userInfo?.goal ?: ""
		ageText.value = age.intValue.toString()
	}

	LaunchedEffect(age.intValue) {
		ageText.value = age.intValue.toString()
	}

	fun buildUpdate(u: UserJoined): UserInfoTicsUpdateDto {
		return UserInfoTicsUpdateDto(
			userId = u.id,
			preferredName = preferredName.value.trim(),
			age = age.intValue,
			stressLevel = stress.intValue,
			ticType = ticType.value,
			ticFrequency = ticFrequency.value,
			ticDuration = ticDuration.value,
			goal = goal.value.trim()
		)
	}

	Box(
		modifier = Modifier
			.fillMaxSize()
			.background(appBackgroundGradient())
	) {
		LazyColumn(
			modifier = Modifier
				.fillMaxSize()
				.statusBarsPadding()
				.navigationBarsPadding()
				.padding(horizontal = 16.dp),
			verticalArrangement = Arrangement.spacedBy(16.dp),
			contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp)
		) {
			item {
				ProfileHeader(user, userInfo)
			}

			if (user != null && userInfo == null) {
				item {
					InfoSection(title = stringResource(Res.string.personal_details)) {
						Text(
							text = stringResource(Res.string.profile_error),
							color = MaterialTheme.colorScheme.error
						)

						if (error != null) {
							Text(
								text = stringResource(Res.string.error_prefix, error ?: ""),
								color = MaterialTheme.colorScheme.onSurfaceVariant
							)
						}

						AppButton(
							text = if (loading) {
								stringResource(Res.string.loading)
							} else {
								stringResource(Res.string.retry)
							},
							enabled = !loading,
							onClick = { scope.launch { sessionViewModel.loadSession() } }
						)
					}
				}
			}

			if (user != null && userInfo != null) {
				if (!isEditing) {
					item {
						AppButton(
							text = stringResource(Res.string.edit_profile),
							onClick = { isEditing = true }
						)
					}
				} else {
					item {
						InfoSection(title = stringResource(Res.string.edit_personal_details)) {
							Column(
								modifier = Modifier.fillMaxWidth(),
								horizontalAlignment = Alignment.CenterHorizontally
							) {
								val profileImageUrl =
									user.profileImageUrl?.let { url ->
										if (url.startsWith("http")) {
											url
										} else {
											"$appBaseUrl$url"
										}
									}

								Box(
									modifier = Modifier
										.size(96.dp)
										.clip(CircleShape)
										.background(MaterialTheme.colorScheme.surface.copy(alpha = 0.35f))
										.border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f), CircleShape),
									contentAlignment = Alignment.Center
								) {
									if (profileImageBitmap != null) {
										Image(
											bitmap = profileImageBitmap,
											contentDescription = stringResource(Res.string.selected_profile_photo),
											modifier = Modifier
												.fillMaxSize()
												.clip(CircleShape)
										)
									} else {
										Icon(
											imageVector = Icons.Default.Person,
											contentDescription = null,
											modifier = Modifier.size(52.dp),
											tint = MaterialTheme.colorScheme.onSurface
										)
									}
								}

								Spacer(
									modifier = Modifier.height(10.dp)
								)

								Surface(
									onClick = {
										imagePicker.pickImage { bytes ->
											if (bytes != null) {
												profileImageBytes = bytes
											}
										}
									},
									shape = RoundedCornerShape(16.dp),
									color = MaterialTheme.colorScheme.surface.copy(alpha = 0.35f),
									border = BorderStroke(
										1.dp,
										MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
									)
								) {
									Text(
										text = stringResource(Res.string.choose_profile_photo),
										modifier = Modifier.padding(
											horizontal = 16.dp,
											vertical = 10.dp
										),
										color = MaterialTheme.colorScheme.onSurface,
										fontWeight = FontWeight.Medium
									)
								}
							}

							Spacer(
								modifier = Modifier.height(8.dp)
							)
							TextField(
								value = preferredName.value,
								onValueChange = { preferredName.value = it },
								label = stringResource(Res.string.preferred_name),
								singleLine = true
							)

							Text(
								text = stringResource(Res.string.age),
								color = MaterialTheme.colorScheme.onSurface
							)

							TextField(
								value = ageText.value,
								onValueChange = { raw ->
									val digitsOnly = raw.take(3).filter { it.isDigit() }
									ageText.value = digitsOnly
									val parsed = digitsOnly.toIntOrNull()
									if (parsed != null) {
										val coerced = parsed.coerceIn(18, 125)
										age.intValue = coerced
										if (parsed > 125 || (digitsOnly.length >= 2 && parsed < 18) || (digitsOnly.length == 1 && parsed == 0)) {
											ageText.value = coerced.toString()
										}
									}
								},
								label = "",
								singleLine = true
							)

							Slider(
								value = age.intValue.toFloat(),
								onValueChange = { age.intValue = it.toInt().coerceIn(18, 125) },
								valueRange = 18f..125f,
								steps = 62,
							)

							Text(
								text = stringResource(Res.string.stress_value, stress.intValue),
								color = MaterialTheme.colorScheme.onSurface
							)

							Slider(
								value = stress.intValue.toFloat(),
								onValueChange = { stress.intValue = it.toInt() },
								valueRange = 0f..10f,
								steps = 9,
							)
						}
					}

					item {
						InfoSection(title = stringResource(Res.string.edit_condition_info)) {
							Text(
								text = stringResource(Res.string.tics_type),
								color = MaterialTheme.colorScheme.onSurface
							)

							Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
								ProfileRadioOptionRow(
									text = stringResource(Res.string.tics_motor),
									selected = ticType.value == TicType.MOTOR,
									onClick = { ticType.value = TicType.MOTOR }
								)
								ProfileRadioOptionRow(
									text = stringResource(Res.string.tics_vocal),
									selected = ticType.value == TicType.VOCAL,
									onClick = { ticType.value = TicType.VOCAL }
								)
								ProfileRadioOptionRow(
									text = stringResource(Res.string.tics_both),
									selected = ticType.value == TicType.BOTH,
									onClick = { ticType.value = TicType.BOTH }
								)
							}

							Text(
								text = stringResource(Res.string.tics_frequency),
								color = MaterialTheme.colorScheme.onSurface
							)

							Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
								ProfileRadioOptionRow(
									text = stringResource(Res.string.frequency_rare),
									selected = ticFrequency.value == TicFrequency.RARE,
									onClick = { ticFrequency.value = TicFrequency.RARE }
								)
								ProfileRadioOptionRow(
									text = stringResource(Res.string.frequency_moderate),
									selected = ticFrequency.value == TicFrequency.MODERATE,
									onClick = { ticFrequency.value = TicFrequency.MODERATE }
								)
								ProfileRadioOptionRow(
									text = stringResource(Res.string.frequency_daily),
									selected = ticFrequency.value == TicFrequency.DAILY,
									onClick = { ticFrequency.value = TicFrequency.DAILY }
								)
							}

							Text(
								text = stringResource(Res.string.tic_duration_question),
								color = MaterialTheme.colorScheme.onSurface
							)

							Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
								ProfileRadioOptionRow(
									text = stringResource(Res.string.tic_duration_0_1),
									selected = ticDuration.value == TicDuration.ZERO_TO_ONE_YEAR,
									onClick = { ticDuration.value = TicDuration.ZERO_TO_ONE_YEAR }
								)
								ProfileRadioOptionRow(
									text = stringResource(Res.string.tic_duration_1_3),
									selected = ticDuration.value == TicDuration.ONE_TO_THREE_YEARS,
									onClick = { ticDuration.value = TicDuration.ONE_TO_THREE_YEARS }
								)
								ProfileRadioOptionRow(
									text = stringResource(Res.string.tic_duration_3_plus),
									selected = ticDuration.value == TicDuration.THREE_PLUS_YEARS,
									onClick = { ticDuration.value = TicDuration.THREE_PLUS_YEARS }
								)
							}

							TextField(
								value = goal.value,
								onValueChange = { goal.value = it },
								label = stringResource(Res.string.goal_label),
								singleLine = false
							)
						}
					}

					item {
						AppButton(
							text = if (loading) {
								stringResource(Res.string.saving)
							} else {
								stringResource(Res.string.save)
							},
							enabled = !loading,
							onClick = {
								val u = user

                                scope.launch {

                                    val profileOk =
                                        sessionViewModel.updateProfileUserInfoTics(
                                            buildUpdate(u)
                                        )

                                    if (!profileOk) {
                                        return@launch
                                    }

                                    val imageOk =
                                        profileImageBytes?.let { bytes ->
                                            sessionViewModel.uploadProfileImage(bytes)
                                        } ?: true

                                    if (imageOk) {
                                        profileImageBytes = null
                                        isEditing = false
                                    }
                                }
							}
						)
					}

					item {
						AppButton(
							text = stringResource(Res.string.cancel),
							enabled = !loading,
							onClick = { isEditing = false }
						)
					}
				}
			}

			if (user != null) {
				item {
					InfoSection(title = stringResource(Res.string.account_info)) {
						InfoRow(
							icon = Icons.Default.Email,
							label = stringResource(Res.string.email_label),
							value = user.email
						)
						InfoRow(
							icon = Icons.Default.Person,
							label = stringResource(Res.string.username),
							value = user.username
						)
					}
				}
			}

			if (userInfo != null) {
				item {
					InfoSection(title = stringResource(Res.string.personal_details)) {
						userInfo.age?.let {
							InfoRow(
								icon = Icons.Default.DateRange,
								label = stringResource(Res.string.age),
								value = it.toString()
							)
						}
						userInfo.stressLevel?.let {
							InfoRow(
								icon = Icons.Default.Warning,
								label = stringResource(Res.string.stress_level),
								value = "$it/10"
							)
						}
					}
				}

				item {
					InfoSection(title = stringResource(Res.string.condition_info)) {
						userInfo.ticType?.let {
							InfoRow(
								icon = Icons.Default.Info,
								label = stringResource(Res.string.tics_type),
								value = when (it) {
									TicType.MOTOR -> stringResource(Res.string.tics_motor)
									TicType.VOCAL -> stringResource(Res.string.tics_vocal)
									TicType.BOTH -> stringResource(Res.string.tics_both)
								}
							)
						}
						userInfo.ticFrequency?.let {
							InfoRow(
								icon = Icons.Default.Refresh,
								label = stringResource(Res.string.tics_frequency),
								value = when (it) {
									TicFrequency.RARE -> stringResource(Res.string.frequency_rare)
									TicFrequency.MODERATE -> stringResource(Res.string.frequency_moderate)
									TicFrequency.DAILY -> stringResource(Res.string.frequency_daily)
								}
							)
						}
						userInfo.goal?.let {
							InfoRow(
								icon = Icons.Default.Star,
								label = stringResource(Res.string.goal),
								value = it
							)
						}
						userInfo.ticDuration?.let {
							InfoRow(
								icon = Icons.Default.DateRange,
								label = stringResource(Res.string.tic_duration_question),
								value = when (it) {
									TicDuration.ZERO_TO_ONE_YEAR -> stringResource(Res.string.tic_duration_0_1)
									TicDuration.ONE_TO_THREE_YEARS -> stringResource(Res.string.tic_duration_1_3)
									TicDuration.THREE_PLUS_YEARS -> stringResource(Res.string.tic_duration_3_plus)
								}
							)
						}
					}
				}
			}

			item {
				InfoSection(title = stringResource(Res.string.support)) {
					SettingsRow(
						icon = Icons.AutoMirrored.Filled.Help,
						label = stringResource(Res.string.help_support),
						onClick = onHelpSupportClick
					)
					SettingsRow(
						icon = Icons.Default.Lock,
						label = stringResource(Res.string.privacy_policy),
						onClick = onPrivacyPolicyClick
					)

					SettingsRow(
						icon = Icons.Default.Description,
						label = stringResource(Res.string.terms),
						onClick = onTermsClick
					)

					SettingsRow(
						icon = Icons.Default.Refresh,
						label = stringResource(Res.string.refund_policy),
						onClick = onRefundPolicyClick
					)
				}
			}

			item {
				InfoSection(title = stringResource(Res.string.video_settings)) {
					Surface(
						modifier = Modifier.fillMaxWidth(),
						shape = RoundedCornerShape(20.dp),
						color = MaterialTheme.colorScheme.surface.copy(alpha = 0.35f),
						border = BorderStroke(
							width = 1.dp,
							color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
						)
					) {
						Row(
							modifier = Modifier
								.fillMaxWidth()
								.padding(horizontal = 16.dp, vertical = 16.dp),
							verticalAlignment = Alignment.CenterVertically
						) {
							Text(
								text = stringResource(Res.string.keep_screen_awake),
								color = MaterialTheme.colorScheme.onSurface
							)
							Spacer(Modifier.weight(1f))
							Switch(
								checked = keepScreenAwake,
								onCheckedChange = { enabled ->
									keepScreenAwake = enabled
									appSettings.setKeepScreenAwake(enabled)
								}
							)
						}
					}

					Surface(
						modifier = Modifier.fillMaxWidth(),
						shape = RoundedCornerShape(20.dp),
						color = MaterialTheme.colorScheme.surface.copy(alpha = 0.35f),
						border = BorderStroke(
							width = 1.dp,
							color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
						)
					) {
						Column(
							modifier = Modifier
								.fillMaxWidth()
								.padding(horizontal = 16.dp, vertical = 16.dp)
						) {
							Row(
								modifier = Modifier.fillMaxWidth(),
								verticalAlignment = Alignment.CenterVertically
							) {
								Text(
									text = stringResource(Res.string.download_wifi_only),
									color = MaterialTheme.colorScheme.onSurface
								)
								Spacer(Modifier.weight(1f))
								Switch(
									checked = downloadWifiOnly,
									onCheckedChange = { enabled ->
										downloadWifiOnly = enabled
										appSettings.setDownloadWifiOnly(enabled)
									}
								)
							}

							Text(
								text = stringResource(Res.string.download_wifi_only_description),
								style = MaterialTheme.typography.bodySmall,
								color = MaterialTheme.colorScheme.onSurfaceVariant
							)
						}
					}
				}
			}

			item(key = "reminders:${reminderUser.orEmpty()}") {
				InfoSection(title = stringResource(Res.string.reminders)) {
					var morningTime by remember(reminderUser) { mutableStateOf(prefs.morning(reminderUser)) }
					var eveningTime by remember(reminderUser) { mutableStateOf(prefs.evening(reminderUser)) }

					Surface(
						modifier = Modifier.fillMaxWidth(),
						shape = RoundedCornerShape(20.dp),
						color = MaterialTheme.colorScheme.surface.copy(alpha = 0.35f),
						border = BorderStroke(
							width = 1.dp,
							color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
						)
					) {
						Row(
							modifier = Modifier
								.fillMaxWidth()
								.padding(horizontal = 16.dp, vertical = 16.dp),
							verticalAlignment = Alignment.CenterVertically
						) {
							Text(
								text = stringResource(Res.string.morning_evening),
								color = MaterialTheme.colorScheme.onSurface
							)
							Spacer(Modifier.weight(1f))
							Switch(
								enabled = reminderState != null && reminderUser != null && reminderUser == prefs.owner(),
								checked = remindersEnabled,
								onCheckedChange = toggle@{ enabled ->
									if (reminderUser == null || reminderUser != prefs.owner()) return@toggle
									reminderState = access.update(notificationsEnabled, enabled)
									if (enabled && reminderState == ReminderAccess.Blocked) {
										requestNotifications()
									}
								}
							)
						}
					}
					if (reminderState == ReminderAccess.Blocked) {
						Surface(
							modifier = Modifier.fillMaxWidth(),
							shape = RoundedCornerShape(16.dp),
							color = MaterialTheme.colorScheme.errorContainer
						) {
							Column(
								modifier = Modifier.padding(12.dp),
								verticalArrangement = Arrangement.spacedBy(8.dp)
							) {
								Text(
									text = stringResource(Res.string.notifications_disabled_warning),
									style = MaterialTheme.typography.bodyMedium,
									color = MaterialTheme.colorScheme.onErrorContainer
								)

								OutlinedButton(
									onClick = {
										reminderManager.openNotificationSettings()
									},
									modifier = Modifier.fillMaxWidth()
								) {
									Text(stringResource(Res.string.open_notification_settings))
								}
								TextButton(
									onClick = { reminderState = access.update(false, false) },
									modifier = Modifier.fillMaxWidth()
								) {
									Text(stringResource(Res.string.keep_reminders_off))
								}
							}
						}
					}
					if (remindersEnabled) {
						Spacer(modifier = Modifier.height(8.dp))

						TimeSlider(
							label = stringResource(Res.string.morning_reminder_label),
							initialTime = morningTime,
							onTimeSelected = change@{
								if (reminderUser != prefs.owner() || !prefs.enabled(reminderUser)) return@change
								morningTime = it
								prefs.setMorning(reminderUser, it)
								reminderManager.enableMorningAndEvening()
							}
						)

						Spacer(modifier = Modifier.height(8.dp))

						TimeSlider(
							label = stringResource(Res.string.evening_reminder_label),
							initialTime = eveningTime,
							onTimeSelected = change@{
								if (reminderUser != prefs.owner() || !prefs.enabled(reminderUser)) return@change
								eveningTime = it
								prefs.setEvening(reminderUser, it)
								reminderManager.enableMorningAndEvening()
							}
						)
					}
				}
			}

			item {
				InfoSection(title = stringResource(Res.string.download_quality)) {
					Text(
						text = stringResource(Res.string.download_quality_description),
						style = MaterialTheme.typography.bodyMedium,
						color = MaterialTheme.colorScheme.onSurfaceVariant
					)

					Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
						VideoQuality.entries.forEach { resolution ->
							ProfileRadioOptionRow(
								text = resolution.label,
								selected = downloadResolution == resolution,
								onClick = {
									downloadResolution = resolution
									appSettings.setDownloadResolution(resolution)
								}
							)
						}
					}
				}
			}

			item {
				Spacer(modifier = Modifier.height(8.dp))

				if (pendingProgressCount > 0) {
					Text(
						text = stringResource(
							Res.string.pending_progress_logout_info
						),
						style = MaterialTheme.typography.bodySmall,
						color = MaterialTheme.colorScheme.onSurfaceVariant,
						modifier = Modifier.padding(vertical = 8.dp)
					)
				}

				AppButton(
					text = stringResource(Res.string.logout),
					onClick = {
						scope.launch {
							withContext(NonCancellable) {
								sessionViewModel.logout()
								onLogout()
							}
						}
					}
				)
			}

			item {
				InfoSection(title = stringResource(Res.string.danger_zone)) {
					SettingsRow(
						icon = Icons.Default.Delete,
						label = stringResource(Res.string.delete_account),
						onClick = {
							deleteError = null
							deleteConfirmText = ""
							showDeleteDialog = true
						}
					)
					if (deleteError != null) {
						Text(
							text = deleteError ?: "",
							color = MaterialTheme.colorScheme.error
						)
					}
				}
			}
		}
	}

	if (showDeleteDialog) {
		val deleteFailedMessage = stringResource(Res.string.session_delete_account_failed)
		AlertDialog(
			onDismissRequest = { if (!isDeleting) showDeleteDialog = false },
			title = { Text(stringResource(Res.string.delete_account)) },
			text = {
				Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
					Text(stringResource(Res.string.delete_account_message))
					Spacer(modifier = Modifier.height(6.dp))
					TextField(
						value = deleteConfirmText,
						onValueChange = { deleteConfirmText = it },
						label = stringResource(Res.string.delete_confirm_hint),
						singleLine = true
					)
				}
			},
			confirmButton = {
				TextButton(
					enabled = !isDeleting && deleteConfirmText == stringResource(Res.string.delete_confirm_word),
					onClick = {
						scope.launch {
							isDeleting = true
							deleteError = null
							val ok = withContext(NonCancellable) {
								sessionViewModel.deleteAccount()
							}
							isDeleting = false
							if (ok) {
								showDeleteDialog = false
								onAccountDeleted()
							} else {
								deleteError = sessionViewModel.error.value ?: deleteFailedMessage
							}
						}
					}
				) {
					Text(if (isDeleting) stringResource(Res.string.deleting) else stringResource(Res.string.delete))
				}
			},
			dismissButton = {
				TextButton(
					enabled = !isDeleting,
					onClick = { showDeleteDialog = false }
				) {
					Text(stringResource(Res.string.cancel))
				}
			}
		)
	}
}