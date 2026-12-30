package com.scruple.wallet.ecash

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

object EcashConstants {
    const val DUST_FLOOR_GRAINS: Long = 5_000L
    const val DEFAULT_SOFT_BALANCE_CAP_GRAINS: Long = 10_000_000_000L // 100 XSL
    const val DEFAULT_RESTORE_GAP_LIMIT: Int = 200
    const val TOKEN_PREFIX: String = "scashA"
    const val DEFAULT_MAINNET_MINT_HOST: String = "scruple.grownostr.org"
    const val DEFAULT_MAINNET_MINT_URL: String = "https://$DEFAULT_MAINNET_MINT_HOST"
}

@Serializable
data class EcashFederationDto(
    @SerialName("federation_id") val federationId: String,
    val network: String,
    val status: String = "ACTIVE",
    @SerialName("migration_target_fed_id") val migrationTargetFedId: String? = null,
    @SerialName("migration_deadline_unix") val migrationDeadlineUnix: Long? = null,
    @SerialName("custody_mode") val custodyMode: String = "federated_xsl2_tiered",
    val threshold: Int = 1,
    @SerialName("guardians_total") val guardiansTotal: Int = 1,
    @SerialName("guardian_urls") val guardianUrls: List<String> = emptyList(),
    @SerialName("guardian_names") val guardianNames: List<String> = emptyList(),
    @SerialName("active_tree_id") val activeTreeId: Int = 0,
    @SerialName("retired_tree_count") val retiredTreeCount: Int = 0,
    @SerialName("earliest_retired_sunset_unix") val earliestRetiredSunsetUnix: Long? = null,
    @SerialName("retired_unspent_note_count") val retiredUnspentNoteCount: Int = 0,
    @SerialName("retired_unspent_grains") val retiredUnspentGrains: Long = 0L,
    @SerialName("swap_fee_grains") val swapFeeGrains: Long = 1L,
    @SerialName("min_melt_fee_reserve_grains") val minMeltFeeReserveGrains: Long = 5_000L,
    @SerialName("min_mint_grains") val minMintGrains: Long = 5_000L,
    @SerialName("max_mint_grains") val maxMintGrains: Long = 100_000_000_000L,
    @SerialName("min_melt_grains") val minMeltGrains: Long = 5_000L,
    @SerialName("max_melt_grains") val maxMeltGrains: Long = 50_000_000_000L,
    @SerialName("standard_confirmations") val standardConfirmations: Long = 6L,
    @SerialName("melt_batch_interval_secs") val meltBatchIntervalSecs: Long = 120L,
    @SerialName("epoch_id") val epochId: Long = 0L,
    @SerialName("epoch_timestamp") val epochTimestamp: Long = 0L,
    @SerialName("unspent_grains") val unspentGrains: Long = 0L,
    @SerialName("pending_send_grains") val pendingSendGrains: Long = 0L,
    @SerialName("pending_melt_grains") val pendingMeltGrains: Long = 0L,
    @SerialName("pending_change_grains") val pendingChangeGrains: Long = 0L,
    @SerialName("pending_withdrawal_grains") val pendingWithdrawalGrains: Long = 0L,
    @SerialName("unclaimed_sent_grains") val unclaimedSentGrains: Long = 0L,
    @SerialName("unspent_note_count") val unspentNoteCount: Int = 0,
    @SerialName("soft_balance_cap_grains") val softBalanceCapGrains: Long = EcashConstants.DEFAULT_SOFT_BALANCE_CAP_GRAINS,
    @SerialName("supported_lock_tags") val supportedLockTags: List<Int> = listOf(1, 2),
    @SerialName("htlc_preimage_disclosure") val htlcPreimageDisclosure: Boolean = false,
) {
    val isMigrating: Boolean get() = status.equals("MIGRATING", ignoreCase = true)
    val isSingleNodeDev: Boolean get() = custodyMode.equals("single_node_dev", ignoreCase = true)
    val supportsHtlcSha256: Boolean get() = 3 in supportedLockTags
    fun supportsLockTag(tag: Int): Boolean = tag in supportedLockTags
    val displayName: String
        get() {
            val hosts = guardianUrls.mapNotNull { url ->
                url.trim()
                    .removePrefix("https://")
                    .removePrefix("http://")
                    .substringBefore('/')
                    .takeIf { it.isNotBlank() }
            }
            val preferred = hosts.firstOrNull {
                it.equals(EcashConstants.DEFAULT_MAINNET_MINT_HOST, ignoreCase = true)
            }
            return preferred ?: hosts.firstOrNull() ?: federationId.take(12)
        }
}

@Serializable
data class EcashNoteDto(
    val id: String,
    @SerialName("fed_id") val fedId: String,
    @SerialName("tree_id") val treeId: Int,
    @SerialName("leaf_index") val leafIndex: Int,
    val amount: Long,
    val state: String,
    @SerialName("pending_melt_quote_id") val pendingMeltQuoteId: String? = null,
    @SerialName("is_bearer") val isBearer: Boolean = true,
    @SerialName("is_retired_tree") val isRetiredTree: Boolean = false,
)

@Serializable
data class EcashMintQuoteDto(
    @SerialName("fed_id") val fedId: String,
    @SerialName("quote_id") val quoteId: String,
    val address: String,
    @SerialName("amount_grains") val amountGrains: Long,
    @SerialName("credited_grains") val creditedGrains: Long = 0L,
    val confirmations: Long = 0L,
    @SerialName("required_confirmations") val requiredConfirmations: Long = 6L,
    val state: String = "UNPAID",
    @SerialName("expiry_unix") val expiryUnix: Long = 0L,
    @SerialName("monitor_until_unix") val monitorUntilUnix: Long = 0L,
    @SerialName("l1_txid") val l1Txid: String? = null,
) {
    val isPaid: Boolean get() = state.equals("PAID", ignoreCase = true)
    val isIssued: Boolean get() = state.equals("ISSUED", ignoreCase = true)
    val isTerminal: Boolean get() = isIssued || state.equals("DOUBLE_SPEND_DETECTED", ignoreCase = true)
}

@Serializable
data class EcashPendingMeltDto(
    @SerialName("fed_id") val fedId: String,
    @SerialName("quote_id") val quoteId: String,
    @SerialName("request_id") val requestId: String,
    @SerialName("target_address") val targetAddress: String,
    @SerialName("amount_grains") val amountGrains: Long,
    @SerialName("fee_reserve_grains") val feeReserveGrains: Long = 0L,
    @SerialName("pending_change_grains") val pendingChangeGrains: Long = 0L,
    val state: String = "PENDING",
    @SerialName("l1_txid") val l1Txid: String? = null,
) {
    val isTerminal: Boolean
        get() = state.equals("CONFIRMED", ignoreCase = true) ||
            state.equals("REFUNDED", ignoreCase = true) ||
            state.equals("EXPIRED", ignoreCase = true)
}

@Serializable
data class EcashPendingSendDto(
    @SerialName("request_id") val requestId: String,
    @SerialName("fed_id") val fedId: String,
    @SerialName("amount_grains") val amountGrains: Long,
    @SerialName("fee_grains") val feeGrains: Long = 0L,
    @SerialName("change_grains") val changeGrains: Long = 0L,
    val memo: String = "",
)

@Serializable
data class EcashSentTokenDto(
    val id: String,
    @SerialName("fed_id") val fedId: String,
    @SerialName("tree_id") val treeId: Int,
    @SerialName("leaf_index") val leafIndex: Int,
    @SerialName("amount_grains") val amountGrains: Long,
    @SerialName("fee_grains") val feeGrains: Long = 0L,
    val memo: String = "",
    val token: String,
    @SerialName("created_unix") val createdUnix: Long = 0L,
    val state: String = "UNCLAIMED",
    @SerialName("has_lock_descriptor") val hasLockDescriptor: Boolean = false,
    @SerialName("lock_type") val lockType: String? = null,
    @SerialName("lock_tag") val lockTag: Int? = null,
    @SerialName("htlc_digest_hex") val htlcDigestHex: String? = null,
    val locktime: Long? = null,
) {
    val isUnclaimed: Boolean get() = state.equals("UNCLAIMED", ignoreCase = true)
    val isClaimed: Boolean get() = state.equals("CLAIMED", ignoreCase = true)
    val isReclaimed: Boolean get() = state.equals("RECLAIMED", ignoreCase = true)
    val isTerminal: Boolean get() = isClaimed || isReclaimed
    val isHtlc: Boolean get() = lockType.equals("htlc", ignoreCase = true) || lockType.equals("htlc_sha256", ignoreCase = true)
    val isP2pk: Boolean get() = lockType.equals("p2pk", ignoreCase = true)
}

@Serializable
data class EcashProvisionedSubSeedDto(
    @SerialName("subseed_index") val subseedIndex: Int,
    val label: String = "",
    @SerialName("created_unix") val createdUnix: Long = 0L,
    val status: String = "ACTIVE",
)

@Serializable
data class EcashSnapshotDto(
    val network: String = "mainnet",
    @SerialName("sqisign_pubkey_hex") val sqisignPubkeyHex: String = "",
    @SerialName("default_soft_balance_cap_grains") val defaultSoftBalanceCapGrains: Long = EcashConstants.DEFAULT_SOFT_BALANCE_CAP_GRAINS,
    @SerialName("total_unspent_grains") val totalUnspentGrains: Long = 0L,
    @SerialName("total_pending_send_grains") val totalPendingSendGrains: Long = 0L,
    @SerialName("total_pending_melt_grains") val totalPendingMeltGrains: Long = 0L,
    @SerialName("total_pending_change_grains") val totalPendingChangeGrains: Long = 0L,
    @SerialName("total_pending_withdrawal_grains") val totalPendingWithdrawalGrains: Long = 0L,
    @SerialName("total_unclaimed_sent_grains") val totalUnclaimedSentGrains: Long = 0L,
    @SerialName("pending_receive_count") val pendingReceiveCount: Int = 0,
    @SerialName("is_sub_seed") val isSubSeed: Boolean = false,
    @SerialName("subseed_index") val subseedIndex: Int? = null,
    @SerialName("subseed_allocation_confirmed") val subseedAllocationConfirmed: Boolean = true,
    @SerialName("next_subseed_index") val nextSubseedIndex: Int = 1,
    @SerialName("provisioned_subseeds") val provisionedSubseeds: List<EcashProvisionedSubSeedDto> = emptyList(),
    val federations: List<EcashFederationDto> = emptyList(),
    val notes: List<EcashNoteDto> = emptyList(),
    @SerialName("pending_mint_quotes") val pendingMintQuotes: List<EcashMintQuoteDto> = emptyList(),
    @SerialName("pending_melts") val pendingMelts: List<EcashPendingMeltDto> = emptyList(),
    @SerialName("pending_sends") val pendingSends: List<EcashPendingSendDto> = emptyList(),
    @SerialName("sent_tokens") val sentTokens: List<EcashSentTokenDto> = emptyList(),
)

@Serializable
data class EcashJoinResultDto(
    @SerialName("federation_id") val federationId: String,
    val snapshot: EcashSnapshotDto,
)

@Serializable
data class EcashSyncFederationResultDto(
    @SerialName("federation_id") val federationId: String,
    @SerialName("updated_notes") val updatedNotes: Int = 0,
    @SerialName("updated_sent_tokens") val updatedSentTokens: Int = 0,
    @SerialName("polled_mint_quotes") val polledMintQuotes: Int = 0,
    @SerialName("polled_melts") val polledMelts: Int = 0,
    @SerialName("recovered_pending_count") val recoveredPendingCount: Int = 0,
    val snapshot: EcashSnapshotDto,
)

@Serializable
data class EcashMintQuoteResultDto(
    val quote: EcashMintQuoteDto,
    val snapshot: EcashSnapshotDto,
)

@Serializable
data class EcashMintClaimResultDto(
    @SerialName("fed_id") val fedId: String,
    @SerialName("quote_id") val quoteId: String,
    @SerialName("amount_grains") val amountGrains: Long,
    @SerialName("tree_id") val treeId: Int,
    @SerialName("leaf_index") val leafIndex: Int,
    val snapshot: EcashSnapshotDto,
)

@Serializable
data class EcashSendResultDto(
    @SerialName("sent_id") val sentId: String = "",
    val token: String,
    @SerialName("amount_grains") val amountGrains: Long,
    @SerialName("fee_grains") val feeGrains: Long,
    @SerialName("change_grains") val changeGrains: Long,
    val snapshot: EcashSnapshotDto,
)

@Serializable
data class EcashReceiveResultDto(
    @SerialName("fed_id") val fedId: String,
    @SerialName("amount_grains") val amountGrains: Long,
    @SerialName("tree_id") val treeId: Int,
    @SerialName("leaf_index") val leafIndex: Int,
    val snapshot: EcashSnapshotDto,
)

@Serializable
data class EcashReclaimResultDto(
    @SerialName("fed_id") val fedId: String,
    @SerialName("sent_id") val sentId: String,
    @SerialName("amount_grains") val amountGrains: Long,
    @SerialName("tree_id") val treeId: Int,
    @SerialName("leaf_index") val leafIndex: Int,
    val snapshot: EcashSnapshotDto,
)

@Serializable
data class EcashRecoveredSendDto(
    @SerialName("sent_id") val sentId: String = "",
    val token: String = "",
    @SerialName("amount_grains") val amountGrains: Long = 0L,
    @SerialName("fee_grains") val feeGrains: Long = 0L,
    @SerialName("change_grains") val changeGrains: Long = 0L,
)

@Serializable
data class EcashRecoverPendingResultDto(
    @SerialName("recovered_sends") val recoveredSends: List<EcashRecoveredSendDto> = emptyList(),
    @SerialName("recovered_mints") val recoveredMints: List<String> = emptyList(),
    @SerialName("recovered_receives") val recoveredReceives: List<String> = emptyList(),
    @SerialName("recovered_melts") val recoveredMelts: List<String> = emptyList(),
    val errors: List<String> = emptyList(),
    val snapshot: EcashSnapshotDto,
) {
    val totalRecoveredCount: Int
        get() = recoveredSends.size + recoveredMints.size + recoveredReceives.size + recoveredMelts.size
}

@Serializable
data class EcashMeltSubmitResultDto(
    @SerialName("quote_id") val quoteId: String,
    @SerialName("request_id") val requestId: String,
    val address: String,
    @SerialName("amount_grains") val amountGrains: Long,
    @SerialName("fee_reserve_grains") val feeReserveGrains: Long,
    @SerialName("change_grains") val changeGrains: Long,
    val state: String,
    @SerialName("l1_txid") val l1Txid: String? = null,
    val confirmations: Long = 0L,
    @SerialName("required_confirmations") val requiredConfirmations: Long = 6L,
    val snapshot: EcashSnapshotDto,
)

@Serializable
data class EcashMeltPollResultDto(
    @SerialName("quote_id") val quoteId: String,
    val address: String,
    @SerialName("amount_grains") val amountGrains: Long,
    @SerialName("fee_reserve_grains") val feeReserveGrains: Long,
    val state: String,
    @SerialName("l1_txid") val l1Txid: String? = null,
    val confirmations: Long = 0L,
    @SerialName("required_confirmations") val requiredConfirmations: Long = 6L,
    val snapshot: EcashSnapshotDto,
)

@Serializable
data class EcashRestoreResultDto(
    @SerialName("federation_id") val federationId: String,
    @SerialName("trees_scanned") val treesScanned: List<Int> = emptyList(),
    @SerialName("total_hints_found") val totalHintsFound: Int = 0,
    @SerialName("unspent_notes_restored") val unspentNotesRestored: Int = 0,
    @SerialName("restored_balance_grains") val restoredBalanceGrains: Long = 0L,
    @SerialName("unclaimed_sent_tokens_restored") val unclaimedSentTokensRestored: Int = 0,
    @SerialName("unclaimed_sent_grains") val unclaimedSentGrains: Long = 0L,
    val snapshot: EcashSnapshotDto,
)

@Serializable
data class EcashMigrateResultDto(
    @SerialName("federation_id") val federationId: String,
    @SerialName("migrated_count") val migratedCount: Int = 0,
    val snapshot: EcashSnapshotDto,
)

@Serializable
data class EcashTokenPreviewDto(
    val version: Int = 1,
    @SerialName("suite_id") val suiteId: Int = 1,
    @SerialName("fed_id") val fedId: String,
    @SerialName("gateway_url") val gatewayUrl: String = "",
    val memo: String = "",
    @SerialName("note_count") val noteCount: Int = 1,
    @SerialName("total_amount_grains") val totalAmountGrains: Long = 0L,
    @SerialName("has_lock_descriptor") val hasLockDescriptor: Boolean = false,
    @SerialName("lock_type") val lockType: String? = null,
    @SerialName("lock_tag") val lockTag: Int? = null,
    @SerialName("htlc_digest_hex") val htlcDigestHex: String? = null,
    @SerialName("receiver_pk_hex") val receiverPkHex: String? = null,
    @SerialName("refund_pk_hex") val refundPkHex: String? = null,
    val locktime: Long? = null,
) {
    val isHtlc: Boolean get() = lockType.equals("htlc", ignoreCase = true) || lockType.equals("htlc_sha256", ignoreCase = true)
    val isHtlcSha256: Boolean get() = lockType.equals("htlc_sha256", ignoreCase = true)
    val isP2pk: Boolean get() = lockType.equals("p2pk", ignoreCase = true)
}

@Serializable
data class EcashProvisionSubSeedResultDto(
    @SerialName("subseed_index") val subseedIndex: Int,
    val token: String,
    val snapshot: EcashSnapshotDto,
)

@Serializable
data class EcashHtlcPreimageStatusDto(
    val status: String,
    @SerialName("preimage_hex") val preimageHex: String? = null,
) {
    val isClaimed: Boolean get() = status.equals("CLAIMED", ignoreCase = true) && !preimageHex.isNullOrBlank()
}

@Serializable
data class EcashPreparedReceiveStatusDto(
    val network: String = "mainnet",
    @SerialName("available_secret_count") val availableSecretCount: Int = 0,
    @SerialName("pending_receipt_count") val pendingReceiptCount: Int = 0,
    @SerialName("pending_wal_count") val pendingWalCount: Int = 0,
    @SerialName("pending_receipts_total_grains") val pendingReceiptsTotalGrains: Long = 0L,
)

@Serializable
data class EcashPreparedReceiveResultDto(
    @SerialName("receipt_id") val receiptId: String,
    @SerialName("fed_id") val fedId: String,
    @SerialName("amount_grains") val amountGrains: Long,
    @SerialName("tree_id") val treeId: Int,
    @SerialName("leaf_index") val leafIndex: Int,
    @SerialName("remaining_available_count") val remainingAvailableCount: Int = 0,
    @SerialName("pending_receipt_count") val pendingReceiptCount: Int = 0,
)

@Serializable
data class EcashImportedPreparedReceiptDto(
    @SerialName("receipt_id") val receiptId: String,
    @SerialName("fed_id") val fedId: String,
    @SerialName("amount_grains") val amountGrains: Long,
)

@Serializable
data class EcashAbsorbPreparedResultDto(
    @SerialName("imported_count") val importedCount: Int = 0,
    @SerialName("total_imported_grains") val totalImportedGrains: Long = 0L,
    @SerialName("acknowledged_count") val acknowledgedCount: Int = 0,
    @SerialName("imported_receipts") val importedReceipts: List<EcashImportedPreparedReceiptDto> = emptyList(),
    val snapshot: EcashSnapshotDto,
)

enum class EcashHtlcHashAlg(val wireValue: String, val label: String) {
    SHA256("sha256", "SHA-256 (Lightning 0x03)"),
    BLAKE3("blake3", "BLAKE3 (Scruple 0x02)"),
}

enum class EcashSendLockMode(val label: String) {
    BEARER("Bearer"),
    P2PK("P2PK Lock"),
    HTLC_SHA256("HTLC SHA-256"),
    HTLC_BLAKE3("HTLC BLAKE3"),
}

enum class EcashMeltSpeed(val wireValue: String, val label: String) {
    BATCHED("batched", "Batched"),
    IMMEDIATE("immediate", "Immediate"),
}

/**
 * Metadata-only local activity record persisted in `activity.json` alongside `wallet.json`
 * (contains zero secrets or bearer tokens) so eCash sends and receives appear in Activity.
 */
@Serializable
data class EcashActivityRecord(
    val id: String,
    val kind: String, // "SENT" or "RECEIVED"
    @SerialName("fed_id") val fedId: String,
    @SerialName("amount_grains") val amountGrains: Long,
    @SerialName("fee_grains") val feeGrains: Long = 0L,
    val memo: String = "",
    @SerialName("timestamp_ms") val timestampEpochMs: Long = 0L,
    val backfilled: Boolean = false,
    @SerialName("sent_id") val sentId: String? = null,
)

