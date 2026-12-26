package com.scruple.wallet.ui.ecash

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallMade
import androidx.compose.material.icons.automirrored.outlined.CallReceived
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.NorthEast
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SouthWest
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.scruple.wallet.ecash.EcashConstants
import com.scruple.wallet.ui.coins.EcashActivityItemUi
import com.scruple.wallet.ui.components.AmountText
import com.scruple.wallet.ui.components.EmptyState
import com.scruple.wallet.ui.components.ScrupleCard
import com.scruple.wallet.ui.components.SectionHeader
import com.scruple.wallet.ui.components.SignedAmountText
import com.scruple.wallet.ui.components.StatusPill
import com.scruple.wallet.ui.components.StatusTone
import com.scruple.wallet.ui.components.formatGrainsCount
import com.scruple.wallet.ui.components.formatGrainsToXsl
import com.scruple.wallet.ui.components.resolveColor
import com.scruple.wallet.ui.components.truncateMiddle
import com.scruple.wallet.ui.theme.ScrupleColors
import com.scruple.wallet.ui.theme.ScrupleRadius
import com.scruple.wallet.ui.theme.ScrupleSpacing
import com.scruple.wallet.ui.theme.ScrupleStroke
import com.scruple.wallet.ui.theme.ScrupleTextStyles
import com.scruple.wallet.ui.theme.scrupleColors
import com.scruple.wallet.ui.theme.tabular

/**
 * Clean, plain-English eCash view rendered inside [WalletScreen] when [WalletLayerMode.ECASH]
 * is active. Uses consistent Pending/Confirmed terminology matching On-Chain balances.
 */
fun LazyListScope.ecashWalletItems(
    state: EcashUiState,
    showGrains: Boolean,
    onToggleUnit: () -> Unit,
    onSwitchToOnChain: () -> Unit,
    onNavigateToCoinsActivity: () -> Unit,
    actions: EcashActions,
) {
    if (!state.isAvailable) {
        item(key = "ecash_unavailable") {
            ScrupleCard {
                EmptyState(
                    title = "eCash unavailable",
                    description = "eCash isn't available on this device build right now.",
                    icon = Icons.Outlined.WarningAmber,
                    primaryActionLabel = "Back to On-Chain",
                    onPrimaryAction = onSwitchToOnChain,
                )
            }
        }
        return
    }

    // Optional busy strip
    if (state.isBusy && !state.busyMessage.isNullOrBlank()) {
        item(key = "ecash_busy_banner") {
            val tint = StatusTone.INFO.resolveColor()
            ScrupleCard(
                containerColor = tint.copy(alpha = ScrupleColors.BadgeTintAlpha),
                borderColor = tint.copy(alpha = 0.35f),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = tint,
                    )
                    Text(
                        text = state.busyMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = tint,
                    )
                }
            }
        }
    }

    // Optional transient banner
    if (!state.bannerMessage.isNullOrBlank()) {
        item(key = "ecash_banner") {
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

    // Optional separate eCash seed backup warning (when !usesSharedWalletSeed)
    if (state.isReady && !state.usesSharedWalletSeed) {
        item(key = "ecash_separate_seed_warning") {
            val warnTint = StatusTone.WARNING.resolveColor()
            ScrupleCard(
                containerColor = warnTint.copy(alpha = 0.08f),
                borderColor = warnTint.copy(alpha = 0.40f),
                contentPadding = PaddingValues(14.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = null,
                            tint = warnTint,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Separate eCash Backup Phrase",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = warnTint,
                        )
                    }
                    Text(
                        text = "This wallet uses a separate 24-word recovery phrase for eCash that is not shared with your on-chain wallet seed. Back it up on paper to protect your eCash balance.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = actions::onOpenBackupMnemonic,
                        shape = CircleShape,
                        border = BorderStroke(ScrupleStroke.hairline, warnTint.copy(alpha = 0.65f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = warnTint),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Key,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(
                            text = "Back Up eCash Phrase",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                }
            }
        }
    }

    // 2. Hero eCash Balance Card (with unified Pending card matching On-Chain!)
    item(key = "ecash_balance_hero") {
        EcashBalanceHeroCard(
            state = state,
            showGrains = showGrains,
            onToggleUnit = onToggleUnit,
            actions = actions,
        )
    }

    // 3. Pending Transfers (Interrupted Sends, Unclaimed Sent Payments, Deposits, Withdrawals)
    val interruptedSends = state.pendingSends
    val unclaimedSentTokens = state.sentTokens.filter { it.isUnclaimed }
    val activeDeposits = state.mintQuotes.filter { !it.isIssued && !it.state.equals("EXPIRED", true) }
    val activeWithdrawals = state.melts.filter { !it.isTerminal }

    if (interruptedSends.isNotEmpty() ||
        unclaimedSentTokens.isNotEmpty() ||
        activeDeposits.isNotEmpty() ||
        activeWithdrawals.isNotEmpty()
    ) {
        item(key = "ecash_pending_transfers_header") {
            SectionHeader(
                title = "Pending Transfers",
                actionLabel = "See all",
                onAction = onNavigateToCoinsActivity,
            )
        }
        item(key = "ecash_pending_transfers_list") {
            val semantic = MaterialTheme.scrupleColors
            ScrupleCard(contentPadding = PaddingValues(0.dp)) {
                var rendered = 0
                val totalCount = interruptedSends.size +
                    unclaimedSentTokens.size +
                    activeDeposits.size +
                    activeWithdrawals.size

                interruptedSends.forEach { pendingSend ->
                    EcashPendingSendRow(
                        pendingSend = pendingSend,
                        isBusy = state.isBusy,
                        onRecover = actions::onRecoverPending,
                    )
                    rendered++
                    if (rendered < totalCount) {
                        HorizontalDivider(
                            color = semantic.hairline,
                            modifier = Modifier.padding(horizontal = ScrupleSpacing.md),
                        )
                    }
                }

                unclaimedSentTokens.forEach { sentToken ->
                    EcashUnclaimedSentRow(
                        sentToken = sentToken,
                        isBusy = state.isBusy,
                        onOpen = { actions.onOpenSentTokenDetail(sentToken.id) },
                        onReclaim = { actions.onReclaimSentToken(sentToken.id) },
                    )
                    rendered++
                    if (rendered < totalCount) {
                        HorizontalDivider(
                            color = semantic.hairline,
                            modifier = Modifier.padding(horizontal = ScrupleSpacing.md),
                        )
                    }
                }

                activeDeposits.forEach { quote ->
                    EcashDepositRow(
                        quote = quote,
                        isBusy = state.isBusy,
                        onOpen = { actions.onMintOpenQuote(quote) },
                        onPayOnChain = { actions.onMintPayFromOnChain(quote.address, quote.amountGrains) },
                        onPoll = { actions.onMintPollQuote(quote.fedId, quote.quoteId) },
                        onClaim = { actions.onMintClaimQuote(quote.fedId, quote.quoteId) },
                    )
                    rendered++
                    if (rendered < totalCount) {
                        HorizontalDivider(
                            color = semantic.hairline,
                            modifier = Modifier.padding(horizontal = ScrupleSpacing.md),
                        )
                    }
                }
                activeWithdrawals.forEach { withdrawal ->
                    EcashWithdrawalRow(
                        withdrawal = withdrawal,
                        isBusy = state.isBusy,
                        onPoll = { actions.onMeltPollStatus(withdrawal.fedId, withdrawal.quoteId) },
                    )
                    rendered++
                    if (rendered < totalCount) {
                        HorizontalDivider(
                            color = semantic.hairline,
                            modifier = Modifier.padding(horizontal = ScrupleSpacing.md),
                        )
                    }
                }
            }
        }
    }

    // 4. Connected Mints Section
    item(key = "ecash_mints_header") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            SectionHeader(
                title = "eCash Mints",
                actionLabel = "+ Add Mint",
                onAction = { actions.onOpenSheet(EcashSheetMode.JOIN_FEDERATION) },
                modifier = Modifier.weight(1f),
            )
            if (state.federations.isNotEmpty()) {
                IconButton(
                    onClick = actions::onSyncAll,
                    enabled = !state.isBusy,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CloudSync,
                        contentDescription = "Refresh balance",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }

    if (state.federations.isEmpty()) {
        item(key = "ecash_mints_empty") {
            val isMainnet = state.networkLabel.equals("MAINNET", ignoreCase = true)
            ScrupleCard {
                if (isMainnet) {
                    EmptyState(
                        title = "No eCash mint connected",
                        description = "Connect to the default Scruple mint (${EcashConstants.DEFAULT_MAINNET_MINT_HOST}) or add another mint to make instant private payments.",
                        icon = Icons.Outlined.Bolt,
                        primaryActionLabel = "Connect ${EcashConstants.DEFAULT_MAINNET_MINT_HOST}",
                        onPrimaryAction = actions::onConnectDefaultMint,
                        secondaryActionLabel = "Add Another Mint",
                        onSecondaryAction = { actions.onOpenSheet(EcashSheetMode.JOIN_FEDERATION) },
                    )
                } else {
                    EmptyState(
                        title = "No eCash mint connected",
                        description = "Connect to a Scruple eCash mint to make instant private payments and move funds between on-chain and eCash.",
                        icon = Icons.Outlined.Bolt,
                        primaryActionLabel = "Add Mint",
                        onPrimaryAction = { actions.onOpenSheet(EcashSheetMode.JOIN_FEDERATION) },
                    )
                }
            }
        }
    } else {
        item(key = "ecash_mints_list") {
            val semantic = MaterialTheme.scrupleColors
            ScrupleCard(contentPadding = PaddingValues(0.dp)) {
                state.federations.forEachIndexed { idx, mint ->
                    EcashMintRow(
                        mint = mint,
                        onSelect = { actions.onSelectFederation(mint.federationId) },
                        onOpenDetail = { actions.onOpenFederationDetail(mint.federationId) },
                        onSync = { actions.onSyncFederation(mint.federationId) },
                        onRemove = { actions.onRequestRemoveFederation(mint.federationId) },
                        isBusy = state.isBusy,
                    )
                    if (idx < state.federations.lastIndex) {
                        HorizontalDivider(
                            color = semantic.hairline,
                            modifier = Modifier.padding(horizontal = ScrupleSpacing.md),
                        )
                    }
                }
            }
        }
    }

    // 5. Recent eCash Activity preview (Sent, Received, Deposits, Withdrawals)
    val recentCompleted = state.activity.filter { !it.isPending }.take(6)
    if (recentCompleted.isNotEmpty()) {
        item(key = "ecash_recent_header") {
            SectionHeader(
                title = "Recent Activity",
                actionLabel = "See all",
                onAction = onNavigateToCoinsActivity,
            )
        }
        item(key = "ecash_recent_list") {
            val semantic = MaterialTheme.scrupleColors
            ScrupleCard(contentPadding = PaddingValues(0.dp)) {
                recentCompleted.forEachIndexed { idx, item ->
                    EcashRecentActivityRow(
                        item = item,
                        onClick = item.sentTokenId?.let { sentId ->
                            { actions.onOpenSentTokenDetail(sentId) }
                        },
                    )
                    if (idx < recentCompleted.lastIndex) {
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

@Composable
private fun EcashRecentActivityRow(
    item: EcashActivityItemUi,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = ScrupleSpacing.md, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = item.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SignedAmountText(
                    netGrains = item.netAmountGrains,
                    style = MaterialTheme.typography.titleSmall.tabular(),
                )
                StatusPill(
                    text = item.statusLabel,
                    tone = item.statusTone,
                    leadingDot = item.isPending,
                )
            }
            if (onClick != null) {
                Icon(
                    imageVector = Icons.Outlined.ChevronRight,
                    contentDescription = "View details",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EcashBalanceHeroCard(
    state: EcashUiState,
    showGrains: Boolean,
    onToggleUnit: () -> Unit,
    actions: EcashActions,
) {
    val semantic = MaterialTheme.scrupleColors
    val activeMint = state.activeFederation
    val displayGrains = activeMint?.unspentGrains ?: state.totalUnspentGrains
    val displayCoinCount = activeMint?.unspentNoteCount ?: state.totalUnspentNoteCount
    val pendingChangeGrains = activeMint?.pendingChangeGrains ?: state.totalPendingChangeGrains
    val pendingWithdrawalGrains = activeMint?.pendingWithdrawalGrains ?: state.totalPendingWithdrawalGrains
    val pendingSendGrains = (activeMint?.pendingSendGrains ?: state.totalPendingSendGrains)
        .takeIf { it > 0L }
        ?: state.pendingSends
            .filter { activeMint == null || it.fedId == activeMint.federationId }
            .sumOf { it.amountGrains }
    val unclaimedSentGrains = (activeMint?.unclaimedSentGrains ?: state.totalUnclaimedSentGrains)
        .takeIf { it > 0L }
        ?: state.sentTokens
            .filter { it.isUnclaimed && (activeMint == null || it.fedId == activeMint.federationId) }
            .sumOf { it.amountGrains }
    val hasMints = state.federations.isNotEmpty()

    val activeQuotes = state.mintQuotes.filter { q ->
        activeMint == null || q.fedId == activeMint.federationId
    }
    val mempoolDepositGrains = activeQuotes
        .filter { it.state.equals("SEEN_MEMPOOL", ignoreCase = true) }
        .sumOf { it.creditedGrains.takeIf { c -> c > 0L } ?: it.amountGrains }
    val readyToAddGrains = activeQuotes
        .filter { it.isPaid }
        .sumOf { it.creditedGrains.takeIf { c -> c > 0L } ?: it.amountGrains }
    val activeWithdrawalCount = state.melts.count { m ->
        !m.isTerminal && (activeMint == null || m.fedId == activeMint.federationId)
    }
    val activeDepositCount = activeQuotes.count { it.state.equals("SEEN_MEMPOOL", true) || it.isPaid }
    val activePendingSendCount = state.pendingSends.count { ps ->
        activeMint == null || ps.fedId == activeMint.federationId
    }
    val activeUnclaimedSentCount = state.sentTokens.count { st ->
        st.isUnclaimed && (activeMint == null || st.fedId == activeMint.federationId)
    }
    val totalPendingCount = activeWithdrawalCount + activeDepositCount + activePendingSendCount + activeUnclaimedSentCount
    val incomingPendingGrains = pendingChangeGrains + mempoolDepositGrains + readyToAddGrains
    val estAfterConfirmGrains = displayGrains + incomingPendingGrains

    ScrupleCard(
        contentPadding = PaddingValues(ScrupleSpacing.lg),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
        ) {
            // Hero balance block (tappable to toggle XSL / grains)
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
                        text = "ECASH BALANCE",
                        style = ScrupleTextStyles.sectionEyebrow,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "$displayCoinCount coin${if (displayCoinCount == 1) "" else "s"}",
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                AmountText(
                    grains = displayGrains,
                    style = ScrupleTextStyles.displayHero,
                    color = MaterialTheme.colorScheme.onSurface,
                    glyphColor = MaterialTheme.colorScheme.primary,
                    showGrains = showGrains,
                    showTicker = true,
                )

                val subtitle = if (showGrains) {
                    "℈ ${formatGrainsToXsl(displayGrains)} XSL · tap to switch"
                } else {
                    "${formatGrainsCount(displayGrains)} grains"
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (state.federations.size > 1) {
                    Text(
                        text = "All mints: ℈${formatGrainsToXsl(state.totalUnspentGrains)} XSL",
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Unified Pending Card (consistent with On-Chain's Unconfirmed card!)
            val hasPending = incomingPendingGrains > 0L ||
                pendingWithdrawalGrains > 0L ||
                pendingSendGrains > 0L ||
                unclaimedSentGrains > 0L ||
                activePendingSendCount > 0 ||
                activeUnclaimedSentCount > 0
            if (hasPending) {
                val pendingTone = when {
                    pendingSendGrains > 0L || activePendingSendCount > 0 -> StatusTone.NEGATIVE
                    mempoolDepositGrains > 0L || readyToAddGrains > 0L -> StatusTone.POSITIVE
                    else -> StatusTone.WARNING
                }
                val pendingTint = pendingTone.resolveColor()
                ScrupleCard(
                    containerColor = pendingTint.copy(alpha = 0.08f),
                    borderColor = pendingTint.copy(alpha = 0.32f),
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
                                    tint = pendingTint,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = "PENDING",
                                    style = ScrupleTextStyles.sectionEyebrow,
                                    color = pendingTint,
                                )
                            }
                            val count = totalPendingCount.coerceAtLeast(1)
                            StatusPill(
                                text = "$count pending",
                                tone = pendingTone,
                                leadingDot = true,
                            )
                        }

                        if (incomingPendingGrains > 0L) {
                            val estText = if (showGrains) {
                                "Est. after confirm: ${formatGrainsCount(estAfterConfirmGrains)} gr"
                            } else {
                                "Est. after confirm: ℈${formatGrainsToXsl(estAfterConfirmGrains)} XSL"
                            }
                            Text(
                                text = estText,
                                style = MaterialTheme.typography.titleSmall.tabular().copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
                            verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs),
                        ) {
                            if (pendingChangeGrains > 0L) {
                                StatusPill(
                                    text = "Returning change +℈${formatGrainsToXsl(pendingChangeGrains)}",
                                    tone = StatusTone.WARNING,
                                    icon = Icons.Outlined.Schedule,
                                )
                            }
                            if (mempoolDepositGrains > 0L) {
                                StatusPill(
                                    text = "Deposit +℈${formatGrainsToXsl(mempoolDepositGrains)} (mempool)",
                                    tone = StatusTone.INFO,
                                    icon = Icons.Outlined.Schedule,
                                )
                            }
                            if (readyToAddGrains > 0L) {
                                StatusPill(
                                    text = "Ready to add +℈${formatGrainsToXsl(readyToAddGrains)}",
                                    tone = StatusTone.POSITIVE,
                                    icon = Icons.Outlined.Schedule,
                                )
                            }
                            if (pendingWithdrawalGrains > 0L) {
                                StatusPill(
                                    text = "Withdrawing ℈${formatGrainsToXsl(pendingWithdrawalGrains)}",
                                    tone = StatusTone.INFO,
                                )
                            }
                            if (pendingSendGrains > 0L) {
                                StatusPill(
                                    text = "Interrupted send ℈${formatGrainsToXsl(pendingSendGrains)}",
                                    tone = StatusTone.NEGATIVE,
                                    icon = Icons.Outlined.WarningAmber,
                                )
                            }
                            if (unclaimedSentGrains > 0L) {
                                StatusPill(
                                    text = "Unclaimed sent ℈${formatGrainsToXsl(unclaimedSentGrains)}",
                                    tone = StatusTone.WARNING,
                                    icon = Icons.Outlined.Schedule,
                                )
                            }
                        }
                    }
                }
            }

            // Active mint selector chips
            if (hasMints) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    state.federations.forEach { mint ->
                        val selected = mint.federationId == activeMint?.federationId
                        Surface(
                            onClick = { actions.onSelectFederation(mint.federationId) },
                            shape = CircleShape,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary.copy(alpha = ScrupleColors.BadgeTintAlpha)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            border = BorderStroke(
                                ScrupleStroke.hairline,
                                if (selected) MaterialTheme.colorScheme.primary else semantic.hairline,
                            ),
                        ) {
                            Text(
                                text = mint.displayName,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                    Surface(
                        onClick = { actions.onOpenSheet(EcashSheetMode.JOIN_FEDERATION) },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Add,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = "Add Mint",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // Maintenance notices (only when action is actually needed)
            if (activeMint != null && (activeMint.isMigrating || activeMint.retiredUnspentNoteCount > 0)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (activeMint.isMigrating) {
                        StatusPill(
                            text = "Mint is closing — withdraw your eCash soon",
                            tone = StatusTone.NEGATIVE,
                            icon = Icons.Outlined.WarningAmber,
                        )
                    }
                    if (activeMint.retiredUnspentNoteCount > 0) {
                        StatusPill(
                            text = "Tap to upgrade ${activeMint.retiredUnspentNoteCount} older coin(s)",
                            tone = StatusTone.WARNING,
                            icon = Icons.Outlined.SwapHoriz,
                            modifier = Modifier.clickable {
                                actions.onOpenFederationDetail(activeMint.federationId)
                            },
                        )
                    }
                }
            }

            // Row 1: Send & Receive eCash
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
            ) {
                Button(
                    onClick = { actions.onOpenSheet(EcashSheetMode.SEND) },
                    enabled = hasMints && displayGrains > 0L && !state.isBusy,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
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
                    onClick = { actions.onOpenSheet(EcashSheetMode.RECEIVE) },
                    enabled = !state.isBusy,
                    shape = CircleShape,
                    border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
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

            // Row 2: Deposit (On-Chain -> eCash) & Withdraw (eCash -> On-Chain)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
            ) {
                OutlinedButton(
                    onClick = { actions.onOpenSheet(EcashSheetMode.MINT) },
                    enabled = hasMints && activeMint?.isMigrating != true && !state.isBusy,
                    shape = CircleShape,
                    border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.CallReceived,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.size(5.dp))
                    Text(
                        text = "Deposit",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                }

                OutlinedButton(
                    onClick = { actions.onOpenSheet(EcashSheetMode.MELT) },
                    enabled = hasMints && displayGrains >= 5_000L && !state.isBusy,
                    shape = CircleShape,
                    border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.CallMade,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.size(5.dp))
                    Text(
                        text = "Withdraw",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }
}

@Composable
private fun EcashMintRow(
    mint: EcashFederationItemUi,
    onSelect: () -> Unit,
    onOpenDetail: () -> Unit,
    onSync: () -> Unit,
    onRemove: () -> Unit,
    isBusy: Boolean,
) {
    val semantic = MaterialTheme.scrupleColors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDetail)
            .padding(horizontal = ScrupleSpacing.md, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = mint.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (mint.isSelected) {
                        StatusPill(text = "Active", tone = StatusTone.PRIMARY)
                    }
                }
                Text(
                    text = mint.quorumLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "℈${formatGrainsToXsl(mint.unspentGrains)}",
                    style = MaterialTheme.typography.titleSmall.tabular(),
                    color = if (mint.unspentGrains > 0L) semantic.positive else MaterialTheme.colorScheme.onSurface,
                )
                if (mint.pendingChangeGrains > 0L) {
                    Text(
                        text = "+℈${formatGrainsToXsl(mint.pendingChangeGrains)} pending",
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = semantic.warning,
                    )
                } else {
                    Text(
                        text = "Limit ℈${formatGrainsToXsl(mint.softBalanceCapGrains)}",
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(
                    text = mint.displayStatus,
                    tone = if (mint.isMigrating) StatusTone.NEGATIVE else StatusTone.POSITIVE,
                )
                if (mint.retiredUnspentNoteCount > 0) {
                    StatusPill(
                        text = "${mint.retiredUnspentNoteCount} coin(s) to upgrade",
                        tone = StatusTone.WARNING,
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!mint.isSelected) {
                    TextButton(
                        onClick = onSelect,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text("Use", style = MaterialTheme.typography.labelMedium)
                    }
                }
                TextButton(
                    onClick = onSync,
                    enabled = !isBusy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text("Refresh", style = MaterialTheme.typography.labelMedium)
                }
                IconButton(
                    onClick = onRemove,
                    enabled = !isBusy,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = "Remove mint",
                        tint = semantic.negative,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun EcashPendingSendRow(
    pendingSend: EcashPendingSendItemUi,
    isBusy: Boolean,
    onRecover: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ScrupleSpacing.md, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Interrupted Send ℈${formatGrainsToXsl(pendingSend.amountGrains)} XSL",
                    style = MaterialTheme.typography.titleSmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = buildList {
                    if (pendingSend.memo.isNotBlank()) add(pendingSend.memo)
                    add(pendingSend.fedDisplayName)
                    add("Paused mid-send")
                }.joinToString(" · ")
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            StatusPill(
                text = "Interrupted",
                tone = StatusTone.NEGATIVE,
                leadingDot = true,
            )
        }

        Button(
            onClick = onRecover,
            enabled = !isBusy,
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Refresh,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
            )
            Spacer(modifier = Modifier.size(6.dp))
            Text("Resume / Recover Pending", style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun EcashUnclaimedSentRow(
    sentToken: EcashSentTokenItemUi,
    isBusy: Boolean,
    onOpen: () -> Unit,
    onReclaim: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = ScrupleSpacing.md, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Unclaimed Send ℈${formatGrainsToXsl(sentToken.amountGrains)} XSL",
                    style = MaterialTheme.typography.titleSmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = buildList {
                    if (sentToken.memo.isNotBlank()) add(sentToken.memo)
                    add(sentToken.fedDisplayName)
                    add(sentToken.createdLabel)
                }.joinToString(" · ")
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            StatusPill(
                text = sentToken.displayStatus,
                tone = sentToken.tone,
                leadingDot = true,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = onOpen,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.QrCode2,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.size(5.dp))
                Text("View Code", style = MaterialTheme.typography.labelMedium)
            }
            if (!sentToken.hasLockDescriptor) {
                TextButton(
                    onClick = onReclaim,
                    enabled = !isBusy,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.Undo,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.size(4.dp))
                    Text("Reclaim", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun EcashDepositRow(
    quote: EcashMintQuoteItemUi,
    isBusy: Boolean,
    onOpen: () -> Unit,
    onPayOnChain: () -> Unit,
    onPoll: () -> Unit,
    onClaim: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = ScrupleSpacing.md, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Deposit +℈${formatGrainsToXsl(quote.amountGrains)} XSL",
                    style = MaterialTheme.typography.titleSmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val progressText = if (quote.isIssued) {
                    quote.fedDisplayName
                } else {
                    "${quote.fedDisplayName} · ${quote.confirmations}/${quote.requiredConfirmations} confirmations"
                }
                Text(
                    text = progressText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            StatusPill(text = quote.displayStatus, tone = quote.tone, leadingDot = true)
        }

        if (!quote.isIssued) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs),
            ) {
                if (quote.state.equals("UNPAID", ignoreCase = true)) {
                    OutlinedButton(
                        onClick = onPayOnChain,
                        enabled = !isBusy,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Text("Pay from On-Chain", style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (quote.isPaid) {
                    Button(
                        onClick = onClaim,
                        enabled = !isBusy,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                    ) {
                        Text("Add to Balance", style = MaterialTheme.typography.labelMedium)
                    }
                }
                TextButton(
                    onClick = onPoll,
                    enabled = !isBusy,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.size(4.dp))
                    Text("Check", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun EcashWithdrawalRow(
    withdrawal: EcashMeltItemUi,
    isBusy: Boolean,
    onPoll: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ScrupleSpacing.md, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Withdraw ℈${formatGrainsToXsl(withdrawal.amountGrains)} XSL",
                    style = MaterialTheme.typography.titleSmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "To ${truncateMiddle(withdrawal.targetAddress, 8)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!withdrawal.isTerminal && withdrawal.pendingChangeGrains > 0L) {
                    Text(
                        text = "+℈${formatGrainsToXsl(withdrawal.pendingChangeGrains)} XSL change returning when confirmed",
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = MaterialTheme.scrupleColors.warning,
                    )
                }
            }
            StatusPill(text = withdrawal.displayStatus, tone = withdrawal.tone, leadingDot = true)
        }

        if (!withdrawal.isTerminal) {
            TextButton(
                onClick = onPoll,
                enabled = !isBusy,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.size(4.dp))
                Text("Check Status", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
