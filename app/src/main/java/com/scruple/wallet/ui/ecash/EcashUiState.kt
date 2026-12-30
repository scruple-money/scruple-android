package com.scruple.wallet.ui.ecash

import com.scruple.wallet.ecash.EcashConstants
import com.scruple.wallet.ecash.EcashMeltSpeed
import com.scruple.wallet.ecash.EcashSendLockMode
import com.scruple.wallet.ecash.EcashTokenPreviewDto
import com.scruple.wallet.ui.coins.EcashActivityItemUi
import com.scruple.wallet.ui.components.StatusTone

enum class WalletLayerMode(val label: String) {
    ECASH("eCash"),
    ON_CHAIN("On-Chain"),
    VAULTS("Vaults"),
}

enum class EcashSheetMode {
    NONE,
    JOIN_FEDERATION,
    SEND,
    RECEIVE,
    MINT,
    MELT,
    FEDERATION_DETAIL,
    SENT_TOKEN_DETAIL,
    BACKUP_MNEMONIC,
}

data class EcashFederationItemUi(
    val federationId: String,
    val displayName: String,
    val network: String,
    val status: String,
    val isMigrating: Boolean,
    val custodyMode: String,
    val threshold: Int,
    val guardiansTotal: Int,
    val guardianUrls: List<String>,
    val guardianNames: List<String>,
    val activeTreeId: Int,
    val retiredTreeCount: Int,
    val earliestRetiredSunsetUnix: Long?,
    val retiredUnspentNoteCount: Int,
    val retiredUnspentGrains: Long,
    val swapFeeGrains: Long,
    val minMeltFeeReserveGrains: Long,
    val minMintGrains: Long,
    val maxMintGrains: Long,
    val minMeltGrains: Long,
    val maxMeltGrains: Long,
    val standardConfirmations: Long,
    val meltBatchIntervalSecs: Long,
    val epochId: Long,
    val unspentGrains: Long,
    val pendingSendGrains: Long = 0L,
    val pendingMeltGrains: Long,
    val pendingChangeGrains: Long = 0L,
    val pendingWithdrawalGrains: Long = 0L,
    val unclaimedSentGrains: Long = 0L,
    val unspentNoteCount: Int,
    val softBalanceCapGrains: Long,
    val isSelected: Boolean,
    val supportedLockTags: List<Int> = listOf(1, 2),
    val htlcPreimageDisclosure: Boolean = false,
) {
    val supportsHtlcSha256: Boolean get() = 3 in supportedLockTags
    val lockCapabilitiesSummary: String
        get() = buildList {
            if (1 in supportedLockTags) add("P2PK")
            if (2 in supportedLockTags) add("BLAKE3 HTLC")
            if (3 in supportedLockTags) add("SHA-256 HTLC")
        }.joinToString(" · ").ifEmpty { "Bearer only" }
    val quorumLabel: String
        get() = if (custodyMode.equals("single_node_dev", ignoreCase = true)) {
            "Test mint"
        } else {
            "$threshold of $guardiansTotal guardians"
        }

    val displayStatus: String
        get() = if (isMigrating) "Moving to new mint" else "Active"
}

data class EcashMintQuoteItemUi(
    val fedId: String,
    val fedDisplayName: String,
    val quoteId: String,
    val address: String,
    val amountGrains: Long,
    val creditedGrains: Long,
    val confirmations: Long,
    val requiredConfirmations: Long,
    val state: String,
    val l1Txid: String?,
) {
    val isPaid: Boolean get() = state.equals("PAID", ignoreCase = true)
    val isIssued: Boolean get() = state.equals("ISSUED", ignoreCase = true)
    val displayStatus: String
        get() = when (state.uppercase()) {
            "UNPAID" -> "Waiting for deposit"
            "SEEN_MEMPOOL" -> "Pending (mempool)"
            "PAID" -> "Ready to add"
            "ISSUED" -> "Confirmed"
            "EXPIRED" -> "Expired"
            else -> "Failed"
        }
    val tone: StatusTone
        get() = when (state.uppercase()) {
            "PAID", "ISSUED" -> StatusTone.POSITIVE
            "SEEN_MEMPOOL" -> StatusTone.INFO
            "UNPAID" -> StatusTone.WARNING
            "EXPIRED" -> StatusTone.MUTED
            else -> StatusTone.NEGATIVE
        }
}

data class EcashMeltItemUi(
    val fedId: String,
    val fedDisplayName: String,
    val quoteId: String,
    val requestId: String,
    val targetAddress: String,
    val amountGrains: Long,
    val feeReserveGrains: Long,
    val pendingChangeGrains: Long = 0L,
    val state: String,
    val l1Txid: String?,
) {
    val isTerminal: Boolean
        get() = state.equals("CONFIRMED", ignoreCase = true) ||
            state.equals("REFUNDED", ignoreCase = true) ||
            state.equals("EXPIRED", ignoreCase = true)

    val displayStatus: String
        get() = when (state.uppercase()) {
            "CONFIRMED" -> "Confirmed"
            "BROADCAST" -> "Pending (mempool)"
            "PENDING", "AWAITING_REFILL", "UNPAID" -> "Pending"
            "REFUNDED" -> "Returned"
            "EXPIRED" -> "Expired"
            else -> "Pending"
        }

    val tone: StatusTone
        get() = when (state.uppercase()) {
            "CONFIRMED" -> StatusTone.POSITIVE
            "BROADCAST" -> StatusTone.INFO
            "PENDING", "AWAITING_REFILL" -> StatusTone.WARNING
            "REFUNDED" -> StatusTone.PRIMARY
            else -> StatusTone.MUTED
        }
}

data class EcashNoteItemUi(
    val id: String,
    val fedId: String,
    val fedDisplayName: String,
    val treeId: Int,
    val leafIndex: Int,
    val amountGrains: Long,
    val state: String,
    val pendingMeltQuoteId: String?,
    val isRetiredTree: Boolean,
) {
    val displayStatus: String
        get() = when (state.uppercase()) {
            "UNSPENT" -> "Available"
            "PENDING_SEND", "PENDING_MELT" -> "Pending"
            else -> "Used"
        }

    val tone: StatusTone
        get() = when (state.uppercase()) {
            "UNSPENT" -> StatusTone.POSITIVE
            "PENDING_SEND", "PENDING_MELT" -> StatusTone.WARNING
            else -> StatusTone.MUTED
        }
}

data class EcashPendingSendItemUi(
    val requestId: String,
    val fedId: String,
    val fedDisplayName: String,
    val amountGrains: Long,
    val feeGrains: Long = 0L,
    val changeGrains: Long = 0L,
    val memo: String = "",
)

data class EcashSentTokenItemUi(
    val id: String,
    val fedId: String,
    val fedDisplayName: String,
    val treeId: Int,
    val leafIndex: Int,
    val amountGrains: Long,
    val feeGrains: Long = 0L,
    val memo: String = "",
    val token: String,
    val createdUnix: Long = 0L,
    val createdLabel: String = "Earlier",
    val state: String = "UNCLAIMED",
    val hasLockDescriptor: Boolean = false,
    val lockType: String? = null,
    val lockTag: Int? = null,
    val htlcDigestHex: String? = null,
    val locktime: Long? = null,
) {
    val isUnclaimed: Boolean get() = state.equals("UNCLAIMED", ignoreCase = true)
    val isClaimed: Boolean get() = state.equals("CLAIMED", ignoreCase = true)
    val isReclaimed: Boolean get() = state.equals("RECLAIMED", ignoreCase = true)
    val isTerminal: Boolean get() = isClaimed || isReclaimed
    val isHtlc: Boolean get() = lockType.equals("htlc", ignoreCase = true) || lockType.equals("htlc_sha256", ignoreCase = true)
    val isP2pk: Boolean get() = lockType.equals("p2pk", ignoreCase = true)
    val lockDisplayLabel: String?
        get() = when (lockType?.lowercase()) {
            "p2pk" -> "P2PK Lock (0x01)"
            "htlc" -> "BLAKE3 HTLC (0x02)"
            "htlc_sha256" -> "SHA-256 HTLC (0x03 · Lightning)"
            null -> if (hasLockDescriptor) "Locked token" else null
            else -> "Locked ($lockType)"
        }

    val displayStatus: String
        get() = when (state.uppercase()) {
            "UNCLAIMED" -> "Unclaimed"
            "CLAIMED" -> "Claimed"
            "RECLAIMED" -> "Reclaimed"
            else -> state
        }

    val tone: StatusTone
        get() = when (state.uppercase()) {
            "UNCLAIMED" -> StatusTone.WARNING
            "CLAIMED" -> StatusTone.POSITIVE
            "RECLAIMED" -> StatusTone.PRIMARY
            else -> StatusTone.MUTED
        }
}

data class EcashSentTokenDetailUiState(
    val sentId: String? = null,
    val isWorking: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val preimageStatus: String? = null,
    val disclosedPreimageHex: String? = null,
)

data class EcashBackupMnemonicUiState(
    val words: List<String> = emptyList(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
)

data class EcashJoinFormUiState(
    val urlsInput: String = "",
    val softCapXslInput: String = "100",
    val restoreFromSeed: Boolean = false,
    val gapLimitInput: String = EcashConstants.DEFAULT_RESTORE_GAP_LIMIT.toString(),
    val isWorking: Boolean = false,
    val errorMessage: String? = null,
)

data class EcashSendFormUiState(
    val selectedFedId: String? = null,
    val amountInput: String = "",
    val memoInput: String = "",
    val lockMode: EcashSendLockMode = EcashSendLockMode.BEARER,
    val receiverPkInput: String = "",
    val htlcDigestInput: String = "",
    val locktimeSecsInput: String = "3600",
    val generatedSentId: String? = null,
    val generatedToken: String? = null,
    val generatedAmountGrains: Long = 0L,
    val generatedFeeGrains: Long = 0L,
    val generatedChangeGrains: Long = 0L,
    val isProving: Boolean = false,
    val isReclaiming: Boolean = false,
    val errorMessage: String? = null,
)

data class EcashReceiveFormUiState(
    val tokenInput: String = "",
    val htlcPreimageInput: String = "",
    val preview: EcashTokenPreviewDto? = null,
    val previewError: String? = null,
    val isSwapping: Boolean = false,
    val errorMessage: String? = null,
)

data class EcashMintFormUiState(
    val selectedFedId: String? = null,
    val amountInput: String = "",
    val activeQuote: EcashMintQuoteItemUi? = null,
    val isWorking: Boolean = false,
    val errorMessage: String? = null,
)

data class EcashMeltFormUiState(
    val selectedFedId: String? = null,
    val addressInput: String = "",
    val amountInput: String = "",
    val speed: EcashMeltSpeed = EcashMeltSpeed.BATCHED,
    val useRefundNote: Boolean = false,
    val activeMelt: EcashMeltItemUi? = null,
    val isProving: Boolean = false,
    val errorMessage: String? = null,
)

data class EcashFedDetailUiState(
    val federationId: String? = null,
    val softCapXslInput: String = "",
    val gapLimitInput: String = EcashConstants.DEFAULT_RESTORE_GAP_LIMIT.toString(),
    val isWorking: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

data class EcashUiState(
    val isAvailable: Boolean = true,
    val isReady: Boolean = false,
    val isBusy: Boolean = false,
    val busyMessage: String? = null,
    val networkLabel: String = "MAINNET",
    val usesSharedWalletSeed: Boolean = true,
    val isSubSeed: Boolean = false,
    val subseedIndex: Int? = null,
    val sqisignPubkeyHex: String = "",
    val preparedAvailableCount: Int = 0,
    val preparedPendingReceiptCount: Int = 0,
    val preparedPendingWalCount: Int = 0,
    val preparedPendingTotalGrains: Long = 0L,
    val totalUnspentGrains: Long = 0L,
    val totalPendingSendGrains: Long = 0L,
    val totalPendingMeltGrains: Long = 0L,
    val totalPendingChangeGrains: Long = 0L,
    val totalPendingWithdrawalGrains: Long = 0L,
    val totalUnclaimedSentGrains: Long = 0L,
    val totalUnspentNoteCount: Int = 0,
    val federations: List<EcashFederationItemUi> = emptyList(),
    val selectedFederationId: String? = null,
    val mintQuotes: List<EcashMintQuoteItemUi> = emptyList(),
    val melts: List<EcashMeltItemUi> = emptyList(),
    val pendingSends: List<EcashPendingSendItemUi> = emptyList(),
    val sentTokens: List<EcashSentTokenItemUi> = emptyList(),
    val notes: List<EcashNoteItemUi> = emptyList(),
    val activity: List<EcashActivityItemUi> = emptyList(),
    val activeSheet: EcashSheetMode = EcashSheetMode.NONE,
    val joinForm: EcashJoinFormUiState = EcashJoinFormUiState(),
    val sendForm: EcashSendFormUiState = EcashSendFormUiState(),
    val receiveForm: EcashReceiveFormUiState = EcashReceiveFormUiState(),
    val mintForm: EcashMintFormUiState = EcashMintFormUiState(),
    val meltForm: EcashMeltFormUiState = EcashMeltFormUiState(),
    val fedDetail: EcashFedDetailUiState = EcashFedDetailUiState(),
    val sentTokenDetail: EcashSentTokenDetailUiState = EcashSentTokenDetailUiState(),
    val backupMnemonic: EcashBackupMnemonicUiState = EcashBackupMnemonicUiState(),
    val removeFederationTargetId: String? = null,
    val bannerMessage: String? = null,
    val bannerIsError: Boolean = false,
) {
    val activeFederation: EcashFederationItemUi?
        get() = federations.firstOrNull { it.federationId == selectedFederationId }
            ?: federations.firstOrNull()

    val removeFederationTarget: EcashFederationItemUi?
        get() = federations.firstOrNull { it.federationId == removeFederationTargetId }

    val selectedSentToken: EcashSentTokenItemUi?
        get() = sentTokens.firstOrNull { it.id == sentTokenDetail.sentId }
}

interface EcashActions {
    fun onOpenSheet(mode: EcashSheetMode) {}
    fun onDismissSheet() {}
    fun onSelectFederation(fedId: String) {}
    fun onOpenFederationDetail(fedId: String) {}
    fun onSyncAll() {}
    fun onSyncFederation(fedId: String) {}
    fun onConnectDefaultMint() {}

    // Join federation sheet
    fun onJoinUrlsChanged(value: String) {}
    fun onJoinSoftCapChanged(value: String) {}
    fun onJoinRestoreToggled(enabled: Boolean) {}
    fun onJoinGapLimitChanged(value: String) {}
    fun onJoinFederationSubmit() {}

    // Send eCash sheet
    fun onSendFedSelected(fedId: String) {}
    fun onSendAmountChanged(value: String) {}
    fun onSendMemoChanged(value: String) {}
    fun onSendLockModeChanged(mode: EcashSendLockMode) {}
    fun onSendReceiverPkChanged(value: String) {}
    fun onSendHtlcDigestChanged(value: String) {}
    fun onSendLocktimeSecsChanged(value: String) {}
    fun onSendSubmit() {}
    fun onSendCopyToken(token: String) {}
    fun onSendShareToken(token: String) {}
    fun onSendReset() {}

    // Receive eCash sheet
    fun onReceiveTokenChanged(value: String) {}
    fun onReceiveHtlcPreimageChanged(value: String) {}
    fun onReceiveScanQr() {}
    fun onReceiveClaimSubmit() {}
    fun onReceiveHtlcClaimSubmit() {}
    fun onReceiveHtlcRefundSubmit() {}
    fun onReceivePreparedWhileLockedSubmit(rawToken: String) {}

    // Mint (L1 -> eCash) sheet & list
    fun onMintFedSelected(fedId: String) {}
    fun onMintAmountChanged(value: String) {}
    fun onMintCreateQuote() {}
    fun onMintPollQuote(fedId: String, quoteId: String) {}
    fun onMintClaimQuote(fedId: String, quoteId: String) {}
    fun onMintPayFromOnChain(address: String, amountGrains: Long) {}
    fun onMintOpenQuote(quote: EcashMintQuoteItemUi) {}

    // Melt (eCash -> L1) sheet & list
    fun onMeltFedSelected(fedId: String) {}
    fun onMeltAddressChanged(value: String) {}
    fun onMeltUseOwnAddress() {}
    fun onMeltScanQr() {}
    fun onMeltAmountChanged(value: String) {}
    fun onMeltSpeedChanged(speed: EcashMeltSpeed) {}
    fun onMeltUseRefundNoteToggled(useRefundNote: Boolean) {}
    fun onMeltSubmit() {}
    fun onMeltPollStatus(fedId: String, quoteId: String) {}

    // Federation detail sheet
    fun onFedDetailSoftCapChanged(value: String) {}
    fun onFedDetailSaveSoftCap() {}
    fun onFedDetailGapLimitChanged(value: String) {}
    fun onFedDetailRestoreFromSeed() {}
    fun onFedDetailMigrateRetiredNotes() {}

    // Remove mint (unconditional, even with balance or pending transfers)
    fun onRequestRemoveFederation(fedId: String) {}
    fun onDismissRemoveFederation() {}
    fun onConfirmRemoveFederation() {}

    // Sent token outbox, pending recovery & separate eCash backup
    fun onOpenSentTokenDetail(sentId: String) {}
    fun onCheckSentTokenStatus(fedId: String) {}
    fun onCheckSentHtlcPreimage(sentId: String) {}
    fun onCopyDisclosedPreimage(preimageHex: String) {}
    fun onRefundSentLockedToken(token: String) {}
    fun onReclaimSentToken(sentId: String) {}
    fun onDismissSentTokenRecord(sentId: String) {}
    fun onRecoverPending() {}
    fun onOpenBackupMnemonic() {}
    fun onPrepareReceiveSecrets(fedId: String) {}
    fun onRecoverPreparedPending(fedId: String? = null) {}
    fun onAbsorbPreparedReceipts() {}
    fun onCopyOwnSqisignPubkey(pubkeyHex: String) {}

    object NoOp : EcashActions
}
