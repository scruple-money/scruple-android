package com.scruple.wallet.ui.ecash

import android.content.ClipboardManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.scruple.wallet.ecash.EcashConstants
import com.scruple.wallet.ecash.EcashMeltSpeed
import com.scruple.wallet.ecash.EcashSendLockMode
import com.scruple.wallet.ui.components.MonoAddressRow
import com.scruple.wallet.ui.components.QrCodeCard
import com.scruple.wallet.ui.components.ScrupleCard
import com.scruple.wallet.ui.components.ScrupleGlyphIcon
import com.scruple.wallet.ui.components.SectionHeader
import com.scruple.wallet.ui.components.SegmentedTabs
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
import com.scruple.wallet.ui.wallet.networkLabelTone
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EcashActiveSheetHost(
    state: EcashUiState,
    actions: EcashActions,
    modifier: Modifier = Modifier,
) {
    if (state.activeSheet != EcashSheetMode.NONE) {
        val dismissLocked by rememberUpdatedState(
            state.activeSheet == EcashSheetMode.SEND && state.sendForm.isProving,
        )
        val sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { target ->
                !(dismissLocked && target == SheetValue.Hidden)
            },
        )
        ModalBottomSheet(
            onDismissRequest = {
                if (!dismissLocked) actions.onDismissSheet()
            },
            sheetState = sheetState,
            properties = ModalBottomSheetProperties(
                shouldDismissOnBackPress = !dismissLocked,
            ),
            shape = RoundedCornerShape(topStart = ScrupleRadius.sheet, topEnd = ScrupleRadius.sheet),
            containerColor = MaterialTheme.scrupleColors.surfaceElevated,
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = modifier,
        ) {
            when (state.activeSheet) {
                EcashSheetMode.JOIN_FEDERATION -> EcashAddMintSheetContent(
                    networkLabel = state.networkLabel,
                    form = state.joinForm,
                    actions = actions,
                    onClose = actions::onDismissSheet,
                )
                EcashSheetMode.SEND -> EcashSendSheetContent(
                    networkLabel = state.networkLabel,
                    ownSqisignPubkeyHex = state.sqisignPubkeyHex,
                    mints = state.federations,
                    form = state.sendForm,
                    actions = actions,
                    onClose = actions::onDismissSheet,
                )
                EcashSheetMode.RECEIVE -> EcashReceiveSheetContent(
                    networkLabel = state.networkLabel,
                    ownSqisignPubkeyHex = state.sqisignPubkeyHex,
                    form = state.receiveForm,
                    actions = actions,
                    onClose = actions::onDismissSheet,
                )
                EcashSheetMode.MINT -> EcashDepositSheetContent(
                    networkLabel = state.networkLabel,
                    mints = state.federations,
                    form = state.mintForm,
                    actions = actions,
                    onClose = actions::onDismissSheet,
                )
                EcashSheetMode.MELT -> EcashWithdrawSheetContent(
                    networkLabel = state.networkLabel,
                    mints = state.federations,
                    form = state.meltForm,
                    actions = actions,
                    onClose = actions::onDismissSheet,
                )
                EcashSheetMode.FEDERATION_DETAIL -> {
                    val mint = state.federations.firstOrNull { it.federationId == state.fedDetail.federationId }
                        ?: state.activeFederation
                    if (mint != null) {
                        EcashMintDetailSheetContent(
                            mint = mint,
                            detail = state.fedDetail,
                            preparedAvailableCount = state.preparedAvailableCount,
                            preparedPendingReceiptCount = state.preparedPendingReceiptCount,
                            preparedPendingWalCount = state.preparedPendingWalCount,
                            preparedPendingTotalGrains = state.preparedPendingTotalGrains,
                            actions = actions,
                            onClose = actions::onDismissSheet,
                        )
                    }
                }
                EcashSheetMode.SENT_TOKEN_DETAIL -> {
                    state.selectedSentToken?.let { sentToken ->
                        EcashSentTokenDetailSheetContent(
                            sentToken = sentToken,
                            detail = state.sentTokenDetail,
                            onCopyToken = actions::onSendCopyToken,
                            onShareToken = actions::onSendShareToken,
                            onCheckStatus = { actions.onCheckSentTokenStatus(sentToken.fedId) },
                            onCheckHtlcPreimage = if (sentToken.isHtlc) {
                                { actions.onCheckSentHtlcPreimage(sentToken.id) }
                            } else {
                                null
                            },
                            onCopyDisclosedPreimage = actions::onCopyDisclosedPreimage,
                            onRefundLocked = if (sentToken.hasLockDescriptor) {
                                { actions.onRefundSentLockedToken(sentToken.token) }
                            } else {
                                null
                            },
                            onReclaim = { actions.onReclaimSentToken(sentToken.id) },
                            onDismissRecord = { actions.onDismissSentTokenRecord(sentToken.id) },
                            onClose = actions::onDismissSheet,
                        )
                    }
                }
                EcashSheetMode.BACKUP_MNEMONIC -> {
                    EcashBackupMnemonicSheetContent(
                        backup = state.backupMnemonic,
                        onClose = actions::onDismissSheet,
                    )
                }
                EcashSheetMode.NONE -> Unit
            }
        }
    }

    state.removeFederationTarget?.let { target ->
        val activeDeposits = state.mintQuotes.filter {
            it.fedId == target.federationId && !it.isIssued && !it.state.equals("EXPIRED", true)
        }
        val activePendingSends = state.pendingSends.filter { it.fedId == target.federationId }
        val activeUnclaimedSents = state.sentTokens.filter {
            it.fedId == target.federationId && it.isUnclaimed
        }
        RemoveMintConfirmDialog(
            mint = target,
            activeDepositCount = activeDeposits.size,
            activeDepositGrains = activeDeposits.sumOf { q ->
                q.creditedGrains.takeIf { c -> c > 0L } ?: q.amountGrains
            },
            activeWithdrawalCount = state.melts.count {
                it.fedId == target.federationId && !it.isTerminal
            },
            pendingSendCount = activePendingSends.size,
            pendingSendGrains = activePendingSends.sumOf { it.amountGrains }
                .takeIf { it > 0L } ?: target.pendingSendGrains,
            unclaimedSentCount = activeUnclaimedSents.size,
            unclaimedSentGrains = activeUnclaimedSents.sumOf { it.amountGrains }
                .takeIf { it > 0L } ?: target.unclaimedSentGrains,
            isBusy = state.isBusy,
            onConfirm = actions::onConfirmRemoveFederation,
            onDismiss = actions::onDismissRemoveFederation,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EcashSentTokenDetailModal(
    sentToken: EcashSentTokenItemUi,
    detail: EcashSentTokenDetailUiState,
    onCopyToken: (String) -> Unit,
    onShareToken: (String) -> Unit,
    onCheckStatus: () -> Unit,
    onReclaim: () -> Unit,
    onDismissRecord: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onCheckHtlcPreimage: (() -> Unit)? = null,
    onCopyDisclosedPreimage: (String) -> Unit = {},
    onRefundLocked: (() -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = ScrupleRadius.sheet, topEnd = ScrupleRadius.sheet),
        containerColor = MaterialTheme.scrupleColors.surfaceElevated,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier,
    ) {
        EcashSentTokenDetailSheetContent(
            sentToken = sentToken,
            detail = detail,
            onCopyToken = onCopyToken,
            onShareToken = onShareToken,
            onCheckStatus = onCheckStatus,
            onCheckHtlcPreimage = onCheckHtlcPreimage,
            onCopyDisclosedPreimage = onCopyDisclosedPreimage,
            onRefundLocked = onRefundLocked,
            onReclaim = onReclaim,
            onDismissRecord = onDismissRecord,
            onClose = onDismiss,
        )
    }
}

@Composable
private fun SheetHeader(
    title: String,
    badge: String,
    badgeTone: StatusTone,
    onClose: () -> Unit,
    closeEnabled: Boolean = true,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            StatusPill(text = badge, tone = badgeTone)
        }
        IconButton(
            onClick = { if (closeEnabled) onClose() },
            enabled = closeEnabled,
        ) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = "Close",
                tint = if (closeEnabled) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                },
            )
        }
    }
}

@Composable
private fun MintChipPicker(
    mints: List<EcashFederationItemUi>,
    selectedMintId: String?,
    onSelect: (String) -> Unit,
    enabled: Boolean = true,
) {
    val semantic = MaterialTheme.scrupleColors
    if (mints.size <= 1) return
    Column(verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs)) {
        Text(
            text = "ECASH MINT",
            style = ScrupleTextStyles.sectionEyebrow,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs),
        ) {
            mints.forEach { mint ->
                val selected = mint.federationId == (selectedMintId ?: mints.firstOrNull()?.federationId)
                Surface(
                    onClick = { if (enabled) onSelect(mint.federationId) },
                    enabled = enabled,
                    shape = RoundedCornerShape(ScrupleRadius.md),
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary.copy(alpha = ScrupleColors.BadgeTintAlpha)
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                    border = BorderStroke(
                        if (selected) ScrupleStroke.focused else ScrupleStroke.hairline,
                        if (selected) MaterialTheme.colorScheme.primary else semantic.hairline,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = mint.displayName,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "℈${formatGrainsToXsl(mint.unspentGrains)} XSL",
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetErrorCard(message: String?) {
    if (message.isNullOrBlank()) return
    val tint = StatusTone.NEGATIVE.resolveColor()
    ScrupleCard(
        containerColor = tint.copy(alpha = ScrupleColors.BadgeTintAlpha),
        borderColor = tint.copy(alpha = 0.35f),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = tint,
        )
    }
}

@Composable
private fun EcashAddMintSheetContent(
    networkLabel: String,
    form: EcashJoinFormUiState,
    actions: EcashActions,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = ScrupleSpacing.screenHorizontal)
            .padding(bottom = ScrupleSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
    ) {
        SheetHeader(
            title = "Add eCash Mint",
            badge = networkLabel,
            badgeTone = networkLabelTone(networkLabel),
            onClose = onClose,
        )

        Text(
            text = "Enter the web address of an eCash mint to connect. Your wallet automatically verifies the mint's security before joining.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        val isMainnet = networkLabel.equals("MAINNET", ignoreCase = true)
        OutlinedTextField(
            value = form.urlsInput,
            onValueChange = actions::onJoinUrlsChanged,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Mint Address (URL)") },
            placeholder = {
                Text(if (isMainnet) EcashConstants.DEFAULT_MAINNET_MINT_URL else "https://mint.example.com")
            },
            supportingText = if (isMainnet) {
                { Text("Default mint: ${EcashConstants.DEFAULT_MAINNET_MINT_URL}") }
            } else {
                null
            },
            textStyle = ScrupleTextStyles.monoData,
            minLines = 2,
            maxLines = 4,
            shape = RoundedCornerShape(ScrupleRadius.md),
            trailingIcon = {
                IconButton(
                    onClick = {
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                        if (!clip.isNullOrBlank()) actions.onJoinUrlsChanged(clip.trim())
                    },
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentPaste,
                        contentDescription = "Paste URL",
                        modifier = Modifier.size(18.dp),
                    )
                }
            },
        )

        OutlinedTextField(
            value = form.softCapXslInput,
            onValueChange = actions::onJoinSoftCapChanged,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Balance Limit (XSL)") },
            placeholder = { Text("100") },
            supportingText = { Text("Recommended spending limit for this mint (default 100 XSL).") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            shape = RoundedCornerShape(ScrupleRadius.md),
        )

        ScrupleCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Restore previous balance",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Check if you already have eCash on this mint from your backup phrase.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = form.restoreFromSeed,
                    onCheckedChange = actions::onJoinRestoreToggled,
                )
            }
        }

        SheetErrorCard(form.errorMessage)

        Button(
            onClick = actions::onJoinFederationSubmit,
            enabled = form.urlsInput.isNotBlank() && !form.isWorking,
            shape = CircleShape,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
        ) {
            if (form.isWorking) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text(if (form.restoreFromSeed) "Connecting & Restoring…" else "Connecting…")
            } else {
                Text(
                    text = if (form.restoreFromSeed) "Connect & Restore" else "Connect Mint",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                )
            }
        }
    }
}

@Composable
private fun EcashSendSheetContent(
    networkLabel: String,
    ownSqisignPubkeyHex: String,
    mints: List<EcashFederationItemUi>,
    form: EcashSendFormUiState,
    actions: EcashActions,
    onClose: () -> Unit,
) {
    val semantic = MaterialTheme.scrupleColors
    val selectedMint = mints.firstOrNull { it.federationId == form.selectedFedId } ?: mints.firstOrNull()
    var copied by remember(form.generatedToken) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_800L)
            copied = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = ScrupleSpacing.screenHorizontal)
            .padding(bottom = ScrupleSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
    ) {
        SheetHeader(
            title = "Send eCash",
            badge = networkLabel,
            badgeTone = networkLabelTone(networkLabel),
            onClose = onClose,
            closeEnabled = !form.isProving,
        )

        if (!form.generatedToken.isNullOrBlank()) {
            StatusPill(
                text = "Payment ready to share",
                tone = StatusTone.POSITIVE,
                leadingDot = true,
            )

            Text(
                text = "Saved under Unclaimed Payments until claimed — you can view or reclaim anytime.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            QrCodeCard(
                content = form.generatedToken,
                qrSize = 216.dp,
                caption = "Have the recipient scan this QR code or paste the code below",
            )

            ScrupleCard(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                borderColor = semantic.hairline,
                contentPadding = PaddingValues(14.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    InfoRow("Amount", "℈${formatGrainsToXsl(form.generatedAmountGrains)} XSL")
                    if (form.generatedFeeGrains > 0L) {
                        InfoRow("Fee", "${formatGrainsCount(form.generatedFeeGrains)} gr")
                    }
                    InfoRow("Remaining Balance", "℈${formatGrainsToXsl(form.generatedChangeGrains)} XSL")
                    HorizontalDivider(color = semantic.hairline)
                    Text(
                        text = form.generatedToken,
                        style = ScrupleTextStyles.monoData,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            SheetErrorCard(form.errorMessage)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
            ) {
                Button(
                    onClick = {
                        actions.onSendCopyToken(form.generatedToken)
                        copied = true
                    },
                    enabled = !form.isReclaiming,
                    shape = CircleShape,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(if (copied) "Copied" else "Copy Code")
                }

                OutlinedButton(
                    onClick = { actions.onSendShareToken(form.generatedToken) },
                    enabled = !form.isReclaiming,
                    shape = CircleShape,
                    border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Share,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Share")
                }
            }

            if (!form.generatedSentId.isNullOrBlank()) {
                OutlinedButton(
                    onClick = { actions.onReclaimSentToken(form.generatedSentId) },
                    enabled = !form.isReclaiming,
                    shape = CircleShape,
                    border = BorderStroke(ScrupleStroke.hairline, semantic.warning.copy(alpha = 0.6f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = semantic.warning),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                ) {
                    if (form.isReclaiming) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = semantic.warning,
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Text("Reclaiming…")
                    } else {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Undo,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text("Reclaim to Balance")
                    }
                }
            }

            TextButton(
                onClick = actions::onSendReset,
                enabled = !form.isReclaiming,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Send Another Payment")
            }
            return@Column
        }

        MintChipPicker(
            mints = mints,
            selectedMintId = selectedMint?.federationId,
            onSelect = actions::onSendFedSelected,
            enabled = !form.isProving,
        )

        Column(verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "AMOUNT (XSL)",
                    style = ScrupleTextStyles.sectionEyebrow,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (selectedMint != null) {
                    Text(
                        text = "Available: ℈${formatGrainsToXsl(selectedMint.unspentGrains)} XSL",
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            OutlinedTextField(
                value = form.amountInput,
                onValueChange = actions::onSendAmountChanged,
                enabled = !form.isProving,
                modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.headlineSmall.tabular(),
                placeholder = { Text("0.001") },
                leadingIcon = {
                    ScrupleGlyphIcon(size = 20.dp, tint = MaterialTheme.colorScheme.primary)
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                shape = RoundedCornerShape(ScrupleRadius.md),
            )
        }

        OutlinedTextField(
            value = form.memoInput,
            onValueChange = actions::onSendMemoChanged,
            enabled = !form.isProving,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Note (optional)") },
            placeholder = { Text("e.g. coffee, lunch") },
            singleLine = true,
            shape = RoundedCornerShape(ScrupleRadius.md),
        )

        // Optional conditional lock selector (Bearer, P2PK 0x01, HTLC SHA-256 0x03, HTLC BLAKE3 0x02).
        // Collapsed by default for Bearer sends so the primary CTA stays above the fold on small viewports;
        // a subtle button below the CTA expands the conditional lock controls in place above the CTA.
        var showLockOptions by remember(form.lockMode) {
            mutableStateOf(form.lockMode != EcashSendLockMode.BEARER)
        }
        if (showLockOptions || form.lockMode != EcashSendLockMode.BEARER) {
            Column(verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "PAYMENT CONDITION",
                        style = ScrupleTextStyles.sectionEyebrow,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (form.lockMode == EcashSendLockMode.BEARER) {
                        Text(
                            text = "Hide",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.clickable(enabled = !form.isProving) { showLockOptions = false },
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs),
                ) {
                    EcashSendLockMode.entries.forEach { mode ->
                        val selected = form.lockMode == mode
                        val unsupportedSha256 = mode == EcashSendLockMode.HTLC_SHA256 &&
                            selectedMint != null && !selectedMint.supportsHtlcSha256
                        Surface(
                            onClick = { if (!form.isProving) actions.onSendLockModeChanged(mode) },
                            shape = CircleShape,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            border = BorderStroke(
                                ScrupleStroke.hairline,
                                if (selected) MaterialTheme.colorScheme.primary else semantic.hairline,
                            ),
                        ) {
                            Text(
                                text = if (unsupportedSha256) "${mode.label} (N/A)" else mode.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = when {
                                    unsupportedSha256 -> semantic.muted
                                    selected -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
            }
        }

        if (form.lockMode != EcashSendLockMode.BEARER) {
            if (form.lockMode == EcashSendLockMode.HTLC_SHA256 &&
                selectedMint != null && !selectedMint.supportsHtlcSha256
            ) {
                StatusPill(
                    text = "This mint does not advertise SHA-256 HTLC (0x03) support yet",
                    tone = StatusTone.WARNING,
                    leadingDot = true,
                )
            }
            OutlinedTextField(
                value = form.receiverPkInput,
                onValueChange = actions::onSendReceiverPkChanged,
                enabled = !form.isProving,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Recipient SQIsign Public Key (166 hex)") },
                placeholder = { Text("83-byte hex pubkey…") },
                textStyle = ScrupleTextStyles.monoData,
                singleLine = true,
                shape = RoundedCornerShape(ScrupleRadius.md),
            )
            if (form.lockMode == EcashSendLockMode.HTLC_SHA256 ||
                form.lockMode == EcashSendLockMode.HTLC_BLAKE3
            ) {
                OutlinedTextField(
                    value = form.htlcDigestInput,
                    onValueChange = actions::onSendHtlcDigestChanged,
                    enabled = !form.isProving,
                    modifier = Modifier.fillMaxWidth(),
                    label = {
                        Text(
                            if (form.lockMode == EcashSendLockMode.HTLC_SHA256) {
                                "SHA-256 Payment Hash (64 hex)"
                            } else {
                                "BLAKE3 HTLC Digest (64 hex)"
                            },
                        )
                    },
                    placeholder = { Text("32-byte digest hex…") },
                    textStyle = ScrupleTextStyles.monoData,
                    singleLine = true,
                    shape = RoundedCornerShape(ScrupleRadius.md),
                )
            }
            OutlinedTextField(
                value = form.locktimeSecsInput,
                onValueChange = actions::onSendLocktimeSecsChanged,
                enabled = !form.isProving,
                modifier = Modifier.fillMaxWidth(),
                label = {
                    Text(
                        if (form.lockMode == EcashSendLockMode.P2PK) {
                            "Refund Timeout (seconds, 0 = no refund)"
                        } else {
                            "Refund Timeout (seconds, required > 0)"
                        },
                    )
                },
                placeholder = { Text("3600") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                shape = RoundedCornerShape(ScrupleRadius.md),
            )
            if (ownSqisignPubkeyHex.isNotBlank()) {
                Text(
                    text = "Refund key defaults to this wallet's SQIsign pubkey (${truncateMiddle(ownSqisignPubkeyHex, 8)}).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (selectedMint != null && selectedMint.swapFeeGrains > 0L) {
            Text(
                text = "Small mint fee: ${formatGrainsCount(selectedMint.swapFeeGrains)} grain(s)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (form.isProving) {
            Text(
                text = "Creating payment proof — please wait until finished.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SheetErrorCard(form.errorMessage)

        Button(
            onClick = actions::onSendSubmit,
            enabled = selectedMint != null && form.amountInput.isNotBlank() && !form.isProving,
            shape = CircleShape,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
        ) {
            if (form.isProving) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text("Preparing Payment…")
            } else {
                Text(
                    text = "Create Payment Code",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                )
            }
        }

        if (!showLockOptions && form.lockMode == EcashSendLockMode.BEARER && !form.isProving) {
            TextButton(
                onClick = { showLockOptions = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Add P2PK / HTLC Lock Condition")
            }
        }
    }
}

@Composable
private fun EcashReceiveSheetContent(
    networkLabel: String,
    ownSqisignPubkeyHex: String,
    form: EcashReceiveFormUiState,
    actions: EcashActions,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val semantic = MaterialTheme.scrupleColors

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = ScrupleSpacing.screenHorizontal)
            .padding(bottom = ScrupleSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
    ) {
        SheetHeader(
            title = "Receive eCash",
            badge = networkLabel,
            badgeTone = networkLabelTone(networkLabel),
            onClose = onClose,
        )

        Text(
            text = "Paste or scan an eCash payment code to add it directly to your balance.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        OutlinedTextField(
            value = form.tokenInput,
            onValueChange = actions::onReceiveTokenChanged,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("eCash Payment Code") },
            placeholder = { Text("Paste code here…") },
            textStyle = ScrupleTextStyles.monoData,
            minLines = 3,
            maxLines = 5,
            shape = RoundedCornerShape(ScrupleRadius.md),
            trailingIcon = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                            if (!clip.isNullOrBlank()) actions.onReceiveTokenChanged(clip.trim())
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentPaste,
                            contentDescription = "Paste code",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = actions::onReceiveScanQr) {
                        Icon(
                            imageVector = Icons.Outlined.QrCodeScanner,
                            contentDescription = "Scan QR",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            },
        )

        val preview = form.preview
        if (preview != null) {
            ScrupleCard(
                containerColor = semantic.positive.copy(alpha = 0.08f),
                borderColor = semantic.positive.copy(alpha = 0.35f),
                contentPadding = PaddingValues(14.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusPill(
                            text = "Valid eCash payment",
                            tone = StatusTone.POSITIVE,
                            leadingDot = true,
                        )
                        if (preview.hasLockDescriptor) {
                            val lockLabel = when {
                                preview.isHtlcSha256 -> "SHA-256 HTLC (0x03)"
                                preview.isHtlc -> "BLAKE3 HTLC (0x02)"
                                preview.isP2pk -> "P2PK (0x01)"
                                else -> "Locked"
                            }
                            StatusPill(text = lockLabel, tone = StatusTone.INFO)
                        }
                    }
                    InfoRow("Amount", "℈${formatGrainsToXsl(preview.totalAmountGrains)} XSL")
                    if (preview.gatewayUrl.isNotBlank()) {
                        val host = preview.gatewayUrl
                            .removePrefix("https://")
                            .removePrefix("http://")
                            .substringBefore('/')
                        InfoRow("Mint", host)
                    }
                    if (preview.memo.isNotBlank()) {
                        InfoRow("Note", preview.memo)
                    }
                    if (!preview.htlcDigestHex.isNullOrBlank()) {
                        InfoRow("Hash", truncateMiddle(preview.htlcDigestHex, 10))
                    }
                    if ((preview.locktime ?: 0L) > 0L) {
                        InfoRow("Refund Locktime", "${preview.locktime} (unix)")
                    }
                }
            }
            if (preview.isHtlc) {
                OutlinedTextField(
                    value = form.htlcPreimageInput,
                    onValueChange = actions::onReceiveHtlcPreimageChanged,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("HTLC Preimage (64 hex)") },
                    placeholder = { Text("32-byte secret preimage hex…") },
                    textStyle = ScrupleTextStyles.monoData,
                    singleLine = true,
                    shape = RoundedCornerShape(ScrupleRadius.md),
                )
            }
        } else if (!form.previewError.isNullOrBlank() && form.tokenInput.isNotBlank()) {
            StatusPill(
                text = "Invalid eCash payment code",
                tone = StatusTone.NEGATIVE,
                leadingDot = true,
            )
        }

        if (ownSqisignPubkeyHex.isNotBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Your SQIsign key: ${truncateMiddle(ownSqisignPubkeyHex, 8)}",
                    style = ScrupleTextStyles.monoData,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { actions.onCopyOwnSqisignPubkey(ownSqisignPubkeyHex) }) {
                    Text("Copy Key")
                }
            }
        }

        SheetErrorCard(form.errorMessage)

        val isHtlcPreview = preview?.isHtlc == true
        Button(
            onClick = if (isHtlcPreview) actions::onReceiveHtlcClaimSubmit else actions::onReceiveClaimSubmit,
            enabled = form.tokenInput.isNotBlank() && form.previewError == null && !form.isSwapping &&
                (!isHtlcPreview || form.htlcPreimageInput.trim().length == 64),
            shape = CircleShape,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
        ) {
            if (form.isSwapping) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text("Adding to Balance…")
            } else {
                Text(
                    text = if (isHtlcPreview) "Claim HTLC with Preimage" else "Claim eCash",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                )
            }
        }

        if (preview?.hasLockDescriptor == true) {
            OutlinedButton(
                onClick = actions::onReceiveHtlcRefundSubmit,
                enabled = form.tokenInput.isNotBlank() && !form.isSwapping,
                shape = CircleShape,
                border = BorderStroke(ScrupleStroke.hairline, semantic.warning.copy(alpha = 0.6f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = semantic.warning),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
            ) {
                Text("Refund Expired Locked Token")
            }
        }
    }
}

@Composable
private fun EcashDepositSheetContent(
    networkLabel: String,
    mints: List<EcashFederationItemUi>,
    form: EcashMintFormUiState,
    actions: EcashActions,
    onClose: () -> Unit,
) {
    val semantic = MaterialTheme.scrupleColors
    val selectedMint = mints.firstOrNull { it.federationId == form.selectedFedId } ?: mints.firstOrNull()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = ScrupleSpacing.screenHorizontal)
            .padding(bottom = ScrupleSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
    ) {
        SheetHeader(
            title = "Deposit to eCash",
            badge = networkLabel,
            badgeTone = networkLabelTone(networkLabel),
            onClose = onClose,
        )

        val quote = form.activeQuote
        if (quote != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "℈${formatGrainsToXsl(quote.amountGrains)} XSL",
                    style = MaterialTheme.typography.titleMedium.tabular(),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                StatusPill(text = quote.displayStatus, tone = quote.tone, leadingDot = true)
            }

            QrCodeCard(
                content = quote.address,
                qrSize = 196.dp,
                caption = "Send ℈${formatGrainsToXsl(quote.amountGrains)} XSL to this deposit address",
            )

            ScrupleCard(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                borderColor = semantic.hairline,
                contentPadding = PaddingValues(12.dp),
            ) {
                MonoAddressRow(
                    address = quote.address,
                    badgeText = "Deposit",
                    badgeTone = StatusTone.INFO,
                    truncateKeep = null,
                    showCopyButton = true,
                )
                Spacer(modifier = Modifier.height(6.dp))
                InfoRow("Confirmations", "${quote.confirmations} of ${quote.requiredConfirmations}")
            }

            SheetErrorCard(form.errorMessage)

            if (!quote.isIssued && !quote.isPaid) {
                Button(
                    onClick = { actions.onMintPayFromOnChain(quote.address, quote.amountGrains) },
                    enabled = !form.isWorking,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AccountBalanceWallet,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Pay from On-Chain Wallet")
                }
            }

            if (quote.isPaid) {
                Button(
                    onClick = { actions.onMintClaimQuote(quote.fedId, quote.quoteId) },
                    enabled = !form.isWorking,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                ) {
                    if (form.isWorking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Text("Adding eCash…")
                    } else {
                        Text("Add to eCash Balance")
                    }
                }
            }

            if (!quote.isIssued) {
                OutlinedButton(
                    onClick = { actions.onMintPollQuote(quote.fedId, quote.quoteId) },
                    enabled = !form.isWorking,
                    shape = CircleShape,
                    border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Check Deposit Status")
                }
            }
            return@Column
        }

        MintChipPicker(
            mints = mints,
            selectedMintId = selectedMint?.federationId,
            onSelect = actions::onMintFedSelected,
        )

        OutlinedTextField(
            value = form.amountInput,
            onValueChange = actions::onMintAmountChanged,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Deposit Amount (XSL)") },
            placeholder = { Text("0.01") },
            leadingIcon = {
                ScrupleGlyphIcon(size = 20.dp, tint = MaterialTheme.colorScheme.primary)
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            shape = RoundedCornerShape(ScrupleRadius.md),
        )

        if (selectedMint != null) {
            val remainingCap = (selectedMint.softBalanceCapGrains - selectedMint.unspentGrains).coerceAtLeast(0L)
            ScrupleCard(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                borderColor = semantic.hairline,
                contentPadding = PaddingValues(12.dp),
            ) {
                InfoRow("Minimum", "℈${formatGrainsToXsl(selectedMint.minMintGrains)} XSL")
                InfoRow("Remaining Limit", "℈${formatGrainsToXsl(remainingCap)} XSL")
                InfoRow("Confirmations Needed", "${selectedMint.standardConfirmations} blocks")
            }
        }

        SheetErrorCard(form.errorMessage)

        Button(
            onClick = actions::onMintCreateQuote,
            enabled = selectedMint != null && form.amountInput.isNotBlank() && !form.isWorking,
            shape = CircleShape,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
        ) {
            if (form.isWorking) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text("Creating Deposit…")
            } else {
                Text(
                    text = "Continue",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                )
            }
        }
    }
}

@Composable
private fun EcashWithdrawSheetContent(
    networkLabel: String,
    mints: List<EcashFederationItemUi>,
    form: EcashMeltFormUiState,
    actions: EcashActions,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val semantic = MaterialTheme.scrupleColors
    val selectedMint = mints.firstOrNull { it.federationId == form.selectedFedId } ?: mints.firstOrNull()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = ScrupleSpacing.screenHorizontal)
            .padding(bottom = ScrupleSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
    ) {
        SheetHeader(
            title = "Withdraw to On-Chain",
            badge = networkLabel,
            badgeTone = networkLabelTone(networkLabel),
            onClose = onClose,
        )

        val activeWithdrawal = form.activeMelt
        if (activeWithdrawal != null) {
            ScrupleCard(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                borderColor = semantic.hairline,
                contentPadding = PaddingValues(14.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Withdrawal",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        StatusPill(text = activeWithdrawal.displayStatus, tone = activeWithdrawal.tone, leadingDot = true)
                    }
                    InfoRow("Amount", "℈${formatGrainsToXsl(activeWithdrawal.amountGrains)} XSL")
                    InfoRow("Network Fee Reserve", "℈${formatGrainsToXsl(activeWithdrawal.feeReserveGrains)} XSL")
                    if (activeWithdrawal.pendingChangeGrains > 0L && !activeWithdrawal.isTerminal) {
                        InfoRow("Returning Change", "+℈${formatGrainsToXsl(activeWithdrawal.pendingChangeGrains)} XSL")
                    }
                    InfoRow("Destination", truncateMiddle(activeWithdrawal.targetAddress, 10))
                }
            }

            Text(
                text = "Your remaining change stays safely in your pending eCash balance and becomes spendable again as soon as this withdrawal confirms.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SheetErrorCard(form.errorMessage)

            if (!activeWithdrawal.isTerminal) {
                Button(
                    onClick = { actions.onMeltPollStatus(activeWithdrawal.fedId, activeWithdrawal.quoteId) },
                    enabled = !form.isProving,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Check Status")
                }
            }
            return@Column
        }

        MintChipPicker(
            mints = mints,
            selectedMintId = selectedMint?.federationId,
            onSelect = actions::onMeltFedSelected,
        )

        Column(verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "DESTINATION ADDRESS",
                    style = ScrupleTextStyles.sectionEyebrow,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(
                    onClick = actions::onMeltUseOwnAddress,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text("Use My Address", style = MaterialTheme.typography.labelMedium)
                }
            }
            OutlinedTextField(
                value = form.addressInput,
                onValueChange = actions::onMeltAddressChanged,
                modifier = Modifier.fillMaxWidth(),
                textStyle = ScrupleTextStyles.monoData,
                placeholder = { Text("Paste or scan Scruple address") },
                singleLine = true,
                shape = RoundedCornerShape(ScrupleRadius.md),
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = {
                                val cm = context.getSystemService(ClipboardManager::class.java)
                                val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                                if (!clip.isNullOrBlank()) actions.onMeltAddressChanged(clip.trim())
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ContentPaste,
                                contentDescription = "Paste address",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        IconButton(onClick = actions::onMeltScanQr) {
                            Icon(
                                imageVector = Icons.Outlined.QrCodeScanner,
                                contentDescription = "Scan QR",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                },
            )
            val meltAddrTrimmed = form.addressInput.trim().lowercase()
            if (meltAddrTrimmed.startsWith("xsl1:") || meltAddrTrimmed.startsWith("xsl2:")) {
                StatusPill(
                    text = "Legacy hex address (no checksum) — verify every character",
                    tone = StatusTone.WARNING,
                    leadingDot = true,
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "AMOUNT (XSL)",
                    style = ScrupleTextStyles.sectionEyebrow,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (selectedMint != null) {
                    Text(
                        text = "Available: ℈${formatGrainsToXsl(selectedMint.unspentGrains)} XSL",
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            OutlinedTextField(
                value = form.amountInput,
                onValueChange = actions::onMeltAmountChanged,
                modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.headlineSmall.tabular(),
                placeholder = { Text("0.005") },
                leadingIcon = {
                    ScrupleGlyphIcon(size = 20.dp, tint = MaterialTheme.colorScheme.primary)
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                shape = RoundedCornerShape(ScrupleRadius.md),
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs)) {
            Text(
                text = "SPEED",
                style = ScrupleTextStyles.sectionEyebrow,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SegmentedTabs(
                options = listOf("Standard (Lower Fee)", "Fast"),
                selectedIndex = if (form.speed == EcashMeltSpeed.BATCHED) 0 else 1,
                onSelect = { idx ->
                    actions.onMeltSpeedChanged(
                        if (idx == 0) EcashMeltSpeed.BATCHED else EcashMeltSpeed.IMMEDIATE,
                    )
                },
            )
        }

        if (selectedMint != null) {
            ScrupleCard(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                borderColor = semantic.hairline,
                contentPadding = PaddingValues(12.dp),
            ) {
                InfoRow("Minimum Withdrawal", "℈${formatGrainsToXsl(EcashConstants.DUST_FLOOR_GRAINS)} XSL")
                InfoRow("Est. Network Fee", "℈${formatGrainsToXsl(selectedMint.minMeltFeeReserveGrains)} XSL")
            }
        }

        SheetErrorCard(form.errorMessage)

        Button(
            onClick = actions::onMeltSubmit,
            enabled = selectedMint != null && form.addressInput.isNotBlank() && form.amountInput.isNotBlank() && !form.isProving,
            shape = CircleShape,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
        ) {
            if (form.isProving) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text("Starting Withdrawal…")
            } else {
                Text(
                    text = "Withdraw to On-Chain",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                )
            }
        }
    }
}

@Composable
private fun EcashMintDetailSheetContent(
    mint: EcashFederationItemUi,
    detail: EcashFedDetailUiState,
    preparedAvailableCount: Int,
    preparedPendingReceiptCount: Int,
    preparedPendingWalCount: Int,
    preparedPendingTotalGrains: Long,
    actions: EcashActions,
    onClose: () -> Unit,
) {
    val semantic = MaterialTheme.scrupleColors

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = ScrupleSpacing.screenHorizontal)
            .padding(bottom = ScrupleSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
    ) {
        SheetHeader(
            title = mint.displayName,
            badge = mint.displayStatus,
            badgeTone = if (mint.isMigrating) StatusTone.NEGATIVE else StatusTone.POSITIVE,
            onClose = onClose,
        )

        ScrupleCard(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            borderColor = semantic.hairline,
            contentPadding = PaddingValues(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                InfoRow("Available Balance", "℈${formatGrainsToXsl(mint.unspentGrains)} XSL")
                if (mint.pendingChangeGrains > 0L) {
                    InfoRow("Pending Change", "+℈${formatGrainsToXsl(mint.pendingChangeGrains)} XSL")
                }
                InfoRow("Security", mint.quorumLabel)
                InfoRow("Balance Limit", "℈${formatGrainsToXsl(mint.softBalanceCapGrains)} XSL")
                if (mint.swapFeeGrains > 0L) {
                    InfoRow("Send Fee", "${formatGrainsCount(mint.swapFeeGrains)} gr")
                }
                InfoRow("Min Withdrawal Fee", "℈${formatGrainsToXsl(mint.minMeltFeeReserveGrains)} XSL")
                InfoRow("Lock Support", mint.lockCapabilitiesSummary)
                InfoRow(
                    "HTLC Preimage Lookup",
                    if (mint.htlcPreimageDisclosure) "Supported (SIP-0002 §6.5)" else "Legacy mint",
                )
            }
        }

        // SIP-0002 §3.6 Prepared Receive Secrets (Seedless Bearer Receive Pool)
        ScrupleCard(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            borderColor = semantic.hairline,
            contentPadding = PaddingValues(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Seedless Receive Pool (SIP-0002 §3.6)",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Pre-derived secrets let this phone swap incoming plain bearer eCash while locked without exposing your wallet seed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                InfoRow("Ready Secrets", "$preparedAvailableCount")
                if (preparedPendingReceiptCount > 0) {
                    InfoRow(
                        "Pending Import",
                        "$preparedPendingReceiptCount (℈${formatGrainsToXsl(preparedPendingTotalGrains)} XSL)",
                    )
                }
                if (preparedPendingWalCount > 0) {
                    InfoRow("Interrupted Swaps (WAL)", "$preparedPendingWalCount")
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
                ) {
                    OutlinedButton(
                        onClick = { actions.onPrepareReceiveSecrets(mint.federationId) },
                        enabled = !detail.isWorking,
                        shape = CircleShape,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Prepare 8 Secrets")
                    }
                    if (preparedPendingReceiptCount > 0) {
                        Button(
                            onClick = actions::onAbsorbPreparedReceipts,
                            enabled = !detail.isWorking,
                            shape = CircleShape,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Import Pending")
                        }
                    }
                }
                if (preparedPendingWalCount > 0) {
                    OutlinedButton(
                        onClick = { actions.onRecoverPreparedPending(mint.federationId) },
                        enabled = !detail.isWorking,
                        shape = CircleShape,
                        border = BorderStroke(ScrupleStroke.hairline, semantic.warning.copy(alpha = 0.6f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = semantic.warning),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Recover Pending Seedless Swap ($preparedPendingWalCount)")
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.xs)) {
            SectionHeader(title = "Servers (${mint.guardianUrls.size})")
            ScrupleCard(contentPadding = PaddingValues(12.dp)) {
                mint.guardianUrls.forEachIndexed { idx, url ->
                    Text(
                        text = url,
                        style = ScrupleTextStyles.monoData,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (idx < mint.guardianUrls.lastIndex) {
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                }
            }
        }

        if (mint.retiredUnspentNoteCount > 0) {
            ScrupleCard(
                containerColor = semantic.warning.copy(alpha = 0.08f),
                borderColor = semantic.warning.copy(alpha = 0.35f),
                contentPadding = PaddingValues(14.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${mint.retiredUnspentNoteCount} older coin(s) need a quick upgrade",
                        style = MaterialTheme.typography.titleSmall,
                        color = semantic.warning,
                    )
                    Text(
                        text = "Upgrade these coins so they stay spendable on this mint.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = actions::onFedDetailMigrateRetiredNotes,
                        enabled = !detail.isWorking,
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Upgrade Coins")
                    }
                }
            }
        }

        OutlinedTextField(
            value = detail.softCapXslInput,
            onValueChange = actions::onFedDetailSoftCapChanged,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Balance Limit (XSL)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            shape = RoundedCornerShape(ScrupleRadius.md),
            trailingIcon = {
                TextButton(
                    onClick = actions::onFedDetailSaveSoftCap,
                    enabled = !detail.isWorking,
                ) {
                    Text("Save")
                }
            },
        )

        OutlinedButton(
            onClick = actions::onFedDetailRestoreFromSeed,
            enabled = !detail.isWorking,
            shape = CircleShape,
            border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
        ) {
            Text("Recover Balance from Backup Phrase")
        }

        if (!detail.statusMessage.isNullOrBlank()) {
            StatusPill(text = detail.statusMessage, tone = StatusTone.POSITIVE, leadingDot = true)
        }
        SheetErrorCard(detail.errorMessage)

        Button(
            onClick = { actions.onSyncFederation(mint.federationId) },
            enabled = !detail.isWorking,
            shape = CircleShape,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
        ) {
            if (detail.isWorking) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text("Refreshing…")
            } else {
                Text("Refresh Mint")
            }
        }

        HorizontalDivider(color = semantic.hairline)

        OutlinedButton(
            onClick = { actions.onRequestRemoveFederation(mint.federationId) },
            enabled = !detail.isWorking,
            shape = CircleShape,
            border = BorderStroke(ScrupleStroke.hairline, semantic.negative.copy(alpha = 0.6f)),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = semantic.negative,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.DeleteOutline,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.size(6.dp))
            Text("Remove Mint")
        }
    }
}

@Composable
private fun EcashSentTokenDetailSheetContent(
    sentToken: EcashSentTokenItemUi,
    detail: EcashSentTokenDetailUiState,
    onCopyToken: (String) -> Unit,
    onShareToken: (String) -> Unit,
    onCheckStatus: () -> Unit,
    onCheckHtlcPreimage: (() -> Unit)? = null,
    onCopyDisclosedPreimage: (String) -> Unit = {},
    onRefundLocked: (() -> Unit)? = null,
    onReclaim: () -> Unit,
    onDismissRecord: () -> Unit,
    onClose: () -> Unit,
) {
    val semantic = MaterialTheme.scrupleColors
    var copied by remember(sentToken.id, sentToken.token) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_800L)
            copied = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = ScrupleSpacing.screenHorizontal)
            .padding(bottom = ScrupleSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
    ) {
        SheetHeader(
            title = "Sent eCash",
            badge = sentToken.displayStatus,
            badgeTone = sentToken.tone,
            onClose = onClose,
        )

        ScrupleCard(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            borderColor = semantic.hairline,
            contentPadding = PaddingValues(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                InfoRow("Amount", "℈${formatGrainsToXsl(sentToken.amountGrains)} XSL")
                if (sentToken.feeGrains > 0L) {
                    InfoRow("Fee", "${formatGrainsCount(sentToken.feeGrains)} gr")
                }
                if (sentToken.memo.isNotBlank()) {
                    InfoRow("Memo", sentToken.memo)
                }
                InfoRow("Mint", sentToken.fedDisplayName)
                InfoRow("Created", sentToken.createdLabel)
                sentToken.lockDisplayLabel?.let { lockLbl ->
                    InfoRow("Lock", lockLbl)
                }
                if (!sentToken.htlcDigestHex.isNullOrBlank()) {
                    InfoRow("HTLC Hash", truncateMiddle(sentToken.htlcDigestHex, 10))
                }
                if ((sentToken.locktime ?: 0L) > 0L) {
                    InfoRow("Refund Locktime", "${sentToken.locktime} (unix)")
                }
            }
        }

        if (!detail.preimageStatus.isNullOrBlank()) {
            ScrupleCard(
                containerColor = semantic.info.copy(alpha = 0.08f),
                borderColor = semantic.info.copy(alpha = 0.35f),
                contentPadding = PaddingValues(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    InfoRow("HTLC Preimage Status", detail.preimageStatus)
                    if (!detail.disclosedPreimageHex.isNullOrBlank()) {
                        Text(
                            text = detail.disclosedPreimageHex,
                            style = ScrupleTextStyles.monoData,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        OutlinedButton(
                            onClick = { onCopyDisclosedPreimage(detail.disclosedPreimageHex) },
                            shape = CircleShape,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text("Copy Claimed Preimage")
                        }
                    }
                }
            }
        }

        if (sentToken.isUnclaimed) {
            QrCodeCard(
                content = sentToken.token,
                qrSize = 216.dp,
                caption = "Have the recipient scan this QR code or paste the code below",
            )

            ScrupleCard(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                borderColor = semantic.hairline,
                contentPadding = PaddingValues(12.dp),
            ) {
                Text(
                    text = sentToken.token,
                    style = ScrupleTextStyles.monoData,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (!detail.statusMessage.isNullOrBlank()) {
                StatusPill(text = detail.statusMessage, tone = StatusTone.POSITIVE, leadingDot = true)
            }
            SheetErrorCard(detail.errorMessage)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
            ) {
                Button(
                    onClick = {
                        onCopyToken(sentToken.token)
                        copied = true
                    },
                    enabled = !detail.isWorking,
                    shape = CircleShape,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(if (copied) "Copied" else "Copy Code")
                }

                OutlinedButton(
                    onClick = { onShareToken(sentToken.token) },
                    enabled = !detail.isWorking,
                    shape = CircleShape,
                    border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Share,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Share")
                }
            }

            OutlinedButton(
                onClick = onCheckStatus,
                enabled = !detail.isWorking,
                shape = CircleShape,
                border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
            ) {
                if (detail.isWorking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    Text("Checking…")
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Check Status")
                }
            }

            if (sentToken.isHtlc && onCheckHtlcPreimage != null) {
                OutlinedButton(
                    onClick = onCheckHtlcPreimage,
                    enabled = !detail.isWorking,
                    shape = CircleShape,
                    border = BorderStroke(ScrupleStroke.hairline, semantic.info.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                ) {
                    Text("Check Claimed HTLC Preimage")
                }
            }

            if (sentToken.hasLockDescriptor) {
                if (onRefundLocked != null) {
                    OutlinedButton(
                        onClick = onRefundLocked,
                        enabled = !detail.isWorking,
                        shape = CircleShape,
                        border = BorderStroke(ScrupleStroke.hairline, semantic.warning.copy(alpha = 0.6f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = semantic.warning),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                    ) {
                        Text("Refund After Locktime Expiry")
                    }
                }
                Text(
                    text = "This payment has a lock condition and cannot be reclaimed directly as a bearer token (use Refund once locktime expires).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Button(
                    onClick = onReclaim,
                    enabled = !detail.isWorking,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = semantic.warning,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    if (detail.isWorking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Text("Reclaiming…")
                    } else {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Undo,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text("Reclaim to Balance")
                    }
                }
                Text(
                    text = "Reclaiming swaps this unclaimed token back into your own eCash balance. Once reclaimed, the code above will no longer work for the recipient.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            val finalSummary = if (sentToken.isReclaimed) {
                "You reclaimed this payment back into your eCash balance."
            } else {
                "This payment has been claimed by the recipient."
            }
            ScrupleCard(
                containerColor = sentToken.tone.resolveColor().copy(alpha = 0.08f),
                borderColor = sentToken.tone.resolveColor().copy(alpha = 0.35f),
                contentPadding = PaddingValues(14.dp),
            ) {
                Text(
                    text = finalSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            if (!detail.statusMessage.isNullOrBlank()) {
                StatusPill(text = detail.statusMessage, tone = StatusTone.POSITIVE, leadingDot = true)
            }
            SheetErrorCard(detail.errorMessage)

            if (sentToken.isHtlc && onCheckHtlcPreimage != null) {
                OutlinedButton(
                    onClick = onCheckHtlcPreimage,
                    enabled = !detail.isWorking,
                    shape = CircleShape,
                    border = BorderStroke(ScrupleStroke.hairline, semantic.info.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                ) {
                    Text("Lookup Disclosed HTLC Preimage")
                }
            }

            OutlinedButton(
                onClick = onDismissRecord,
                enabled = !detail.isWorking,
                shape = CircleShape,
                border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.size(6.dp))
                Text("Remove from History")
            }
        }
    }
}

@Composable
private fun EcashBackupMnemonicSheetContent(
    backup: EcashBackupMnemonicUiState,
    onClose: () -> Unit,
) {
    val semantic = MaterialTheme.scrupleColors
    var revealed by remember(backup.words) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = ScrupleSpacing.screenHorizontal)
            .padding(bottom = ScrupleSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
    ) {
        SheetHeader(
            title = "eCash Backup Phrase",
            badge = "Private",
            badgeTone = StatusTone.WARNING,
            onClose = onClose,
        )

        ScrupleCard(
            containerColor = semantic.warning.copy(alpha = ScrupleColors.BadgeTintAlpha),
            borderColor = semantic.warning.copy(alpha = 0.35f),
            contentPadding = PaddingValues(12.dp),
        ) {
            Text(
                text = "Never share these 24 words or take a photo of them. Anyone with these words can spend your eCash. Clipboard copy is disabled.",
                style = MaterialTheme.typography.bodySmall,
                color = semantic.warning,
            )
        }

        if (backup.isLoading) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = ScrupleSpacing.lg),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(modifier = Modifier.size(10.dp))
                Text(
                    text = "Loading eCash backup phrase…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else if (!backup.errorMessage.isNullOrBlank()) {
            SheetErrorCard(backup.errorMessage)
        } else if (backup.words.isEmpty()) {
            ScrupleCard(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                borderColor = semantic.hairline,
                contentPadding = PaddingValues(16.dp),
            ) {
                Text(
                    text = "eCash backup phrase is unavailable right now.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else if (!revealed) {
            ScrupleCard(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                borderColor = semantic.hairline,
                contentPadding = PaddingValues(20.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.VisibilityOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(32.dp),
                    )
                    Text(
                        text = "Phrase hidden for privacy",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Make sure nobody is looking at your screen, then tap below to reveal all 24 words and write them down on paper.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = { revealed = true },
                        shape = CircleShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        Icon(Icons.Outlined.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.size(8.dp))
                        Text("Reveal 24-Word Phrase")
                    }
                }
            }
        } else {
            val wordCount = backup.words.size
            val rows = (wordCount + 1) / 2
            ScrupleCard(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                borderColor = semantic.hairline,
                contentPadding = PaddingValues(14.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (row in 0 until rows) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
                        ) {
                            val leftIdx = row
                            val rightIdx = row + rows
                            EcashMnemonicWordCell(
                                number = leftIdx + 1,
                                word = backup.words.getOrNull(leftIdx).orEmpty(),
                                modifier = Modifier.weight(1f),
                            )
                            if (rightIdx < wordCount) {
                                EcashMnemonicWordCell(
                                    number = rightIdx + 1,
                                    word = backup.words.getOrNull(rightIdx).orEmpty(),
                                    modifier = Modifier.weight(1f),
                                )
                            } else {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            OutlinedButton(
                onClick = { revealed = false },
                shape = CircleShape,
                border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
            ) {
                Icon(Icons.Outlined.VisibilityOff, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.size(8.dp))
                Text("Hide Phrase")
            }
        }

        Button(
            onClick = onClose,
            shape = CircleShape,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
        ) {
            Text("Done")
        }
    }
}

@Composable
private fun EcashMnemonicWordCell(
    number: Int,
    word: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = number.toString().padStart(2, ' '),
            style = ScrupleTextStyles.monoData,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = word,
            style = ScrupleTextStyles.monoAddress.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun RemoveMintConfirmDialog(
    mint: EcashFederationItemUi,
    activeDepositCount: Int,
    activeDepositGrains: Long,
    activeWithdrawalCount: Int,
    pendingSendCount: Int,
    pendingSendGrains: Long,
    unclaimedSentCount: Int,
    unclaimedSentGrains: Long,
    isBusy: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val semantic = MaterialTheme.scrupleColors
    val hasUnspent = mint.unspentGrains > 0L
    val hasActiveDeposits = activeDepositCount > 0
    val hasPendingSends = pendingSendCount > 0 || pendingSendGrains > 0L
    val hasUnclaimedSents = unclaimedSentCount > 0 || unclaimedSentGrains > 0L
    val hasPending = mint.pendingChangeGrains > 0L ||
        mint.pendingWithdrawalGrains > 0L ||
        mint.pendingMeltGrains > 0L ||
        hasActiveDeposits ||
        activeWithdrawalCount > 0 ||
        hasPendingSends ||
        hasUnclaimedSents
    val requiresExplicitConfirmation = hasActiveDeposits || hasPendingSends || hasUnclaimedSents
    var confirmedRisk by remember(mint.federationId, requiresExplicitConfirmation) {
        mutableStateOf(false)
    }

    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = { Text("Remove '${mint.displayName}'?") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
            ) {
                if (hasUnspent || hasPending) {
                    ScrupleCard(
                        containerColor = semantic.dangerContainer,
                        borderColor = semantic.negative.copy(alpha = 0.4f),
                        contentPadding = PaddingValues(12.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (hasUnspent) {
                                Text(
                                    text = "Available balance: ℈${formatGrainsToXsl(mint.unspentGrains)} XSL",
                                    style = MaterialTheme.typography.bodySmall.tabular().copy(fontWeight = FontWeight.SemiBold),
                                    color = semantic.negative,
                                )
                            }
                            if (mint.pendingChangeGrains > 0L) {
                                Text(
                                    text = "Pending change: +℈${formatGrainsToXsl(mint.pendingChangeGrains)} XSL",
                                    style = MaterialTheme.typography.bodySmall.tabular(),
                                    color = semantic.negative,
                                )
                            }
                            if (mint.pendingWithdrawalGrains > 0L || activeWithdrawalCount > 0) {
                                val count = activeWithdrawalCount.coerceAtLeast(1)
                                Text(
                                    text = "$count pending withdrawal${if (count == 1) "" else "s"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = semantic.negative,
                                )
                            }
                            if (hasActiveDeposits) {
                                val depositAmt = if (activeDepositGrains > 0L) {
                                    " (℈${formatGrainsToXsl(activeDepositGrains)} XSL)"
                                } else {
                                    ""
                                }
                                Text(
                                    text = "$activeDepositCount pending deposit${if (activeDepositCount == 1) "" else "s"}$depositAmt",
                                    style = MaterialTheme.typography.bodySmall.tabular(),
                                    color = semantic.negative,
                                )
                            }
                            if (hasPendingSends) {
                                val count = pendingSendCount.coerceAtLeast(1)
                                val amt = if (pendingSendGrains > 0L) {
                                    " (℈${formatGrainsToXsl(pendingSendGrains)} XSL)"
                                } else {
                                    ""
                                }
                                Text(
                                    text = "$count interrupted pending send${if (count == 1) "" else "s"}$amt",
                                    style = MaterialTheme.typography.bodySmall.tabular().copy(fontWeight = FontWeight.SemiBold),
                                    color = semantic.negative,
                                )
                            }
                            if (hasUnclaimedSents) {
                                val count = unclaimedSentCount.coerceAtLeast(1)
                                val amt = if (unclaimedSentGrains > 0L) {
                                    " (℈${formatGrainsToXsl(unclaimedSentGrains)} XSL)"
                                } else {
                                    ""
                                }
                                Text(
                                    text = "$count unclaimed sent payment${if (count == 1) "" else "s"}$amt",
                                    style = MaterialTheme.typography.bodySmall.tabular().copy(fontWeight = FontWeight.SemiBold),
                                    color = semantic.negative,
                                )
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = null,
                            tint = semantic.negative,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Unclaimed pending deposits (on-chain deposits not yet added to your balance) require the quote ID and are NOT automatically discovered from your 24-word backup phrase alone. Removing this mint permanently deletes local deposit quote records and local pending send records from this device.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Text(
                        text = "Confirmed unspent eCash and deterministic unclaimed sent payments can be restored from your 24-word backup phrase later if this mint remains online.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (requiresExplicitConfirmation) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { confirmedRisk = !confirmedRisk }
                                .padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Checkbox(
                                checked = confirmedRisk,
                                onCheckedChange = { confirmedRisk = it },
                            )
                            Text(
                                text = "I understand removing this mint deletes local deposit quotes and pending send records",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                } else {
                    Text(
                        text = "Remove this mint and its local history from this app? You can reconnect it anytime.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !isBusy && (!requiresExplicitConfirmation || confirmedRisk),
                colors = ButtonDefaults.buttonColors(
                    containerColor = semantic.negative,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) {
                Text("Remove Mint")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isBusy) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = ScrupleTextStyles.monoData,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
