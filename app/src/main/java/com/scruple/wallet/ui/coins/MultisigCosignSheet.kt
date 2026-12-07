package com.scruple.wallet.ui.coins

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.scruple.wallet.core.model.CosignerRole
import com.scruple.wallet.ui.components.AmountText
import com.scruple.wallet.ui.components.MonoAddressRow
import com.scruple.wallet.ui.components.QrCodeCard
import com.scruple.wallet.ui.components.ScrupleCard
import com.scruple.wallet.ui.components.StatusPill
import com.scruple.wallet.ui.components.StatusTone
import com.scruple.wallet.ui.components.formatGrainsCount
import com.scruple.wallet.ui.components.formatGrainsToXsl
import com.scruple.wallet.ui.theme.ScrupleColors
import com.scruple.wallet.ui.theme.ScrupleRadius
import com.scruple.wallet.ui.theme.ScrupleSpacing
import com.scruple.wallet.ui.theme.ScrupleStroke
import com.scruple.wallet.ui.theme.ScrupleTextStyles
import com.scruple.wallet.ui.theme.scrupleColors

/**
 * Plain-English QR Cosign & Broadcast sheet for Shared Vault spends (`xslms1:p:`).
 *
 * Opened automatically whenever the user scans a Desktop cosign QR code (or proposes a spend on
 * phone), displaying exact recipient(s), vault change, network fee, per-cosigner approval status,
 * a 1-tap "Approve & Broadcast" button when this phone satisfies the threshold, and an updated
 * scannable QR code whenever another cosigner or desktop node needs to take over.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MultisigCosignSheet(
    state: CosignSpendSheetUi,
    walletOpen: Boolean,
    actions: CoinsActions,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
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
        MultisigCosignSheetContent(
            state = state,
            walletOpen = walletOpen,
            actions = actions,
            onDismiss = onDismiss,
        )
    }
}

@Composable
fun MultisigCosignSheetContent(
    state: CosignSpendSheetUi,
    walletOpen: Boolean,
    actions: CoinsActions,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = MaterialTheme.scrupleColors
    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(scrollState)
            .padding(horizontal = ScrupleSpacing.screenHorizontal)
            .navigationBarsPadding()
            .padding(bottom = ScrupleSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
    ) {
        // Header row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (state.broadcastTxid != null) "Vault Spend Sent" else "Approve Vault Spend",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = state.vaultName.ifBlank { "Shared Vault" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onDismiss) {
                Icon(Icons.Outlined.Close, contentDescription = "Close")
            }
        }

        // 1. Broadcast Success State
        if (!state.broadcastTxid.isNullOrBlank()) {
            ScrupleCard(
                containerColor = semantic.positive.copy(alpha = ScrupleColors.BadgeTintAlpha),
                borderColor = semantic.positive.copy(alpha = 0.35f),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(semantic.positive.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            tint = semantic.positive,
                            modifier = Modifier.size(30.dp),
                        )
                    }
                    Text(
                        text = "Signed & Broadcast!",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Your multisig vault transaction has been signed and broadcast to the Scruple network.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    MonoAddressRow(
                        address = state.broadcastTxid,
                        label = "TRANSACTION ID",
                        truncateKeep = 12,
                    )
                }
            }

            Button(
                onClick = onDismiss,
                shape = CircleShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
            ) {
                Text("Done")
            }
            return
        }

        // 2. Error Banner
        if (!state.errorMessage.isNullOrBlank()) {
            ScrupleCard(
                containerColor = semantic.negative.copy(alpha = ScrupleColors.BadgeTintAlpha),
                borderColor = semantic.negative.copy(alpha = 0.38f),
                contentPadding = PaddingValues(12.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WarningAmber,
                        contentDescription = null,
                        tint = semantic.negative,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = state.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.negative,
                    )
                }
            }
        }

        val summary = state.summary
        if (summary == null) {
            OutlinedButton(
                onClick = onDismiss,
                shape = CircleShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Text("Close")
            }
            return
        }

        // 3. Vault & Approval Status Pills
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val primaryProg = summary.progress.firstOrNull()
            if (primaryProg != null) {
                StatusPill(
                    text = "${primaryProg.validSignatures} / ${primaryProg.requiredSignatures} approvals",
                    tone = if (summary.readyToFinalize) StatusTone.POSITIVE else StatusTone.WARNING,
                    icon = Icons.Outlined.Shield,
                )
            }
            if (state.securityCode.isNotBlank()) {
                StatusPill(
                    text = "Code ${state.securityCode}",
                    tone = StatusTone.INFO,
                )
            }
        }

        // 4. Plain-English Spend Review Card
        val recipientOutputs = summary.outputs.filter { !it.isVaultChange }
        val changeOutputs = summary.outputs.filter { it.isVaultChange }
        ScrupleCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "SPEND DETAILS — REVIEW CAREFULLY",
                    style = ScrupleTextStyles.sectionEyebrow,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                val shownRecipients = recipientOutputs.ifEmpty { summary.outputs }
                shownRecipients.forEachIndexed { idx, out ->
                    if (idx > 0) HorizontalDivider(color = semantic.hairline)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = if (shownRecipients.size == 1) "SENDING" else "RECIPIENT #${idx + 1}",
                            style = ScrupleTextStyles.sectionEyebrow,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        AmountText(
                            grains = out.amountGrains,
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        MonoAddressRow(
                            address = out.address,
                            label = "TO ADDRESS",
                            truncateKeep = 12,
                        )
                    }
                }

                if (changeOutputs.isNotEmpty() && recipientOutputs.isNotEmpty()) {
                    HorizontalDivider(color = semantic.hairline)
                    val totalChange = changeOutputs.sumOf { it.amountGrains }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Change back to vault",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "℈${formatGrainsToXsl(totalChange)}",
                            style = ScrupleTextStyles.monoData,
                            color = semantic.info,
                        )
                    }
                }

                HorizontalDivider(color = semantic.hairline)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Network fee",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "℈${formatGrainsToXsl(summary.feeGrains)} (${formatGrainsCount(summary.feeGrains)} gr)",
                        style = ScrupleTextStyles.monoData,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }

        // 5. Per-Cosigner Approval Status
        if (state.cosignerStatuses.isNotEmpty()) {
            ScrupleCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "APPROVALS",
                        style = ScrupleTextStyles.sectionEyebrow,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    state.cosignerStatuses.forEach { signer ->
                        CosignSignerRow(signer = signer)
                    }
                }
            }
        }

        // 6. Wallet Unlocked Gate OR Primary Approve / Broadcast Buttons
        if (!walletOpen) {
            ScrupleCard(
                containerColor = semantic.warning.copy(alpha = ScrupleColors.BadgeTintAlpha),
                borderColor = semantic.warning.copy(alpha = 0.35f),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Unlock your phone wallet to sign this vault spend.",
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.warning,
                    )
                    Button(
                        onClick = actions::onMultisigUnlockExistingWallet,
                        shape = CircleShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        Icon(Icons.Outlined.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.size(6.dp))
                        Text("Unlock Wallet")
                    }
                }
            }
        } else {
            if (state.isBusy) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.size(10.dp))
                    Text(
                        text = state.busyLabel.ifBlank { "Signing with SQIsign…" },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (summary.readyToFinalize) {
                Button(
                    onClick = actions::onMultisigBroadcastReadyCosign,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(
                        text = "Broadcast Transaction",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            } else if (state.canSignWithThisPhone && state.willCompleteThreshold) {
                Button(
                    onClick = actions::onMultisigApproveAndBroadcastCosign,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(
                        text = "Approve & Broadcast",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
                OutlinedButton(
                    onClick = actions::onMultisigApproveOnlyCosign,
                    shape = CircleShape,
                    border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                ) {
                    Icon(Icons.Outlined.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Approve Only (Show QR for PC)")
                }
            } else if (state.canSignWithThisPhone) {
                Button(
                    onClick = actions::onMultisigApproveOnlyCosign,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    Icon(Icons.Outlined.Shield, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(
                        text = "Approve & Sign with This Phone",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }

        // 7. Updated Cosign QR Code (shown whenever more approvals are needed after this phone
        //    signed, or when threshold is met and broadcast failed / user wants PC to broadcast).
        val showQrCard = state.qrPayload.isNotBlank() && (
            (!state.canSignWithThisPhone && !summary.readyToFinalize) ||
                (summary.readyToFinalize)
            )
        if (showQrCard) {
            ScrupleCard {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = if (summary.readyToFinalize) {
                            "Signed Spend QR (Ready to Broadcast)"
                        } else {
                            "Scan with Next Cosigner or PC"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = if (summary.readyToFinalize) {
                            "All required approvals are collected. Tap Broadcast above, or scan this QR with your PC webcam to broadcast from Desktop."
                        } else {
                            "Show this QR code to the next cosigner device (or click 'Scan Cosign QR' on your Desktop PC)."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    if (state.qrFitsSingle) {
                        QrCodeCard(
                            content = state.qrPayload,
                            qrSize = 240.dp,
                            expandable = true,
                            caption = "Tap QR to expand full screen",
                        )
                    } else {
                        Text(
                            text = "This transaction is too large for a single QR code. Use Share or Copy below.",
                            style = MaterialTheme.typography.bodySmall,
                            color = semantic.warning,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
                    ) {
                        OutlinedButton(
                            onClick = actions::onMultisigCopyCosignQrCode,
                            shape = CircleShape,
                            border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp),
                        ) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text("Copy Code")
                        }
                        OutlinedButton(
                            onClick = actions::onMultisigShareCosignQrCode,
                            shape = CircleShape,
                            border = BorderStroke(ScrupleStroke.hairline, semantic.hairline),
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp),
                        ) {
                            Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text("Share")
                        }
                    }
                }
            }
        }

        // 8. Emergency Paper Backup volatile-RAM signing (when Desktop PC is lost)
        if (!summary.readyToFinalize && !state.matchedVaultId.isNullOrBlank()) {
            TextButton(
                onClick = actions::onMultisigToggleEmergencyPaperSign,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = if (state.showEmergencyPaperSign) {
                        "Hide Paper Backup Cosign"
                    } else {
                        "Lost PC? Sign with Paper Backup"
                    },
                    color = semantic.warning,
                )
            }
            if (state.showEmergencyPaperSign) {
                ScrupleCard {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "Enter your 24-word Paper Backup phrase to sign strictly in volatile RAM (never saved; erased immediately after signing).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = state.emergencyPaperPhrase,
                            onValueChange = actions::onMultisigEmergencyPaperPhraseChanged,
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("24-word Paper Backup phrase") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            shape = RoundedCornerShape(ScrupleRadius.md),
                        )
                        Button(
                            onClick = actions::onMultisigSignWithEmergencyPaper,
                            enabled = !state.isBusy && state.emergencyPaperPhrase.isNotBlank(),
                            shape = CircleShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp),
                        ) {
                            Text("Sign in RAM & Erase Phrase")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CosignSignerRow(
    signer: CosignSignerStatusUi,
) {
    val semantic = MaterialTheme.scrupleColors
    val badgeColor = when {
        signer.hasSigned -> semantic.positive
        signer.isThisPhone -> semantic.info
        signer.role == CosignerRole.OFFLINE_BACKUP -> semantic.warning
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(ScrupleRadius.md))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = cosignerRoleIcon(signer.role),
            contentDescription = null,
            tint = badgeColor,
            modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = signer.label.ifBlank { signer.role.displayName },
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (signer.isThisPhone) {
                Text(
                    text = "This Phone",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        StatusPill(
            text = if (signer.hasSigned) "Signed" else "Pending",
            tone = if (signer.hasSigned) StatusTone.POSITIVE else StatusTone.MUTED,
        )
    }
}
