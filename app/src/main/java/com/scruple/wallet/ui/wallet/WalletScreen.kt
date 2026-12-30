package com.scruple.wallet.ui.wallet

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NorthEast
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SouthWest
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.scruple.wallet.ui.coins.CoinsActions
import com.scruple.wallet.ui.coins.MultisigSheetsHost
import com.scruple.wallet.ui.coins.MultisigUiState
import com.scruple.wallet.ui.coins.MultisigVaultsHost
import com.scruple.wallet.ui.components.AmountText
import com.scruple.wallet.ui.components.EmptyState
import com.scruple.wallet.ui.components.ScrupleCard
import com.scruple.wallet.ui.components.ScrupleIconMark
import com.scruple.wallet.ui.components.ScrupleWordmark
import com.scruple.wallet.ui.components.SectionHeader
import com.scruple.wallet.ui.components.SegmentedTabs
import com.scruple.wallet.ui.components.SignedAmountText
import com.scruple.wallet.ui.components.StatusPill
import com.scruple.wallet.ui.components.StatusTone
import com.scruple.wallet.ui.components.formatGrainsCount
import com.scruple.wallet.ui.components.formatGrainsToXsl
import com.scruple.wallet.ui.components.resolveColor
import com.scruple.wallet.ui.components.truncateMiddle
import com.scruple.wallet.ui.ecash.EcashActions
import com.scruple.wallet.ui.ecash.EcashActiveSheetHost
import com.scruple.wallet.ui.ecash.WalletLayerMode
import com.scruple.wallet.ui.ecash.ecashWalletItems
import com.scruple.wallet.ui.theme.ScrupleColors
import com.scruple.wallet.ui.theme.ScrupleRadius
import com.scruple.wallet.ui.theme.ScrupleSpacing
import com.scruple.wallet.ui.theme.ScrupleStroke
import com.scruple.wallet.ui.theme.ScrupleTextStyles
import com.scruple.wallet.ui.theme.scrupleColors
import com.scruple.wallet.ui.theme.tabular

/**
 * Primary Wallet Home screen: minimal top bar, hero balance card with `℈` & tabular numerals,
 * conditional breakdown chips, Send/Receive pills, active miner status strip, and recent activity.
 */
@Composable
fun WalletScreen(
    state: WalletUiState = WalletUiState(),
    actions: WalletActions = WalletActions.NoOp,
    ecashActions: EcashActions = EcashActions.NoOp,
    multisigState: MultisigUiState = MultisigUiState(),
    multisigActions: CoinsActions = CoinsActions.NoOp,
    modifier: Modifier = Modifier,
) {
    val semantic = MaterialTheme.scrupleColors
    val resolvedLockedTarget = if (state.activeWallet == null) {
        state.lockedWalletTarget ?: state.wallets.singleOrNull() ?: state.wallets.firstOrNull()
    } else {
        null
    }

    if (state.layerMode == WalletLayerMode.VAULTS && state.activeWallet != null) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = ScrupleSpacing.screenHorizontal,
                        vertical = ScrupleSpacing.md,
                    ),
                verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.sectionGap),
            ) {
                WalletTopBar(
                    activeWallet = state.activeWallet,
                    networkLabel = state.networkLabel,
                    nodeStatus = state.nodeStatus,
                    chainHeight = state.chainHeight,
                    headerHeight = state.headerHeight,
                    onWalletPillClick = { actions.onOpenSheet(WalletSheetMode.SWITCHER) },
                    onNodePillClick = actions::onNavigateToNode,
                )
                SegmentedTabs(
                    options = WalletLayerMode.entries.map { it.label },
                    selectedIndex = state.layerMode.ordinal,
                    onSelect = { idx -> actions.onSelectLayerMode(WalletLayerMode.entries[idx]) },
                )
            }
            MultisigVaultsHost(
                walletOpen = true,
                state = multisigState,
                actions = multisigActions,
                modifier = Modifier.weight(1f),
            )
        }
    } else {
        LazyColumn(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            contentPadding = PaddingValues(
                horizontal = ScrupleSpacing.screenHorizontal,
                vertical = ScrupleSpacing.md,
            ),
            verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.sectionGap),
        ) {
            // 1. Minimal contextual top bar: Wallet switcher pill + Node sync pill
            item(key = "wallet_top_bar") {
                WalletTopBar(
                    activeWallet = state.activeWallet,
                    lockedWallet = resolvedLockedTarget,
                    networkLabel = state.networkLabel,
                    nodeStatus = state.nodeStatus,
                    chainHeight = state.chainHeight,
                    headerHeight = state.headerHeight,
                    onWalletPillClick = { actions.onOpenSheet(WalletSheetMode.SWITCHER) },
                    onNodePillClick = actions::onNavigateToNode,
                )
            }

            // 1b. Direct eCash | On-Chain | Vaults switcher (shown once wallet is unlocked)
            if (state.activeWallet != null) {
                item(key = "wallet_layer_switcher") {
                    SegmentedTabs(
                        options = WalletLayerMode.entries.map { it.label },
                        selectedIndex = state.layerMode.ordinal,
                        onSelect = { idx -> actions.onSelectLayerMode(WalletLayerMode.entries[idx]) },
                    )
                }
            }

            // Optional transient banner (status / error)
            if (!state.bannerMessage.isNullOrBlank()) {
                item(key = "wallet_banner") {
                    val tone = if (state.bannerIsError) StatusTone.NEGATIVE else StatusTone.POSITIVE
                    val tint = tone.resolveColor()
                    ScrupleCard(
                        containerColor = tint.copy(alpha = ScrupleColors.BadgeTintAlpha),
                        borderColor = tint.copy(alpha = 0.35f),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = state.bannerMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = tint,
                        )
                    }
                }
            }

            // 2. Startup loading / Locked unlock prompt / First-time setup OR Unlocked Body
            if (state.activeWallet == null) {
                if (state.isWalletInitializing) {
                    item(key = "wallet_initializing") {
                        ScrupleCard(contentPadding = PaddingValues(ScrupleSpacing.xl)) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(28.dp),
                                    strokeWidth = 2.5.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = "Opening wallet…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else if (resolvedLockedTarget != null) {
                    item(key = "wallet_locked_unlock") {
                        WalletLockedUnlockCard(
                            wallet = resolvedLockedTarget,
                            hasMultipleWallets = state.wallets.size > 1,
                            onboarding = state.onboardingState,
                            preparedReceiveAvailableCount = state.ecashState.preparedAvailableCount,
                            preparedReceivePendingReceiptCount = state.ecashState.preparedPendingReceiptCount,
                            preparedReceivePendingWalCount = state.ecashState.preparedPendingWalCount,
                            onPassphraseChanged = actions::onOnboardingPassphraseChanged,
                            onUnlockSubmit = actions::onUnlockWalletSubmit,
                            onOpenUnencrypted = { actions.onSelectWallet(resolvedLockedTarget) },
                            onOpenSwitcher = { actions.onOpenSheet(WalletSheetMode.SWITCHER) },
                            onClaimPreparedBearer = ecashActions::onReceivePreparedWhileLockedSubmit,
                            onRecoverPreparedPending = { ecashActions.onRecoverPreparedPending(null) },
                        )
                    }
                } else {
                    item(key = "wallet_empty_onboarding") {
                        WalletFirstTimeSetupCard(
                            onCreateWallet = { actions.onOpenSheet(WalletSheetMode.CREATE) },
                            onRecoverWallet = { actions.onOpenSheet(WalletSheetMode.RECOVER) },
                            onPairSharedVault = actions::onOpenMultisigPairing,
                        )
                    }
                }
            } else if (state.layerMode == WalletLayerMode.ECASH) {
                ecashWalletItems(
                    state = state.ecashState,
                    showGrains = state.showGrainsUnit,
                    onToggleUnit = actions::onToggleUnit,
                    onSwitchToOnChain = { actions.onSelectLayerMode(WalletLayerMode.ON_CHAIN) },
                    onNavigateToCoinsActivity = actions::onNavigateToCoinsActivity,
                    actions = ecashActions,
                )
            } else {
                item(key = "wallet_balance_hero") {
                    WalletBalanceHeroCard(
                        balance = state.balance,
                        showGrains = state.showGrainsUnit,
                        onToggleUnit = actions::onToggleUnit,
                        onSendClick = { actions.onOpenSheet(WalletSheetMode.SEND) },
                        onReceiveClick = { actions.onOpenSheet(WalletSheetMode.RECEIVE) },
                        onFrozenClick = actions::onNavigateToCoinsUtxos,
                    )
                }
            }

            // 3. Subtle Active Miner Banner (only while mining or initializing, in On-Chain view)
            if (state.layerMode == WalletLayerMode.ON_CHAIN &&
                (state.activeMiner.isActive || state.activeMiner.isInitializing)
            ) {
                item(key = "wallet_miner_banner") {
                    ActiveMinerStrip(
                        miner = state.activeMiner,
                        onOpenMiner = actions::onNavigateToMiner,
                        onStopMiner = actions::onStopMinerQuick,
                    )
                }
            }

            // 4. Recent On-Chain Activity preview (when wallet is unlocked & in On-Chain mode)
            if (state.activeWallet != null && state.layerMode == WalletLayerMode.ON_CHAIN) {
                item(key = "recent_activity_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
                    ) {
                        SectionHeader(
                            title = "Recent Activity",
                            actionLabel = if (state.recentActivity.isNotEmpty()) "See all" else null,
                            onAction = actions::onNavigateToCoinsActivity,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = actions::onRescanWallet,
                            enabled = !state.isHistoryScanning,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = "Rescan HD wallet",
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(modifier = Modifier.size(4.dp))
                            Text(
                                text = if (state.isHistoryScanning) "Rescanning…" else "Rescan",
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }

                if (state.isHistoryScanning) {
                    item(key = "history_scanning_pill") {
                        StatusPill(
                            text = "Rescanning HD addresses & chain history…",
                            tone = StatusTone.WARNING,
                            leadingDot = true,
                        )
                    }
                }

                if (state.recentActivity.isEmpty()) {
                    item(key = "recent_activity_empty") {
                        ScrupleCard {
                            EmptyState(
                                title = "No transactions yet",
                                description = "Receive XSL or start solo mining to see incoming coins here.",
                                icon = Icons.Outlined.AccountBalanceWallet,
                                primaryActionLabel = "Receive XSL",
                                onPrimaryAction = { actions.onOpenSheet(WalletSheetMode.RECEIVE) },
                            )
                        }
                    }
                } else {
                    item(key = "recent_activity_list") {
                        ScrupleCard(contentPadding = PaddingValues(0.dp)) {
                            val previewRows = state.recentActivity.take(6)
                            previewRows.forEachIndexed { index, row ->
                                WalletActivityListRow(
                                    row = row,
                                    onClick = { actions.onOpenTxDetail(row.txidHex) },
                                )
                                if (index < previewRows.lastIndex) {
                                    HorizontalDivider(
                                        color = semantic.hairline,
                                        modifier = Modifier.padding(horizontal = ScrupleSpacing.md),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item(key = "wallet_bottom_spacer") {
                Spacer(modifier = Modifier.height(ScrupleSpacing.sm))
            }
        }
    }

    // Active Modal Bottom Sheets
    when (state.activeSheet) {
        WalletSheetMode.SEND -> {
            SendSheet(
                state = state.sendState,
                actions = actions,
                onDismiss = actions::onDismissSheet,
            )
        }
        WalletSheetMode.RECEIVE -> {
            ReceiveSheet(
                state = state.receiveState,
                actions = actions,
                onDismiss = actions::onDismissSheet,
            )
        }
        WalletSheetMode.SWITCHER,
        WalletSheetMode.UNLOCK,
        WalletSheetMode.CREATE,
        WalletSheetMode.BACKUP,
        WalletSheetMode.VIEW_SEED_PHRASE,
        WalletSheetMode.RECOVER,
        WalletSheetMode.ENCRYPT,
        WalletSheetMode.DELETE,
        WalletSheetMode.RENAME,
        WalletSheetMode.SUBSEED_PROVISION,
        -> {
            WalletOnboardingSheet(
                mode = state.activeSheet,
                activeWallet = state.activeWallet,
                wallets = state.wallets,
                onboarding = state.onboardingState,
                actions = actions,
                onDismiss = actions::onDismissSheet,
                networkLabel = state.networkLabel,
                pendingOutgoingGrains = state.balance.pendingOutgoingGrains,
            )
        }
        WalletSheetMode.NONE -> Unit
    }

    // Active eCash Modal Bottom Sheets
    EcashActiveSheetHost(
        state = state.ecashState,
        actions = ecashActions,
    )

    // Active Shared Vaults (Multisig) Modal Bottom Sheets
    MultisigSheetsHost(
        walletOpen = state.activeWallet != null,
        state = multisigState,
        actions = multisigActions,
    )
}

@Composable
private fun WalletTopBar(
    activeWallet: WalletSummaryUi?,
    lockedWallet: WalletSummaryUi? = null,
    networkLabel: String,
    nodeStatus: NodeStatusUi,
    chainHeight: Long,
    headerHeight: Long,
    onWalletPillClick: () -> Unit,
    onNodePillClick: () -> Unit,
) {
    val semantic = MaterialTheme.scrupleColors

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Active wallet selector pill
        Surface(
            onClick = onWalletPillClick,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Row(
                modifier = Modifier.padding(start = 6.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
            ) {
                ScrupleIconMark(size = 24.dp)
                Text(
                    text = activeWallet?.name ?: lockedWallet?.name ?: "Scruple Wallet",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (activeWallet?.isEncrypted == true || lockedWallet?.isEncrypted == true) {
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = if (activeWallet != null) "Encrypted" else "Locked",
                        tint = if (activeWallet != null) semantic.positive else semantic.warning,
                        modifier = Modifier.size(14.dp),
                    )
                }
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowDown,
                    contentDescription = "Switch wallet",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        // Node sync & full network status pill (never truncates TESTNET; stays visible while syncing)
        val normalizedNet = stateNetworkLabelOrDefault(networkLabel)
        val netTone = networkLabelTone(normalizedNet)
        val netColor = netTone.resolveColor()
        val isNonMainnet = normalizedNet != "MAINNET"
        val nodeSuffix = when {
            nodeStatus == NodeStatusUi.SYNCING && headerHeight > chainHeight ->
                "#${formatGrainsCount(chainHeight)}/${formatGrainsCount(headerHeight)}"
            nodeStatus == NodeStatusUi.CONNECTED && chainHeight > 0L ->
                "#${formatGrainsCount(chainHeight)}"
            else -> nodeStatus.label
        }
        Surface(
            onClick = onNodePillClick,
            shape = CircleShape,
            color = if (isNonMainnet) netColor.copy(alpha = ScrupleColors.BadgeTintAlpha) else MaterialTheme.colorScheme.surface,
            border = BorderStroke(
                ScrupleStroke.hairline,
                if (isNonMainnet) netColor.copy(alpha = 0.45f) else semantic.hairline,
            ),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(nodeStatus.tone.resolveColor()),
                )
                Text(
                    text = normalizedNet,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = netColor,
                    maxLines = 1,
                )
                Text(
                    text = "· $nodeSuffix",
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun stateNetworkLabelOrDefault(raw: String): String =
    raw.trim().uppercase().ifBlank { "MAINNET" }

@Composable
private fun WalletLockedUnlockCard(
    wallet: WalletSummaryUi,
    hasMultipleWallets: Boolean,
    onboarding: WalletOnboardingUiState,
    preparedReceiveAvailableCount: Int = 0,
    preparedReceivePendingReceiptCount: Int = 0,
    preparedReceivePendingWalCount: Int = 0,
    onPassphraseChanged: (String) -> Unit,
    onUnlockSubmit: () -> Unit,
    onOpenUnencrypted: () -> Unit,
    onOpenSwitcher: () -> Unit,
    onClaimPreparedBearer: (String) -> Unit = {},
    onRecoverPreparedPending: () -> Unit = {},
) {
    val semantic = MaterialTheme.scrupleColors
    var revealPassphrase by remember(wallet.id) { mutableStateOf(false) }
    var showSeedlessReceive by remember(wallet.id) { mutableStateOf(false) }
    var seedlessTokenInput by remember(wallet.id) { mutableStateOf("") }

    ScrupleCard(
        contentPadding = PaddingValues(ScrupleSpacing.lg),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
        ) {
            Spacer(modifier = Modifier.height(ScrupleSpacing.xs))
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = ScrupleColors.BadgeTintAlpha)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs),
                ) {
                    Text(
                        text = "Unlock ${wallet.name}",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (wallet.isSubSeed) {
                        StatusPill(
                            text = wallet.subseedIndex?.let { "Sub #$it" } ?: "Sub-Seed",
                            tone = StatusTone.INFO,
                        )
                    }
                }
                Text(
                    text = if (wallet.isEncrypted) {
                        "Enter your passphrase to open your wallet."
                    } else {
                        "Tap below to open your wallet."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (wallet.isEncrypted) {
                OutlinedTextField(
                    value = onboarding.passphrase,
                    onValueChange = onPassphraseChanged,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Passphrase") },
                    singleLine = true,
                    visualTransformation = if (revealPassphrase) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (onboarding.passphrase.isNotEmpty() && !onboarding.isWorking) {
                                onUnlockSubmit()
                            }
                        },
                    ),
                    trailingIcon = {
                        IconButton(onClick = { revealPassphrase = !revealPassphrase }) {
                            Icon(
                                imageVector = if (revealPassphrase) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = "Toggle visibility",
                            )
                        }
                    },
                    shape = RoundedCornerShape(ScrupleRadius.md),
                )

                if (!onboarding.errorMessage.isNullOrBlank()) {
                    Text(
                        text = onboarding.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.negative,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Button(
                    onClick = onUnlockSubmit,
                    enabled = onboarding.passphrase.isNotEmpty() && !onboarding.isWorking,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                ) {
                    if (onboarding.isWorking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Text("Unlocking…")
                    } else {
                        Text(
                            text = "Unlock Wallet",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                }
            } else {
                Button(
                    onClick = onOpenUnencrypted,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                ) {
                    Text(
                        text = "Open Wallet",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }

            if (preparedReceiveAvailableCount > 0 ||
                preparedReceivePendingReceiptCount > 0 ||
                preparedReceivePendingWalCount > 0
            ) {
                HorizontalDivider(color = semantic.hairline)
                if (preparedReceiveAvailableCount > 0) {
                    if (!showSeedlessReceive) {
                        OutlinedButton(
                            onClick = { showSeedlessReceive = true },
                            shape = CircleShape,
                            border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Receive Bearer eCash While Locked ($preparedReceiveAvailableCount ready)")
                        }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs),
                        ) {
                            Text(
                                text = "Seedless Bearer Receive ($preparedReceiveAvailableCount secrets ready)",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedTextField(
                                value = seedlessTokenInput,
                                onValueChange = { seedlessTokenInput = it },
                                modifier = Modifier.fillMaxWidth(),
                                placeholder = { Text("Paste scashA… bearer payment code") },
                                textStyle = ScrupleTextStyles.monoData,
                                minLines = 2,
                                maxLines = 3,
                                shape = RoundedCornerShape(ScrupleRadius.md),
                            )
                            Button(
                                onClick = {
                                    val raw = seedlessTokenInput.trim()
                                    if (raw.isNotEmpty()) {
                                        onClaimPreparedBearer(raw)
                                        seedlessTokenInput = ""
                                    }
                                },
                                enabled = seedlessTokenInput.trim().startsWith("scashA"),
                                shape = CircleShape,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Swap & Claim Without Unlocking")
                            }
                        }
                    }
                }
                if (preparedReceivePendingReceiptCount > 0) {
                    Text(
                        text = "$preparedReceivePendingReceiptCount seedless receipt(s) queued — unlock to import into balance.",
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.positive,
                    )
                }
                if (preparedReceivePendingWalCount > 0) {
                    OutlinedButton(
                        onClick = onRecoverPreparedPending,
                        shape = CircleShape,
                        border = BorderStroke(ScrupleStroke.hairline, semantic.warning.copy(alpha = 0.6f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = semantic.warning),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Recover Pending Swap ($preparedReceivePendingWalCount)")
                    }
                }
            }

            if (hasMultipleWallets) {
                TextButton(
                    onClick = onOpenSwitcher,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Switch wallet")
                }
            }
        }
    }
}

@Composable
private fun WalletFirstTimeSetupCard(
    onCreateWallet: () -> Unit,
    onRecoverWallet: () -> Unit,
    onPairSharedVault: () -> Unit,
) {
    ScrupleCard(
        contentPadding = PaddingValues(ScrupleSpacing.lg),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
        ) {
            Spacer(modifier = Modifier.height(ScrupleSpacing.xs))
            ScrupleWordmark(height = 38.dp)
            Text(
                text = "Post-quantum eCash and self-custody Scruple wallet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(ScrupleSpacing.xxs))
            Button(
                onClick = onCreateWallet,
                shape = CircleShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
            ) {
                Text(
                    text = "Create Wallet",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                )
            }
            OutlinedButton(
                onClick = onRecoverWallet,
                shape = CircleShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
            ) {
                Text("Recover Wallet")
            }
            TextButton(
                onClick = onPairSharedVault,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Shield,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.size(6.dp))
                Text("Pair Shared Vault with PC")
            }
        }
    }
}

@Composable
private fun WalletBalanceHeroCard(
    balance: BalanceBreakdownUi,
    showGrains: Boolean,
    onToggleUnit: () -> Unit,
    onSendClick: () -> Unit,
    onReceiveClick: () -> Unit,
    onFrozenClick: () -> Unit,
) {
    val semantic = MaterialTheme.scrupleColors

    ScrupleCard(
        contentPadding = PaddingValues(ScrupleSpacing.lg),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
        ) {
            // Hero spendable balance (tappable to toggle XSL / grains)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(ScrupleRadius.md))
                    .clickable(onClick = onToggleUnit)
                    .padding(vertical = ScrupleSpacing.xxs),
                verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "SPENDABLE BALANCE",
                        style = ScrupleTextStyles.sectionEyebrow,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "${balance.utxoCount} UTXO${if (balance.utxoCount == 1) "" else "s"}",
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                AmountText(
                    grains = balance.spendableGrains,
                    style = ScrupleTextStyles.displayHero,
                    color = MaterialTheme.colorScheme.onSurface,
                    glyphColor = MaterialTheme.colorScheme.primary,
                    showGrains = showGrains,
                    showTicker = true,
                )

                val subtitle = if (showGrains) {
                    "℈ ${formatGrainsToXsl(balance.spendableGrains)} XSL · tap to switch"
                } else {
                    "${formatGrainsCount(balance.spendableGrains)} grains"
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Dedicated Unconfirmed (Mempool) Balance Card whenever any mempool tx affects the wallet
            val hasUnconfirmedMempool = balance.unconfirmedIncomingGrains > 0L ||
                balance.pendingOutgoingGrains > 0L ||
                balance.unconfirmedTxCount > 0
            if (hasUnconfirmedMempool) {
                val mempoolTone = if (balance.unconfirmedReceivedGrains > 0L) StatusTone.POSITIVE else StatusTone.WARNING
                val mempoolTint = mempoolTone.resolveColor()
                ScrupleCard(
                    containerColor = mempoolTint.copy(alpha = 0.08f),
                    borderColor = mempoolTint.copy(alpha = 0.32f),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Schedule,
                                    contentDescription = null,
                                    tint = mempoolTint,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = "UNCONFIRMED (MEMPOOL)",
                                    style = ScrupleTextStyles.sectionEyebrow,
                                    color = mempoolTint,
                                )
                            }
                            val txCount = balance.unconfirmedTxCount.coerceAtLeast(1)
                            StatusPill(
                                text = "$txCount pending tx${if (txCount == 1) "" else "s"}",
                                tone = mempoolTone,
                                leadingDot = true,
                            )
                        }

                        if (balance.unconfirmedIncomingGrains > 0L) {
                            val estText = if (showGrains) {
                                "Est. after confirm: ${formatGrainsCount(balance.estimatedAfterConfirmGrains)} gr"
                            } else {
                                "Est. after confirm: ℈${formatGrainsToXsl(balance.estimatedAfterConfirmGrains)} XSL"
                            }
                            Text(
                                text = estText,
                                style = MaterialTheme.typography.titleSmall.tabular().copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (balance.unconfirmedReceivedGrains > 0L) {
                                StatusPill(
                                    text = "Incoming +℈${formatGrainsToXsl(balance.unconfirmedReceivedGrains)} (unconfirmed)",
                                    tone = StatusTone.POSITIVE,
                                    icon = Icons.Outlined.Schedule,
                                )
                            }
                            if (balance.unconfirmedChangeGrains > 0L) {
                                StatusPill(
                                    text = "Change +℈${formatGrainsToXsl(balance.unconfirmedChangeGrains)} (unconfirmed)",
                                    tone = StatusTone.WARNING,
                                    icon = Icons.Outlined.Schedule,
                                )
                            }
                            if (balance.pendingOutgoingGrains > 0L) {
                                StatusPill(
                                    text = "Pending Out ℈${formatGrainsToXsl(balance.pendingOutgoingGrains)}",
                                    tone = StatusTone.INFO,
                                )
                            }
                        }
                    }
                }
            }

            // Conditional breakdown chips (Immature / Frozen)
            val hasBreakdown = balance.frozenCount > 0 || balance.immatureGrains > 0L
            if (hasBreakdown) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (balance.immatureGrains > 0L) {
                        StatusPill(
                            text = "Immature ℈${formatGrainsToXsl(balance.immatureGrains)}",
                            tone = StatusTone.WARNING,
                            icon = Icons.Outlined.Schedule,
                        )
                    }
                    if (balance.frozenCount > 0) {
                        StatusPill(
                            text = "Frozen ℈${formatGrainsToXsl(balance.frozenGrains)} (${balance.frozenCount})",
                            tone = StatusTone.FROZEN,
                            icon = Icons.Outlined.AcUnit,
                            modifier = Modifier.clickable(onClick = onFrozenClick),
                        )
                    }
                }
            }

            // Primary pill buttons: Send & Receive
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
            ) {
                Button(
                    onClick = onSendClick,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.NorthEast,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(
                        text = "Send",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }

                OutlinedButton(
                    onClick = onReceiveClick,
                    shape = CircleShape,
                    border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.SouthWest,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(
                        text = "Receive",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveMinerStrip(
    miner: ActiveMinerBannerUi,
    onOpenMiner: () -> Unit,
    onStopMiner: () -> Unit,
) {
    val semantic = MaterialTheme.scrupleColors
    val accent = if (miner.isInitializing) semantic.warning else semantic.positive

    ScrupleCard(
        onClick = onOpenMiner,
        containerColor = accent.copy(alpha = 0.08f),
        borderColor = accent.copy(alpha = 0.28f),
        contentPadding = PaddingValues(horizontal = ScrupleSpacing.md, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(accent),
                )
                Column {
                    val headline = if (miner.isInitializing) {
                        "Initializing RandomX dataset…"
                    } else {
                        "Mining · ${formatGrainsCount(miner.hashrateHps)} H/s"
                    }
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.labelLarge.tabular(),
                        color = accent,
                    )
                    Text(
                        text = if (miner.statusText.isNotBlank()) {
                            miner.statusText
                        } else {
                            "${miner.blocksFoundSession} block${if (miner.blocksFoundSession == 1L) "" else "s"} found this session"
                        },
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            TextButton(
                onClick = onStopMiner,
                contentPadding = PaddingValues(horizontal = ScrupleSpacing.sm, vertical = 0.dp),
            ) {
                Text(
                    text = "Stop",
                    style = MaterialTheme.typography.labelLarge,
                    color = semantic.negative,
                )
            }
        }
    }
}

@Composable
fun WalletActivityListRow(
    row: WalletActivityRowUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val kindColor = row.kind.tone.resolveColor()
    val icon = when (row.kind) {
        WalletHistoryKind.MINED -> Icons.Outlined.Bolt
        WalletHistoryKind.RECEIVED -> Icons.Outlined.SouthWest
        WalletHistoryKind.SENT -> Icons.Outlined.NorthEast
        WalletHistoryKind.SELF_TRANSFER -> Icons.Outlined.SwapHoriz
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = ScrupleSpacing.md, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(kindColor.copy(alpha = ScrupleColors.BadgeTintAlpha)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = row.kind.label,
                tint = kindColor,
                modifier = Modifier.size(18.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = row.label?.takeIf { it.isNotBlank() } ?: row.kind.label,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!row.confirmed) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusPill(
                        text = "Unconfirmed",
                        tone = StatusTone.WARNING,
                        leadingDot = true,
                    )
                    Text(
                        text = "0 conf",
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            } else {
                val statusText = if (row.blockHeight != null) {
                    "${row.timestampLabel} · #${formatGrainsCount(row.blockHeight)}"
                } else {
                    "${row.timestampLabel} · Confirmed"
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            SignedAmountText(
                netGrains = row.netAmountGrains,
                style = MaterialTheme.typography.titleSmall,
                showTicker = false,
                colorOverride = kindColor,
            )
            Text(
                text = truncateMiddle(row.txidHex, 5),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
