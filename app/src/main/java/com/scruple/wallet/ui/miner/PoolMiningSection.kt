package com.scruple.wallet.ui.miner

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.scruple.wallet.miner.MinerStatus
import com.scruple.wallet.miner.pool.PoolProtocol
import com.scruple.wallet.ui.components.MonoAddressRow
import com.scruple.wallet.ui.components.SCRUPLE_TICKER
import com.scruple.wallet.ui.components.ScrupleCard
import com.scruple.wallet.ui.components.SectionHeader
import com.scruple.wallet.ui.components.StatusPill
import com.scruple.wallet.ui.components.StatusTone
import com.scruple.wallet.ui.components.formatGrainsToXsl
import com.scruple.wallet.ui.components.truncateMiddle
import com.scruple.wallet.ui.theme.ScrupleColors
import com.scruple.wallet.ui.theme.ScrupleRadius
import com.scruple.wallet.ui.theme.ScrupleSpacing
import com.scruple.wallet.ui.theme.ScrupleTextStyles
import com.scruple.wallet.ui.theme.monoTabular
import com.scruple.wallet.ui.theme.scrupleColors
import com.scruple.wallet.ui.theme.tabular
import java.util.Locale

/**
 * Pool Mining Hero card displaying connection status, live hashrate, TLS badge, and primary CTAs.
 */
@Composable
internal fun PoolHeroCard(
    state: MinerUiState,
    actions: MinerActions,
) {
    val semantic = MaterialTheme.scrupleColors
    val pool = state.pool
    val selected = pool.selectedPool
    val isPoolActive = state.isPoolSessionActive

    val (statusLabel, statusTone, showDot) = when {
        isPoolActive && state.status == MinerStatus.MINING && pool.connectedWs ->
            Triple("POOL · LIVE", StatusTone.POSITIVE, true)
        isPoolActive && state.status == MinerStatus.INITIALIZING_RANDOMX && !pool.connectedWs ->
            Triple("CONNECTING…", StatusTone.WARNING, true)
        isPoolActive && state.status == MinerStatus.INITIALIZING_RANDOMX ->
            Triple("INITIALIZING RANDOMX", StatusTone.WARNING, true)
        isPoolActive && state.status == MinerStatus.PAUSED ->
            Triple("PAUSED", StatusTone.INFO, false)
        isPoolActive && state.status == MinerStatus.PAUSED_THERMAL ->
            Triple("PAUSED · THERMAL", StatusTone.WARNING, true)
        isPoolActive && state.status == MinerStatus.PAUSED_BATTERY ->
            Triple("PAUSED · BATTERY", StatusTone.WARNING, true)
        state.status == MinerStatus.ERROR && state.mode == com.scruple.wallet.miner.MiningMode.POOL ->
            Triple("ERROR", StatusTone.NEGATIVE, true)
        selected != null ->
            Triple("POOL READY", StatusTone.MUTED, false)
        else ->
            Triple("NO POOL SAVED", StatusTone.MUTED, false)
    }

    ScrupleCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusPill(
                text = statusLabel,
                tone = statusTone,
                leadingDot = showDot,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (selected != null) {
                    StatusPill(
                        text = if (selected.isTls) "wss · TLS" else "ws://",
                        tone = if (selected.isTls) StatusTone.POSITIVE else StatusTone.WARNING,
                    )
                }
                if (isPoolActive) {
                    StatusPill(
                        text = if (state.jitActive) "JIT Active" else "Interpreted",
                        tone = if (state.jitActive) StatusTone.PRIMARY else StatusTone.WARNING,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(ScrupleSpacing.md))

        val shownHashrate = if (isPoolActive) state.liveHashrateHps else 0.0
        Text(
            text = formatPoolHashrate(shownHashrate),
            style = ScrupleTextStyles.displayHero,
            color = if (isPoolActive && state.status == MinerStatus.MINING) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.82f)
            },
            maxLines = 1,
        )

        Spacer(modifier = Modifier.height(ScrupleSpacing.xs))

        val subtitle = when {
            isPoolActive -> {
                val activeCount = if (state.status == MinerStatus.MINING) state.activeThreads else 0
                val pName = pool.poolName.ifBlank { selected?.name.orEmpty().ifBlank { "Pool" } }
                val worker = selected?.effectiveWorker ?: PoolProtocol.DEFAULT_WORKER_NAME
                "$pName · @$worker · $activeCount/${state.maxThreads} threads"
            }
            selected == null ->
                "Add a scruple-pool-v1 endpoint to mine shares without running a local node."
            !state.walletReady && selected.customAddress.isBlank() ->
                "Unlock a wallet or set a custom payout address on '${selected.name}' to mine."
            else ->
                "${selected.name} · @${selected.effectiveWorker} · Peak ${formatPoolHashrate(state.peakHashrateHps)}"
        }
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall.tabular(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        if (pool.plaintextWs && selected != null) {
            Spacer(modifier = Modifier.height(ScrupleSpacing.sm))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(ScrupleRadius.md))
                    .background(semantic.warning.copy(alpha = ScrupleColors.BadgeTintAlpha))
                    .padding(ScrupleSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = semantic.warning,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Unencrypted remote ws:// endpoint — prefer wss:// outside localhost.",
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.warning,
                )
            }
        }

        val errMsg = pool.wsError
        if (!errMsg.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(ScrupleSpacing.sm))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(ScrupleRadius.md))
                    .background(semantic.negative.copy(alpha = ScrupleColors.BadgeTintAlpha))
                    .padding(ScrupleSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = semantic.negative,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = errMsg,
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.negative,
                )
            }
        }

        Spacer(modifier = Modifier.height(ScrupleSpacing.md))

        when {
            isPoolActive -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
                ) {
                    Button(
                        onClick = actions.onStop,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = semantic.negative,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                        shape = RoundedCornerShape(ScrupleRadius.md),
                        modifier = Modifier
                            .weight(1.3f)
                            .height(ScrupleSpacing.minTouchTarget),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Stop,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.size(ScrupleSpacing.xs))
                        Text("Stop Pool Mining")
                    }

                    OutlinedButton(
                        onClick = if (state.isPaused) actions.onResume else actions.onPause,
                        shape = RoundedCornerShape(ScrupleRadius.md),
                        modifier = Modifier
                            .weight(1f)
                            .height(ScrupleSpacing.minTouchTarget),
                    ) {
                        Icon(
                            imageVector = if (state.isPaused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.size(ScrupleSpacing.xs))
                        Text(if (state.isPaused) "Resume" else "Pause")
                    }
                }
            }

            selected == null -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
                ) {
                    Button(
                        onClick = actions.onOpenAddPool,
                        shape = RoundedCornerShape(ScrupleRadius.md),
                        modifier = Modifier
                            .weight(1.1f)
                            .height(ScrupleSpacing.minTouchTarget),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.size(ScrupleSpacing.xs))
                        Text("Add Pool")
                    }

                    OutlinedButton(
                        onClick = actions.onOpenPoolsDirectory,
                        shape = RoundedCornerShape(ScrupleRadius.md),
                        modifier = Modifier
                            .weight(1.1f)
                            .height(ScrupleSpacing.minTouchTarget),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.size(ScrupleSpacing.xs))
                        Text("Browse Pools", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            !state.walletReady && selected.customAddress.isBlank() -> {
                Button(
                    onClick = actions.onOpenWallet,
                    shape = RoundedCornerShape(ScrupleRadius.md),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(ScrupleSpacing.minTouchTarget),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AccountBalanceWallet,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.size(ScrupleSpacing.xs))
                    Text(state.walletActionLabel.ifBlank { "Unlock Wallet" })
                }
            }

            else -> {
                Button(
                    onClick = actions.onStartPoolMining,
                    enabled = state.canStartPoolMining,
                    shape = RoundedCornerShape(ScrupleRadius.md),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(ScrupleSpacing.minTouchTarget),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.size(ScrupleSpacing.xs))
                    Text("Start Pool Mining")
                }
            }
        }
    }
}

/**
 * Saved Pool selector, `pools.scruple.money` discovery link, and inline Add/Edit profile form.
 */
@Composable
internal fun PoolProfilesCard(
    state: MinerUiState,
    actions: MinerActions,
) {
    val semantic = MaterialTheme.scrupleColors
    val pool = state.pool
    val editable = !state.isRunningOrPaused

    ScrupleCard {
        SectionHeader(
            title = "Mining Pools",
            trailingContent = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusPill(text = PoolProtocol.PROTOCOL_VERSION, tone = StatusTone.INFO)
                    if (editable && !pool.editorOpen) {
                        TextButton(
                            onClick = actions.onOpenAddPool,
                            contentPadding = PaddingValues(horizontal = ScrupleSpacing.sm, vertical = 0.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Add,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.size(2.dp))
                            Text("Add")
                        }
                    }
                }
            },
        )

        Spacer(modifier = Modifier.height(ScrupleSpacing.sm))

        // Helpful link to pools.scruple.money to compare fees, hashrate share & decentralization
        PoolsDirectoryLinkBanner(
            compact = pool.savedPools.isNotEmpty() && !pool.editorOpen,
            onOpenDirectory = actions.onOpenPoolsDirectory,
        )

        if (pool.savedPools.isNotEmpty()) {
            Spacer(modifier = Modifier.height(ScrupleSpacing.sm))
            Column(verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs)) {
                pool.savedPools.forEach { item ->
                    val isSelected = item.id == pool.selectedPoolId
                    val borderCol = if (isSelected) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                    } else {
                        semantic.hairline
                    }
                    val bgCol = if (isSelected) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(ScrupleRadius.md))
                            .background(bgCol)
                            .border(1.dp, borderCol, RoundedCornerShape(ScrupleRadius.md))
                            .clickable(enabled = editable) { actions.onSelectPool(item.id) }
                            .padding(horizontal = ScrupleSpacing.md, vertical = ScrupleSpacing.sm),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (isSelected) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primary),
                                    )
                                }
                                Text(
                                    text = item.name,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                text = item.url,
                                style = MaterialTheme.typography.labelMedium.monoTabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val payoutTag = if (item.customAddress.isBlank()) {
                                "Wallet default"
                            } else {
                                "Custom ${truncateMiddle(item.customAddress, keep = 6)}"
                            }
                            Text(
                                text = "@${item.effectiveWorker} · $payoutTag",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        if (editable && isSelected) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { actions.onOpenEditPool(item.id) },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Edit,
                                        contentDescription = "Edit pool",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                IconButton(
                                    onClick = { actions.onRemovePoolProfile(item.id) },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DeleteOutline,
                                        contentDescription = "Remove pool",
                                        tint = semantic.negative,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(visible = pool.editorOpen && editable) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(modifier = Modifier.height(ScrupleSpacing.md))
                HorizontalDivider(color = semantic.hairline)
                Spacer(modifier = Modifier.height(ScrupleSpacing.md))
                PoolProfileEditorForm(
                    draft = pool.editorDraft,
                    defaultWalletAddress = pool.defaultWalletPayoutAddress,
                    actions = actions,
                )
            }
        }
    }
}

@Composable
private fun PoolsDirectoryLinkBanner(
    compact: Boolean,
    onOpenDirectory: () -> Unit,
) {
    val semantic = MaterialTheme.scrupleColors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(ScrupleRadius.md))
            .background(semantic.info.copy(alpha = 0.10f))
            .border(1.dp, semantic.info.copy(alpha = 0.25f), RoundedCornerShape(ScrupleRadius.md))
            .clickable(onClick = onOpenDirectory)
            .padding(
                horizontal = ScrupleSpacing.md,
                vertical = if (compact) ScrupleSpacing.sm else ScrupleSpacing.md,
            ),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Public,
                contentDescription = null,
                tint = semantic.info,
                modifier = Modifier.size(18.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (compact) {
                        "Find & compare pools at pools.scruple.money"
                    } else {
                        "Need help choosing a pool?"
                    },
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (!compact) {
                    Text(
                        text = "Visit pools.scruple.money to compare live fees, decentralization, and copy a wss:// endpoint.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
            contentDescription = "Open pools.scruple.money",
            tint = semantic.info,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun PoolProfileEditorForm(
    draft: PoolProfileDraftUi,
    defaultWalletAddress: String?,
    actions: MinerActions,
) {
    val semantic = MaterialTheme.scrupleColors

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
    ) {
        Text(
            text = if (draft.isEditing) "EDIT POOL PROFILE" else "ADD POOL PROFILE",
            style = ScrupleTextStyles.sectionEyebrow,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // 1. Pool Display Name
        OutlinedTextField(
            value = draft.name,
            onValueChange = { actions.onPoolDraftChanged(it, draft.url, draft.worker, draft.customAddress) },
            label = { Text("Pool Display Name") },
            placeholder = { Text("e.g. Community Pool") },
            singleLine = true,
            trailingIcon = {
                StatusPill(
                    text = if (draft.isNameValid) "OK" else "Required",
                    tone = if (draft.isNameValid) StatusTone.POSITIVE else StatusTone.WARNING,
                )
            },
            modifier = Modifier.fillMaxWidth(),
        )

        // 2. Pool WebSocket URL
        OutlinedTextField(
            value = draft.url,
            onValueChange = { actions.onPoolDraftChanged(draft.name, it, draft.worker, draft.customAddress) },
            label = { Text("Pool WebSocket URL") },
            placeholder = { Text("wss://pool.example.com/ws") },
            singleLine = true,
            isError = draft.url.isNotBlank() && !draft.isUrlValid,
            supportingText = {
                val msg = when {
                    draft.url.isNotBlank() && !draft.isUrlValid ->
                        draft.urlError ?: "Expected ws:// or wss:// endpoint"
                    draft.isUnencryptedRemoteUrl ->
                        "Warning: remote ws:// is unencrypted; prefer wss:// outside localhost."
                    else ->
                        "Server ws:// or wss:// endpoint speaking ${PoolProtocol.PROTOCOL_VERSION}."
                }
                Text(
                    text = msg,
                    color = when {
                        draft.url.isNotBlank() && !draft.isUrlValid -> semantic.negative
                        draft.isUnencryptedRemoteUrl -> semantic.warning
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            },
            modifier = Modifier.fillMaxWidth(),
        )

        // 3. Worker Name
        OutlinedTextField(
            value = draft.worker,
            onValueChange = { actions.onPoolDraftChanged(draft.name, draft.url, it, draft.customAddress) },
            label = { Text("Worker Name") },
            placeholder = { Text(PoolProtocol.DEFAULT_WORKER_NAME) },
            singleLine = true,
            supportingText = {
                Text("Identifies this phone on the pool (blank -> ${PoolProtocol.DEFAULT_WORKER_NAME}).")
            },
            modifier = Modifier.fillMaxWidth(),
        )

        // 4. Optional Payout Address Override
        val walletHint = defaultWalletAddress?.let { "Wallet ${truncateMiddle(it, keep = 6)}" } ?: "Wallet default"
        OutlinedTextField(
            value = draft.customAddress,
            onValueChange = { actions.onPoolDraftChanged(draft.name, draft.url, draft.worker, it) },
            label = { Text("Payout Address (Optional Override)") },
            placeholder = { Text("Leave blank to use $walletHint") },
            singleLine = true,
            isError = draft.customAddress.isNotBlank() && !draft.isCustomAddressValid,
            supportingText = {
                val msg = if (draft.customAddress.isNotBlank() && !draft.isCustomAddressValid) {
                    draft.addressError ?: "Invalid Scruple address for active network"
                } else {
                    "Optional xsl1... override; leave blank to credit your open wallet ($walletHint)."
                }
                Text(
                    text = msg,
                    color = if (draft.customAddress.isNotBlank() && !draft.isCustomAddressValid) {
                        semantic.negative
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            },
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
        ) {
            Button(
                onClick = actions.onSavePoolProfile,
                enabled = draft.canSave,
                shape = RoundedCornerShape(ScrupleRadius.md),
                modifier = Modifier
                    .weight(1.2f)
                    .height(ScrupleSpacing.minTouchTarget),
            ) {
                Text(if (draft.isEditing) "Update Pool" else "Save Pool")
            }

            OutlinedButton(
                onClick = actions.onCancelPoolEditor,
                shape = RoundedCornerShape(ScrupleRadius.md),
                modifier = Modifier
                    .weight(0.8f)
                    .height(ScrupleSpacing.minTouchTarget),
            ) {
                Text("Cancel")
            }
        }
    }
}

/**
 * Lightweight Pool Stats card showing essential payout, share, and pool metrics without heavy
 * desktop charts or multi-tab ledgers.
 */
@Composable
internal fun PoolStatsCard(
    state: MinerUiState,
    actions: MinerActions,
) {
    val semantic = MaterialTheme.scrupleColors
    val pool = state.pool
    val minPay = if (pool.minPayoutGrains > 0L) pool.minPayoutGrains else 10_000_000L
    val minPayPct = ((pool.pendingGrains.toDouble() / minPay.toDouble()) * 100.0).coerceIn(0.0, 100.0)

    ScrupleCard {
        SectionHeader(
            title = "Pool Stats",
            trailingContent = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (pool.feeBps > 0) {
                        StatusPill(
                            text = String.format(Locale.US, "%.2f%% fee", pool.feeBps / 100.0),
                            tone = StatusTone.MUTED,
                        )
                    }
                    IconButton(
                        onClick = actions.onRefreshPoolStats,
                        enabled = !pool.isRefreshingStats,
                        modifier = Modifier.size(32.dp),
                    ) {
                        if (pool.isRefreshingStats) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp),
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = "Refresh pool stats",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            },
        )

        if (pool.canLoadWalletStats) {
            Spacer(modifier = Modifier.height(ScrupleSpacing.xs))
            OutlinedButton(
                onClick = actions.onLoadWalletPoolStats,
                shape = RoundedCornerShape(ScrupleRadius.md),
                contentPadding = PaddingValues(horizontal = ScrupleSpacing.md, vertical = 6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Outlined.AccountBalanceWallet,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.size(ScrupleSpacing.xs))
                Text("Load Wallet Balance & Shares (TLS)")
            }
        }

        Spacer(modifier = Modifier.height(ScrupleSpacing.sm))

        // Row 1: Pending Balance | Paid Out
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
        ) {
            PoolMetricCell(
                label = "PENDING",
                value = if (pool.hasAccountStats) "${formatGrainsToXsl(pool.pendingGrains)} $SCRUPLE_TICKER" else "—",
                subValue = if (pool.hasAccountStats) {
                    String.format(Locale.US, "%.0f%% of %s min", minPayPct, formatGrainsToXsl(minPay))
                } else {
                    "Min payout ${formatGrainsToXsl(minPay)} $SCRUPLE_TICKER"
                },
                valueColor = if (pool.pendingGrains > 0L) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            PoolMetricCell(
                label = "PAID OUT",
                value = if (pool.hasAccountStats) "${formatGrainsToXsl(pool.paidGrains)} $SCRUPLE_TICKER" else "—",
                subValue = when {
                    pool.estimatedNextBlockGrains > 0L ->
                        "Next blk ~${formatGrainsToXsl(pool.estimatedNextBlockGrains)} $SCRUPLE_TICKER"
                    pool.poolBlocksFound > 0L ->
                        "${pool.poolBlocksFound} pool block${if (pool.poolBlocksFound == 1L) "" else "s"}"
                    else -> null
                },
                valueColor = if (pool.paidGrains > 0L) semantic.positive else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(modifier = Modifier.height(ScrupleSpacing.sm))
        HorizontalDivider(color = semantic.hairline)
        Spacer(modifier = Modifier.height(ScrupleSpacing.sm))

        // Row 2: Shares | Pool Hashrate
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
        ) {
            val sharesSub = when {
                pool.shareDifficulty > 0L && pool.bestDifficulty > 0L ->
                    "Diff ${formatCompactCount(pool.shareDifficulty)} · Best ${formatCompactCount(pool.bestDifficulty)}"
                pool.shareDifficulty > 0L ->
                    "VarDiff ${formatCompactCount(pool.shareDifficulty)}"
                pool.bestDifficulty > 0L ->
                    "Best 1-in-${formatCompactCount(pool.bestDifficulty)}"
                else -> "Session shares"
            }
            PoolMetricCell(
                label = "YOUR SHARES",
                value = "${pool.acceptedShares} ok / ${pool.rejectedShares} rej",
                subValue = sharesSub,
                valueColor = if (pool.acceptedShares > 0L) semantic.info else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )

            val poolSub = buildString {
                if (pool.poolWorkers > 0) {
                    append("${pool.poolWorkers} worker${if (pool.poolWorkers == 1) "" else "s"}")
                }
                if (pool.poolNetworkSharePct > 0.0) {
                    if (isNotEmpty()) append(" · ")
                    append(String.format(Locale.US, "%.1f%% net", pool.poolNetworkSharePct))
                }
                if (isEmpty() && state.currentHeight > 0L) {
                    append("Height #${state.currentHeight}")
                }
            }.ifEmpty { null }
            PoolMetricCell(
                label = "POOL HASHRATE",
                value = if (pool.poolHashrateHps > 0L) formatPoolHashrate(pool.poolHashrateHps.toDouble()) else "—",
                subValue = poolSub,
                modifier = Modifier.weight(1f),
            )
        }

        // Payout address transparency row
        val payoutAddr = pool.effectivePayoutAddress
        if (!payoutAddr.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(ScrupleSpacing.sm))
            HorizontalDivider(color = semantic.hairline)
            Spacer(modifier = Modifier.height(ScrupleSpacing.sm))
            Text(
                text = if (pool.selectedPool?.customAddress.isNullOrBlank()) {
                    "POOL PAYOUT ADDRESS (WALLET)"
                } else {
                    "POOL PAYOUT ADDRESS (CUSTOM OVERRIDE)"
                },
                style = ScrupleTextStyles.sectionEyebrow,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(ScrupleSpacing.xs))
            MonoAddressRow(
                address = payoutAddr,
                truncateKeep = 12,
                onCopied = { actions.onCopyPayoutAddress(payoutAddr) },
            )
        }

        // Compact active workers summary (lightweight, max 4 rows)
        if (pool.workers.isNotEmpty()) {
            Spacer(modifier = Modifier.height(ScrupleSpacing.sm))
            HorizontalDivider(color = semantic.hairline)
            Spacer(modifier = Modifier.height(ScrupleSpacing.sm))
            Text(
                text = "CONNECTED WORKERS (${pool.workers.size})",
                style = ScrupleTextStyles.sectionEyebrow,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(ScrupleSpacing.xs))
            Column(verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs)) {
                pool.workers.take(4).forEach { w ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = "@${w.workerName}",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (w.isThisDevice) {
                                StatusPill(text = "This Phone", tone = StatusTone.PRIMARY)
                            }
                        }
                        Text(
                            text = buildString {
                                append(formatPoolHashrate(w.reportedHps.toDouble()))
                                if (w.shareDifficulty > 0L) {
                                    append(" · D${formatCompactCount(w.shareDifficulty)}")
                                }
                            },
                            style = MaterialTheme.typography.labelMedium.monoTabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        if (!pool.restError.isNullOrBlank() && !pool.restLoaded) {
            Spacer(modifier = Modifier.height(ScrupleSpacing.sm))
            Text(
                text = "Stats note: ${pool.restError}",
                style = MaterialTheme.typography.bodySmall,
                color = semantic.warning,
            )
        }
    }
}

@Composable
private fun PoolMetricCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    subValue: String? = null,
    valueColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = ScrupleTextStyles.sectionEyebrow,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold).tabular(),
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!subValue.isNullOrBlank()) {
            Text(
                text = subValue,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun formatPoolHashrate(hps: Double): String {
    val safe = if (hps.isFinite() && hps > 0.0) hps else 0.0
    return when {
        safe >= 1_000_000.0 -> String.format(Locale.US, "%.2f MH/s", safe / 1_000_000.0)
        safe >= 1_000.0 -> String.format(Locale.US, "%.2f kH/s", safe / 1_000.0)
        safe > 0.0 -> String.format(Locale.US, "%.1f H/s", safe)
        else -> "0.00 H/s"
    }
}

private fun formatCompactCount(n: Long): String {
    val safe = n.coerceAtLeast(0L)
    return when {
        safe >= 1_000_000_000L -> String.format(Locale.US, "%.1fB", safe / 1_000_000_000.0)
        safe >= 1_000_000L -> String.format(Locale.US, "%.1fM", safe / 1_000_000.0)
        safe >= 1_000L -> String.format(Locale.US, "%.1fK", safe / 1_000.0)
        else -> safe.toString()
    }
}

/**
 * Live decentralized pool directory card powered by `https://pools.scruple.money/api/v1/pools`,
 * matching `scruple` PR #70 (network decentralization KPIs, `<25%` share filter, inverse-share
 * weighted pool picker, and 1-tap Use/Save).
 */
@Composable
internal fun PoolDirectoryCard(
    state: MinerUiState,
    actions: MinerActions,
) {
    val semantic = MaterialTheme.scrupleColors
    val dir = state.pool.directory
    val editable = !state.isRunningOrPaused

    ScrupleCard {
        SectionHeader(
            title = "Recommended Pools",
            trailingContent = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val riskTone = when (dir.riskLevel.lowercase()) {
                        "healthy", "low" -> StatusTone.POSITIVE
                        "caution", "moderate", "elevated" -> StatusTone.WARNING
                        "critical", "high" -> StatusTone.NEGATIVE
                        else -> StatusTone.MUTED
                    }
                    if (dir.hasLoaded) {
                        StatusPill(
                            text = "${dir.recommendedCount} rec · ${dir.riskLevel.uppercase()}",
                            tone = riskTone,
                        )
                    }
                    IconButton(
                        onClick = actions.onRefreshPoolDirectory,
                        enabled = !dir.isLoading,
                        modifier = Modifier.size(32.dp),
                    ) {
                        if (dir.isLoading) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = "Refresh pool directory",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            },
        )

        Spacer(modifier = Modifier.height(ScrupleSpacing.xs))

        Text(
            text = "Live telemetry from pools.scruple.money — prefer smaller online TLS pools under 25% network share.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (dir.hasLoaded) {
            Spacer(modifier = Modifier.height(ScrupleSpacing.sm))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
            ) {
                PoolMetricCell(
                    label = "ONLINE POOLS",
                    value = "${dir.onlineCount}",
                    subValue = "${dir.recommendedCount} under 25%",
                    modifier = Modifier.weight(1f),
                )
                PoolMetricCell(
                    label = "HHI / SOLO",
                    value = if (dir.hhiNetwork > 0) "${dir.hhiNetwork}" else "—",
                    subValue = String.format(Locale.US, "%.0f%% solo/other", dir.soloUnknownSharePct),
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (!dir.alertTitle.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(ScrupleSpacing.sm))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(ScrupleRadius.md))
                    .background(semantic.warning.copy(alpha = ScrupleColors.BadgeTintAlpha))
                    .padding(ScrupleSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = semantic.warning,
                    modifier = Modifier.size(16.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = dir.alertTitle,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = semantic.warning,
                    )
                    if (!dir.alertMessage.isNullOrBlank()) {
                        Text(
                            text = dir.alertMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(ScrupleSpacing.sm))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = actions.onPickDecentralizedPool,
                enabled = editable && !dir.isLoading,
                shape = RoundedCornerShape(ScrupleRadius.md),
                contentPadding = PaddingValues(horizontal = ScrupleSpacing.md, vertical = 8.dp),
                modifier = Modifier.weight(1.2f),
            ) {
                Icon(Icons.Outlined.Shuffle, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.size(ScrupleSpacing.xs))
                Text("Pick Decentralized", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(
                onClick = actions.onSyncRecommendedPools,
                enabled = editable && !dir.isLoading && dir.recommendedCount > 0,
                shape = RoundedCornerShape(ScrupleRadius.md),
                contentPadding = PaddingValues(horizontal = ScrupleSpacing.sm, vertical = 8.dp),
                modifier = Modifier.weight(0.9f),
            ) {
                Icon(Icons.Outlined.Sync, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.size(4.dp))
                Text("Sync All", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        if (dir.entries.isNotEmpty()) {
            Spacer(modifier = Modifier.height(ScrupleSpacing.xs))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = dir.filterUnder25Only,
                    onClick = { actions.onToggleDirectoryUnder25Filter(!dir.filterUnder25Only) },
                    label = { Text("<25% Share Only") },
                )
                Text(
                    text = "${dir.entries.count { !dir.filterUnder25Only || it.isRecommended }} shown",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val visible = dir.entries.filter { !dir.filterUnder25Only || it.isRecommended }.take(8)
            Spacer(modifier = Modifier.height(ScrupleSpacing.xs))
            Column(verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs)) {
                visible.forEach { entry ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(ScrupleRadius.md))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                            .border(
                                1.dp,
                                if (entry.isActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.65f) else semantic.hairline,
                                RoundedCornerShape(ScrupleRadius.md),
                            )
                            .padding(horizontal = ScrupleSpacing.md, vertical = ScrupleSpacing.sm),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = entry.name,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (entry.isRecommended) {
                                    StatusPill(text = "Score ${entry.decentralizationScore}", tone = StatusTone.POSITIVE)
                                } else if (!entry.isOnline) {
                                    StatusPill(text = "Offline", tone = StatusTone.MUTED)
                                } else {
                                    StatusPill(text = "Caution", tone = StatusTone.WARNING)
                                }
                            }
                            Text(
                                text = buildString {
                                    append(String.format(Locale.US, "%.1f%% share · %.2f%% fee", entry.networkSharePct, entry.feeBps / 100.0))
                                    if (entry.regionLabel.isNotBlank()) append(" · ${entry.regionLabel}")
                                    if (entry.workers > 0) append(" · ${entry.workers}w")
                                },
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!entry.cautionReason.isNullOrBlank()) {
                                Text(
                                    text = entry.cautionReason,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = semantic.warning,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        if (editable) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (!entry.isSaved) {
                                    TextButton(
                                        onClick = { actions.onSaveDirectoryPool(entry.id) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    ) {
                                        Text("Save")
                                    }
                                }
                                TextButton(
                                    onClick = { actions.onUseDirectoryPool(entry.id) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                ) {
                                    Text(if (entry.isActive) "Active" else "Use")
                                }
                            }
                        }
                    }
                }
            }
        } else if (!dir.errorMessage.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(ScrupleSpacing.xs))
            Text(
                text = "Directory unavailable: ${dir.errorMessage}",
                style = MaterialTheme.typography.bodySmall,
                color = semantic.warning,
            )
        } else if (!dir.isLoading) {
            Spacer(modifier = Modifier.height(ScrupleSpacing.xs))
            Text(
                text = "Tap Refresh or Pick Decentralized to fetch live recommended Mainnet pools.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
