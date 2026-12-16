package com.limiter.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toBitmap
import com.limiter.app.R
import com.limiter.app.data.DiscoveredApp
import com.limiter.app.model.LockState
import com.limiter.app.model.PendingRemoval
import com.limiter.app.model.PunishmentConfig
import com.limiter.app.model.UsageLimitEntry
import com.limiter.app.model.UsageSnapshot
import com.limiter.app.policy.DeferredActionPolicy
import com.limiter.app.ui.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val iconBitmapCache = LruCache<String, ImageBitmap>(120)
private val appLabelCache = LruCache<String, String>(200)

private enum class RemovalTargetScope {
    MONK,
    USAGE_LIMIT,
    PUNISHMENT
}

private data class PendingRemovalConfirm(
    val packageName: String,
    val scope: RemovalTargetScope
)

fun formatDuration(context: android.content.Context, minutes: Int): String {
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h > 0 && m > 0 -> context.getString(R.string.duration_hours_minutes, h.toString(), m.toString())
        h > 0 -> context.getString(R.string.duration_hours_only, h.toString())
        else -> context.getString(R.string.duration_minutes_only, m.toString())
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LimiterScreen(viewModel: MainViewModel) {
    val state by viewModel.uiState.collectAsState()

    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(1000L)
            viewModel.tickCurrentTime()
        }
    }

    val currentTheme by viewModel.appTheme.collectAsState()
    var showMonkAppPicker by remember { mutableStateOf(false) }
    var showUsageLimitAppPicker by remember { mutableStateOf(false) }
    var usageLimitSetupTarget by remember { mutableStateOf<Pair<String, Int?>?>(null) }
    var showPunishmentAppPicker by remember { mutableStateOf(false) }
    var showPunishmentConfigDialog by remember { mutableStateOf(false) }
    var removalConfirmTarget by remember { mutableStateOf<PendingRemovalConfirm?>(null) }
    var showPunishmentDisableConfirm by remember { mutableStateOf(false) }

    var isMonkExpanded by remember { mutableStateOf(false) }
    var isUsageLimitExpanded by remember { mutableStateOf(false) }
    var isPunishmentExpanded by remember { mutableStateOf(false) }
    var isGoalsExpanded by remember { mutableStateOf(false) }
    var isThemeExpanded by remember { mutableStateOf(false) }
    var isStatusExpanded by remember { mutableStateOf(false) }

    val isMonkActiveAndLocked = state.isMonkWindowActive && state.monkModeConfig.selectedPackages.isNotEmpty()

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.app_name)) })
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            // 0. Top Bold Motto Quote
            TopQuoteBanner()
            Spacer(modifier = Modifier.height(12.dp))

            // Hero Focus Card when Monk Mode is active
            if (isMonkActiveAndLocked) {
                MonkFocusHeroCard(
                    goals = state.monkModeConfig.dailyGoals,
                    lockedCount = state.monkModeConfig.selectedPackages.size,
                    onSaveGoals = { viewModel.setDailyGoals(it) }
                )
                Spacer(modifier = Modifier.height(14.dp))
            }

            // Feedback message banner
            if (state.feedbackMessage != null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = state.feedbackMessage ?: "",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { viewModel.clearFeedbackMessage() },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.cancel))
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            Text(
                text = stringResource(R.string.features_section_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(10.dp))

            // 1. Monk Mode Card (00:00–20:00)
            MonkModeCard(
                state = state,
                isExpanded = isMonkExpanded,
                onToggleExpand = { isMonkExpanded = !isMonkExpanded },
                onOpenPicker = {
                    viewModel.loadAvailableApps()
                    showMonkAppPicker = true
                },
                onRequestRemoval = { pkg ->
                    removalConfirmTarget = PendingRemovalConfirm(pkg, RemovalTargetScope.MONK)
                },
                onCancelRemoval = { pkg ->
                    viewModel.cancelMonkPackageRemoval(pkg)
                }
            )
            Spacer(modifier = Modifier.height(10.dp))

            // 2. Per-App Daily Usage Limit Card (counted from 00:00, 30m–6h, decrease-only)
            UsageLimitCard(
                state = state,
                isExpanded = isUsageLimitExpanded,
                onToggleExpand = { isUsageLimitExpanded = !isUsageLimitExpanded },
                onOpenPicker = {
                    viewModel.loadAvailableApps()
                    showUsageLimitAppPicker = true
                },
                onOpenTightenDialog = { pkg, currentLimit ->
                    usageLimitSetupTarget = pkg to currentLimit
                },
                onRequestRemoval = { pkg ->
                    removalConfirmTarget = PendingRemovalConfirm(pkg, RemovalTargetScope.USAGE_LIMIT)
                },
                onCancelRemoval = { pkg ->
                    viewModel.cancelUsageLimitRemoval(pkg)
                }
            )
            Spacer(modifier = Modifier.height(10.dp))

            // 3. Punishment Engine Card
            PunishmentCard(
                state = state,
                isExpanded = isPunishmentExpanded,
                onToggleExpand = { isPunishmentExpanded = !isPunishmentExpanded },
                onOpenPicker = {
                    viewModel.loadAvailableApps()
                    showPunishmentAppPicker = true
                },
                onRequestRemoval = { pkg ->
                    removalConfirmTarget = PendingRemovalConfirm(pkg, RemovalTargetScope.PUNISHMENT)
                },
                onCancelRemoval = { pkg ->
                    viewModel.cancelPunishmentPackageRemoval(pkg)
                },
                onConfigure = { showPunishmentConfigDialog = true },
                onRequestDisable = { showPunishmentDisableConfirm = true },
                onCancelDisable = { viewModel.cancelPunishmentDisable() },
                onCancelPendingEdit = { viewModel.cancelPendingPunishmentEdit() }
            )
            Spacer(modifier = Modifier.height(10.dp))

            // 4. Daily Goals Card
            DailyGoalsCard(
                dailyGoals = state.monkModeConfig.dailyGoals,
                isExpanded = isGoalsExpanded,
                onToggleExpand = { isGoalsExpanded = !isGoalsExpanded },
                onSaveGoals = { viewModel.setDailyGoals(it) }
            )
            Spacer(modifier = Modifier.height(10.dp))

            // 5. Themes Card (Matrix, Cyberpunk, Dark)
            ThemeSelectorCard(
                currentTheme = currentTheme,
                isExpanded = isThemeExpanded,
                onToggleExpand = { isThemeExpanded = !isThemeExpanded },
                onSelectTheme = { theme -> viewModel.setAppTheme(theme) }
            )
            Spacer(modifier = Modifier.height(10.dp))

            // 6. System Status Card
            StatusCard(
                state = state,
                isExpanded = isStatusExpanded,
                onToggleExpand = { isStatusExpanded = !isStatusExpanded }
            )
            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    // ---- Confirmation Dialogs ----

    if (removalConfirmTarget != null) {
        val target = removalConfirmTarget!!
        AlertDialog(
            onDismissRequest = { removalConfirmTarget = null },
            title = { Text(stringResource(R.string.deferred_remove_title)) },
            text = { Text(stringResource(R.string.deferred_remove_msg, target.packageName)) },
            confirmButton = {
                Button(
                    onClick = {
                        when (target.scope) {
                            RemovalTargetScope.MONK -> viewModel.requestMonkPackageRemoval(target.packageName)
                            RemovalTargetScope.USAGE_LIMIT -> viewModel.requestUsageLimitRemoval(target.packageName)
                            RemovalTargetScope.PUNISHMENT -> viewModel.requestPunishmentPackageRemoval(target.packageName)
                        }
                        removalConfirmTarget = null
                    }
                ) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { removalConfirmTarget = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    if (showPunishmentDisableConfirm) {
        AlertDialog(
            onDismissRequest = { showPunishmentDisableConfirm = false },
            title = { Text(stringResource(R.string.deferred_disable_title)) },
            text = { Text(stringResource(R.string.deferred_disable_msg)) },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.requestPunishmentDisable()
                        showPunishmentDisableConfirm = false
                    }
                ) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showPunishmentDisableConfirm = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    // ---- Feature Dialogs ----

    if (showMonkAppPicker) {
        AppendOnlyAppPickerDialog(
            title = stringResource(R.string.monk_mode_title),
            subtitle = stringResource(R.string.monk_mode_subtitle),
            availableApps = state.availableApps,
            alreadyAddedPackages = state.monkModeConfig.selectedPackages,
            isLoading = state.isLoadingApps,
            onAddPackage = { viewModel.addMonkPackage(it) },
            onDismiss = { showMonkAppPicker = false }
        )
    }

    if (showUsageLimitAppPicker) {
        AppendOnlyAppPickerDialog(
            title = stringResource(R.string.usage_limit_title),
            subtitle = stringResource(R.string.usage_limit_subtitle),
            availableApps = state.availableApps,
            alreadyAddedPackages = state.usageLimitConfig.limits.keys,
            isLoading = state.isLoadingApps,
            onAddPackage = { pkg ->
                showUsageLimitAppPicker = false
                usageLimitSetupTarget = pkg to null
            },
            onDismiss = { showUsageLimitAppPicker = false }
        )
    }

    if (usageLimitSetupTarget != null) {
        val (pkg, existingLimit) = usageLimitSetupTarget!!
        UsageLimitConfigDialog(
            packageName = pkg,
            existingLimitMinutes = existingLimit,
            onDismiss = { usageLimitSetupTarget = null },
            onConfirm = { newLimit ->
                viewModel.addOrTightenUsageLimit(pkg, newLimit)
                usageLimitSetupTarget = null
            }
        )
    }

    if (showPunishmentConfigDialog) {
        PunishmentConfigDialog(
            currentConfig = state.punishmentConfig,
            onDismiss = { showPunishmentConfigDialog = false },
            onApply = { duration, gap ->
                viewModel.setPunishmentConfig(duration, gap)
                showPunishmentConfigDialog = false
            }
        )
    }

    if (showPunishmentAppPicker) {
        AppendOnlyAppPickerDialog(
            title = "⚡ " + stringResource(R.string.punishment_title),
            subtitle = stringResource(R.string.punishment_standalone_subtitle),
            availableApps = state.availableApps,
            alreadyAddedPackages = state.punishmentConfig.selectedPackages,
            isLoading = state.isLoadingApps,
            onAddPackage = { viewModel.addPunishmentPackage(it) },
            onDismiss = { showPunishmentAppPicker = false }
        )
    }
}

// =========================================================================
// Shared Compact UI Building Blocks
// =========================================================================

@Composable
private fun CollapsibleFeatureHeader(
    emoji: String,
    title: String,
    badgeText: String,
    badgeContainerColor: Color,
    badgeContentColor: Color,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggleExpand() },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = emoji, style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = badgeContainerColor
            ) {
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = badgeContentColor,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = if (isExpanded) "Collapse" else "Expand",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

@Composable
private fun ManagedAppActionRow(
    packageName: String,
    nowMillis: Long,
    pendingRemoval: PendingRemoval?,
    subtitle: String? = null,
    statusBadge: String? = null,
    progressFraction: Float? = null,
    tightenActionLabel: String? = null,
    onTightenClick: (() -> Unit)? = null,
    onRequestRemoval: () -> Unit,
    onCancelRemoval: () -> Unit
) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)
        )
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AppIcon(packageName = packageName, modifier = Modifier.size(34.dp))
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        AppLabelText(
                            packageName = packageName,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (subtitle != null) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (statusBadge != null) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.errorContainer
                        ) {
                            Text(
                                text = statusBadge,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    if (tightenActionLabel != null && onTightenClick != null) {
                        TextButton(
                            onClick = onTightenClick,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.heightIn(min = 32.dp)
                        ) {
                            Text(tightenActionLabel, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    if (pendingRemoval == null) {
                        IconButton(
                            onClick = onRequestRemoval,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = stringResource(R.string.monk_mode_remove_app),
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            if (progressFraction != null) {
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { progressFraction.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp),
                    color = if (progressFraction >= 1f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            }

            if (pendingRemoval != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val remaining = DeferredActionPolicy.formatDelayRemainingPersian(
                            pendingRemoval.remainingMillis(nowMillis)
                        )
                        Text(
                            text = stringResource(R.string.pending_removal_countdown, remaining),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onCancelRemoval,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier.heightIn(min = 28.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.cancel_pending_action),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppendOnlyAppPickerDialog(
    title: String,
    subtitle: String,
    availableApps: List<DiscoveredApp>,
    alreadyAddedPackages: Set<String>,
    isLoading: Boolean,
    onAddPackage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    val filteredApps = remember(availableApps, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) availableApps
        else availableApps.filter {
            it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.cancel))
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(stringResource(R.string.search_placeholder)) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Default.Clear, contentDescription = "Clear")
                            }
                        }
                    },
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = stringResource(R.string.selected_count, alreadyAddedPackages.size),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )

                Spacer(modifier = Modifier.height(8.dp))

                if (isLoading) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else if (filteredApps.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.no_apps_found))
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        items(filteredApps, key = { it.packageName }) { app ->
                            val isLockedAdded = app.packageName in alreadyAddedPackages
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (isLockedAdded) Modifier
                                        else Modifier.clickable { onAddPackage(app.packageName) }
                                    )
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = isLockedAdded,
                                    onCheckedChange = if (isLockedAdded) null else { _ -> onAddPackage(app.packageName) },
                                    enabled = !isLockedAdded,
                                    modifier = Modifier.size(48.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                AppIcon(packageName = app.packageName, modifier = Modifier.size(40.dp))
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = app.label,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = app.packageName,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (isLockedAdded) {
                                        Text(
                                            text = stringResource(R.string.picker_locked_added),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.secondary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Button(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Text(stringResource(R.string.confirm))
                }
            }
        }
    }
}

// =========================================================================
// Feature Cards
// =========================================================================

@Composable
fun TopQuoteBanner(modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        ),
        shape = MaterialTheme.shapes.medium
    ) {
        Text(
            text = stringResource(R.string.app_top_quote),
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.Black,
                fontStyle = FontStyle.Italic
            ),
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        )
    }
}

@Composable
fun MonkFocusHeroCard(
    goals: String,
    lockedCount: Int,
    onSaveGoals: (String) -> Unit
) {
    var isEditing by remember { mutableStateOf(goals.isBlank()) }
    var currentText by remember(goals) { mutableStateOf(goals) }

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        ),
        shape = MaterialTheme.shapes.extraLarge
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "🧘‍♂️", style = MaterialTheme.typography.headlineSmall)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.monk_hero_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = stringResource(R.string.monk_hero_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                AssistChip(
                    onClick = {},
                    label = { Text(stringResource(R.string.monk_locked_badge, lockedCount)) },
                    leadingIcon = {
                        Icon(
                            Icons.Default.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.15f))
            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text = "🎯", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.monk_daily_goals_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
                if (!isEditing && goals.isNotBlank()) {
                    IconButton(onClick = { isEditing = true }, modifier = Modifier.size(36.dp)) {
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = stringResource(R.string.monk_daily_goals_edit),
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (isEditing) {
                OutlinedTextField(
                    value = currentText,
                    onValueChange = { currentText = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(stringResource(R.string.monk_daily_goals_hint)) },
                    shape = MaterialTheme.shapes.medium,
                    maxLines = 3
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    if (goals.isNotBlank()) {
                        TextButton(onClick = {
                            currentText = goals
                            isEditing = false
                        }) {
                            Text(stringResource(R.string.cancel))
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Button(
                        onClick = {
                            onSaveGoals(currentText)
                            isEditing = false
                        }
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.monk_daily_goals_save))
                    }
                }
            } else {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
                    ),
                    shape = MaterialTheme.shapes.medium
                ) {
                    Text(
                        text = goals.ifBlank { stringResource(R.string.monk_daily_goals_empty) },
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun MonkModeCard(
    state: MainUiState,
    isExpanded: Boolean = true,
    onToggleExpand: () -> Unit = {},
    onOpenPicker: () -> Unit,
    onRequestRemoval: (String) -> Unit,
    onCancelRemoval: (String) -> Unit
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(
            containerColor = if (state.isMonkWindowActive && state.monkModeConfig.selectedPackages.isNotEmpty())
                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
            else
                MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            CollapsibleFeatureHeader(
                emoji = "🧘‍♂️",
                title = stringResource(R.string.monk_mode_title),
                badgeText = if (state.isMonkWindowActive) "قفل تا ۲۰:۰۰" else "غیرفعال",
                badgeContainerColor = if (state.isMonkWindowActive) MaterialTheme.colorScheme.errorContainer
                else MaterialTheme.colorScheme.surface,
                badgeContentColor = if (state.isMonkWindowActive) MaterialTheme.colorScheme.onErrorContainer
                else MaterialTheme.colorScheme.onSurfaceVariant,
                isExpanded = isExpanded,
                onToggleExpand = onToggleExpand
            )

            if (isExpanded) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.monk_mode_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))

                val selectedPkgs = state.monkModeConfig.selectedPackages
                if (selectedPkgs.isEmpty()) {
                    Text(
                        text = stringResource(R.string.monk_mode_no_packages),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = stringResource(R.string.monk_mode_package_count, selectedPkgs.size),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        selectedPkgs.forEach { pkg ->
                            ManagedAppActionRow(
                                packageName = pkg,
                                nowMillis = state.currentMillis,
                                pendingRemoval = state.monkModeConfig.pendingRemovals[pkg],
                                statusBadge = if (state.isMonkWindowActive) "قفل تا ۲۰:۰۰" else null,
                                onRequestRemoval = { onRequestRemoval(pkg) },
                                onCancelRemoval = { onCancelRemoval(pkg) }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedButton(
                    onClick = onOpenPicker,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.monk_mode_select_apps))
                }
            }
        }
    }
}

@Composable
fun UsageLimitCard(
    state: MainUiState,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onOpenPicker: () -> Unit,
    onOpenTightenDialog: (packageName: String, currentLimit: Int) -> Unit,
    onRequestRemoval: (String) -> Unit,
    onCancelRemoval: (String) -> Unit
) {
    val context = LocalContext.current
    val limits = state.usageLimitConfig.limits
    val activeLocks = state.usageLimitConfig.activeLocks

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            CollapsibleFeatureHeader(
                emoji = "⏱️",
                title = stringResource(R.string.usage_limit_title),
                badgeText = if (limits.isEmpty()) "خالی" else "${limits.size} برنامه",
                badgeContainerColor = if (limits.isEmpty()) MaterialTheme.colorScheme.surface
                else MaterialTheme.colorScheme.primaryContainer,
                badgeContentColor = if (limits.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onPrimaryContainer,
                isExpanded = isExpanded,
                onToggleExpand = onToggleExpand
            )

            if (isExpanded) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.usage_limit_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))

                if (limits.isEmpty()) {
                    Text(
                        text = stringResource(R.string.usage_limit_no_apps),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        limits.values.forEach { entry ->
                            val pkg = entry.packageName
                            val snap = state.usages[pkg] as? UsageSnapshot.Available
                            val usedMillis = snap?.usedMillis ?: 0L
                            val usedMins = (usedMillis / 60_000L).toInt()
                            val limitMillis = entry.limitMinutes * 60_000L
                            val progress = if (limitMillis > 0L) (usedMillis.toFloat() / limitMillis).coerceIn(0f, 1f) else 0f
                            val isLockedMidnight = (activeLocks[pkg] ?: 0L) > state.currentMillis ||
                                    (state.lockStates[pkg]?.state as? LockState.LockedUntil)?.let { it.untilEpochMillis > state.currentMillis } == true &&
                                    usedMillis >= limitMillis

                            ManagedAppActionRow(
                                packageName = pkg,
                                nowMillis = state.currentMillis,
                                pendingRemoval = state.usageLimitConfig.pendingRemovals[pkg],
                                subtitle = "$usedMins / ${formatDuration(context, entry.limitMinutes)} مصرف‌شده",
                                statusBadge = if (isLockedMidnight) stringResource(R.string.usage_limit_locked_until_midnight) else null,
                                progressFraction = progress,
                                tightenActionLabel = stringResource(R.string.usage_limit_decrease),
                                onTightenClick = { onOpenTightenDialog(pkg, entry.limitMinutes) },
                                onRequestRemoval = { onRequestRemoval(pkg) },
                                onCancelRemoval = { onCancelRemoval(pkg) }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedButton(
                    onClick = onOpenPicker,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.usage_limit_add_apps))
                }
            }
        }
    }
}

@Composable
fun UsageLimitConfigDialog(
    packageName: String,
    existingLimitMinutes: Int?,
    onDismiss: () -> Unit,
    onConfirm: (limitMinutes: Int) -> Unit
) {
    val context = LocalContext.current
    val maxAllowed = existingLimitMinutes ?: UsageLimitEntry.MAX_LIMIT_MINUTES
    val initial = minOf(maxAllowed, 60).coerceIn(UsageLimitEntry.MIN_LIMIT_MINUTES, maxAllowed)

    var limitMinutes by remember(packageName, existingLimitMinutes) { mutableIntStateOf(initial) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val quickOptions = listOf(30, 45, 60, 90, 120, 180, 240, 360).filter { it <= maxAllowed }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (existingLimitMinutes == null) stringResource(R.string.usage_limit_add_apps)
                else stringResource(R.string.usage_limit_decrease)
            )
        },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AppIcon(packageName = packageName, modifier = Modifier.size(32.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    AppLabelText(
                        packageName = packageName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = if (existingLimitMinutes != null) {
                        "سقف فعلی: ${formatDuration(context, existingLimitMinutes)} • فقط کاهش تا حداقل ۳۰ دقیقه مجاز است."
                    } else {
                        "بازه مجاز: ۳۰ دقیقه تا ۶ ساعت (۳۶۰ دقیقه) • مصرف از ۰۰:۰۰ محاسبه می‌شود."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = formatDuration(context, limitMinutes),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )

                Spacer(modifier = Modifier.height(8.dp))

                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(quickOptions) { mins ->
                        FilterChip(
                            selected = limitMinutes == mins,
                            onClick = {
                                limitMinutes = mins
                                errorMessage = null
                            },
                            label = { Text(formatDuration(context, mins)) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = {
                            limitMinutes = (limitMinutes - 5).coerceAtLeast(UsageLimitEntry.MIN_LIMIT_MINUTES)
                            errorMessage = null
                        },
                        enabled = limitMinutes > UsageLimitEntry.MIN_LIMIT_MINUTES
                    ) {
                        Text("-۵ دقیقه")
                    }
                    OutlinedButton(
                        onClick = {
                            limitMinutes = (limitMinutes + 5).coerceAtMost(maxAllowed)
                            errorMessage = null
                        },
                        enabled = limitMinutes < maxAllowed
                    ) {
                        Text("+۵ دقیقه")
                    }
                }

                if (errorMessage != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = errorMessage!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val err = if (existingLimitMinutes != null) {
                        UsageLimitEntry.validateDecreaseOnly(existingLimitMinutes, limitMinutes)
                    } else {
                        UsageLimitEntry.validateLimit(limitMinutes)
                    }
                    if (err != null) {
                        errorMessage = err
                        return@Button
                    }
                    onConfirm(limitMinutes)
                }
            ) {
                Text(stringResource(R.string.apply))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@Composable
fun PunishmentCard(
    state: MainUiState,
    isExpanded: Boolean = false,
    onToggleExpand: () -> Unit = {},
    onOpenPicker: () -> Unit = {},
    onRequestRemoval: (String) -> Unit = {},
    onCancelRemoval: (String) -> Unit = {},
    onConfigure: () -> Unit,
    onRequestDisable: () -> Unit,
    onCancelDisable: () -> Unit,
    onCancelPendingEdit: () -> Unit
) {
    val config = state.punishmentConfig
    val isConfigured = config.isConfigured

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(
            containerColor = if (!isConfigured) {
                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            CollapsibleFeatureHeader(
                emoji = "⚡",
                title = stringResource(R.string.punishment_title),
                badgeText = if (isConfigured) "فعال" else "غیرفعال",
                badgeContainerColor = if (isConfigured) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surface,
                badgeContentColor = if (isConfigured) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurfaceVariant,
                isExpanded = isExpanded,
                onToggleExpand = onToggleExpand
            )

            if (isExpanded) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.punishment_standalone_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))

                // Monitored Apps Section
                val selectedPkgs = config.selectedPackages
                if (selectedPkgs.isEmpty()) {
                    Text(
                        text = stringResource(R.string.punishment_no_packages),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = stringResource(R.string.punishment_package_count, selectedPkgs.size),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        selectedPkgs.forEach { pkg ->
                            val activeCooldown = state.activePunishmentCooldowns[pkg]?.takeIf { it > state.currentMillis }
                            val cooldownBadge = activeCooldown?.let { until ->
                                val formattedTime = DateTimeFormatter.ofPattern("HH:mm")
                                    .withZone(ZoneId.systemDefault())
                                    .format(Instant.ofEpochMilli(until))
                                stringResource(R.string.punishment_active_cooldown, formattedTime)
                            }
                            ManagedAppActionRow(
                                packageName = pkg,
                                nowMillis = state.currentMillis,
                                pendingRemoval = config.pendingPackageRemovals[pkg],
                                statusBadge = cooldownBadge,
                                onRequestRemoval = { onRequestRemoval(pkg) },
                                onCancelRemoval = { onCancelRemoval(pkg) }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedButton(
                    onClick = onOpenPicker,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.punishment_select_apps))
                }

                Spacer(modifier = Modifier.height(12.dp))

                if (!isConfigured) {
                    Text(
                        text = stringResource(R.string.punishment_disabled_prompt),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = onConfigure,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                    ) {
                        Text(stringResource(R.string.punishment_configure))
                    }
                } else {
                    Text(
                        text = stringResource(
                            R.string.punishment_status_configured,
                            config.durationMinutes ?: 0,
                            config.gapToleranceSeconds ?: 0
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )

                    // Pending 4h edit banner
                    val pendingEdit = config.pendingEdit
                    if (pendingEdit != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        val remEdit = DeferredActionPolicy.formatDelayRemainingPersian(
                            (pendingEdit.effectiveAtMillis - state.currentMillis).coerceAtLeast(0L)
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.pending_edit_countdown,
                                        pendingEdit.durationMinutes,
                                        pendingEdit.gapToleranceSeconds,
                                        remEdit
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    onClick = onCancelPendingEdit,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) {
                                    Text(stringResource(R.string.cancel_pending_action))
                                }
                            }
                        }
                    }

                    // Pending 32h disable banner
                    val disableAt = config.pendingDisableEffectiveAtMillis
                    if (disableAt != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        val remDisable = DeferredActionPolicy.formatDelayRemainingPersian(
                            (disableAt - state.currentMillis).coerceAtLeast(0L)
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.pending_disable_countdown, remDisable),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    onClick = onCancelDisable,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) {
                                    Text(stringResource(R.string.cancel_pending_action))
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onConfigure,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp)
                        ) {
                            Text(stringResource(R.string.edit_target))
                        }
                        if (disableAt == null) {
                            TextButton(
                                onClick = onRequestDisable,
                                modifier = Modifier.heightIn(min = 44.dp)
                            ) {
                                Text(stringResource(R.string.punishment_disable), color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PunishmentConfigDialog(
    currentConfig: PunishmentConfig,
    onDismiss: () -> Unit,
    onApply: (durationMinutes: Int, gapToleranceSeconds: Int) -> Unit
) {
    var durationText by remember { mutableStateOf(currentConfig.durationMinutes?.toString() ?: "") }
    var gapText by remember { mutableStateOf(currentConfig.gapToleranceSeconds?.toString() ?: "") }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.punishment_title)) },
        text = {
            Column {
                Text(
                    text = if (currentConfig.isConfigured) {
                        "سخت‌تر کردن (افزایش زمان یا کاهش فاصله) فوری است؛ سبک‌تر کردن با تاخیر ۴ ساعته اعمال می‌شود."
                    } else {
                        stringResource(R.string.punishment_standalone_subtitle)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(16.dp))

                OutlinedTextField(
                    value = durationText,
                    onValueChange = {
                        durationText = it
                        errorMessage = null
                    },
                    label = { Text(stringResource(R.string.punishment_duration_label)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedTextField(
                    value = gapText,
                    onValueChange = {
                        gapText = it
                        errorMessage = null
                    },
                    label = { Text(stringResource(R.string.punishment_gap_label)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (errorMessage != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = errorMessage!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val duration = durationText.toIntOrNull()
                    val gap = gapText.toIntOrNull()
                    val durationErr = PunishmentConfig.validateDuration(duration)
                    if (durationErr != null) {
                        errorMessage = durationErr
                        return@Button
                    }
                    val gapErr = PunishmentConfig.validateGapTolerance(gap)
                    if (gapErr != null) {
                        errorMessage = gapErr
                        return@Button
                    }
                    onApply(duration!!, gap!!)
                },
                modifier = Modifier.height(48.dp)
            ) {
                Text(stringResource(R.string.apply))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@Composable
fun DailyGoalsCard(
    dailyGoals: String,
    isExpanded: Boolean = false,
    onToggleExpand: () -> Unit = {},
    onSaveGoals: (String) -> Unit
) {
    var goalsText by remember(dailyGoals) { mutableStateOf(dailyGoals) }
    var isEditing by remember { mutableStateOf(dailyGoals.isBlank()) }

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            CollapsibleFeatureHeader(
                emoji = "🎯",
                title = stringResource(R.string.monk_daily_goals_title),
                badgeText = if (dailyGoals.isNotBlank()) "ثبت شده" else "خالی",
                badgeContainerColor = if (dailyGoals.isNotBlank()) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surface,
                badgeContentColor = if (dailyGoals.isNotBlank()) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurfaceVariant,
                isExpanded = isExpanded,
                onToggleExpand = onToggleExpand
            )

            if (isExpanded) {
                Spacer(modifier = Modifier.height(10.dp))
                if (isEditing || dailyGoals.isBlank()) {
                    OutlinedTextField(
                        value = goalsText,
                        onValueChange = { goalsText = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text(stringResource(R.string.monk_daily_goals_hint)) },
                        singleLine = false,
                        maxLines = 3
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Button(
                            onClick = {
                                onSaveGoals(goalsText)
                                isEditing = false
                            },
                            modifier = Modifier.heightIn(min = 36.dp)
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.monk_daily_goals_save))
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = dailyGoals,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { isEditing = true }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Default.Edit,
                                contentDescription = stringResource(R.string.monk_daily_goals_edit),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ThemeSelectorCard(
    currentTheme: AppTheme,
    isExpanded: Boolean = false,
    onToggleExpand: () -> Unit = {},
    onSelectTheme: (AppTheme) -> Unit
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            CollapsibleFeatureHeader(
                emoji = "🎨",
                title = stringResource(R.string.theme_section_title),
                badgeText = when (currentTheme) {
                    AppTheme.MATRIX -> "Matrix"
                    AppTheme.CYBERPUNK -> "Cyberpunk"
                    AppTheme.DARK -> "Dark"
                },
                badgeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                badgeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                isExpanded = isExpanded,
                onToggleExpand = onToggleExpand
            )

            if (isExpanded) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AppTheme.entries.forEach { theme ->
                        FilterChip(
                            selected = theme == currentTheme,
                            onClick = { onSelectTheme(theme) },
                            label = {
                                Text(
                                    when (theme) {
                                        AppTheme.MATRIX -> "🟩 " + stringResource(R.string.theme_matrix)
                                        AppTheme.CYBERPUNK -> "🟪 " + stringResource(R.string.theme_cyberpunk)
                                        AppTheme.DARK -> "⬛ " + stringResource(R.string.theme_dark)
                                    }
                                )
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun StatusCard(
    state: MainUiState,
    isExpanded: Boolean = false,
    onToggleExpand: () -> Unit = {}
) {
    val context = LocalContext.current
    var showDeviceOwnerDialog by remember { mutableStateOf(false) }
    var showBatteryDialog by remember { mutableStateOf(false) }

    val allHealthy = state.isDeviceOwner && state.hasUsageAccess &&
            state.hasExactAlarmPermission && state.hasNotificationPermission

    if (showDeviceOwnerDialog) {
        AlertDialog(
            onDismissRequest = { showDeviceOwnerDialog = false },
            title = { Text(stringResource(R.string.status_device_owner)) },
            text = { Text(stringResource(R.string.device_owner_cmd_hint)) },
            confirmButton = {
                TextButton(onClick = { showDeviceOwnerDialog = false }) {
                    Text(stringResource(R.string.confirm))
                }
            }
        )
    }

    if (showBatteryDialog) {
        AlertDialog(
            onDismissRequest = { showBatteryDialog = false },
            title = { Text(stringResource(R.string.battery_guidance_title)) },
            text = { Text(stringResource(R.string.battery_guidance_msg)) },
            confirmButton = {
                Button(
                    onClick = {
                        showBatteryDialog = false
                        try {
                            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        } catch (_: Exception) {
                            try {
                                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.parse("package:${context.packageName}")
                                }
                                context.startActivity(intent)
                            } catch (_: Exception) {}
                        }
                    }
                ) {
                    Text(stringResource(R.string.open_settings))
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatteryDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            CollapsibleFeatureHeader(
                emoji = "🛡️",
                title = stringResource(R.string.status_title),
                badgeText = if (allHealthy) "تایید شده" else "نیاز به بررسی",
                badgeContainerColor = if (allHealthy) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.errorContainer,
                badgeContentColor = if (allHealthy) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onErrorContainer,
                isExpanded = isExpanded,
                onToggleExpand = onToggleExpand
            )

            if (isExpanded) {
                Spacer(modifier = Modifier.height(12.dp))
                HealthChipsRow(
                    state = state,
                    onShowDeviceOwnerDialog = { showDeviceOwnerDialog = true },
                    onShowBatteryDialog = { showBatteryDialog = true }
                )

                if (!state.hasExactAlarmPermission) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            try {
                                val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                    data = Uri.parse("package:${context.packageName}")
                                }
                                context.startActivity(intent)
                            } catch (e: Exception) {
                                android.util.Log.e("Limiter", "Failed to open exact alarm settings", e)
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Text(text = stringResource(R.string.btn_grant_exact_alarm))
                    }
                }
            }
        }
    }
}

@Composable
fun HealthChipsRow(
    state: MainUiState,
    onShowDeviceOwnerDialog: () -> Unit,
    onShowBatteryDialog: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
    ) {
        item {
            AssistChip(
                onClick = { if (!state.isDeviceOwner) onShowDeviceOwnerDialog() },
                label = {
                    Text(
                        "${stringResource(R.string.chip_device_owner)}: ${
                            if (state.isDeviceOwner) stringResource(R.string.chip_ok) else stringResource(R.string.chip_fix)
                        }"
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (state.isDeviceOwner) Icons.Default.Check else Icons.Default.Warning,
                        contentDescription = null,
                        tint = if (state.isDeviceOwner) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = if (state.isDeviceOwner) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.errorContainer
                )
            )
        }
        item {
            AssistChip(
                onClick = {
                    if (!state.hasUsageAccess) {
                        try {
                            context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                        } catch (_: Exception) {}
                    }
                },
                label = {
                    Text(
                        "${stringResource(R.string.chip_usage_access)}: ${
                            if (state.hasUsageAccess) stringResource(R.string.chip_ok) else stringResource(R.string.chip_fix)
                        }"
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (state.hasUsageAccess) Icons.Default.Check else Icons.Default.Warning,
                        contentDescription = null,
                        tint = if (state.hasUsageAccess) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = if (state.hasUsageAccess) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.errorContainer
                )
            )
        }
        item {
            AssistChip(
                onClick = {
                    if (!state.hasExactAlarmPermission) {
                        try {
                            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                data = Uri.parse("package:${context.packageName}")
                            }
                            context.startActivity(intent)
                        } catch (_: Exception) {}
                    }
                },
                label = {
                    Text(
                        "${stringResource(R.string.chip_exact_alarm)}: ${
                            if (state.hasExactAlarmPermission) stringResource(R.string.chip_ok) else stringResource(R.string.chip_fix)
                        }"
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (state.hasExactAlarmPermission) Icons.Default.Check else Icons.Default.Warning,
                        contentDescription = null,
                        tint = if (state.hasExactAlarmPermission) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = if (state.hasExactAlarmPermission) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.errorContainer
                )
            )
        }
        item {
            AssistChip(
                onClick = {
                    if (!state.hasNotificationPermission) {
                        try {
                            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            }
                            context.startActivity(intent)
                        } catch (_: Exception) {}
                    }
                },
                label = {
                    Text(
                        "${stringResource(R.string.chip_notifications)}: ${
                            if (state.hasNotificationPermission) stringResource(R.string.chip_ok) else stringResource(R.string.chip_fix)
                        }"
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (state.hasNotificationPermission) Icons.Default.Check else Icons.Default.Warning,
                        contentDescription = null,
                        tint = if (state.hasNotificationPermission) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = if (state.hasNotificationPermission) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.errorContainer
                )
            )
        }
        item {
            val isProtected = state.isUninstallBlocked && state.isUserControlDisabled
            AssistChip(
                onClick = {},
                label = {
                    Text(
                        "${stringResource(R.string.chip_self_protection)}: ${
                            if (isProtected) stringResource(R.string.chip_ok) else stringResource(R.string.status_not_configured)
                        }"
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (isProtected) Icons.Default.Check else Icons.Default.Warning,
                        contentDescription = null,
                        tint = if (isProtected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = if (isProtected) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.errorContainer
                )
            )
        }
        item {
            AssistChip(
                onClick = onShowBatteryDialog,
                label = { Text(stringResource(R.string.chip_battery_optimization)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
        }
    }
}

@Composable
fun AppIcon(packageName: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var bitmap by remember(packageName) {
        mutableStateOf(iconBitmapCache.get(packageName))
    }

    LaunchedEffect(packageName) {
        if (bitmap == null) {
            val loaded = withContext(Dispatchers.IO) {
                try {
                    val drawable = context.packageManager.getApplicationIcon(packageName)
                    drawable.toBitmap().asImageBitmap()
                } catch (_: Exception) {
                    null
                }
            }
            if (loaded != null) {
                iconBitmapCache.put(packageName, loaded)
                bitmap = loaded
            }
        }
    }

    if (bitmap != null) {
        Image(
            bitmap = bitmap!!,
            contentDescription = stringResource(R.string.cd_app_icon),
            modifier = modifier.size(40.dp)
        )
    } else {
        Box(
            modifier = modifier
                .size(40.dp)
                .padding(4.dp),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Default.Lock,
                contentDescription = stringResource(R.string.cd_app_icon),
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun AppLabelText(
    packageName: String,
    style: androidx.compose.ui.text.TextStyle,
    fontWeight: FontWeight = FontWeight.Normal
) {
    val context = LocalContext.current
    var label by remember(packageName) {
        mutableStateOf(appLabelCache.get(packageName) ?: packageName)
    }

    LaunchedEffect(packageName) {
        if (appLabelCache.get(packageName) == null) {
            val resolved = withContext(Dispatchers.IO) {
                try {
                    val pm = context.packageManager
                    val info = pm.getApplicationInfo(
                        packageName,
                        android.content.pm.PackageManager.MATCH_UNINSTALLED_PACKAGES
                    )
                    pm.getApplicationLabel(info).toString().takeIf { it.isNotBlank() } ?: packageName
                } catch (_: Exception) {
                    packageName
                }
            }
            appLabelCache.put(packageName, resolved)
            label = resolved
        }
    }

    Text(
        text = label,
        style = style,
        fontWeight = fontWeight,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}
