package com.scruple.wallet.ui.coins

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.Wifi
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scruple.wallet.core.model.CosignerRole
import com.scruple.wallet.ui.components.MonoAddressRow
import com.scruple.wallet.ui.components.QrCodeCard
import com.scruple.wallet.ui.components.ScrupleCard
import com.scruple.wallet.ui.components.StatusPill
import com.scruple.wallet.ui.components.StatusTone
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

/**
 * Guided, plain-English QR pairing modal sheet for connecting this phone to a Scruple Desktop PC
 * Shared Vault (2-of-2, 2-of-3 Recommended with Paper Backup, 3-of-5, or standalone vault import).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MultisigPairingSheet(
    state: MultisigPairingUiState,
    actions: CoinsActions,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = {
            if (state.step != MultisigPairingStep.BACKUP_PHONE_SEED) onDismiss()
        },
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = ScrupleRadius.sheet, topEnd = ScrupleRadius.sheet),
        containerColor = MaterialTheme.scrupleColors.surfaceElevated,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier,
    ) {
        MultisigPairingSheetContent(
            state = state,
            actions = actions,
            onDismiss = onDismiss,
        )
    }
}

@Composable
fun MultisigPairingSheetContent(
    state: MultisigPairingUiState,
    actions: CoinsActions,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = MaterialTheme.scrupleColors

    Column(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = ScrupleSpacing.screenHorizontal)
            .padding(bottom = ScrupleSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
    ) {
        // Header row with network pill & close button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = when (state.step) {
                        MultisigPairingStep.BACKUP_PHONE_SEED -> "Back Up Phone Phrase"
                        MultisigPairingStep.SHARE_MY_KEY -> "Share My Phone Key"
                        MultisigPairingStep.VERIFY_SECURITY_CODE -> "Verify Security Code"
                        else -> "Pair Shared Vault"
                    },
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                StatusPill(
                    text = state.networkLabel,
                    tone = networkLabelTone(state.networkLabel),
                )
            }
            if (state.step != MultisigPairingStep.BACKUP_PHONE_SEED) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "Close",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Step indicator for main pairing journey
        if (state.walletReady &&
            state.step != MultisigPairingStep.SHARE_MY_KEY &&
            state.step != MultisigPairingStep.BACKUP_PHONE_SEED
        ) {
            val stepNumber = when (state.step) {
                MultisigPairingStep.BACKUP_PHONE_SEED -> 1
                MultisigPairingStep.SCAN_INVITE -> 1
                MultisigPairingStep.REVIEW_INVITE, MultisigPairingStep.SEND_RESPONSE -> 2
                MultisigPairingStep.SCAN_FINAL_VAULT -> 3
                MultisigPairingStep.VERIFY_SECURITY_CODE -> 4
                MultisigPairingStep.SHARE_MY_KEY -> 1
            }
            PairingStepBar(currentStep = stepNumber, totalSteps = 4)
        }

        // Gate: ensure an unlocked phone wallet exists so the Phone key is safely persisted
        if (!state.walletReady) {
            NoPhoneWalletGateCard(
                hasExistingWallets = state.hasExistingWallets,
                isBusy = state.isBusy,
                errorMessage = state.errorMessage,
                onCreatePhoneWallet = actions::onMultisigQuickCreatePhoneWallet,
                onUnlockExisting = actions::onMultisigUnlockExistingWallet,
            )
            return
        }

        if (!state.errorMessage.isNullOrBlank()) {
            ScrupleCard(
                containerColor = semantic.negative.copy(alpha = ScrupleColors.BadgeTintAlpha),
                borderColor = semantic.negative.copy(alpha = 0.4f),
                contentPadding = PaddingValues(12.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WarningAmber,
                        contentDescription = null,
                        tint = semantic.negative,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = state.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.negative,
                    )
                }
            }
        }

        when (state.step) {
            MultisigPairingStep.BACKUP_PHONE_SEED -> StepBackupPhoneSeed(state, actions)
            MultisigPairingStep.SCAN_INVITE -> StepScanInvite(state, actions)
            MultisigPairingStep.REVIEW_INVITE -> StepReviewInvite(state, actions)
            MultisigPairingStep.SEND_RESPONSE -> StepSendResponse(state, actions)
            MultisigPairingStep.SCAN_FINAL_VAULT -> StepScanFinalVault(state, actions)
            MultisigPairingStep.VERIFY_SECURITY_CODE -> StepVerifySecurityCode(state, actions)
            MultisigPairingStep.SHARE_MY_KEY -> StepShareMyKey(state, actions)
        }
    }
}

@Composable
private fun PairingStepBar(
    currentStep: Int,
    totalSteps: Int,
) {
    val labels = listOf("Scan PC", "Approve", "Final QR", "Match Code")
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 1..totalSteps) {
            val done = i < currentStep
            val active = i == currentStep
            val tint = when {
                done || active -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.scrupleColors.hairline
            }
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(tint),
                )
                Text(
                    text = labels.getOrElse(i - 1) { "Step $i" },
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = if (active || done) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun NoPhoneWalletGateCard(
    hasExistingWallets: Boolean,
    isBusy: Boolean,
    errorMessage: String?,
    onCreatePhoneWallet: () -> Unit,
    onUnlockExisting: () -> Unit,
) {
    val semantic = MaterialTheme.scrupleColors
    ScrupleCard(contentPadding = PaddingValues(ScrupleSpacing.lg)) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = ScrupleColors.BadgeTintAlpha)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Shield,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp),
                )
            }
            Text(
                text = "Set Up Your Phone Key First",
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "This phone needs a saved wallet to hold its private key for your Shared Vault. Your phone key never leaves this device.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.negative,
                    textAlign = TextAlign.Center,
                )
            }
            if (hasExistingWallets) {
                Button(
                    onClick = onUnlockExisting,
                    enabled = !isBusy,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                ) {
                    Icon(Icons.Outlined.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(8.dp))
                    Text("Unlock Existing Wallet")
                }
                OutlinedButton(
                    onClick = onCreatePhoneWallet,
                    enabled = !isBusy,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text(if (isBusy) "Creating Phone Wallet…" else "Create New Phone Wallet")
                }
            } else {
                Button(
                    onClick = onCreatePhoneWallet,
                    enabled = !isBusy,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    Text(
                        text = if (isBusy) "Setting Up Phone Key…" else "Create Phone Wallet & Continue",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }
}

@Composable
private fun StepBackupPhoneSeed(
    state: MultisigPairingUiState,
    actions: CoinsActions,
) {
    val semantic = MaterialTheme.scrupleColors
    var acknowledged by remember(state.createdPhoneWalletName, state.createdPhoneMnemonicWords) {
        mutableStateOf(false)
    }

    ScrupleCard(
        containerColor = semantic.warning.copy(alpha = ScrupleColors.BadgeTintAlpha),
        borderColor = semantic.warning.copy(alpha = 0.35f),
        contentPadding = PaddingValues(12.dp),
    ) {
        Text(
            text = "Write down all 24 words on paper before continuing. If you lose your phone, these 24 words restore your Phone key. Clipboard copy is disabled.",
            style = MaterialTheme.typography.bodySmall,
            color = semantic.warning,
        )
    }

    val words = state.createdPhoneMnemonicWords
    val rows = (words.size + 1) / 2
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
                    PairingSeedWordCell(
                        number = leftIdx + 1,
                        word = words.getOrNull(leftIdx).orEmpty(),
                        modifier = Modifier.weight(1f),
                    )
                    if (rightIdx < words.size) {
                        PairingSeedWordCell(
                            number = rightIdx + 1,
                            word = words.getOrNull(rightIdx).orEmpty(),
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(ScrupleRadius.md))
            .clickable { acknowledged = !acknowledged }
            .padding(vertical = ScrupleSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
    ) {
        Checkbox(checked = acknowledged, onCheckedChange = { acknowledged = it })
        Text(
            text = "I wrote down all 24 words safely",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }

    val continueLabel = if (state.postSeedBackupTargetStep == MultisigPairingStep.SHARE_MY_KEY) {
        "Continue to My Phone Key QR"
    } else {
        "Continue to Scan PC QR"
    }
    Button(
        onClick = actions::onMultisigPhoneSeedBackupConfirmed,
        enabled = acknowledged,
        shape = CircleShape,
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp),
    ) {
        Text(
            text = continueLabel,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}

@Composable
private fun PairingSeedWordCell(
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
private fun StepScanInvite(
    state: MultisigPairingUiState,
    actions: CoinsActions,
) {
    val semantic = MaterialTheme.scrupleColors
    var showPasteBox by remember { mutableStateOf(false) }

    ScrupleCard(containerColor = MaterialTheme.colorScheme.surfaceVariant) {
        Column(verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Computer,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = "Start on your computer",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            Text(
                text = "1. Open Scruple on your PC and go to Shared Vaults.\n" +
                    "2. Pick a setup (2-of-3 with Paper Backup is recommended).\n" +
                    "3. Point this phone's camera at the QR code on your PC.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    Button(
        onClick = actions::onMultisigScanInviteQr,
        enabled = !state.isBusy,
        shape = CircleShape,
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp),
    ) {
        Icon(Icons.Outlined.QrCodeScanner, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(modifier = Modifier.size(8.dp))
        Text(
            text = "Scan QR Code on PC",
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        )
    }

    OutlinedButton(
        onClick = actions::onOpenSharePhoneKey,
        enabled = !state.isBusy,
        shape = CircleShape,
        border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp),
    ) {
        Icon(Icons.Outlined.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.size(8.dp))
        Text("Show My Phone Key QR Instead")
    }

    // Collapsible paste fallback (for accessibility or no-camera devices)
    PasteCodeExpander(
        expanded = showPasteBox,
        onToggle = { showPasteBox = !showPasteBox },
        label = "Paste Invite or Vault Code Instead",
        placeholder = "Paste xslms1:i:... or xslms1:v:... code",
        value = state.manualCodeInput,
        onValueChange = actions::onMultisigManualCodeChanged,
        onSubmit = actions::onMultisigSubmitManualCode,
        submitLabel = "Continue",
        isBusy = state.isBusy,
    )
}

@Composable
private fun StepReviewInvite(
    state: MultisigPairingUiState,
    actions: CoinsActions,
) {
    val semantic = MaterialTheme.scrupleColors

    ScrupleCard(containerColor = MaterialTheme.colorScheme.surfaceVariant) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(
                    text = "${state.threshold} of ${state.totalKeys} Shared Vault",
                    tone = StatusTone.PRIMARY,
                    icon = Icons.Outlined.Shield,
                )
                if (state.hasLanCallback) {
                    StatusPill(
                        text = "Instant Wi-Fi",
                        tone = StatusTone.POSITIVE,
                        icon = Icons.Outlined.Wifi,
                    )
                }
            }

            Text(
                text = state.vaultName.ifBlank { "Shared Vault" },
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Text(
                text = state.presetSummary.ifBlank {
                    "Requires ${state.threshold} of ${state.totalKeys} keys to approve a payment."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HorizontalDivider(color = semantic.hairline)

            Row(
                horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = cosignerRoleIcon(state.initiatorRole),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Invited by ${state.initiatorLabel}",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                )
            }
        }
    }

    OutlinedTextField(
        value = state.phoneLabelInput,
        onValueChange = actions::onMultisigPhoneLabelChanged,
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Name for this phone") },
        placeholder = { Text("My Phone") },
        singleLine = true,
        shape = RoundedCornerShape(ScrupleRadius.md),
    )

    Text(
        text = "Only your public key and a one-time signature are shared with your PC. Your private recovery phrase never leaves this phone.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Button(
        onClick = actions::onMultisigApprovePairing,
        enabled = !state.isBusy && !state.isSendingLan,
        shape = CircleShape,
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp),
    ) {
        if (state.isBusy || state.isSendingLan) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onPrimary,
            )
            Spacer(modifier = Modifier.size(10.dp))
            val busyText = when {
                state.isSendingLan -> "Sending Approval to PC…"
                state.poolDeriveTotal > 1 ->
                    "Preparing Private Keys (${state.poolDeriveCompleted}/${state.poolDeriveTotal})…"
                else -> "Signing with Phone Key…"
            }
            Text(busyText)
        } else {
            Icon(Icons.Outlined.VerifiedUser, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.size(8.dp))
            Text(
                text = "Approve & Pair This Phone",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            )
        }
    }
}

@Composable
private fun ColumnScope.StepSendResponse(
    state: MultisigPairingUiState,
    actions: CoinsActions,
) {
    val semantic = MaterialTheme.scrupleColors
    var showBackupQrWhenDelivered by remember { mutableStateOf(false) }

    if (state.lanDelivered) {
        if (state.lanWaitingForFinalVault) {
            val view = LocalView.current
            DisposableEffect(view) {
                val prev = view.keepScreenOn
                view.keepScreenOn = true
                onDispose { view.keepScreenOn = prev }
            }
        }
        ScrupleCard(
            containerColor = semantic.positive.copy(alpha = ScrupleColors.BadgeTintAlpha),
            borderColor = semantic.positive.copy(alpha = 0.4f),
            contentPadding = PaddingValues(ScrupleSpacing.lg),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
            ) {
                Icon(
                    imageVector = Icons.Outlined.CheckCircle,
                    contentDescription = null,
                    tint = semantic.positive,
                    modifier = Modifier.size(44.dp),
                )
                Text(
                    text = "Phone Paired with PC!",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = if (state.lanWaitingForFinalVault) {
                        "Your PC received this phone's keys over Wi-Fi. Keep this screen open while you finish your Paper Backup on PC — the Final Vault will sync automatically over Wi-Fi in <1 second (no QR scanning needed)."
                    } else {
                        "Your PC received this phone's key over your local Wi-Fi. Finish the remaining steps on your PC (like your Paper Backup), then scan the Final Vault QR shown on your PC."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (state.lanWaitingForFinalVault) {
                    Spacer(modifier = Modifier.size(4.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "Waiting for Final Vault from PC over Wi-Fi…",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }

        if (state.lanWaitingForFinalVault) {
            OutlinedButton(
                onClick = actions::onMultisigScanFinalVaultQr,
                shape = CircleShape,
                border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Icon(Icons.Outlined.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.size(8.dp))
                Text("Offline? Scan Final Vault QR Instead")
            }
        } else {
            Button(
                onClick = actions::onMultisigScanFinalVaultQr,
                shape = CircleShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
            ) {
                Icon(Icons.Outlined.QrCodeScanner, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.size(8.dp))
                Text(
                    text = "Scan Final Vault QR on PC",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                )
            }
        }

        TextButton(
            onClick = { showBackupQrWhenDelivered = !showBackupQrWhenDelivered },
            modifier = Modifier.align(Alignment.CenterHorizontally),
        ) {
            Text(if (showBackupQrWhenDelivered) "Hide Phone Approval Code" else "Show Phone Approval QR / Code")
        }

        AnimatedVisibility(visible = showBackupQrWhenDelivered) {
            ResponseCodeFallbackCard(state, actions)
        }
    } else {
        if (!state.lanStatusNote.isNullOrBlank()) {
            ScrupleCard(
                containerColor = semantic.warning.copy(alpha = ScrupleColors.BadgeTintAlpha),
                borderColor = semantic.warning.copy(alpha = 0.35f),
                contentPadding = PaddingValues(12.dp),
            ) {
                Text(
                    text = state.lanStatusNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.warning,
                )
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Hold this QR code up to your PC's webcam",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "Position your phone 6–12 inches from your PC camera to add it to '${state.vaultName.ifBlank { "Shared Vault" }}'. Tap the QR to enlarge it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        ResponseCodeFallbackCard(state, actions)

        Button(
            onClick = actions::onMultisigAdvanceToScanFinal,
            shape = CircleShape,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            Text(
                text = "Next: Scan Final Vault QR",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            )
        }

        if (state.hasLanCallback) {
            TextButton(
                onClick = actions::onMultisigRetryLanDelivery,
                enabled = !state.isSendingLan,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Icon(Icons.Outlined.Wifi, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.size(6.dp))
                Text(if (state.isSendingLan) "Retrying Wi-Fi Send…" else "Try Sending Over Wi-Fi Again")
            }
        }
    }
}

@Composable
private fun ResponseCodeFallbackCard(
    state: MultisigPairingUiState,
    actions: CoinsActions,
) {
    val semantic = MaterialTheme.scrupleColors
    var forceOfflineQr by remember(state.lanHandoffQr, state.responsePayload) { mutableStateOf(false) }
    val showFastWifiQr = !state.lanHandoffQr.isNullOrBlank() && !forceOfflineQr
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
    ) {
        if (showFastWifiQr) {
            QrCodeCard(
                content = state.lanHandoffQr!!,
                qrSize = 292.dp,
                caption = "Instant Wi-Fi QR · Hold up to your PC webcam — transfers all keys in <1 second with no firewall setup.",
                expandable = true,
            )
            if (state.responsePayload.isNotBlank()) {
                TextButton(onClick = { forceOfflineQr = true }) {
                    Text("Not on same Wi-Fi? Switch to offline QR")
                }
            }
        } else if (state.responsePayload.isNotBlank()) {
            val frames = state.responseQrFrames.ifEmpty { listOf(state.responsePayload) }
            var frameIdx by remember(frames) { mutableIntStateOf(0) }
            LaunchedEffect(frames) {
                if (frames.size > 1) {
                    while (true) {
                        delay(380L)
                        frameIdx = (frameIdx + 1) % frames.size
                    }
                }
            }
            val activeQr = frames[frameIdx.coerceIn(0, frames.lastIndex)]
            val caption = if (frames.size > 1) {
                "Animated QR · Frame ${frameIdx + 1} / ${frames.size} — Tap QR to enlarge full-screen for webcam, or Share/Copy below."
            } else {
                "Tip: Tap QR to enlarge full-screen. If your PC webcam struggles, dim your phone screen slightly."
            }
            QrCodeCard(
                content = activeQr,
                qrSize = 296.dp,
                caption = caption,
                expandable = true,
            )
            if (!state.lanHandoffQr.isNullOrBlank()) {
                TextButton(onClick = { forceOfflineQr = false }) {
                    Text("Use Instant Wi-Fi QR instead")
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
        ) {
            Button(
                onClick = actions::onMultisigShareResponseCode,
                shape = CircleShape,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.size(6.dp))
                Text("Share to PC")
            }
            OutlinedButton(
                onClick = actions::onMultisigCopyResponseCode,
                shape = CircleShape,
                border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.size(6.dp))
                Text("Copy Code")
            }
        }
    }
}

@Composable
private fun StepScanFinalVault(
    state: MultisigPairingUiState,
    actions: CoinsActions,
) {
    var showPasteBox by remember { mutableStateOf(false) }

    ScrupleCard(containerColor = MaterialTheme.colorScheme.surfaceVariant) {
        Column(verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm)) {
            Text(
                text = "Ready for the Final Vault QR",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = "Finish any remaining steps on your PC (such as writing down and testing your Paper Backup). When your PC displays the Final Vault QR and 8-digit Security Code, scan it here.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    Button(
        onClick = actions::onMultisigScanFinalVaultQr,
        enabled = !state.isBusy,
        shape = CircleShape,
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp),
    ) {
        Icon(Icons.Outlined.QrCodeScanner, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(modifier = Modifier.size(8.dp))
        Text(
            text = "Scan Final Vault QR",
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        )
    }

    PasteCodeExpander(
        expanded = showPasteBox,
        onToggle = { showPasteBox = !showPasteBox },
        label = "Paste Final Vault Code Instead",
        placeholder = "Paste xslms1:v:... code from your PC",
        value = state.manualCodeInput,
        onValueChange = actions::onMultisigManualCodeChanged,
        onSubmit = actions::onMultisigSubmitManualCode,
        submitLabel = "Verify Vault Code",
        isBusy = state.isBusy,
    )
}

@Composable
private fun StepVerifySecurityCode(
    state: MultisigPairingUiState,
    actions: CoinsActions,
) {
    val semantic = MaterialTheme.scrupleColors
    var techExpanded by remember { mutableStateOf(false) }

    // Hero 8-digit Security Code verification card
    ScrupleCard(
        containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
        borderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
        contentPadding = PaddingValues(ScrupleSpacing.lg),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
        ) {
            Text(
                text = "SECURITY CODE",
                style = ScrupleTextStyles.sectionEyebrow,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = state.securityCode.replace("-", " - "),
                style = MaterialTheme.typography.displaySmall.tabular().copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Do these 8 numbers match your PC screen?",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Matching these 8 numbers proves both devices created the exact same vault and nobody tampered with the QR codes.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }

    // Vault summary & cosigner list
    ScrupleCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = state.vaultName.ifBlank { "Shared Vault" },
                    style = MaterialTheme.typography.titleMedium,
                )
                StatusPill(
                    text = "${state.threshold} of ${state.cosigners.size} keys",
                    tone = StatusTone.INFO,
                    icon = Icons.Outlined.Shield,
                )
            }

            if (state.finalVaultAddress.isNotBlank()) {
                MonoAddressRow(
                    address = state.finalVaultAddress,
                    label = "VAULT ADDRESS",
                    truncateKeep = 12,
                )
            }

            HorizontalDivider(color = semantic.hairline)

            Text(
                text = "KEYS IN THIS VAULT",
                style = ScrupleTextStyles.sectionEyebrow,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            state.cosigners.forEach { cosigner ->
                CosignerBadgeRow(cosigner = cosigner)
            }
        }
    }

    // Collapsible Technical Details (hex pubkeys, xsl2: legacy hash)
    ScrupleCard(contentPadding = PaddingValues(0.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { techExpanded = !techExpanded }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Technical Details",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Icon(
                imageVector = if (techExpanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
        AnimatedVisibility(visible = techExpanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HorizontalDivider(color = semantic.hairline)
                if (state.finalVaultLegacyAddress.isNotBlank()) {
                    Text(
                        text = "Descriptor ID: ${truncateMiddle(state.finalVaultLegacyAddress, 14)}",
                        style = ScrupleTextStyles.monoData,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                state.cosigners.forEachIndexed { idx, c ->
                    Text(
                        text = "#${idx + 1} ${c.label}: ${truncateMiddle(c.pubkeyHex, 12)}",
                        style = ScrupleTextStyles.monoData,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    Button(
        onClick = actions::onMultisigConfirmSavePairedVault,
        enabled = !state.isBusy,
        shape = CircleShape,
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp),
    ) {
        Icon(Icons.Outlined.CheckCircle, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(modifier = Modifier.size(8.dp))
        Text(
            text = if (state.isBusy) "Saving Vault…" else "Yes, Codes Match — Save Vault",
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        )
    }

    OutlinedButton(
        onClick = actions::onMultisigCancelSecurityMismatch,
        enabled = !state.isBusy,
        shape = CircleShape,
        border = BorderStroke(ScrupleStroke.hairline, semantic.negative.copy(alpha = 0.4f)),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = semantic.negative),
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp),
    ) {
        Text("Codes Don't Match — Cancel")
    }
}

@Composable
private fun StepShareMyKey(
    state: MultisigPairingUiState,
    actions: CoinsActions,
) {
    val semantic = MaterialTheme.scrupleColors

    Text(
        text = "Share this phone's public key with a PC or family member setting up a 3-of-5 or custom Shared Vault.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    OutlinedTextField(
        value = state.phoneLabelInput,
        onValueChange = actions::onMultisigPhoneLabelChanged,
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Label for this phone") },
        placeholder = { Text("My Phone") },
        singleLine = true,
        trailingIcon = {
            TextButton(onClick = actions::onMultisigRefreshKeyShare) {
                Text("Update")
            }
        },
        shape = RoundedCornerShape(ScrupleRadius.md),
    )

    if (state.keySharePayload.isNotBlank()) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            QrCodeCard(
                content = state.keySharePayload,
                qrSize = 264.dp,
                caption = "Tip: If your PC webcam struggles to scan, dim your phone screen slightly. Tap QR to enlarge.",
                expandable = true,
            )
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
    ) {
        Button(
            onClick = actions::onMultisigShareKeyShare,
            enabled = state.keySharePayload.isNotBlank(),
            shape = CircleShape,
            modifier = Modifier
                .weight(1f)
                .height(48.dp),
        ) {
            Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.size(6.dp))
            Text("Share Key")
        }
        OutlinedButton(
            onClick = actions::onMultisigCopyKeyShare,
            enabled = state.keySharePayload.isNotBlank(),
            shape = CircleShape,
            border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
            modifier = Modifier
                .weight(1f)
                .height(48.dp),
        ) {
            Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.size(6.dp))
            Text("Copy Code")
        }
    }

    OutlinedButton(
        onClick = actions::onMultisigAdvanceToScanFinal,
        shape = CircleShape,
        border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp),
    ) {
        Icon(Icons.Outlined.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.size(8.dp))
        Text("Next: Scan Final Vault QR")
    }
}

@Composable
private fun PasteCodeExpander(
    expanded: Boolean,
    onToggle: () -> Unit,
    label: String,
    placeholder: String,
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    submitLabel: String,
    isBusy: Boolean,
) {
    val semantic = MaterialTheme.scrupleColors
    ScrupleCard(contentPadding = PaddingValues(0.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Icon(
                imageVector = if (expanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
            ) {
                HorizontalDivider(color = semantic.hairline)
                OutlinedTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = ScrupleTextStyles.monoData,
                    placeholder = { Text(placeholder) },
                    minLines = 2,
                    maxLines = 4,
                    shape = RoundedCornerShape(ScrupleRadius.md),
                )
                Button(
                    onClick = onSubmit,
                    enabled = value.isNotBlank() && !isBusy,
                    shape = CircleShape,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(submitLabel)
                }
            }
        }
    }
}

@Composable
fun CosignerBadgeRow(
    cosigner: PairingCosignerUi,
    modifier: Modifier = Modifier,
) {
    val semantic = MaterialTheme.scrupleColors
    val iconColor = when {
        cosigner.isThisPhone -> semantic.positive
        cosigner.role == CosignerRole.OFFLINE_BACKUP -> semantic.warning
        else -> MaterialTheme.colorScheme.primary
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(iconColor.copy(alpha = ScrupleColors.BadgeTintAlpha)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = cosignerRoleIcon(cosigner.role),
                contentDescription = null,
                tint = iconColor,
                modifier = Modifier.size(16.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            val primaryLabel = cosigner.label.ifBlank { cosigner.role.displayName }
            Text(
                text = primaryLabel,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!primaryLabel.equals(cosigner.role.displayName, ignoreCase = true)) {
                Text(
                    text = cosigner.role.displayName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (cosigner.isThisPhone) {
            StatusPill(text = "This Phone ✓", tone = StatusTone.POSITIVE)
        } else if (cosigner.role == CosignerRole.OFFLINE_BACKUP) {
            StatusPill(text = "Offline Backup", tone = StatusTone.WARNING)
        }
    }
}

fun cosignerRoleIcon(role: CosignerRole): ImageVector = when (role) {
    CosignerRole.DESKTOP -> Icons.Outlined.Computer
    CosignerRole.PHONE -> Icons.Outlined.Smartphone
    CosignerRole.OFFLINE_BACKUP -> Icons.Outlined.Description
    CosignerRole.OTHER -> Icons.Outlined.Devices
}

/**
 * Modal sheet showing a saved vault's standalone `xslms1:v:...` QR code and 8-digit Security Code
 * so the user can easily sync or back up the vault configuration to another device.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportVaultQrSheet(
    modal: ExportVaultQrUi,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onDismiss: () -> Unit,
) {
    val semantic = MaterialTheme.scrupleColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = ScrupleRadius.sheet, topEnd = ScrupleRadius.sheet),
        containerColor = semantic.surfaceElevated,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ScrupleSpacing.screenHorizontal)
                .padding(bottom = ScrupleSpacing.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(modal.vaultName, style = MaterialTheme.typography.headlineSmall)
                    Text(
                        text = "${modal.threshold} of ${modal.totalCosigners} Shared Vault · Security Code ${modal.securityCode}",
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Outlined.Close, contentDescription = "Close")
                }
            }

            val frames = modal.qrFrames.ifEmpty {
                if (modal.qrPayload.length <= com.scruple.wallet.core.crypto.MultisigPairingCodec.MAX_SINGLE_QR_CHARS) {
                    listOf(modal.qrPayload)
                } else {
                    emptyList()
                }
            }
            if (frames.isNotEmpty()) {
                var frameIdx by remember(frames) { mutableIntStateOf(0) }
                LaunchedEffect(frames) {
                    if (frames.size > 1) {
                        while (true) {
                            delay(380L)
                            frameIdx = (frameIdx + 1) % frames.size
                        }
                    }
                }
                val activeQr = frames[frameIdx.coerceIn(0, frames.lastIndex)]
                val caption = if (frames.size > 1) {
                    "Animated QR · Frame ${frameIdx + 1} / ${frames.size} — tap to enlarge, or use Share/Copy below (or Backup Config .json) for instant import."
                } else {
                    "Tip: If your PC webcam struggles to scan, dim your phone screen slightly. Tap QR to enlarge."
                }
                QrCodeCard(
                    content = activeQr,
                    qrSize = 264.dp,
                    caption = caption,
                    expandable = true,
                )
            } else {
                ScrupleCard(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentPadding = PaddingValues(ScrupleSpacing.md),
                ) {
                    Text(
                        text = "This rotating vault is too large for a single QR code. Use Share Code or Copy Code below (or Backup Config .json in Vault Details) to import on another device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
            ) {
                Button(
                    onClick = onShare,
                    shape = CircleShape,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Share Code")
                }
                OutlinedButton(
                    onClick = onCopy,
                    shape = CircleShape,
                    border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Copy Code")
                }
            }
        }
    }
}
