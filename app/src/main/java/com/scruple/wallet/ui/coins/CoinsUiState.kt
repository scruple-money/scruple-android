package com.scruple.wallet.ui.coins

import com.scruple.wallet.core.model.CosignerRole
import com.scruple.wallet.ui.components.StatusTone
import com.scruple.wallet.ui.ecash.EcashNoteItemUi
import com.scruple.wallet.ui.ecash.EcashSentTokenDetailUiState
import com.scruple.wallet.ui.ecash.EcashSentTokenItemUi
import com.scruple.wallet.ui.wallet.WalletActivityRowUi
import com.scruple.wallet.ui.wallet.WalletHistoryKind

enum class CoinsSegment(val label: String) {
    ACTIVITY("Activity"),
    UTXOS("Coins"),
    ADDRESSES("Addresses"),
    MULTISIG("Vaults");

    companion object {
        /** Visible segments on the Coins tab (Vaults live on the Wallet tab). */
        val visibleTabs: List<CoinsSegment> = listOf(ACTIVITY, UTXOS, ADDRESSES)
    }
}

enum class ActivityFilterUi(val label: String) {
    ALL("All"),
    ECASH("eCash"),
    RECEIVED("Received"),
    SENT("Sent"),
    MINED("Mined"),
    SELF("Self"),
}

enum class CoinsSourceFilterUi(val label: String) {
    ALL("All"),
    ON_CHAIN("On-Chain"),
    ECASH("eCash"),
}

data class EcashActivityItemUi(
    val id: String,
    val title: String,
    val subtitle: String,
    val netAmountGrains: Long,
    val statusLabel: String,
    val statusTone: StatusTone,
    val isPending: Boolean,
    val mintName: String,
    val sentTokenId: String? = null,
)

enum class AddressFilterUi(val label: String) {
    ALL("All"),
    RECEIVE("Receive"),
    CHANGE("Change"),
}

data class TxIoItemUi(
    val idLabel: String, // outpoint "h:t:o" or output "#0"
    val addressOrHash: String,
    val amountGrains: Long,
)

data class TxDetailUi(
    val txidHex: String,
    val wtxidHex: String = "",
    val kind: WalletHistoryKind,
    val amountGrains: Long,
    val netAmountGrains: Long,
    val feeGrains: Long,
    val bytes: Int = 0,
    val confirmed: Boolean,
    val blockHeight: Long? = null,
    val confirmations: Long = 0L,
    val timestampLabel: String,
    val isCoinbase: Boolean = false,
    val walletInputs: List<TxIoItemUi> = emptyList(),
    val walletOutputs: List<TxIoItemUi> = emptyList(),
    val externalOutputs: List<TxIoItemUi> = emptyList(),
    val rawHex: String = "",
    val canBumpFee: Boolean = false,
    val currentFeeRateGrPerByte: Long = 1L,
    val suggestedBumpFeeRateGrPerByte: Long = 2L,
)

data class UtxoItemUi(
    val outpointKey: String, // "height:tx_index:out_index"
    val height: Long,
    val address: String,
    val amountGrains: Long,
    val isCoinbase: Boolean = false,
    val isMature: Boolean = true,
    val confirmationsRemaining: Long = 0L,
    val isFrozen: Boolean = false,
    val isPendingSpent: Boolean = false,
    val isSelected: Boolean = false,
    val label: String? = null,
) {
    val isSelectable: Boolean get() = isMature && !isFrozen && !isPendingSpent
}

data class AddressItemUi(
    val hdIndex: Int?,
    val isChange: Boolean,
    val address: String,
    val pubkeyHex: String = "",
    val label: String? = null,
    val balanceGrains: Long = 0L,
    val utxoCount: Int = 0,
    val isUsed: Boolean = false,
)

data class SignatureProgressUi(
    val vaultAddress: String,
    val validSignatures: Int,
    val requiredSignatures: Int,
) {
    val isMet: Boolean get() = requiredSignatures > 0 && validSignatures >= requiredSignatures
}

data class PartialTxOutputUi(
    val index: Int,
    val address: String,
    val amountGrains: Long,
    val isVaultChange: Boolean = false,
)

data class CosignSignerStatusUi(
    val label: String,
    val role: CosignerRole,
    val isThisPhone: Boolean = false,
    val hasSigned: Boolean = false,
)

data class CosignSpendSheetUi(
    val visible: Boolean = false,
    val vaultName: String = "Shared Vault",
    val matchedVaultId: String? = null,
    val securityCode: String = "",
    val summary: PartialTxSummaryUi? = null,
    val cosignerStatuses: List<CosignSignerStatusUi> = emptyList(),
    val canSignWithThisPhone: Boolean = false,
    val willCompleteThreshold: Boolean = false,
    val qrPayload: String = "",
    val qrFitsSingle: Boolean = true,
    val broadcastTxid: String? = null,
    val showEmergencyPaperSign: Boolean = false,
    val emergencyPaperPhrase: String = "",
    val isBusy: Boolean = false,
    val busyLabel: String = "",
    val errorMessage: String? = null,
)

enum class VaultRecoveryMode(val label: String) {
    CONFIG_JSON("Vault Config File"),
    ALL_SEEDS("All Seed Phrases"),
}

data class VaultRecoverySheetUi(
    val visible: Boolean = false,
    val mode: VaultRecoveryMode = VaultRecoveryMode.CONFIG_JSON,
    val configJsonInput: String = "",
    val seedVaultName: String = "Recovered Vault",
    val seedThreshold: Int = 2,
    val seedTotal: Int = 3,
    val includeLocalPhoneSeed: Boolean = true,
    val seedPhrases: List<String> = listOf("", "", ""),
    val isBusy: Boolean = false,
    val busyLabel: String = "",
    val errorMessage: String? = null,
)

data class PartialTxSummaryUi(
    val txidHex: String,
    val sighashHex: String,
    val totalInGrains: Long,
    val totalOutGrains: Long,
    val feeGrains: Long,
    val outputs: List<PartialTxOutputUi> = emptyList(),
    val progress: List<SignatureProgressUi> = emptyList(),
    val readyToFinalize: Boolean = false,
)

enum class MultisigPairingStep {
    BACKUP_PHONE_SEED,
    SCAN_INVITE,
    REVIEW_INVITE,
    SEND_RESPONSE,
    SCAN_FINAL_VAULT,
    VERIFY_SECURITY_CODE,
    SHARE_MY_KEY,
}

data class PairingCosignerUi(
    val label: String,
    val role: CosignerRole,
    val pubkeyHex: String,
    val isThisPhone: Boolean = false,
)

data class ExportVaultQrUi(
    val vaultName: String,
    val threshold: Int,
    val totalCosigners: Int,
    val securityCode: String,
    val vaultAddress: String,
    val qrPayload: String,
    val qrFrames: List<String> = emptyList(),
)

data class MultisigPairingUiState(
    val visible: Boolean = false,
    val step: MultisigPairingStep = MultisigPairingStep.SCAN_INVITE,
    val networkLabel: String = "MAINNET",
    val walletReady: Boolean = true,
    val hasExistingWallets: Boolean = false,
    val createdPhoneWalletName: String = "",
    val createdPhoneMnemonicWords: List<String> = emptyList(),
    val postSeedBackupTargetStep: MultisigPairingStep = MultisigPairingStep.SCAN_INVITE,
    val vaultName: String = "",
    val threshold: Int = 2,
    val totalKeys: Int = 3,
    val presetSummary: String = "",
    val initiatorLabel: String = "Desktop PC",
    val initiatorRole: CosignerRole = CosignerRole.DESKTOP,
    val phoneLabelInput: String = "My Phone",
    val hasLanCallback: Boolean = false,
    val poolSize: Int = 1,
    val poolDeriveCompleted: Int = 0,
    val poolDeriveTotal: Int = 0,
    val responsePayload: String = "",
    val responseQrFrames: List<String> = emptyList(),
    val lanHandoffQr: String? = null,
    val lanDelivered: Boolean = false,
    val lanWaitingForFinalVault: Boolean = false,
    val lanStatusNote: String? = null,
    val isSendingLan: Boolean = false,
    val finalVaultAddress: String = "",
    val finalVaultLegacyAddress: String = "",
    val securityCode: String = "",
    val cosigners: List<PairingCosignerUi> = emptyList(),
    val isStandaloneImport: Boolean = false,
    val keySharePayload: String = "",
    val manualCodeInput: String = "",
    val isBusy: Boolean = false,
    val errorMessage: String? = null,
)

data class MultisigVaultUi(
    val id: String,
    val name: String,
    val threshold: Int,
    val totalCosigners: Int,
    val vaultAddress: String,
    val legacyAddress: String = "",
    val securityCode: String = "",
    val cosigners: List<PairingCosignerUi> = emptyList(),
    val matureBalanceGrains: Long = 0L,
    val immatureBalanceGrains: Long = 0L,
    val unconfirmedIncomingGrains: Long = 0L,
    val pendingOutgoingGrains: Long = 0L,
    val utxoCount: Int = 0,
    val isRotating: Boolean = false,
    val poolSize: Int = 1,
    val backupReserveSize: Int = 0,
    val activeReceiveIndex: Int = 0,
    val usedAddressCount: Int = 0,
    val recentActivity: List<WalletActivityRowUi> = emptyList(),
    val isPersisted: Boolean = true,
)

data class MultisigUiState(
    val networkLabel: String = "MAINNET",
    val nodeConnected: Boolean = false,
    val nodeHeight: Long = 0L,
    val nodeHeaderHeight: Long = 0L,
    val hasExistingWallets: Boolean = false,
    val localCosignerKeys: List<AddressItemUi> = emptyList(),
    val selectedLocalKeyIndex: Int = 0,
    val vaults: List<MultisigVaultUi> = emptyList(),
    val activeVault: MultisigVaultUi? = null,
    val threshold: Int = 2,
    val cosignerPubkeysInput: String = "",
    val vaultError: String? = null,
    val proposeRecipient: String = "",
    val proposeAmount: String = "",
    val proposeFeeRateGrPerByte: Long = 1L,
    val partialJsonInput: String = "",
    val mergeJsonInput: String = "",
    val partialSummary: PartialTxSummaryUi? = null,
    val partialError: String? = null,
    val showCreateVaultSheet: Boolean = false,
    val pairing: MultisigPairingUiState = MultisigPairingUiState(),
    val cosignSheet: CosignSpendSheetUi = CosignSpendSheetUi(),
    val recoverySheet: VaultRecoverySheetUi = VaultRecoverySheetUi(),
    val exportVaultQrModal: ExportVaultQrUi? = null,
    val deleteVaultTarget: MultisigVaultUi? = null,
    val isBusy: Boolean = false,
)

data class CoinsUiState(
    val walletOpen: Boolean = true,
    val activeSegment: CoinsSegment = CoinsSegment.ACTIVITY,
    // Activity (On-Chain + eCash)
    val activityQuery: String = "",
    val activityFilter: ActivityFilterUi = ActivityFilterUi.ALL,
    val activityRows: List<WalletActivityRowUi> = emptyList(),
    val ecashActivity: List<EcashActivityItemUi> = emptyList(),
    val selectedEcashSentToken: EcashSentTokenItemUi? = null,
    val ecashSentTokenDetail: EcashSentTokenDetailUiState = EcashSentTokenDetailUiState(),
    val ecashNetworkLabel: String = "MAINNET",
    val isHistoryScanning: Boolean = false,
    val selectedTxDetail: TxDetailUi? = null,
    val rbfFeeRateInput: String = "2",
    // Coins (On-Chain + eCash)
    val coinsSourceFilter: CoinsSourceFilterUi = CoinsSourceFilterUi.ALL,
    val utxos: List<UtxoItemUi> = emptyList(),
    val ecashCoins: List<EcashNoteItemUi> = emptyList(),
    // Addresses
    val addressQuery: String = "",
    val addressFilter: AddressFilterUi = AddressFilterUi.ALL,
    val addressUnusedOnly: Boolean = false,
    val addresses: List<AddressItemUi> = emptyList(),
    val qrAddressModal: String? = null,
    // Multisig
    val multisig: MultisigUiState = MultisigUiState(),
    // Inline label edit dialog
    val editingLabelTargetKey: String? = null,
    val editingLabelTitle: String = "",
    val editingLabelDraft: String = "",
    val statusBanner: String? = null,
    val statusIsError: Boolean = false,
) {
    val selectedUtxos: List<UtxoItemUi> get() = utxos.filter { it.isSelected && it.isSelectable }
    val selectedUtxoSumGrains: Long get() = selectedUtxos.sumOf { it.amountGrains }
    val frozenUtxoCount: Int get() = utxos.count { it.isFrozen }
    val frozenUtxoSumGrains: Long get() = utxos.filter { it.isFrozen && it.isMature && !it.isPendingSpent }.sumOf { it.amountGrains }
}

interface CoinsActions {
    fun onSelectSegment(segment: CoinsSegment) {}

    // Activity & TxDetail / FSS-RBF
    fun onActivityQueryChanged(query: String) {}
    fun onActivityFilterSelected(filter: ActivityFilterUi) {}
    fun onOpenTxDetail(txidHex: String) {}
    fun onDismissTxDetail() {}
    fun onOpenEcashSentToken(sentId: String) {}
    fun onDismissEcashSentToken() {}
    fun onCopyEcashSentToken(token: String) {}
    fun onShareEcashSentToken(token: String) {}
    fun onCheckEcashSentTokenStatus(fedId: String) {}
    fun onReclaimEcashSentToken(sentId: String) {}
    fun onDismissEcashSentTokenHistory(sentId: String) {}
    fun onRbfFeeRateChanged(value: String) {}
    fun onBumpFeeConfirm(txidHex: String, newFeeRateGrPerByte: Long) {}

    // Coins / Coin Control
    fun onCoinsSourceFilterSelected(filter: CoinsSourceFilterUi) {}
    fun onToggleUtxoSelection(outpointKey: String) {}
    fun onSelectAllSpendable() {}
    fun onClearUtxoSelection() {}
    fun onToggleFreezeUtxo(outpointKey: String) {}
    fun onSendSelectedUtxos() {}

    // Addresses
    fun onAddressQueryChanged(query: String) {}
    fun onAddressFilterSelected(filter: AddressFilterUi) {}
    fun onAddressUnusedOnlyToggled(unusedOnly: Boolean) {}
    fun onDeriveNextReceiveAddress() {}
    fun onOpenAddressQr(address: String) {}
    fun onDismissAddressQr() {}

    // Inline label editing (UTXOs & Addresses)
    fun onStartEditLabel(key: String, title: String, currentLabel: String) {}
    fun onLabelDraftChanged(value: String) {}
    fun onCommitLabelEdit() {}
    fun onDismissLabelEdit() {}

    // Multisig — Guided QR Pairing & Vault Management
    fun onOpenMultisigPairing() {}
    fun onOpenSharePhoneKey() {}
    fun onDismissMultisigPairing() {}
    fun onMultisigQuickCreatePhoneWallet() {}
    fun onMultisigPhoneSeedBackupConfirmed() {}
    fun onMultisigUnlockExistingWallet() {}
    fun onMultisigScanInviteQr() {}
    fun onMultisigScanFinalVaultQr() {}
    fun onMultisigManualCodeChanged(value: String) {}
    fun onMultisigSubmitManualCode() {}
    fun onMultisigPhoneLabelChanged(value: String) {}
    fun onMultisigApprovePairing() {}
    fun onMultisigRetryLanDelivery() {}
    fun onMultisigCopyResponseCode() {}
    fun onMultisigShareResponseCode() {}
    fun onMultisigAdvanceToScanFinal() {}
    fun onMultisigConfirmSavePairedVault() {}
    fun onMultisigCancelSecurityMismatch() {}
    fun onMultisigRefreshKeyShare() {}
    fun onMultisigCopyKeyShare() {}
    fun onMultisigShareKeyShare() {}
    fun onMultisigExportVaultQr(vault: MultisigVaultUi) {}
    fun onMultisigDismissExportVaultQr() {}
    fun onMultisigCopyExportVaultQr() {}
    fun onMultisigShareExportVaultQr() {}
    fun onMultisigRequestDeleteVault(vault: MultisigVaultUi) {}
    fun onMultisigConfirmDeleteVault() {}
    fun onMultisigDismissDeleteVault() {}
    fun onMultisigRotateReceiveAddress(vault: MultisigVaultUi) {}
    fun onMultisigShareVaultBackupJson(vault: MultisigVaultUi) {}
    fun onMultisigCopyVaultBackupJson(vault: MultisigVaultUi) {}
    fun onMultisigOpenVaultTxDetail(txidHex: String) {}
    fun onMultisigOpenRestoreSheet() {}
    fun onMultisigDismissRestoreSheet() {}
    fun onMultisigRestoreModeChanged(mode: VaultRecoveryMode) {}
    fun onMultisigRestoreConfigJsonChanged(value: String) {}
    fun onMultisigRestoreFromConfigJson() {}
    fun onMultisigRestoreSeedNameChanged(value: String) {}
    fun onMultisigRestoreSeedPolicyChanged(threshold: Int, total: Int) {}
    fun onMultisigRestoreIncludePhoneChanged(include: Boolean) {}
    fun onMultisigRestoreSeedPhraseChanged(index: Int, value: String) {}
    fun onMultisigRestoreFromAllSeeds() {}
    fun onMultisigToggleEmergencyPaperSign() {}
    fun onMultisigEmergencyPaperPhraseChanged(value: String) {}
    fun onMultisigSignWithEmergencyPaper() {}

    // Multisig — Advanced / Manual & PartialTx Cosigning
    fun onOpenCreateVaultSheet() {}
    fun onDismissCreateVaultSheet() {}
    fun onMultisigLocalKeySelected(index: Int) {}
    fun onMultisigAddLocalPubkey() {}
    fun onMultisigThresholdChanged(threshold: Int) {}
    fun onMultisigPubkeysInputChanged(value: String) {}
    fun onMultisigDeriveVault() {}
    fun onMultisigSelectVault(vault: MultisigVaultUi) {}
    fun onMultisigRefreshVaultUtxos() {}
    fun onMultisigFundVault(vaultAddress: String) {}
    fun onMultisigProposeRecipientChanged(value: String) {}
    fun onMultisigProposeAmountChanged(value: String) {}
    fun onMultisigProposeFeeRateChanged(rate: Long) {}
    fun onMultisigProposePartialTx() {}
    fun onMultisigPartialJsonChanged(value: String) {}
    fun onMultisigParsePartialJson() {}
    fun onMultisigSignPartialTx() {}
    fun onMultisigMergeJsonChanged(value: String) {}
    fun onMultisigMergeCosignerJson() {}
    fun onMultisigFinalizeAndBroadcast() {}

    // Multisig — QR Scan-to-Cosign & Broadcast Sheet
    fun onMultisigScanCosignQr() {}
    fun onMultisigOpenCosignSheet() {}
    fun onMultisigDismissCosignSheet() {}
    fun onMultisigApproveAndBroadcastCosign() {}
    fun onMultisigApproveOnlyCosign() {}
    fun onMultisigBroadcastReadyCosign() {}
    fun onMultisigCopyCosignQrCode() {}
    fun onMultisigShareCosignQrCode() {}

    object NoOp : CoinsActions
}
