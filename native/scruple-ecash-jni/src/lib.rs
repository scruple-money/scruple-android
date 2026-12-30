use std::panic;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, OnceLock};

use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_TRUE};
use jni::JNIEnv;
use serde::Serialize;

use scruple_cash_core::{
    decode_sub_seed_token, CustodyMode, FederationStatus, Hash32, LockDescriptor, MeltQuote,
    MeltSpeed, MeltState, MintQuote, MintQuoteState, Network, P2pkLock, SubSeedV1, TokenV1,
    BEARER_LOCK_HASH, LOCK_TAG_HTLC, LOCK_TAG_HTLC_SHA256, LOCK_TAG_P2PK, PK_LEN,
};
use scruple_cash_wallet::{
    FederationBalance, HtlcPreimageStatus, MeltSubmission, PreparedReceiveStore,
    ProvisionedSubSeedRecord, RecoverySummary, RestoreSummary, SendResult, SentTokenState,
    SubSeedSlotStatus, UnlockRequiredReason, Wallet, WalletError, WalletNoteState, WalletStore,
    MAX_PREPARED_RECEIVE_SECRETS,
};

fn format_wallet_error(err: &WalletError) -> String {
    match err {
        WalletError::Api {
            status: 401,
            code: 1007,
            ..
        } => "Deposit claim authorization failed (HTTP 401, code 1007): missing or invalid claim signature, or this deposit belongs to a different wallet or recovery phrase.".to_string(),
        WalletError::InvalidResponse(msg) if msg.contains("has no bound claim_pubkey") => {
            "This pending deposit was created before the mint security upgrade and cannot be claimed automatically. Contact the mint operator for recovery.".to_string()
        }
        WalletError::InvalidArgument(msg)
            if msg.contains("does not own the SQIsign claim_pubkey") =>
        {
            "This wallet's recovery phrase does not own this deposit quote, so it cannot be claimed here.".to_string()
        }
        WalletError::UnlockRequired { reason, detail } => match reason {
            UnlockRequiredReason::LockedToken => format!(
                "UNLOCK_REQUIRED:LOCKED_TOKEN: Unlock your wallet to claim a P2PK or HTLC locked payment ({detail})."
            ),
            UnlockRequiredReason::TreeRotated => format!(
                "UNLOCK_REQUIRED:TREE_ROTATED: The mint rotated its note tree; unlock your wallet to refresh prepared receive secrets ({detail})."
            ),
            UnlockRequiredReason::PoolExhausted => format!(
                "UNLOCK_REQUIRED:POOL_EXHAUSTED: No prepared receive secrets remain for this mint; unlock your wallet to claim and replenish ({detail})."
            ),
        },
        _ => err.to_string(),
    }
}

struct ActiveEcashSession {
    wallet_dir: PathBuf,
    network: Network,
    wallet: Wallet,
}

static ACTIVE_ECASH: Mutex<Option<ActiveEcashSession>> = Mutex::new(None);
static TOKIO_RT: OnceLock<tokio::runtime::Runtime> = OnceLock::new();

fn runtime() -> Result<&'static tokio::runtime::Runtime, String> {
    if let Some(rt) = TOKIO_RT.get() {
        return Ok(rt);
    }
    let built = tokio::runtime::Builder::new_multi_thread()
        .enable_all()
        .thread_name("scruple-ecash-rt")
        .build()
        .map_err(|e| format!("failed to create Tokio runtime: {e}"))?;
    let _ = TOKIO_RT.set(built);
    TOKIO_RT
        .get()
        .ok_or_else(|| "failed to initialize Tokio runtime".to_string())
}

fn parse_network(raw: &str) -> Result<Network, String> {
    match raw.trim().to_ascii_lowercase().as_str() {
        "mainnet" | "main" => Ok(Network::Mainnet),
        "testnet" | "test" => Ok(Network::Testnet),
        "devnet" | "dev" => Ok(Network::Devnet),
        other => Err(format!(
            "unsupported network '{other}' (expected mainnet, testnet, or devnet)"
        )),
    }
}

fn parse_hash32(hex_str: &str) -> Result<Hash32, String> {
    let trimmed = hex_str.trim();
    let bytes = hex::decode(trimmed).map_err(|e| format!("invalid hex '{trimmed}': {e}"))?;
    bytes
        .try_into()
        .map_err(|_| format!("expected 32-byte (64-hex) value, got '{}'", trimmed))
}

fn parse_pk83(hex_str: &str) -> Result<[u8; PK_LEN], String> {
    let trimmed = hex_str.trim();
    let bytes = hex::decode(trimmed).map_err(|e| format!("invalid SQIsign pubkey hex: {e}"))?;
    bytes.try_into().map_err(|_| {
        format!(
            "expected {PK_LEN}-byte ({} hex char) SQIsign public key",
            PK_LEN * 2
        )
    })
}

fn subseed_status_str(status: SubSeedSlotStatus) -> &'static str {
    match status {
        SubSeedSlotStatus::Active => "ACTIVE",
        SubSeedSlotStatus::Retired => "RETIRED",
        SubSeedSlotStatus::Compromised => "COMPROMISED",
    }
}

fn parse_subseed_status(raw: &str) -> Result<SubSeedSlotStatus, String> {
    match raw.trim().to_ascii_uppercase().as_str() {
        "ACTIVE" => Ok(SubSeedSlotStatus::Active),
        "RETIRED" => Ok(SubSeedSlotStatus::Retired),
        "COMPROMISED" => Ok(SubSeedSlotStatus::Compromised),
        other => Err(format!(
            "unsupported sub-seed status '{other}' (expected ACTIVE, RETIRED, or COMPROMISED)"
        )),
    }
}

struct DecodedLockMeta {
    lock_type: Option<String>,
    lock_tag: Option<u8>,
    htlc_digest_hex: Option<String>,
    receiver_pk_hex: Option<String>,
    refund_pk_hex: Option<String>,
    locktime: Option<u64>,
}

fn extract_lock_meta(lock_bytes: Option<&[u8]>) -> DecodedLockMeta {
    let Some(bytes) = lock_bytes else {
        return DecodedLockMeta {
            lock_type: None,
            lock_tag: None,
            htlc_digest_hex: None,
            receiver_pk_hex: None,
            refund_pk_hex: None,
            locktime: None,
        };
    };
    match LockDescriptor::from_bytes(bytes) {
        Ok(LockDescriptor::P2pk(p)) => DecodedLockMeta {
            lock_type: Some("p2pk".to_string()),
            lock_tag: Some(LOCK_TAG_P2PK),
            htlc_digest_hex: None,
            receiver_pk_hex: Some(hex::encode(p.receiver_pk)),
            refund_pk_hex: Some(hex::encode(p.refund_pk)),
            locktime: Some(p.locktime),
        },
        Ok(LockDescriptor::Htlc(h)) => DecodedLockMeta {
            lock_type: Some("htlc".to_string()),
            lock_tag: Some(LOCK_TAG_HTLC),
            htlc_digest_hex: Some(hex::encode(h.htlc_digest)),
            receiver_pk_hex: Some(hex::encode(h.receiver_pk)),
            refund_pk_hex: Some(hex::encode(h.refund_pk)),
            locktime: Some(h.locktime),
        },
        Ok(LockDescriptor::HtlcSha256(h)) => DecodedLockMeta {
            lock_type: Some("htlc_sha256".to_string()),
            lock_tag: Some(LOCK_TAG_HTLC_SHA256),
            htlc_digest_hex: Some(hex::encode(h.htlc_digest)),
            receiver_pk_hex: Some(hex::encode(h.receiver_pk)),
            refund_pk_hex: Some(hex::encode(h.refund_pk)),
            locktime: Some(h.locktime),
        },
        Err(_) => DecodedLockMeta {
            lock_type: Some("unknown".to_string()),
            lock_tag: bytes.first().copied(),
            htlc_digest_hex: None,
            receiver_pk_hex: None,
            refund_pk_hex: None,
            locktime: None,
        },
    }
}

fn extract_token_lock_meta(token_str: &str) -> DecodedLockMeta {
    let Ok(parsed) = TokenV1::decode_string(token_str.trim()) else {
        return extract_lock_meta(None);
    };
    let lock_bytes = parsed
        .notes
        .iter()
        .find_map(|n| n.lock_desc.as_deref());
    extract_lock_meta(lock_bytes)
}

fn custody_mode_str(mode: CustodyMode) -> &'static str {
    match mode {
        CustodyMode::FederatedXsl2Tiered => "federated_xsl2_tiered",
        CustodyMode::SingleNodeDev => "single_node_dev",
    }
}

fn fed_status_str(status: FederationStatus) -> &'static str {
    match status {
        FederationStatus::Active => "ACTIVE",
        FederationStatus::Migrating => "MIGRATING",
    }
}

fn mint_quote_state_str(state: MintQuoteState) -> &'static str {
    match state {
        MintQuoteState::Unpaid => "UNPAID",
        MintQuoteState::SeenMempool => "SEEN_MEMPOOL",
        MintQuoteState::Paid => "PAID",
        MintQuoteState::Issued => "ISSUED",
        MintQuoteState::Expired => "EXPIRED",
        MintQuoteState::DoubleSpendDetected => "DOUBLE_SPEND_DETECTED",
    }
}

fn melt_state_str(state: MeltState) -> &'static str {
    match state {
        MeltState::Unpaid => "UNPAID",
        MeltState::Pending => "PENDING",
        MeltState::AwaitingRefill => "AWAITING_REFILL",
        MeltState::Broadcast => "BROADCAST",
        MeltState::Confirmed => "CONFIRMED",
        MeltState::Refunded => "REFUNDED",
        MeltState::Expired => "EXPIRED",
    }
}

fn parse_melt_speed(raw: &str) -> Result<MeltSpeed, String> {
    match raw.trim().to_ascii_lowercase().as_str() {
        "batched" => Ok(MeltSpeed::Batched),
        "immediate" => Ok(MeltSpeed::Immediate),
        other => Err(format!("unsupported melt speed '{other}' (expected batched or immediate)")),
    }
}

fn sent_token_state_str(state: SentTokenState) -> &'static str {
    match state {
        SentTokenState::Unclaimed => "UNCLAIMED",
        SentTokenState::ClaimedByRecipient => "CLAIMED",
        SentTokenState::ReclaimedBySelf => "RECLAIMED",
    }
}

#[derive(Serialize)]
struct FederationSnapshotDto {
    federation_id: String,
    network: String,
    status: String,
    migration_target_fed_id: Option<String>,
    migration_deadline_unix: Option<u64>,
    custody_mode: String,
    threshold: u8,
    guardians_total: u8,
    guardian_urls: Vec<String>,
    guardian_names: Vec<String>,
    active_tree_id: u32,
    retired_tree_count: usize,
    earliest_retired_sunset_unix: Option<u64>,
    retired_unspent_note_count: usize,
    retired_unspent_grains: u64,
    swap_fee_grains: u64,
    min_melt_fee_reserve_grains: u64,
    min_mint_grains: u64,
    max_mint_grains: u64,
    min_melt_grains: u64,
    max_melt_grains: u64,
    standard_confirmations: u64,
    melt_batch_interval_secs: u64,
    epoch_id: u64,
    epoch_timestamp: u64,
    unspent_grains: u64,
    pending_send_grains: u64,
    pending_melt_grains: u64,
    pending_change_grains: u64,
    pending_withdrawal_grains: u64,
    unclaimed_sent_grains: u64,
    unspent_note_count: usize,
    soft_balance_cap_grains: u64,
    supported_lock_tags: Vec<u8>,
    htlc_preimage_disclosure: bool,
}

#[derive(Serialize)]
struct NoteSummaryDto {
    id: String,
    fed_id: String,
    tree_id: u32,
    leaf_index: u32,
    amount: u64,
    state: String,
    pending_melt_quote_id: Option<String>,
    is_bearer: bool,
    is_retired_tree: bool,
}

#[derive(Serialize)]
struct MintQuoteDto {
    fed_id: String,
    quote_id: String,
    address: String,
    amount_grains: u64,
    credited_grains: u64,
    confirmations: u64,
    required_confirmations: u64,
    state: String,
    expiry_unix: u64,
    monitor_until_unix: u64,
    l1_txid: Option<String>,
}

#[derive(Serialize)]
struct PendingMeltDto {
    fed_id: String,
    quote_id: String,
    request_id: String,
    target_address: String,
    amount_grains: u64,
    fee_reserve_grains: u64,
    pending_change_grains: u64,
    state: String,
    l1_txid: Option<String>,
}

#[derive(Serialize)]
struct PendingSendDto {
    request_id: String,
    fed_id: String,
    amount_grains: u64,
    fee_grains: u64,
    change_grains: u64,
    memo: String,
}

#[derive(Serialize)]
struct SentTokenDto {
    id: String,
    fed_id: String,
    tree_id: u32,
    leaf_index: u32,
    amount_grains: u64,
    fee_grains: u64,
    memo: String,
    token: String,
    created_unix: u64,
    state: String,
    has_lock_descriptor: bool,
    lock_type: Option<String>,
    lock_tag: Option<u8>,
    htlc_digest_hex: Option<String>,
    locktime: Option<u64>,
}

#[derive(Serialize)]
struct ProvisionedSubSeedDto {
    subseed_index: u32,
    label: String,
    created_unix: u64,
    status: String,
}

#[derive(Serialize)]
struct EcashSnapshotDto {
    network: String,
    sqisign_pubkey_hex: String,
    default_soft_balance_cap_grains: u64,
    total_unspent_grains: u64,
    total_pending_send_grains: u64,
    total_pending_melt_grains: u64,
    total_pending_change_grains: u64,
    total_pending_withdrawal_grains: u64,
    total_unclaimed_sent_grains: u64,
    pending_receive_count: usize,
    is_sub_seed: bool,
    subseed_index: Option<u32>,
    subseed_allocation_confirmed: bool,
    next_subseed_index: u32,
    provisioned_subseeds: Vec<ProvisionedSubSeedDto>,
    federations: Vec<FederationSnapshotDto>,
    notes: Vec<NoteSummaryDto>,
    pending_mint_quotes: Vec<MintQuoteDto>,
    pending_melts: Vec<PendingMeltDto>,
    pending_sends: Vec<PendingSendDto>,
    sent_tokens: Vec<SentTokenDto>,
}

#[derive(Serialize)]
struct JoinResultDto {
    federation_id: String,
    snapshot: EcashSnapshotDto,
}

#[derive(Serialize)]
struct SyncFederationResultDto {
    federation_id: String,
    updated_notes: usize,
    updated_sent_tokens: usize,
    polled_mint_quotes: usize,
    polled_melts: usize,
    recovered_pending_count: usize,
    snapshot: EcashSnapshotDto,
}

#[derive(Serialize)]
struct MintQuoteResultDto {
    quote: MintQuoteDto,
    snapshot: EcashSnapshotDto,
}

#[derive(Serialize)]
struct MintClaimResultDto {
    fed_id: String,
    quote_id: String,
    amount_grains: u64,
    tree_id: u32,
    leaf_index: u32,
    snapshot: EcashSnapshotDto,
}

#[derive(Serialize)]
struct SendResultDto {
    sent_id: String,
    token: String,
    amount_grains: u64,
    fee_grains: u64,
    change_grains: u64,
    snapshot: EcashSnapshotDto,
}

#[derive(Serialize)]
struct ReceiveResultDto {
    fed_id: String,
    amount_grains: u64,
    tree_id: u32,
    leaf_index: u32,
    snapshot: EcashSnapshotDto,
}

#[derive(Serialize)]
struct ReclaimResultDto {
    fed_id: String,
    sent_id: String,
    amount_grains: u64,
    tree_id: u32,
    leaf_index: u32,
    snapshot: EcashSnapshotDto,
}

#[derive(Serialize)]
struct RecoveredSendDto {
    sent_id: String,
    token: String,
    amount_grains: u64,
    fee_grains: u64,
    change_grains: u64,
}

#[derive(Serialize)]
struct RecoverPendingResultDto {
    recovered_sends: Vec<RecoveredSendDto>,
    recovered_mints: Vec<String>,
    recovered_receives: Vec<String>,
    recovered_melts: Vec<String>,
    errors: Vec<String>,
    snapshot: EcashSnapshotDto,
}

#[derive(Serialize)]
struct MeltSubmitResultDto {
    quote_id: String,
    request_id: String,
    address: String,
    amount_grains: u64,
    fee_reserve_grains: u64,
    change_grains: u64,
    state: String,
    l1_txid: Option<String>,
    confirmations: u64,
    required_confirmations: u64,
    snapshot: EcashSnapshotDto,
}

#[derive(Serialize)]
struct MeltPollResultDto {
    quote_id: String,
    address: String,
    amount_grains: u64,
    fee_reserve_grains: u64,
    state: String,
    l1_txid: Option<String>,
    confirmations: u64,
    required_confirmations: u64,
    snapshot: EcashSnapshotDto,
}

#[derive(Serialize)]
struct RestoreResultDto {
    federation_id: String,
    trees_scanned: Vec<u32>,
    total_hints_found: usize,
    unspent_notes_restored: usize,
    restored_balance_grains: u64,
    unclaimed_sent_tokens_restored: usize,
    unclaimed_sent_grains: u64,
    snapshot: EcashSnapshotDto,
}

#[derive(Serialize)]
struct MigrateResultDto {
    federation_id: String,
    migrated_count: usize,
    snapshot: EcashSnapshotDto,
}

#[derive(Serialize)]
struct TokenPreviewDto {
    version: u8,
    suite_id: u8,
    fed_id: String,
    gateway_url: String,
    memo: String,
    note_count: usize,
    total_amount_grains: u64,
    has_lock_descriptor: bool,
    lock_type: Option<String>,
    lock_tag: Option<u8>,
    htlc_digest_hex: Option<String>,
    receiver_pk_hex: Option<String>,
    refund_pk_hex: Option<String>,
    locktime: Option<u64>,
}

#[derive(Serialize)]
struct ProvisionSubSeedResultDto {
    subseed_index: u32,
    token: String,
    snapshot: EcashSnapshotDto,
}

#[derive(Serialize)]
struct HtlcPreimageStatusDto {
    status: String,
    preimage_hex: Option<String>,
}

#[derive(Serialize)]
struct PreparedReceiveStatusDto {
    network: String,
    available_secret_count: usize,
    pending_receipt_count: usize,
    pending_wal_count: usize,
    pending_receipts_total_grains: u64,
}

#[derive(Serialize)]
struct PreparedReceiveResultDto {
    receipt_id: String,
    fed_id: String,
    amount_grains: u64,
    tree_id: u32,
    leaf_index: u32,
    remaining_available_count: usize,
    pending_receipt_count: usize,
}

#[derive(Serialize)]
struct ImportedPreparedReceiptDto {
    receipt_id: String,
    fed_id: String,
    amount_grains: u64,
}

#[derive(Serialize)]
struct AbsorbPreparedResultDto {
    imported_count: usize,
    total_imported_grains: u64,
    acknowledged_count: usize,
    imported_receipts: Vec<ImportedPreparedReceiptDto>,
    snapshot: EcashSnapshotDto,
}

fn mint_quote_to_dto(fed_id_hex: String, q: &MintQuote) -> MintQuoteDto {
    MintQuoteDto {
        fed_id: fed_id_hex,
        quote_id: q.quote_id.clone(),
        address: q.address.clone(),
        amount_grains: q.amount_grains,
        credited_grains: q.credited_grains,
        confirmations: q.confirmations,
        required_confirmations: q.required_confirmations,
        state: mint_quote_state_str(q.state).to_string(),
        expiry_unix: q.expiry_unix,
        monitor_until_unix: q.monitor_until_unix,
        l1_txid: q.l1_txid.map(hex::encode),
    }
}

fn build_snapshot(wallet: &Wallet) -> EcashSnapshotDto {
    let data = wallet.data();
    let balances: Vec<FederationBalance> = wallet.balances();
    let bal_by_fed: std::collections::HashMap<&str, &FederationBalance> = balances
        .iter()
        .map(|b| (b.federation_id.as_str(), b))
        .collect();

    let mut total_unspent: u64 = 0;
    let mut total_pending_send: u64 = 0;
    let mut total_pending_melt: u64 = 0;
    let mut total_pending_change: u64 = 0;
    let mut total_pending_withdrawal: u64 = 0;
    let mut total_unclaimed_sent: u64 = 0;
    let mut federations = Vec::with_capacity(data.federations.len());

    for (fed_hex, rec) in &data.federations {
        let info = &rec.info;
        let bal = bal_by_fed.get(fed_hex.as_str());
        let unspent_grains = bal.map(|b| b.unspent_grains).unwrap_or(0);
        let pending_send_grains = bal.map(|b| b.pending_send_grains).unwrap_or(0);
        let pending_melt_grains = bal.map(|b| b.pending_melt_grains).unwrap_or(0);
        let unclaimed_sent_grains = bal.map(|b| b.unclaimed_sent_grains).unwrap_or(0);
        let unspent_note_count = bal.map(|b| b.unspent_note_count).unwrap_or(0);

        let mut fed_pending_change: u64 = 0;
        let mut fed_pending_withdrawal: u64 = 0;
        for m in data.pending_melts.values() {
            if hex::encode(m.fed_id) == *fed_hex
                && !matches!(
                    m.state,
                    MeltState::Confirmed | MeltState::Refunded | MeltState::Expired
                )
            {
                let change_sum = m
                    .pending_change_notes
                    .iter()
                    .fold(0u64, |acc, n| acc.saturating_add(n.amount));
                fed_pending_change = fed_pending_change.saturating_add(change_sum);
                fed_pending_withdrawal = fed_pending_withdrawal.saturating_add(m.amount_grains);
            }
        }

        total_unspent = total_unspent.saturating_add(unspent_grains);
        total_pending_send = total_pending_send.saturating_add(pending_send_grains);
        total_pending_melt = total_pending_melt.saturating_add(pending_melt_grains);
        total_pending_change = total_pending_change.saturating_add(fed_pending_change);
        total_pending_withdrawal = total_pending_withdrawal.saturating_add(fed_pending_withdrawal);
        total_unclaimed_sent = total_unclaimed_sent.saturating_add(unclaimed_sent_grains);

        let active_tree_id = info.trees.active_tree_id;
        let mut retired_unspent_note_count = 0usize;
        let mut retired_unspent_grains = 0u64;
        for note in &data.notes {
            if hex::encode(note.fed_id) == *fed_hex
                && matches!(note.state, WalletNoteState::Unspent)
                && note.tree_id != active_tree_id
            {
                retired_unspent_note_count += 1;
                retired_unspent_grains = retired_unspent_grains.saturating_add(note.amount);
            }
        }

        let earliest_retired_sunset_unix = info
            .trees
            .retired_trees
            .iter()
            .map(|t| t.sunset_unix)
            .min();

        let guardian_names = info
            .custody
            .guardians
            .iter()
            .map(|g| g.name.clone())
            .collect();

        federations.push(FederationSnapshotDto {
            federation_id: fed_hex.clone(),
            network: info.network.to_string(),
            status: fed_status_str(info.status).to_string(),
            migration_target_fed_id: info.migration_target_fed_id.map(hex::encode),
            migration_deadline_unix: info.migration_deadline_unix,
            custody_mode: custody_mode_str(info.custody.mode).to_string(),
            threshold: info.custody.threshold,
            guardians_total: info.custody.guardians_total,
            guardian_urls: rec.guardian_urls.clone(),
            guardian_names,
            active_tree_id,
            retired_tree_count: info.trees.retired_trees.len(),
            earliest_retired_sunset_unix,
            retired_unspent_note_count,
            retired_unspent_grains,
            swap_fee_grains: info.fees.swap_fee_grains,
            min_melt_fee_reserve_grains: info.fees.min_melt_fee_reserve_grains,
            min_mint_grains: info.limits.min_mint_grains,
            max_mint_grains: info.limits.max_mint_grains,
            min_melt_grains: info.limits.min_melt_grains,
            max_melt_grains: info.limits.max_melt_grains,
            standard_confirmations: info.l1_policy.standard_confirmations,
            melt_batch_interval_secs: info.l1_policy.melt_batch_interval_secs,
            epoch_id: info.epoch_id,
            epoch_timestamp: info.epoch_timestamp,
            unspent_grains,
            pending_send_grains,
            pending_melt_grains,
            pending_change_grains: fed_pending_change,
            pending_withdrawal_grains: fed_pending_withdrawal,
            unclaimed_sent_grains,
            unspent_note_count,
            soft_balance_cap_grains: rec.soft_balance_cap_grains,
            supported_lock_tags: info.effective_supported_lock_tags(),
            htlc_preimage_disclosure: info.htlc_preimage_disclosure,
        });
    }

    let mut notes = Vec::with_capacity(data.notes.len());
    for note in &data.notes {
        let fed_hex = hex::encode(note.fed_id);
        let active_tree = data
            .federations
            .get(&fed_hex)
            .map(|r| r.info.trees.active_tree_id)
            .unwrap_or(note.tree_id);
        let (state_str, pending_quote) = match &note.state {
            WalletNoteState::Unspent => ("UNSPENT".to_string(), None),
            WalletNoteState::PendingSend { request_id } => {
                ("PENDING_SEND".to_string(), Some(request_id.clone()))
            }
            WalletNoteState::PendingMelt { quote_id } => {
                ("PENDING_MELT".to_string(), Some(quote_id.clone()))
            }
            WalletNoteState::Spent => ("SPENT".to_string(), None),
        };
        notes.push(NoteSummaryDto {
            id: note.id.clone(),
            fed_id: fed_hex,
            tree_id: note.tree_id,
            leaf_index: note.leaf_index,
            amount: note.amount,
            state: state_str,
            pending_melt_quote_id: pending_quote,
            is_bearer: note.lock_hash == BEARER_LOCK_HASH,
            is_retired_tree: note.tree_id != active_tree,
        });
    }
    // Newest notes first
    notes.reverse();

    let mut pending_mint_records: Vec<_> = data.pending_mint_quotes.values().collect();
    pending_mint_records.sort_by(|a, b| {
        b.quote
            .expiry_unix
            .cmp(&a.quote.expiry_unix)
            .then_with(|| b.claim_key_index.cmp(&a.claim_key_index))
            .then_with(|| b.quote.quote_id.cmp(&a.quote.quote_id))
    });
    let pending_mint_quotes: Vec<MintQuoteDto> = pending_mint_records
        .into_iter()
        .map(|rec| mint_quote_to_dto(hex::encode(rec.fed_id), &rec.quote))
        .collect();

    let mut pending_melts: Vec<PendingMeltDto> = data
        .pending_melts
        .values()
        .map(|rec| {
            let change_sum = rec
                .pending_change_notes
                .iter()
                .fold(0u64, |acc, n| acc.saturating_add(n.amount));
            PendingMeltDto {
                fed_id: hex::encode(rec.fed_id),
                quote_id: rec.quote_id.clone(),
                request_id: rec.request_id.clone(),
                target_address: rec.target_address.clone(),
                amount_grains: rec.amount_grains,
                fee_reserve_grains: rec.fee_reserve_grains,
                pending_change_grains: change_sum,
                state: melt_state_str(rec.state).to_string(),
                l1_txid: rec.l1_txid.map(hex::encode),
            }
        })
        .collect();
    pending_melts.reverse();

    let mut pending_sends: Vec<PendingSendDto> = data
        .pending_sends
        .values()
        .map(|rec| PendingSendDto {
            request_id: rec.request_id.clone(),
            fed_id: hex::encode(rec.fed_id),
            amount_grains: rec.recipient_amount,
            fee_grains: rec.fee_grains,
            change_grains: rec.change_amount,
            memo: rec.memo.clone(),
        })
        .collect();
    pending_sends.reverse();

    let sent_tokens: Vec<SentTokenDto> = wallet
        .sent_tokens(None)
        .into_iter()
        .map(|rec| {
            let lock_meta = if rec.has_lock_descriptor {
                extract_token_lock_meta(&rec.token)
            } else {
                extract_lock_meta(None)
            };
            SentTokenDto {
                id: rec.id,
                fed_id: hex::encode(rec.fed_id),
                tree_id: rec.tree_id,
                leaf_index: rec.leaf_index,
                amount_grains: rec.amount_grains,
                fee_grains: rec.fee_grains,
                memo: rec.memo,
                token: rec.token,
                created_unix: rec.created_unix,
                state: sent_token_state_str(rec.state).to_string(),
                has_lock_descriptor: rec.has_lock_descriptor,
                lock_type: lock_meta.lock_type,
                lock_tag: lock_meta.lock_tag,
                htlc_digest_hex: lock_meta.htlc_digest_hex,
                locktime: lock_meta.locktime,
            }
        })
        .collect();

    let provisioned_subseeds: Vec<ProvisionedSubSeedDto> = wallet
        .provisioned_subseeds()
        .into_iter()
        .map(|rec: ProvisionedSubSeedRecord| ProvisionedSubSeedDto {
            subseed_index: rec.subseed_index,
            label: rec.label,
            created_unix: rec.created_unix,
            status: subseed_status_str(rec.status).to_string(),
        })
        .collect();

    EcashSnapshotDto {
        network: data.network.to_string(),
        sqisign_pubkey_hex: hex::encode(wallet.sqisign_pubkey()),
        default_soft_balance_cap_grains: data.default_soft_balance_cap_grains,
        total_unspent_grains: total_unspent,
        total_pending_send_grains: total_pending_send,
        total_pending_melt_grains: total_pending_melt,
        total_pending_change_grains: total_pending_change,
        total_pending_withdrawal_grains: total_pending_withdrawal,
        total_unclaimed_sent_grains: total_unclaimed_sent,
        pending_receive_count: data.pending_receives.len(),
        is_sub_seed: wallet.is_sub_seed(),
        subseed_index: wallet.subseed_index(),
        subseed_allocation_confirmed: wallet.is_subseed_allocation_confirmed(),
        next_subseed_index: wallet.next_subseed_index(),
        provisioned_subseeds,
        federations,
        notes,
        pending_mint_quotes,
        pending_melts,
        pending_sends,
        sent_tokens,
    }
}

fn get_opt_string(env: &mut JNIEnv, s: JString) -> Result<Option<String>, String> {
    if s.is_null() {
        return Ok(None);
    }
    let val: String = env
        .get_string(&s)
        .map_err(|e| format!("invalid JNI string: {e}"))?
        .into();
    if val.is_empty() {
        Ok(None)
    } else {
        Ok(Some(val))
    }
}

fn get_req_string(env: &mut JNIEnv, s: JString, name: &str) -> Result<String, String> {
    if s.is_null() {
        return Err(format!("missing required parameter '{name}'"));
    }
    env.get_string(&s)
        .map(|v| v.into())
        .map_err(|e| format!("invalid JNI string '{name}': {e}"))
}

fn throw_runtime_exception(env: &mut JNIEnv, message: &str) {
    let _ = env.throw_new("java/lang/RuntimeException", message);
}

fn return_json_or_throw<T: Serialize>(
    env: &mut JNIEnv,
    res: Result<T, String>,
    panic_label: &str,
) -> jstring {
    match res {
        Ok(val) => match serde_json::to_string(&val) {
            Ok(json) => match env.new_string(&json) {
                Ok(js) => js.into_raw(),
                Err(e) => {
                    throw_runtime_exception(env, &format!("failed to allocate JNI string: {e}"));
                    std::ptr::null_mut()
                }
            },
            Err(e) => {
                throw_runtime_exception(env, &format!("{panic_label}: JSON encode error: {e}"));
                std::ptr::null_mut()
            }
        },
        Err(err) => {
            throw_runtime_exception(env, &err);
            std::ptr::null_mut()
        }
    }
}

fn with_active_wallet<T>(f: impl FnOnce(&mut Wallet) -> Result<T, String>) -> Result<T, String> {
    let mut guard = ACTIVE_ECASH
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    let session = guard
        .as_mut()
        .ok_or_else(|| "eCash wallet is not open".to_string())?;
    f(&mut session.wallet)
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeOpenOrInit(
    mut env: JNIEnv,
    _class: JClass,
    wallet_dir: JString,
    network: JString,
    mnemonic: JString,
    passphrase: JString,
    default_soft_cap_grains: jlong,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<EcashSnapshotDto, String> {
        let dir_str = get_req_string(&mut env, wallet_dir, "walletDir")?;
        let net_str = get_req_string(&mut env, network, "network")?;
        let mnemonic_opt = get_opt_string(&mut env, mnemonic)?;
        let pass_opt = get_opt_string(&mut env, passphrase)?;
        let cap_opt = if default_soft_cap_grains > 0 {
            Some(default_soft_cap_grains as u64)
        } else {
            None
        };

        let net = parse_network(&net_str)?;
        let dir = PathBuf::from(&dir_str);

        let mut guard = ACTIVE_ECASH
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());

        // Fast path if the exact same wallet_dir and network is already open.
        if let Some(existing) = guard.as_ref() {
            if existing.wallet_dir == dir && existing.network == net {
                return Ok(build_snapshot(&existing.wallet));
            }
        }

        let store = WalletStore::new(&dir, pass_opt.clone());
        let wallet = if store.exists() {
            Wallet::open(&dir, net, pass_opt).map_err(|e| e.to_string())?
        } else if let Some(phrase) = mnemonic_opt {
            Wallet::from_mnemonic(&dir, net, &phrase, pass_opt, cap_opt)
                .map_err(|e| e.to_string())?
        } else {
            let (w, _phrase) = Wallet::init(&dir, net, pass_opt, cap_opt)
                .map_err(|e| e.to_string())?;
            w
        };

        let snap = build_snapshot(&wallet);
        *guard = Some(ActiveEcashSession {
            wallet_dir: dir,
            network: net,
            wallet,
        });
        Ok(snap)
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeOpenOrInit"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeOpenOrInit");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeClose(
    _env: JNIEnv,
    _class: JClass,
) {
    let _ = panic::catch_unwind(panic::AssertUnwindSafe(|| {
        let mut guard = ACTIVE_ECASH
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        *guard = None;
    }));
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeGetSnapshot(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<EcashSnapshotDto, String> {
        with_active_wallet(|w| Ok(build_snapshot(w)))
    }));
    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeGetSnapshot"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeGetSnapshot");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeRekeyPassphrase(
    mut env: JNIEnv,
    _class: JClass,
    wallet_dir: JString,
    old_passphrase: JString,
    new_passphrase: JString,
) {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<(), String> {
        let dir_str = get_req_string(&mut env, wallet_dir, "walletDir")?;
        let old_pass = get_opt_string(&mut env, old_passphrase)?;
        let new_pass = get_opt_string(&mut env, new_passphrase)?;
        let dir = PathBuf::from(&dir_str);

        let mut guard = ACTIVE_ECASH
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());

        let old_store = WalletStore::new(&dir, old_pass);
        if !old_store.exists() {
            return Ok(());
        }
        let data = old_store.load().map_err(|e| e.to_string())?;
        let net = data.network;
        let new_store = WalletStore::new(&dir, new_pass.clone());
        new_store.save(&data).map_err(|e| e.to_string())?;

        // Re-open active session if it points at this directory so subsequent saves use new passphrase.
        if guard
            .as_ref()
            .map(|s| s.wallet_dir == dir)
            .unwrap_or(false)
        {
            let reopened = Wallet::open(&dir, net, new_pass).map_err(|e| e.to_string())?;
            *guard = Some(ActiveEcashSession {
                wallet_dir: dir,
                network: net,
                wallet: reopened,
            });
        }
        Ok(())
    }));

    match result {
        Ok(Ok(())) => {}
        Ok(Err(err)) => throw_runtime_exception(&mut env, &err),
        Err(_) => throw_runtime_exception(&mut env, "native panic in nativeRekeyPassphrase"),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeJoinFederation(
    mut env: JNIEnv,
    _class: JClass,
    urls_json: JString,
    soft_cap_grains: jlong,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<JoinResultDto, String> {
        let urls_raw = get_req_string(&mut env, urls_json, "urlsJson")?;
        let urls: Vec<String> = serde_json::from_str(&urls_raw)
            .map_err(|e| format!("invalid guardian URLs JSON: {e}"))?;
        let cap_opt = if soft_cap_grains > 0 {
            Some(soft_cap_grains as u64)
        } else {
            None
        };
        let rt = runtime()?;
        with_active_wallet(|w| {
            let info = rt
                .block_on(w.join_federation(&urls, cap_opt))
                .map_err(|e| e.to_string())?;
            let fed_hex = hex::encode(info.federation_id);
            Ok(JoinResultDto {
                federation_id: fed_hex,
                snapshot: build_snapshot(w),
            })
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeJoinFederation"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeJoinFederation");
            std::ptr::null_mut()
        }
    }
}

fn remove_federation_in_wallet(
    wallet: &mut Wallet,
    fed_id: Hash32,
) -> Result<EcashSnapshotDto, String> {
    let fed_hex = hex::encode(fed_id);
    let fed_prefix = format!("{fed_hex}:");

    let backup = wallet.data().clone();
    let data = wallet.data_mut();

    let removed_fed = data.federations.remove(&fed_hex).is_some();

    let notes_before = data.notes.len();
    data.notes.retain(|n| n.fed_id != fed_id);
    let removed_notes = notes_before - data.notes.len();

    let mint_quotes_before = data.pending_mint_quotes.len();
    data.pending_mint_quotes.retain(|_, r| r.fed_id != fed_id);
    let removed_mint_quotes = mint_quotes_before - data.pending_mint_quotes.len();

    let sends_before = data.pending_sends.len();
    data.pending_sends.retain(|_, r| r.fed_id != fed_id);
    let removed_sends = sends_before - data.pending_sends.len();

    let melts_before = data.pending_melts.len();
    data.pending_melts.retain(|_, r| r.fed_id != fed_id);
    let removed_melts = melts_before - data.pending_melts.len();

    let receives_before = data.pending_receives.len();
    data.pending_receives
        .retain(|k, _| !k.to_ascii_lowercase().starts_with(&fed_prefix));
    let removed_receives = receives_before - data.pending_receives.len();

    let sent_tokens_before = data.sent_tokens.len();
    data.sent_tokens.retain(|_, r| r.fed_id != fed_id);
    let removed_sent_tokens = sent_tokens_before - data.sent_tokens.len();

    let recent_issued_before = data.recent_issued_mint_quotes.len();
    data.recent_issued_mint_quotes
        .retain(|_, r| r.fed_id != fed_id);
    let removed_recent_issued = recent_issued_before - data.recent_issued_mint_quotes.len();

    // Note: intentionally preserve `data.counters` (monotonic HD derivation counters per
    // (fed_id, tree_id)), `data.send_counters` (monotonic outgoing sent-token counters),
    // and `data.mint_claim_counters` (monotonic per-federation SQIsign mint claim key
    // counters) so re-joining the same mint later never reuses derived keys.

    if !removed_fed
        && removed_notes == 0
        && removed_mint_quotes == 0
        && removed_sends == 0
        && removed_melts == 0
        && removed_receives == 0
        && removed_sent_tokens == 0
        && removed_recent_issued == 0
    {
        return Err(format!("mint '{fed_hex}' is not connected"));
    }

    if let Err(e) = wallet.save() {
        *wallet.data_mut() = backup;
        return Err(e.to_string());
    }

    Ok(build_snapshot(wallet))
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeRemoveFederation(
    mut env: JNIEnv,
    _class: JClass,
    fed_id_hex: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<EcashSnapshotDto, String> {
        let fed_str = get_req_string(&mut env, fed_id_hex, "fedIdHex")?;
        let fed_id = parse_hash32(&fed_str)?;
        with_active_wallet(|w| remove_federation_in_wallet(w, fed_id))
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeRemoveFederation"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeRemoveFederation");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeSetSoftBalanceCap(
    mut env: JNIEnv,
    _class: JClass,
    fed_id_hex: JString,
    cap_grains: jlong,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<EcashSnapshotDto, String> {
        let fed_str = get_req_string(&mut env, fed_id_hex, "fedIdHex")?;
        if cap_grains <= 0 {
            return Err("soft balance cap must be positive".to_string());
        }
        let fed_id = parse_hash32(&fed_str)?;
        with_active_wallet(|w| {
            w.set_soft_balance_cap(&fed_id, cap_grains as u64)
                .map_err(|e| e.to_string())?;
            Ok(build_snapshot(w))
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeSetSoftBalanceCap"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeSetSoftBalanceCap");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeSyncFederation(
    mut env: JNIEnv,
    _class: JClass,
    fed_id_hex: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<SyncFederationResultDto, String> {
        let fed_str = get_req_string(&mut env, fed_id_hex, "fedIdHex")?;
        let fed_id = parse_hash32(&fed_str)?;
        let rt = runtime()?;
        with_active_wallet(|w| {
            rt.block_on(w.sync_federation(&fed_id))
                .map_err(|e| format_wallet_error(&e))?;

            // Best-effort recovery of interrupted write-ahead ops & late/supplemental mint quotes
            // before note/sent-token state sync so recovered sends appear immediately.
            let recovered_pending_count = match rt.block_on(w.recover_pending()) {
                Ok(rec) => {
                    rec.recovered_sends.len()
                        + rec.recovered_mints.len()
                        + rec.recovered_receives.len()
                        + rec.recovered_melts.len()
                }
                Err(_) => 0,
            };

            let updated_notes = rt
                .block_on(w.sync_note_states(&fed_id))
                .map_err(|e| format_wallet_error(&e))?;

            let updated_sent_tokens = rt
                .block_on(w.sync_sent_token_states(&fed_id))
                .unwrap_or(0);

            // Poll non-terminal mint quotes for this federation
            let mint_quote_ids: Vec<String> = w
                .data()
                .pending_mint_quotes
                .values()
                .filter(|r| {
                    r.fed_id == fed_id
                        && !matches!(
                            r.quote.state,
                            MintQuoteState::Issued | MintQuoteState::DoubleSpendDetected
                        )
                })
                .map(|r| r.quote.quote_id.clone())
                .collect();
            let mut polled_mint_quotes = 0usize;
            for qid in mint_quote_ids {
                if rt.block_on(w.poll_mint_quote(&fed_id, &qid)).is_ok() {
                    polled_mint_quotes += 1;
                }
            }

            // Poll non-terminal melts for this federation
            let melt_quote_ids: Vec<String> = w
                .data()
                .pending_melts
                .values()
                .filter(|r| {
                    r.fed_id == fed_id
                        && !matches!(
                            r.state,
                            MeltState::Confirmed | MeltState::Refunded | MeltState::Expired
                        )
                })
                .map(|r| r.quote_id.clone())
                .collect();
            let mut polled_melts = 0usize;
            for qid in melt_quote_ids {
                if rt.block_on(w.poll_melt(&fed_id, &qid)).is_ok() {
                    polled_melts += 1;
                }
            }

            Ok(SyncFederationResultDto {
                federation_id: hex::encode(fed_id),
                updated_notes,
                updated_sent_tokens,
                polled_mint_quotes,
                polled_melts,
                recovered_pending_count,
                snapshot: build_snapshot(w),
            })
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeSyncFederation"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeSyncFederation");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeMintQuote(
    mut env: JNIEnv,
    _class: JClass,
    fed_id_hex: JString,
    amount_grains: jlong,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<MintQuoteResultDto, String> {
        let fed_str = get_req_string(&mut env, fed_id_hex, "fedIdHex")?;
        if amount_grains <= 0 {
            return Err("mint amount must be positive".to_string());
        }
        let fed_id = parse_hash32(&fed_str)?;
        let rt = runtime()?;
        with_active_wallet(|w| {
            let quote = rt
                .block_on(w.mint_quote(&fed_id, amount_grains as u64))
                .map_err(|e| format_wallet_error(&e))?;
            Ok(MintQuoteResultDto {
                quote: mint_quote_to_dto(hex::encode(fed_id), &quote),
                snapshot: build_snapshot(w),
            })
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeMintQuote"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeMintQuote");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativePollMintQuote(
    mut env: JNIEnv,
    _class: JClass,
    fed_id_hex: JString,
    quote_id: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<MintQuoteResultDto, String> {
        let fed_str = get_req_string(&mut env, fed_id_hex, "fedIdHex")?;
        let qid = get_req_string(&mut env, quote_id, "quoteId")?;
        let fed_id = parse_hash32(&fed_str)?;
        let rt = runtime()?;
        with_active_wallet(|w| {
            let quote = rt
                .block_on(w.poll_mint_quote(&fed_id, &qid))
                .map_err(|e| format_wallet_error(&e))?;
            Ok(MintQuoteResultDto {
                quote: mint_quote_to_dto(hex::encode(fed_id), &quote),
                snapshot: build_snapshot(w),
            })
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativePollMintQuote"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativePollMintQuote");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeMintClaim(
    mut env: JNIEnv,
    _class: JClass,
    fed_id_hex: JString,
    quote_id: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<MintClaimResultDto, String> {
        let fed_str = get_req_string(&mut env, fed_id_hex, "fedIdHex")?;
        let qid = get_req_string(&mut env, quote_id, "quoteId")?;
        let fed_id = parse_hash32(&fed_str)?;
        let rt = runtime()?;
        with_active_wallet(|w| {
            let (note, _resp) = rt
                .block_on(w.mint(&fed_id, &qid))
                .map_err(|e| format_wallet_error(&e))?;
            Ok(MintClaimResultDto {
                fed_id: hex::encode(note.fed_id),
                quote_id: qid,
                amount_grains: note.amount,
                tree_id: note.tree_id,
                leaf_index: note.leaf_index,
                snapshot: build_snapshot(w),
            })
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeMintClaim"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeMintClaim");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeSend(
    mut env: JNIEnv,
    _class: JClass,
    fed_id_hex: JString,
    amount_grains: jlong,
    memo: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<SendResultDto, String> {
        let fed_str = get_req_string(&mut env, fed_id_hex, "fedIdHex")?;
        let memo_str = get_opt_string(&mut env, memo)?.unwrap_or_default();
        if amount_grains <= 0 {
            return Err("send amount must be positive".to_string());
        }
        let fed_id = parse_hash32(&fed_str)?;
        let rt = runtime()?;
        with_active_wallet(|w| {
            let send_res: SendResult = rt
                .block_on(w.send(&fed_id, amount_grains as u64, &memo_str))
                .map_err(|e| format_wallet_error(&e))?;
            let sent_id = if send_res.sent_id.is_empty() {
                send_res.swap.request_id.clone()
            } else {
                send_res.sent_id
            };
            Ok(SendResultDto {
                sent_id,
                token: send_res.token,
                amount_grains: send_res.amount_grains,
                fee_grains: send_res.fee_grains,
                change_grains: send_res.change_grains,
                snapshot: build_snapshot(w),
            })
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeSend"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeSend");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeReceive(
    mut env: JNIEnv,
    _class: JClass,
    token_str: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<ReceiveResultDto, String> {
        let raw_token = get_req_string(&mut env, token_str, "tokenStr")?;
        let rt = runtime()?;
        with_active_wallet(|w| {
            let (note, _swap) = rt
                .block_on(w.receive(raw_token.trim()))
                .map_err(|e| e.to_string())?;
            Ok(ReceiveResultDto {
                fed_id: hex::encode(note.fed_id),
                amount_grains: note.amount,
                tree_id: note.tree_id,
                leaf_index: note.leaf_index,
                snapshot: build_snapshot(w),
            })
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeReceive"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeReceive");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeMelt(
    mut env: JNIEnv,
    _class: JClass,
    fed_id_hex: JString,
    address: JString,
    amount_grains: jlong,
    speed: JString,
    use_refund_note: jboolean,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<MeltSubmitResultDto, String> {
        let fed_str = get_req_string(&mut env, fed_id_hex, "fedIdHex")?;
        let addr_str = get_req_string(&mut env, address, "address")?;
        let speed_str = get_req_string(&mut env, speed, "speed")?;
        if amount_grains <= 0 {
            return Err("melt amount must be positive".to_string());
        }
        let fed_id = parse_hash32(&fed_str)?;
        let melt_speed = parse_melt_speed(&speed_str)?;
        let path_b = use_refund_note == JNI_TRUE;
        let rt = runtime()?;
        with_active_wallet(|w| {
            let sub: MeltSubmission = rt
                .block_on(w.melt(
                    &fed_id,
                    addr_str.trim(),
                    amount_grains as u64,
                    melt_speed,
                    path_b,
                ))
                .map_err(|e| e.to_string())?;
            Ok(MeltSubmitResultDto {
                quote_id: sub.quote.quote_id,
                request_id: sub.response.request_id,
                address: sub.quote.address,
                amount_grains: sub.quote.amount_grains,
                fee_reserve_grains: sub.quote.fee_reserve_grains,
                change_grains: sub.change_grains,
                state: melt_state_str(sub.response.state).to_string(),
                l1_txid: sub.response.l1_txid.map(hex::encode),
                confirmations: sub.response.confirmations,
                required_confirmations: sub.response.required_confirmations,
                snapshot: build_snapshot(w),
            })
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeMelt"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeMelt");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativePollMelt(
    mut env: JNIEnv,
    _class: JClass,
    fed_id_hex: JString,
    quote_id: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<MeltPollResultDto, String> {
        let fed_str = get_req_string(&mut env, fed_id_hex, "fedIdHex")?;
        let qid = get_req_string(&mut env, quote_id, "quoteId")?;
        let fed_id = parse_hash32(&fed_str)?;
        let rt = runtime()?;
        with_active_wallet(|w| {
            let q: MeltQuote = rt
                .block_on(w.poll_melt(&fed_id, &qid))
                .map_err(|e| e.to_string())?;
            Ok(MeltPollResultDto {
                quote_id: q.quote_id,
                address: q.address,
                amount_grains: q.amount_grains,
                fee_reserve_grains: q.fee_reserve_grains,
                state: melt_state_str(q.state).to_string(),
                l1_txid: q.l1_txid.map(hex::encode),
                confirmations: q.confirmations,
                required_confirmations: q.required_confirmations,
                snapshot: build_snapshot(w),
            })
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativePollMelt"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativePollMelt");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeRestoreFederation(
    mut env: JNIEnv,
    _class: JClass,
    fed_id_hex: JString,
    gap_limit: jint,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<RestoreResultDto, String> {
        let fed_str = get_req_string(&mut env, fed_id_hex, "fedIdHex")?;
        let fed_id = parse_hash32(&fed_str)?;
        let gap = if gap_limit > 0 { gap_limit as u32 } else { 200 };
        let rt = runtime()?;
        with_active_wallet(|w| {
            let summary: RestoreSummary = rt
                .block_on(w.restore_federation(&fed_id, gap))
                .map_err(|e| e.to_string())?;
            Ok(RestoreResultDto {
                federation_id: summary.federation_id,
                trees_scanned: summary.trees_scanned,
                total_hints_found: summary.total_hints_found,
                unspent_notes_restored: summary.unspent_notes_restored,
                restored_balance_grains: summary.restored_balance_grains,
                unclaimed_sent_tokens_restored: summary.unclaimed_sent_tokens_restored,
                unclaimed_sent_grains: summary.unclaimed_sent_grains,
                snapshot: build_snapshot(w),
            })
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeRestoreFederation"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeRestoreFederation");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeMigrateRetiredNotes(
    mut env: JNIEnv,
    _class: JClass,
    fed_id_hex: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<MigrateResultDto, String> {
        let fed_str = get_req_string(&mut env, fed_id_hex, "fedIdHex")?;
        let fed_id = parse_hash32(&fed_str)?;
        let rt = runtime()?;
        with_active_wallet(|w| {
            let migrated_count = rt
                .block_on(w.migrate_retired_notes(&fed_id))
                .map_err(|e| e.to_string())?;
            Ok(MigrateResultDto {
                federation_id: hex::encode(fed_id),
                migrated_count,
                snapshot: build_snapshot(w),
            })
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeMigrateRetiredNotes"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeMigrateRetiredNotes");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeDecodeTokenPreview(
    mut env: JNIEnv,
    _class: JClass,
    token_str: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<TokenPreviewDto, String> {
        let raw_token = get_req_string(&mut env, token_str, "tokenStr")?;
        let parsed = TokenV1::decode_string(raw_token.trim()).map_err(|e| e.to_string())?;
        let total_amount_grains = parsed
            .notes
            .iter()
            .try_fold(0u64, |acc, n| acc.checked_add(n.amount))
            .ok_or_else(|| "token note amounts overflow u64".to_string())?;
        let has_lock_descriptor = parsed.notes.iter().any(|n| n.lock_desc.is_some());
        let lock_meta = extract_lock_meta(
            parsed.notes.iter().find_map(|n| n.lock_desc.as_deref()),
        );
        Ok(TokenPreviewDto {
            version: parsed.version,
            suite_id: parsed.suite_id,
            fed_id: hex::encode(parsed.fed_id),
            gateway_url: parsed.gateway_url,
            memo: parsed.memo,
            note_count: parsed.notes.len(),
            total_amount_grains,
            has_lock_descriptor,
            lock_type: lock_meta.lock_type,
            lock_tag: lock_meta.lock_tag,
            htlc_digest_hex: lock_meta.htlc_digest_hex,
            receiver_pk_hex: lock_meta.receiver_pk_hex,
            refund_pk_hex: lock_meta.refund_pk_hex,
            locktime: lock_meta.locktime,
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeDecodeTokenPreview"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeDecodeTokenPreview");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeRecoverPending(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<RecoverPendingResultDto, String> {
        let rt = runtime()?;
        with_active_wallet(|w| {
            let summary: RecoverySummary = rt
                .block_on(w.recover_pending())
                .map_err(|e| format_wallet_error(&e))?;
            let recovered_sends = summary
                .recovered_sends
                .into_iter()
                .map(|s| {
                    let sent_id = if s.sent_id.is_empty() {
                        s.swap.request_id.clone()
                    } else {
                        s.sent_id
                    };
                    RecoveredSendDto {
                        sent_id,
                        token: s.token,
                        amount_grains: s.amount_grains,
                        fee_grains: s.fee_grains,
                        change_grains: s.change_grains,
                    }
                })
                .collect();
            Ok(RecoverPendingResultDto {
                recovered_sends,
                recovered_mints: summary.recovered_mints,
                recovered_receives: summary.recovered_receives,
                recovered_melts: summary.recovered_melts,
                errors: summary.errors,
                snapshot: build_snapshot(w),
            })
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeRecoverPending"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeRecoverPending");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeReclaimSentToken(
    mut env: JNIEnv,
    _class: JClass,
    sent_id: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<ReclaimResultDto, String> {
        let raw_id = get_req_string(&mut env, sent_id, "sentId")?;
        let trimmed = raw_id.trim().to_string();
        if trimmed.is_empty() {
            return Err("missing required parameter 'sentId'".to_string());
        }
        let rt = runtime()?;
        with_active_wallet(|w| {
            let (note, _swap) = rt
                .block_on(w.reclaim_sent_token(&trimmed))
                .map_err(|e| format_wallet_error(&e))?;
            Ok(ReclaimResultDto {
                fed_id: hex::encode(note.fed_id),
                sent_id: trimmed,
                amount_grains: note.amount,
                tree_id: note.tree_id,
                leaf_index: note.leaf_index,
                snapshot: build_snapshot(w),
            })
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeReclaimSentToken"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeReclaimSentToken");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeDismissSentToken(
    mut env: JNIEnv,
    _class: JClass,
    sent_id: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<EcashSnapshotDto, String> {
        let raw_id = get_req_string(&mut env, sent_id, "sentId")?;
        let trimmed = raw_id.trim();
        if trimmed.is_empty() {
            return Err("missing required parameter 'sentId'".to_string());
        }
        with_active_wallet(|w| {
            let _removed = w
                .dismiss_sent_token(trimmed)
                .map_err(|e| format_wallet_error(&e))?;
            Ok(build_snapshot(w))
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeDismissSentToken"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeDismissSentToken");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeExportMnemonic(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<String, String> {
        with_active_wallet(|w| {
            w.mnemonic_opt()
                .map(|m| m.to_string())
                .ok_or_else(|| {
                    "Sub-seed wallets do not store a 24-word recovery phrase".to_string()
                })
        })
    }));

    match result {
        Ok(Ok(phrase)) => match env.new_string(&phrase) {
            Ok(js) => js.into_raw(),
            Err(e) => {
                throw_runtime_exception(&mut env, &format!("failed to allocate JNI string: {e}"));
                std::ptr::null_mut()
            }
        },
        Ok(Err(err)) => {
            throw_runtime_exception(&mut env, &err);
            std::ptr::null_mut()
        }
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeExportMnemonic");
            std::ptr::null_mut()
        }
    }
}

fn htlc_preimage_status_to_dto(status: HtlcPreimageStatus) -> HtlcPreimageStatusDto {
    match status {
        HtlcPreimageStatus::Unspent => HtlcPreimageStatusDto {
            status: "UNSPENT".to_string(),
            preimage_hex: None,
        },
        HtlcPreimageStatus::Pending => HtlcPreimageStatusDto {
            status: "PENDING".to_string(),
            preimage_hex: None,
        },
        HtlcPreimageStatus::Claimed { preimage } => HtlcPreimageStatusDto {
            status: "CLAIMED".to_string(),
            preimage_hex: Some(hex::encode(preimage)),
        },
        HtlcPreimageStatus::SpentWithoutPreimage => HtlcPreimageStatusDto {
            status: "SPENT_WITHOUT_PREIMAGE".to_string(),
            preimage_hex: None,
        },
        HtlcPreimageStatus::Pruned => HtlcPreimageStatusDto {
            status: "PRUNED".to_string(),
            preimage_hex: None,
        },
    }
}

fn aggregate_available_secret_count(store: &PreparedReceiveStore, dir: &Path) -> usize {
    let path = dir.join("prepared_receive.json");
    let Ok(raw) = std::fs::read_to_string(&path) else {
        return 0;
    };
    let Ok(val) = serde_json::from_str::<serde_json::Value>(&raw) else {
        return 0;
    };
    let feds_val = val
        .get("data")
        .and_then(|d| d.get("federations"))
        .or_else(|| val.get("federations"));
    let Some(feds) = feds_val.and_then(|v| v.as_object()) else {
        return 0;
    };
    feds.keys()
        .filter_map(|hex_id| parse_hash32(hex_id).ok())
        .map(|fid| store.available_secret_count(&fid, None))
        .sum()
}

fn build_prepared_status(
    store: &PreparedReceiveStore,
    dir: &Path,
    fed_id_opt: Option<Hash32>,
) -> PreparedReceiveStatusDto {
    let available = match fed_id_opt {
        Some(fid) => store.available_secret_count(&fid, None),
        None => aggregate_available_secret_count(store, dir),
    };
    let pending = store.pending_receipts();
    let total_grains = pending
        .iter()
        .fold(0u64, |acc, r| acc.saturating_add(r.note.amount));
    PreparedReceiveStatusDto {
        network: store.network().to_string(),
        available_secret_count: available,
        pending_receipt_count: pending.len(),
        pending_wal_count: store.pending_receive_keys().len(),
        pending_receipts_total_grains: total_grains,
    }
}

fn verify_opened_sub_seed(wallet: &Wallet, expected: &SubSeedV1) -> Result<(), String> {
    if !wallet.is_sub_seed() {
        return Err(
            "existing eCash wallet directory is a primary mnemonic wallet, not a SIP-0003 sub-seed wallet"
                .to_string(),
        );
    }
    if wallet.subseed_index() != Some(expected.subseed_index) {
        return Err(format!(
            "existing SIP-0003 sub-seed wallet slot mismatch (expected slot #{}, found {:?})",
            expected.subseed_index,
            wallet.subseed_index()
        ));
    }
    let actual_root = wallet
        .data()
        .resolve_root_seed()
        .map_err(|e| format_wallet_error(&e))?;
    // Constant-time equality over the 64-byte root seed without ever exposing bytes in errors.
    let mut diff = 0u8;
    for (&a, &b) in actual_root.iter().zip(expected.sub_seed.iter()) {
        diff |= a ^ b;
    }
    if diff != 0 {
        return Err(
            "existing SIP-0003 sub-seed wallet does not match the provided sub-seed token"
                .to_string(),
        );
    }
    Ok(())
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeOpenOrInitSubSeed(
    mut env: JNIEnv,
    _class: JClass,
    wallet_dir: JString,
    network: JString,
    sub_seed_token: JString,
    passphrase: JString,
    default_soft_cap_grains: jlong,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<EcashSnapshotDto, String> {
        let dir_str = get_req_string(&mut env, wallet_dir, "walletDir")?;
        let net_str = get_req_string(&mut env, network, "network")?;
        let token_str = get_req_string(&mut env, sub_seed_token, "subSeedToken")?;
        let pass_opt = get_opt_string(&mut env, passphrase)?;
        let cap_opt = if default_soft_cap_grains > 0 {
            Some(default_soft_cap_grains as u64)
        } else {
            None
        };

        let net = parse_network(&net_str)?;
        let dir = PathBuf::from(&dir_str);
        let trimmed_token = token_str.trim();
        let decoded = decode_sub_seed_token(trimmed_token)
            .map_err(|e| format!("invalid SIP-0003 sub-seed token: {e}"))?;

        let mut guard = ACTIVE_ECASH
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());

        if let Some(existing) = guard.as_ref() {
            if existing.wallet_dir == dir && existing.network == net {
                verify_opened_sub_seed(&existing.wallet, &decoded)?;
                return Ok(build_snapshot(&existing.wallet));
            }
        }

        let store = WalletStore::new(&dir, pass_opt.clone());
        let wallet = if store.exists() {
            let opened = Wallet::open(&dir, net, pass_opt).map_err(|e| format_wallet_error(&e))?;
            verify_opened_sub_seed(&opened, &decoded)?;
            opened
        } else {
            Wallet::from_sub_seed(&dir, net, trimmed_token, pass_opt, cap_opt)
                .map_err(|e| format_wallet_error(&e))?
        };

        let snap = build_snapshot(&wallet);
        *guard = Some(ActiveEcashSession {
            wallet_dir: dir,
            network: net,
            wallet,
        });
        Ok(snap)
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeOpenOrInitSubSeed"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeOpenOrInitSubSeed");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeConfirmNextSubSeedIndex(
    mut env: JNIEnv,
    _class: JClass,
    min_next_index: jint,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<EcashSnapshotDto, String> {
        if min_next_index <= 0 {
            return Err("sub-seed slot index must be >= 1".to_string());
        }
        with_active_wallet(|w| {
            w.confirm_next_subseed_index(min_next_index as u32)
                .map_err(|e| format_wallet_error(&e))?;
            Ok(build_snapshot(w))
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeConfirmNextSubSeedIndex"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeConfirmNextSubSeedIndex");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeProvisionNextSubSeed(
    mut env: JNIEnv,
    _class: JClass,
    label: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<ProvisionSubSeedResultDto, String> {
        let label_opt = get_opt_string(&mut env, label)?;
        with_active_wallet(|w| {
            let (idx, token) = w
                .provision_next_sub_seed(label_opt)
                .map_err(|e| format_wallet_error(&e))?;
            Ok(ProvisionSubSeedResultDto {
                subseed_index: idx,
                token: token.to_string(),
                snapshot: build_snapshot(w),
            })
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeProvisionNextSubSeed"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeProvisionNextSubSeed");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeDeriveSubSeedToken(
    mut env: JNIEnv,
    _class: JClass,
    subseed_index: jint,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<ProvisionSubSeedResultDto, String> {
        if subseed_index <= 0 {
            return Err("sub-seed slot index must be >= 1".to_string());
        }
        let idx = subseed_index as u32;
        with_active_wallet(|w| {
            let token = w
                .derive_sub_seed_token(idx)
                .map_err(|e| format_wallet_error(&e))?;
            Ok(ProvisionSubSeedResultDto {
                subseed_index: idx,
                token: token.to_string(),
                snapshot: build_snapshot(w),
            })
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeDeriveSubSeedToken"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeDeriveSubSeedToken");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeSetSubSeedStatus(
    mut env: JNIEnv,
    _class: JClass,
    subseed_index: jint,
    status: JString,
    label: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<EcashSnapshotDto, String> {
        if subseed_index <= 0 {
            return Err("sub-seed slot index must be >= 1".to_string());
        }
        let status_str = get_req_string(&mut env, status, "status")?;
        let parsed_status = parse_subseed_status(&status_str)?;
        let label_opt = get_opt_string(&mut env, label)?;
        with_active_wallet(|w| {
            w.set_sub_seed_status(subseed_index as u32, parsed_status, label_opt)
                .map_err(|e| format_wallet_error(&e))?;
            Ok(build_snapshot(w))
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeSetSubSeedStatus"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeSetSubSeedStatus");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeSendP2pk(
    mut env: JNIEnv,
    _class: JClass,
    fed_id_hex: JString,
    amount_grains: jlong,
    receiver_pk_hex: JString,
    locktime_offset_secs: jlong,
    memo: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<SendResultDto, String> {
        let fed_str = get_req_string(&mut env, fed_id_hex, "fedIdHex")?;
        let receiver_str = get_req_string(&mut env, receiver_pk_hex, "receiverPkHex")?;
        let memo_str = get_opt_string(&mut env, memo)?.unwrap_or_default();
        if amount_grains <= 0 {
            return Err("send amount must be positive".to_string());
        }
        if locktime_offset_secs < 0 {
            return Err("locktime offset must be non-negative".to_string());
        }
        let fed_id = parse_hash32(&fed_str)?;
        let receiver_pk = parse_pk83(&receiver_str)?;
        let rt = runtime()?;
        with_active_wallet(|w| {
            let locktime = if locktime_offset_secs == 0 {
                0u64
            } else {
                let info = rt
                    .block_on(w.sync_federation(&fed_id))
                    .map_err(|e| format_wallet_error(&e))?;
                info.epoch_timestamp
                    .checked_add(locktime_offset_secs as u64)
                    .ok_or_else(|| "locktime timestamp overflow".to_string())?
            };
            let p2pk = P2pkLock {
                receiver_pk,
                locktime,
                refund_pk: w.sqisign_pubkey(),
            };
            let send_res: SendResult = rt
                .block_on(w.send_with_lock(
                    &fed_id,
                    amount_grains as u64,
                    &memo_str,
                    Some(LockDescriptor::P2pk(p2pk)),
                ))
                .map_err(|e| format_wallet_error(&e))?;
            let sent_id = if send_res.sent_id.is_empty() {
                send_res.swap.request_id.clone()
            } else {
                send_res.sent_id
            };
            Ok(SendResultDto {
                sent_id,
                token: send_res.token,
                amount_grains: send_res.amount_grains,
                fee_grains: send_res.fee_grains,
                change_grains: send_res.change_grains,
                snapshot: build_snapshot(w),
            })
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeSendP2pk"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeSendP2pk");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeSendHtlc(
    mut env: JNIEnv,
    _class: JClass,
    fed_id_hex: JString,
    amount_grains: jlong,
    hash_alg: JString,
    digest_hex: JString,
    receiver_pk_hex: JString,
    locktime_offset_secs: jlong,
    memo: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<SendResultDto, String> {
        let fed_str = get_req_string(&mut env, fed_id_hex, "fedIdHex")?;
        let alg_str = get_req_string(&mut env, hash_alg, "hashAlg")?;
        let digest_str = get_req_string(&mut env, digest_hex, "digestHex")?;
        let receiver_str = get_req_string(&mut env, receiver_pk_hex, "receiverPkHex")?;
        let memo_str = get_opt_string(&mut env, memo)?.unwrap_or_default();
        if amount_grains <= 0 {
            return Err("send amount must be positive".to_string());
        }
        if locktime_offset_secs <= 0 {
            return Err("HTLC locktime offset must be > 0 seconds".to_string());
        }
        let fed_id = parse_hash32(&fed_str)?;
        let digest = parse_hash32(&digest_str)?;
        let receiver_pk = parse_pk83(&receiver_str)?;
        let rt = runtime()?;
        with_active_wallet(|w| {
            let send_res: SendResult = match alg_str.trim().to_ascii_lowercase().as_str() {
                "sha256" | "htlc_sha256" | "0x03" => {
                    let (res, _lock) = rt
                        .block_on(w.htlc_create_sha256_note(
                            &fed_id,
                            amount_grains as u64,
                            digest,
                            receiver_pk,
                            locktime_offset_secs as u64,
                            &memo_str,
                        ))
                        .map_err(|e| format_wallet_error(&e))?;
                    res
                }
                "blake3" | "htlc" | "0x02" => {
                    let (res, _lock) = rt
                        .block_on(w.htlc_create_note(
                            &fed_id,
                            amount_grains as u64,
                            digest,
                            receiver_pk,
                            locktime_offset_secs as u64,
                            &memo_str,
                        ))
                        .map_err(|e| format_wallet_error(&e))?;
                    res
                }
                other => {
                    return Err(format!(
                        "unsupported HTLC hash algorithm '{other}' (expected sha256 or blake3)"
                    ));
                }
            };
            let sent_id = if send_res.sent_id.is_empty() {
                send_res.swap.request_id.clone()
            } else {
                send_res.sent_id
            };
            Ok(SendResultDto {
                sent_id,
                token: send_res.token,
                amount_grains: send_res.amount_grains,
                fee_grains: send_res.fee_grains,
                change_grains: send_res.change_grains,
                snapshot: build_snapshot(w),
            })
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeSendHtlc"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeSendHtlc");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeReceiveHtlcClaim(
    mut env: JNIEnv,
    _class: JClass,
    token_str: JString,
    preimage_hex: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<ReceiveResultDto, String> {
        let raw_token = get_req_string(&mut env, token_str, "tokenStr")?;
        let pre_str = get_req_string(&mut env, preimage_hex, "preimageHex")?;
        let preimage = parse_hash32(&pre_str)?;
        let rt = runtime()?;
        with_active_wallet(|w| {
            let (note, _swap) = rt
                .block_on(w.htlc_claim(raw_token.trim(), preimage))
                .map_err(|e| format_wallet_error(&e))?;
            Ok(ReceiveResultDto {
                fed_id: hex::encode(note.fed_id),
                amount_grains: note.amount,
                tree_id: note.tree_id,
                leaf_index: note.leaf_index,
                snapshot: build_snapshot(w),
            })
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeReceiveHtlcClaim"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeReceiveHtlcClaim");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeReceiveHtlcRefund(
    mut env: JNIEnv,
    _class: JClass,
    token_str: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<ReceiveResultDto, String> {
        let raw_token = get_req_string(&mut env, token_str, "tokenStr")?;
        let rt = runtime()?;
        with_active_wallet(|w| {
            let (note, _swap) = rt
                .block_on(w.htlc_refund(raw_token.trim()))
                .map_err(|e| format_wallet_error(&e))?;
            Ok(ReceiveResultDto {
                fed_id: hex::encode(note.fed_id),
                amount_grains: note.amount,
                tree_id: note.tree_id,
                leaf_index: note.leaf_index,
                snapshot: build_snapshot(w),
            })
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeReceiveHtlcRefund"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeReceiveHtlcRefund");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeCheckHtlcPreimage(
    mut env: JNIEnv,
    _class: JClass,
    token_str: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<HtlcPreimageStatusDto, String> {
        let raw_token = get_req_string(&mut env, token_str, "tokenStr")?;
        let rt = runtime()?;
        with_active_wallet(|w| {
            let status = rt
                .block_on(w.htlc_check_preimage(raw_token.trim()))
                .map_err(|e| format_wallet_error(&e))?;
            Ok(htlc_preimage_status_to_dto(status))
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeCheckHtlcPreimage"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeCheckHtlcPreimage");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeCheckSentHtlcPreimage(
    mut env: JNIEnv,
    _class: JClass,
    sent_id: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<HtlcPreimageStatusDto, String> {
        let raw_id = get_req_string(&mut env, sent_id, "sentId")?;
        let trimmed = raw_id.trim();
        if trimmed.is_empty() {
            return Err("missing required parameter 'sentId'".to_string());
        }
        let rt = runtime()?;
        with_active_wallet(|w| {
            let status = rt
                .block_on(w.htlc_check_sent_preimage(trimmed))
                .map_err(|e| format_wallet_error(&e))?;
            Ok(htlc_preimage_status_to_dto(status))
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeCheckSentHtlcPreimage"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeCheckSentHtlcPreimage");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativePrepareReceiveSecrets(
    mut env: JNIEnv,
    _class: JClass,
    fed_id_hex: JString,
    target_count: jint,
    prepared_dir: JString,
    network: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<PreparedReceiveStatusDto, String> {
        let fed_str = get_req_string(&mut env, fed_id_hex, "fedIdHex")?;
        let dir_str = get_req_string(&mut env, prepared_dir, "preparedDir")?;
        let net_str = get_req_string(&mut env, network, "network")?;
        if target_count <= 0 || (target_count as usize) > MAX_PREPARED_RECEIVE_SECRETS {
            return Err(format!(
                "targetCount must be between 1 and {MAX_PREPARED_RECEIVE_SECRETS}"
            ));
        }
        let fed_id = parse_hash32(&fed_str)?;
        let net = parse_network(&net_str)?;
        let bundle = with_active_wallet(|w| {
            w.prepare_receive_secrets(&fed_id, target_count as u32)
                .map_err(|e| format_wallet_error(&e))
        })?;
        let mut store = PreparedReceiveStore::open_or_create(&dir_str, net, None)
            .map_err(|e| format_wallet_error(&e))?;
        store
            .store_bundle(bundle)
            .map_err(|e| format_wallet_error(&e))?;
        Ok(build_prepared_status(&store, Path::new(&dir_str), Some(fed_id)))
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativePrepareReceiveSecrets"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativePrepareReceiveSecrets");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeGetPreparedReceiveStatus(
    mut env: JNIEnv,
    _class: JClass,
    prepared_dir: JString,
    network: JString,
    fed_id_hex: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<PreparedReceiveStatusDto, String> {
        let dir_str = get_req_string(&mut env, prepared_dir, "preparedDir")?;
        let net_str = get_req_string(&mut env, network, "network")?;
        let fed_opt = get_opt_string(&mut env, fed_id_hex)?;
        let net = parse_network(&net_str)?;
        let fed_id_opt = match fed_opt {
            Some(f) => Some(parse_hash32(&f)?),
            None => None,
        };
        let store = PreparedReceiveStore::open_or_create(&dir_str, net, None)
            .map_err(|e| format_wallet_error(&e))?;
        Ok(build_prepared_status(&store, Path::new(&dir_str), fed_id_opt))
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeGetPreparedReceiveStatus"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeGetPreparedReceiveStatus");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeReceivePrepared(
    mut env: JNIEnv,
    _class: JClass,
    prepared_dir: JString,
    network: JString,
    token_str: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<PreparedReceiveResultDto, String> {
        let dir_str = get_req_string(&mut env, prepared_dir, "preparedDir")?;
        let net_str = get_req_string(&mut env, network, "network")?;
        let raw_token = get_req_string(&mut env, token_str, "tokenStr")?;
        let net = parse_network(&net_str)?;
        let rt = runtime()?;
        let mut store = PreparedReceiveStore::open_or_create(&dir_str, net, None)
            .map_err(|e| format_wallet_error(&e))?;
        let receipt = rt
            .block_on(store.receive(raw_token.trim()))
            .map_err(|e| format_wallet_error(&e))?;
        let fed_id = receipt.note.fed_id;
        let remaining = store.available_secret_count(&fed_id, None);
        let pending_count = store.pending_receipts().len();
        Ok(PreparedReceiveResultDto {
            receipt_id: receipt.id,
            fed_id: hex::encode(fed_id),
            amount_grains: receipt.note.amount,
            tree_id: receipt.note.tree_id,
            leaf_index: receipt.note.leaf_index,
            remaining_available_count: remaining,
            pending_receipt_count: pending_count,
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeReceivePrepared"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeReceivePrepared");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeRecoverPreparedPending(
    mut env: JNIEnv,
    _class: JClass,
    prepared_dir: JString,
    network: JString,
    fed_id_hex: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<PreparedReceiveStatusDto, String> {
        let dir_str = get_req_string(&mut env, prepared_dir, "preparedDir")?;
        let net_str = get_req_string(&mut env, network, "network")?;
        let fed_opt = get_opt_string(&mut env, fed_id_hex)?;
        let net = parse_network(&net_str)?;
        let fed_id_opt = match fed_opt {
            Some(f) => Some(parse_hash32(&f)?),
            None => None,
        };
        let rt = runtime()?;
        let mut store = PreparedReceiveStore::open_or_create(&dir_str, net, None)
            .map_err(|e| format_wallet_error(&e))?;
        let _summary = rt
            .block_on(store.recover_pending())
            .map_err(|e| format_wallet_error(&e))?;
        Ok(build_prepared_status(&store, Path::new(&dir_str), fed_id_opt))
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeRecoverPreparedPending"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeRecoverPreparedPending");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_scruple_wallet_ecash_EcashNative_nativeAbsorbPreparedReceipts(
    mut env: JNIEnv,
    _class: JClass,
    prepared_dir: JString,
    network: JString,
) -> jstring {
    let result = panic::catch_unwind(panic::AssertUnwindSafe(|| -> Result<AbsorbPreparedResultDto, String> {
        let dir_str = get_req_string(&mut env, prepared_dir, "preparedDir")?;
        let net_str = get_req_string(&mut env, network, "network")?;
        let net = parse_network(&net_str)?;
        let rt = runtime()?;

        let mut store = PreparedReceiveStore::open_or_create(&dir_str, net, None)
            .map_err(|e| format_wallet_error(&e))?;
        // Recover any interrupted prepared WAL entries best-effort before absorbing receipts.
        let _ = rt.block_on(store.recover_pending());
        let receipts = store.pending_receipts();
        if receipts.is_empty() {
            let snap = with_active_wallet(|w| Ok(build_snapshot(w)))?;
            return Ok(AbsorbPreparedResultDto {
                imported_count: 0,
                total_imported_grains: 0,
                acknowledged_count: 0,
                imported_receipts: Vec::new(),
                snapshot: snap,
            });
        }

        let (imported_count, total_imported_grains, ack_ids, imported_receipts, snap) = with_active_wallet(|w| {
            let imported = rt
                .block_on(w.import_prepared_receives(&receipts))
                .map_err(|e| format_wallet_error(&e))?;
            let mut newly_imported = 0usize;
            let mut grains = 0u64;
            let mut ids = Vec::with_capacity(receipts.len());
            let mut rec_dtos = Vec::new();
            for (receipt, (note, inserted)) in receipts.iter().zip(imported.into_iter()) {
                ids.push(receipt.id.clone());
                if inserted {
                    newly_imported += 1;
                    grains = grains.saturating_add(note.amount);
                    rec_dtos.push(ImportedPreparedReceiptDto {
                        receipt_id: receipt.id.clone(),
                        fed_id: hex::encode(note.fed_id),
                        amount_grains: note.amount,
                    });
                }
            }
            Ok((newly_imported, grains, ids, rec_dtos, build_snapshot(w)))
        })?;

        let acknowledged_count = store
            .acknowledge_imported(&ack_ids)
            .map_err(|e| format_wallet_error(&e))?;

        Ok(AbsorbPreparedResultDto {
            imported_count,
            total_imported_grains,
            acknowledged_count,
            imported_receipts,
            snapshot: snap,
        })
    }));

    match result {
        Ok(res) => return_json_or_throw(&mut env, res, "nativeAbsorbPreparedReceipts"),
        Err(_) => {
            throw_runtime_exception(&mut env, "native panic in nativeAbsorbPreparedReceipts");
            std::ptr::null_mut()
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::BTreeMap;
    use scruple_cash_core::{
        CustodyConfig, FeePolicy, FederationInfo, L1Policy, MintLimits, TreesInfo,
    };
    use scruple_cash_wallet::{
        FederationRecord, PendingMeltRecord, PendingMintQuoteRecord, PendingOutputNote,
        PendingReceiveMode, PendingReceiveRecord, PendingSendRecord, SentTokenRecord, WalletNote,
    };

    fn dummy_fed_record(fed_id: Hash32, url: &str) -> FederationRecord {
        FederationRecord {
            info: FederationInfo {
                federation_id: fed_id,
                network: Network::Testnet,
                suite_id: 1,
                status: FederationStatus::Active,
                migration_target_fed_id: None,
                migration_deadline_unix: None,
                custody: CustodyConfig {
                    mode: CustodyMode::SingleNodeDev,
                    threshold: 1,
                    guardians_total: 1,
                    guardians: vec![],
                    cold_vault_addrs: vec![],
                    hot_pool_addrs: vec![],
                    hot_pool_cap_grains: 0,
                    hot_hourly_rate_limit_grains: 0,
                    hot_daily_rate_limit_grains: 0,
                    hot_refill_threshold_grains: 0,
                },
                trees: TreesInfo {
                    active_tree_id: 0,
                    retired_trees: vec![],
                },
                fees: FeePolicy {
                    swap_fee_grains: 1,
                    min_melt_fee_reserve_grains: 5_000,
                },
                limits: MintLimits {
                    min_mint_grains: 5_000,
                    max_mint_grains: 100_000_000_000,
                    min_melt_grains: 5_000,
                    max_melt_grains: 50_000_000_000,
                    max_stark_proof_bytes: 1_000_000,
                    max_total_deposits_grains: None,
                },
                l1_policy: L1Policy {
                    standard_confirmations: 6,
                    fast_confirmations: None,
                    fast_mint_max_grains: 0,
                    melt_batch_interval_secs: 120,
                    melt_timeout_secs: 3600,
                    late_deposit_monitor_secs: 86400,
                },
                epoch_id: 1,
                epoch_timestamp: 1_700_000_000,
                bft_epoch_seq: None,
                supported_lock_tags: vec![LOCK_TAG_P2PK, LOCK_TAG_HTLC, LOCK_TAG_HTLC_SHA256],
                htlc_preimage_disclosure: true,
            },
            guardian_urls: vec![url.to_string()],
            soft_balance_cap_grains: 10_000_000_000,
            cached_subtrees: BTreeMap::new(),
            last_attested_epoch_id: 0,
            last_attested_epoch_timestamp: 0,
        }
    }

    #[test]
    fn remove_federation_clears_balance_and_pending_state_while_preserving_counters_and_other_mints() {
        let unique = format!(
            "scruple-ecash-remove-test-{}-{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        );
        let dir = std::env::temp_dir().join(unique);
        let (mut wallet, _mnemonic) = Wallet::init(&dir, Network::Testnet, None, None).unwrap();

        let fed_a: Hash32 = [0x11u8; 32];
        let fed_b: Hash32 = [0x22u8; 32];
        let fed_a_hex = hex::encode(fed_a);
        let fed_b_hex = hex::encode(fed_b);

        {
            let data = wallet.data_mut();
            data.federations
                .insert(fed_a_hex.clone(), dummy_fed_record(fed_a, "https://a.mint"));
            data.federations
                .insert(fed_b_hex.clone(), dummy_fed_record(fed_b, "https://b.mint"));

            // Advance HD counter, send counter, and mint claim counter for fed_a to verify monotonicity is preserved after removal
            assert_eq!(data.counters.allocate_next(&fed_a, 0).unwrap(), 0);
            assert_eq!(data.counters.allocate_next(&fed_a, 0).unwrap(), 1);
            assert_eq!(data.send_counters.allocate_next(&fed_a, 0).unwrap(), 0);
            assert_eq!(data.send_counters.allocate_next(&fed_a, 0).unwrap(), 1);
            data.mint_claim_counters.insert(fed_a_hex.clone(), 7);

            // Unspent + pending melt notes on fed_a, and unspent note on fed_b
            data.notes.push(WalletNote {
                id: "note_a1".into(),
                fed_id: fed_a,
                tree_id: 0,
                leaf_index: 0,
                amount: 500_000,
                lock_hash: BEARER_LOCK_HASH,
                lock_desc: None,
                secret: [0xaa; 32],
                hd_counter: Some(0),
                state: WalletNoteState::Unspent,
                cached_path: None,
                cached_anchor_root: None,
            });
            data.notes.push(WalletNote {
                id: "note_a2".into(),
                fed_id: fed_a,
                tree_id: 0,
                leaf_index: 1,
                amount: 300_000,
                lock_hash: BEARER_LOCK_HASH,
                lock_desc: None,
                secret: [0xab; 32],
                hd_counter: Some(1),
                state: WalletNoteState::PendingMelt {
                    quote_id: "mlq_a".into(),
                },
                cached_path: None,
                cached_anchor_root: None,
            });
            data.notes.push(WalletNote {
                id: "note_b1".into(),
                fed_id: fed_b,
                tree_id: 0,
                leaf_index: 0,
                amount: 900_000,
                lock_hash: BEARER_LOCK_HASH,
                lock_desc: None,
                secret: [0xbb; 32],
                hd_counter: Some(0),
                state: WalletNoteState::Unspent,
                cached_path: None,
                cached_anchor_root: None,
            });

            // Pending mint quote on fed_a
            data.pending_mint_quotes.insert(
                "mq_a".into(),
                PendingMintQuoteRecord {
                    fed_id: fed_a,
                    quote: MintQuote {
                        quote_id: "mq_a".into(),
                        address: "txsl1qtest".into(),
                        amount_grains: 100_000,
                        credited_grains: 0,
                        confirmations: 1,
                        required_confirmations: 6,
                        state: MintQuoteState::SeenMempool,
                        expiry_unix: 2_000_000_000,
                        monitor_until_unix: 2_000_086_400,
                        l1_txid: None,
                        claim_pubkey: None,
                        guardian_sigs: vec![],
                        additional_quote_ids: vec![],
                    },
                    allocated_counter: Some((0, 2)),
                    claim_key_index: None,
                },
            );

            // Pending melt with returning change on fed_a
            data.pending_melts.insert(
                "mlq_a".into(),
                PendingMeltRecord {
                    quote_id: "mlq_a".into(),
                    request_id: "req_a".into(),
                    fed_id: fed_a,
                    in_tree_id: 0,
                    out_tree_id: 0,
                    target_address: "txsl1qdest".into(),
                    amount_grains: 150_000,
                    fee_reserve_grains: 5_000,
                    input_note_ids: vec!["note_a2".into()],
                    input_nullifiers: vec![[0x01; 32]],
                    pending_change_notes: vec![PendingOutputNote {
                        fed_id: fed_a,
                        tree_id: 0,
                        amount: 145_000,
                        lock_hash: BEARER_LOCK_HASH,
                        secret: [0xcc; 32],
                        hd_counter: 3,
                    }],
                    pending_refund_note: None,
                    refund_note_id: None,
                    refund_lock_hash: None,
                    refund_recovery_hint: None,
                    out_commitments: vec![],
                    bind_digest: [0u8; 32],
                    recovery_hints: vec![],
                    submitted: true,
                    state: MeltState::Pending,
                    l1_txid: None,
                },
            );

            // Pending send on fed_a
            data.pending_sends.insert(
                "send_a".into(),
                PendingSendRecord {
                    request_id: "send_a".into(),
                    fed_id: fed_a,
                    suite_id: 1,
                    gateway_url: "https://a.mint".into(),
                    in_tree_id: 0,
                    out_tree_id: 0,
                    input_note_ids: vec![],
                    input_nullifiers: vec![],
                    change_counter: None,
                    change_amount: 0,
                    recipient_secret: [0xdd; 32],
                    recipient_send_counter: Some(0),
                    recipient_amount: 50_000,
                    recipient_lock_desc: None,
                    out_commitments: vec![],
                    bind_digest: [0u8; 32],
                    recovery_hints: vec![],
                    fee_grains: 1,
                    memo: String::new(),
                },
            );

            // Sent tokens on fed_a and fed_b
            data.sent_tokens.insert(
                "sent_a".into(),
                SentTokenRecord {
                    id: "sent_a".into(),
                    fed_id: fed_a,
                    tree_id: 0,
                    leaf_index: 10,
                    amount_grains: 75_000,
                    fee_grains: 1,
                    memo: "coffee".into(),
                    token: "scashAsent_a".into(),
                    nullifier: [0x12; 32],
                    created_unix: 1_700_000_100,
                    state: SentTokenState::Unclaimed,
                    send_counter: Some(1),
                    has_lock_descriptor: false,
                },
            );
            data.sent_tokens.insert(
                "sent_b".into(),
                SentTokenRecord {
                    id: "sent_b".into(),
                    fed_id: fed_b,
                    tree_id: 0,
                    leaf_index: 11,
                    amount_grains: 40_000,
                    fee_grains: 1,
                    memo: "tea".into(),
                    token: "scashAsent_b".into(),
                    nullifier: [0x23; 32],
                    created_unix: 1_700_000_200,
                    state: SentTokenState::Unclaimed,
                    send_counter: Some(0),
                    has_lock_descriptor: false,
                },
            );

            // Pending receive on fed_a and fed_b
            data.pending_receives.insert(
                format!("{fed_a_hex}:0:{}", hex::encode([0xee; 32])),
                PendingReceiveRecord {
                    out_tree_id: 0,
                    hd_counter: 4,
                    request_id: "rx_a".into(),
                    token_str: "scashAtest".into(),
                    fee_grains: 1,
                    out_amount: 49_999,
                    out_commitments: vec![],
                    bind_digest: None,
                    recovery_hints: vec![],
                    mode: PendingReceiveMode::Plain,
                },
            );
            data.pending_receives.insert(
                format!("{fed_b_hex}:0:{}", hex::encode([0xff; 32])),
                PendingReceiveRecord {
                    out_tree_id: 0,
                    hd_counter: 1,
                    request_id: "rx_b".into(),
                    token_str: "scashBtest".into(),
                    fee_grains: 1,
                    out_amount: 49_999,
                    out_commitments: vec![],
                    bind_digest: None,
                    recovery_hints: vec![],
                    mode: PendingReceiveMode::Plain,
                },
            );
        }
        wallet.save().unwrap();

        // Remove fed_a even though it has unspent balance, pending melt, pending change, pending quote, pending send, and pending receive!
        let snap = remove_federation_in_wallet(&mut wallet, fed_a).unwrap();
        assert_eq!(snap.federations.len(), 1);
        assert_eq!(snap.federations[0].federation_id, fed_b_hex);
        assert_eq!(snap.total_unspent_grains, 900_000);
        assert_eq!(snap.total_pending_melt_grains, 0);
        assert_eq!(snap.total_pending_change_grains, 0);
        assert_eq!(snap.total_pending_withdrawal_grains, 0);
        assert_eq!(snap.total_unclaimed_sent_grains, 40_000);
        assert_eq!(snap.notes.len(), 1);
        assert_eq!(snap.notes[0].id, "note_b1");
        assert!(snap.pending_mint_quotes.is_empty());
        assert!(snap.pending_melts.is_empty());
        assert!(snap.pending_sends.is_empty());
        assert_eq!(snap.sent_tokens.len(), 1);
        assert_eq!(snap.sent_tokens[0].id, "sent_b");
        assert_eq!(snap.pending_receive_count, 1);

        // Reopen from disk to confirm atomic persistence & preserved counters
        let reopened = Wallet::open(&dir, Network::Testnet, None).unwrap();
        assert!(!reopened.data().federations.contains_key(&fed_a_hex));
        assert!(reopened.data().federations.contains_key(&fed_b_hex));
        assert!(reopened.data().pending_sends.is_empty());
        assert_eq!(reopened.data().sent_tokens.len(), 1);
        assert!(reopened.data().sent_tokens.contains_key("sent_b"));
        assert_eq!(reopened.data().pending_receives.len(), 1);
        assert_eq!(reopened.data().counters.peek(&fed_a, 0), 2);
        assert_eq!(reopened.data().send_counters.peek(&fed_a, 0), 2);
        assert_eq!(
            reopened.data().mint_claim_counters.get(&fed_a_hex).copied(),
            Some(7)
        );

        // Removing again returns an error
        assert!(remove_federation_in_wallet(&mut wallet, fed_a).is_err());

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn build_snapshot_exposes_sent_tokens_pending_sends_and_never_leaks_mnemonic() {
        let unique = format!(
            "scruple-ecash-snapshot-sent-test-{}-{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        );
        let dir = std::env::temp_dir().join(unique);
        let (mut wallet, mnemonic) = Wallet::init(&dir, Network::Testnet, None, None).unwrap();
        let fed_id: Hash32 = [0x44u8; 32];
        let fed_hex = hex::encode(fed_id);

        {
            let data = wallet.data_mut();
            data.federations
                .insert(fed_hex.clone(), dummy_fed_record(fed_id, "https://sent.mint"));
            data.notes.push(WalletNote {
                id: "note_pending_send".into(),
                fed_id,
                tree_id: 0,
                leaf_index: 0,
                amount: 100_000,
                lock_hash: BEARER_LOCK_HASH,
                lock_desc: None,
                secret: [0xaa; 32],
                hd_counter: Some(0),
                state: WalletNoteState::PendingSend {
                    request_id: "ps_1".into(),
                },
                cached_path: None,
                cached_anchor_root: None,
            });
            data.pending_sends.insert(
                "ps_1".into(),
                PendingSendRecord {
                    request_id: "ps_1".into(),
                    fed_id,
                    suite_id: 1,
                    gateway_url: "https://sent.mint".into(),
                    in_tree_id: 0,
                    out_tree_id: 0,
                    input_note_ids: vec!["note_pending_send".into()],
                    input_nullifiers: vec![[0x01; 32]],
                    change_counter: Some(1),
                    change_amount: 49_999,
                    recipient_secret: [0xbb; 32],
                    recipient_send_counter: Some(0),
                    recipient_amount: 50_000,
                    recipient_lock_desc: None,
                    out_commitments: vec![],
                    bind_digest: [0u8; 32],
                    recovery_hints: vec![],
                    fee_grains: 1,
                    memo: "in-flight".into(),
                },
            );
            data.sent_tokens.insert(
                "st_old_claimed".into(),
                SentTokenRecord {
                    id: "st_old_claimed".into(),
                    fed_id,
                    tree_id: 0,
                    leaf_index: 1,
                    amount_grains: 25_000,
                    fee_grains: 1,
                    memo: "old".into(),
                    token: "scashAold".into(),
                    nullifier: [0x11; 32],
                    created_unix: 1_700_000_100,
                    state: SentTokenState::ClaimedByRecipient,
                    send_counter: Some(0),
                    has_lock_descriptor: false,
                },
            );
            data.sent_tokens.insert(
                "st_mid_reclaimed".into(),
                SentTokenRecord {
                    id: "st_mid_reclaimed".into(),
                    fed_id,
                    tree_id: 0,
                    leaf_index: 2,
                    amount_grains: 30_000,
                    fee_grains: 1,
                    memo: "reclaimed".into(),
                    token: "scashAmid".into(),
                    nullifier: [0x22; 32],
                    created_unix: 1_700_000_200,
                    state: SentTokenState::ReclaimedBySelf,
                    send_counter: Some(1),
                    has_lock_descriptor: false,
                },
            );
            data.sent_tokens.insert(
                "st_new_unclaimed".into(),
                SentTokenRecord {
                    id: "st_new_unclaimed".into(),
                    fed_id,
                    tree_id: 0,
                    leaf_index: 3,
                    amount_grains: 45_000,
                    fee_grains: 1,
                    memo: "latest".into(),
                    token: "scashAnew".into(),
                    nullifier: [0x33; 32],
                    created_unix: 1_700_000_300,
                    state: SentTokenState::Unclaimed,
                    send_counter: Some(2),
                    has_lock_descriptor: true,
                },
            );
        }

        let snap = build_snapshot(&wallet);
        assert_eq!(snap.total_pending_send_grains, 100_000);
        assert_eq!(snap.total_unclaimed_sent_grains, 45_000);
        assert_eq!(snap.federations[0].pending_send_grains, 100_000);
        assert_eq!(snap.federations[0].unclaimed_sent_grains, 45_000);
        assert_eq!(snap.pending_sends.len(), 1);
        assert_eq!(snap.pending_sends[0].request_id, "ps_1");
        assert_eq!(snap.pending_sends[0].amount_grains, 50_000);
        assert_eq!(snap.pending_sends[0].change_grains, 49_999);
        assert_eq!(snap.pending_sends[0].memo, "in-flight");

        // Sent tokens ordered newest first with exact wire state strings
        let ids_and_states: Vec<(&str, &str, bool)> = snap
            .sent_tokens
            .iter()
            .map(|t| (t.id.as_str(), t.state.as_str(), t.has_lock_descriptor))
            .collect();
        assert_eq!(
            ids_and_states,
            vec![
                ("st_new_unclaimed", "UNCLAIMED", true),
                ("st_mid_reclaimed", "RECLAIMED", false),
                ("st_old_claimed", "CLAIMED", false),
            ]
        );

        // Snapshot JSON must NEVER contain the wallet mnemonic
        let json = serde_json::to_string(&snap).unwrap();
        assert!(!json.contains(&mnemonic));
        assert!(!json.contains("mnemonic"));

        // Dismiss refuses Unclaimed and succeeds for terminal states
        assert!(wallet.dismiss_sent_token("st_new_unclaimed").is_err());
        assert_eq!(wallet.dismiss_sent_token("st_old_claimed").unwrap(), true);
        assert_eq!(wallet.dismiss_sent_token("st_mid_reclaimed").unwrap(), true);
        assert_eq!(wallet.dismiss_sent_token("st_missing").unwrap(), false);
        let snap_after = build_snapshot(&wallet);
        assert_eq!(snap_after.sent_tokens.len(), 1);
        assert_eq!(snap_after.sent_tokens[0].id, "st_new_unclaimed");

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn build_snapshot_sorts_pending_mint_quotes_newest_first_with_random_ids() {
        let unique = format!(
            "scruple-ecash-quote-sort-test-{}-{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        );
        let dir = std::env::temp_dir().join(unique);
        let (mut wallet, _mnemonic) = Wallet::init(&dir, Network::Testnet, None, None).unwrap();
        let fed_id: Hash32 = [0x33u8; 32];
        let fed_hex = hex::encode(fed_id);

        let make_rec = |quote_id: &str, expiry_unix: u64, claim_key_index: Option<u32>| {
            PendingMintQuoteRecord {
                fed_id,
                quote: MintQuote {
                    quote_id: quote_id.into(),
                    address: "txsl1qtest".into(),
                    amount_grains: 50_000,
                    credited_grains: 0,
                    confirmations: 0,
                    required_confirmations: 6,
                    state: MintQuoteState::Unpaid,
                    expiry_unix,
                    monitor_until_unix: expiry_unix + 86_400,
                    l1_txid: None,
                    claim_pubkey: Some([0x11u8; 83]),
                    guardian_sigs: vec![],
                    additional_quote_ids: vec![],
                },
                allocated_counter: None,
                claim_key_index,
            }
        };

        {
            let data = wallet.data_mut();
            data.federations
                .insert(fed_hex, dummy_fed_record(fed_id, "https://a.mint"));
            // Lexicographical quote_id order deliberately disagrees with chronological order.
            data.pending_mint_quotes.insert(
                "mq_ffffffffffffffffffffffffffffffff".into(),
                make_rec(
                    "mq_ffffffffffffffffffffffffffffffff",
                    1_700_000_100,
                    Some(0),
                ),
            );
            data.pending_mint_quotes.insert(
                "mq_00000000000000000000000000000001".into(),
                make_rec(
                    "mq_00000000000000000000000000000001",
                    1_700_000_300,
                    Some(2),
                ),
            );
            data.pending_mint_quotes.insert(
                "mq_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa".into(),
                make_rec(
                    "mq_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                    1_700_000_300,
                    Some(1),
                ),
            );
            data.pending_mint_quotes.insert(
                "mq_55555555555555555555555555555555".into(),
                make_rec("mq_55555555555555555555555555555555", 1_700_000_200, None),
            );
        }

        let snap = build_snapshot(&wallet);
        let ids: Vec<&str> = snap
            .pending_mint_quotes
            .iter()
            .map(|q| q.quote_id.as_str())
            .collect();
        assert_eq!(
            ids,
            vec![
                "mq_00000000000000000000000000000001", // expiry 300, claim_key_index 2
                "mq_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", // expiry 300, claim_key_index 1
                "mq_55555555555555555555555555555555", // expiry 200, legacy None
                "mq_ffffffffffffffffffffffffffffffff", // expiry 100, claim_key_index 0
            ]
        );

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn format_wallet_error_maps_mint_auth_and_legacy_quote_errors_cleanly() {
        let auth_err = WalletError::Api {
            status: 401,
            code: 1007,
            detail: "MINT_AUTH_FAILED: invalid claim signature".into(),
        };
        let auth_msg = format_wallet_error(&auth_err);
        assert!(auth_msg.contains("401") && auth_msg.contains("1007"));
        assert!(auth_msg.contains("missing or invalid claim signature"));
        assert!(auth_msg.contains("different wallet or recovery phrase"));

        // Non-1007 HTTP 401 (e.g., generic unauthorized code 1000) must NOT be misclassified
        // as MINT_AUTH_FAILED.
        let other_401 = WalletError::Api {
            status: 401,
            code: 1000,
            detail: "unauthorized".into(),
        };
        let other_401_msg = format_wallet_error(&other_401);
        assert_eq!(other_401_msg, other_401.to_string());
        assert!(!other_401_msg.contains("Deposit claim authorization failed"));

        let non_401_1007 = WalletError::Api {
            status: 400,
            code: 1007,
            detail: "bad request".into(),
        };
        assert_eq!(format_wallet_error(&non_401_1007), non_401_1007.to_string());

        let legacy_err = WalletError::InvalidResponse(
            "mint quote mq_legacy has no bound claim_pubkey and cannot be minted".into(),
        );
        let legacy_msg = format_wallet_error(&legacy_err);
        assert!(legacy_msg.contains("before the mint security upgrade"));
        assert!(legacy_msg.contains("mint operator"));

        let other_invalid_resp = WalletError::InvalidResponse("unexpected gateway payload".into());
        assert_eq!(
            format_wallet_error(&other_invalid_resp),
            other_invalid_resp.to_string()
        );

        let owner_err = WalletError::InvalidArgument(
            "wallet does not own the SQIsign claim_pubkey bound to mint quote mq_other".into(),
        );
        let owner_msg = format_wallet_error(&owner_err);
        assert!(owner_msg.contains("does not own this deposit quote"));

        let other_invalid_arg = WalletError::InvalidArgument("mint amount below dust floor".into());
        assert_eq!(
            format_wallet_error(&other_invalid_arg),
            other_invalid_arg.to_string()
        );

        let other_err = WalletError::Timeout("timed out".into());
        assert_eq!(format_wallet_error(&other_err), other_err.to_string());

        let locked_err = WalletError::UnlockRequired {
            reason: UnlockRequiredReason::LockedToken,
            detail: "HTLC".into(),
        };
        assert!(format_wallet_error(&locked_err).starts_with("UNLOCK_REQUIRED:LOCKED_TOKEN:"));
    }

    #[test]
    fn subseed_provisioning_status_and_isolated_subseed_wallet_snapshot() {
        let unique = format!(
            "scruple-ecash-subseed-test-{}-{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        );
        let root_dir = std::env::temp_dir().join(&unique);
        let primary_dir = root_dir.join("primary");
        let sub_dir = root_dir.join("sub1");

        let (mut primary, mnemonic) = Wallet::init(&primary_dir, Network::Testnet, None, None).unwrap();
        let snap0 = build_snapshot(&primary);
        assert!(!snap0.is_sub_seed);
        assert_eq!(snap0.subseed_index, None);
        assert!(snap0.subseed_allocation_confirmed);
        assert_eq!(snap0.next_subseed_index, 1);

        let (idx1, token1) = primary
            .provision_next_sub_seed(Some("Android Phone".into()))
            .unwrap();
        assert_eq!(idx1, 1);
        assert!(token1.starts_with("xslsubA"));

        primary
            .set_sub_seed_status(1, SubSeedSlotStatus::Retired, None)
            .unwrap();
        // Cannot reactivate retired slot (SIP-0003 §3.5 monotonic status)
        assert!(primary
            .set_sub_seed_status(1, SubSeedSlotStatus::Active, None)
            .is_err());

        let snap1 = build_snapshot(&primary);
        assert_eq!(snap1.next_subseed_index, 2);
        assert_eq!(snap1.provisioned_subseeds.len(), 1);
        assert_eq!(snap1.provisioned_subseeds[0].subseed_index, 1);
        assert_eq!(snap1.provisioned_subseeds[0].label, "Android Phone");
        assert_eq!(snap1.provisioned_subseeds[0].status, "RETIRED");
        let snap1_json = serde_json::to_string(&snap1).unwrap();
        assert!(!snap1_json.contains(token1.as_str()));
        assert!(!snap1_json.contains(&mnemonic));

        // Open isolated sub-seed wallet from token1
        let sub_wallet =
            Wallet::from_sub_seed(&sub_dir, Network::Testnet, &token1, None, None).unwrap();
        assert!(sub_wallet.is_sub_seed());
        assert_eq!(sub_wallet.subseed_index(), Some(1));
        assert!(sub_wallet.mnemonic_opt().is_none());
        let sub_snap = build_snapshot(&sub_wallet);
        assert!(sub_snap.is_sub_seed);
        assert_eq!(sub_snap.subseed_index, Some(1));
        assert!(!sub_snap.subseed_allocation_confirmed);

        let _ = std::fs::remove_dir_all(&root_dir);
    }

    #[test]
    fn extract_lock_meta_identifies_p2pk_blake3_htlc_and_sha256_htlc() {
        use scruple_cash_core::{HtlcLock, HtlcSha256Lock};

        let rx_pk = [0x11u8; PK_LEN];
        let rf_pk = [0x22u8; PK_LEN];
        let digest = [0x33u8; 32];

        let p2pk_bytes = LockDescriptor::P2pk(P2pkLock {
            receiver_pk: rx_pk,
            locktime: 1_800_000_000,
            refund_pk: rf_pk,
        })
        .to_bytes();
        let m1 = extract_lock_meta(Some(&p2pk_bytes));
        assert_eq!(m1.lock_type.as_deref(), Some("p2pk"));
        assert_eq!(m1.lock_tag, Some(LOCK_TAG_P2PK));
        assert_eq!(m1.locktime, Some(1_800_000_000));
        assert_eq!(m1.htlc_digest_hex, None);

        let b3_bytes = LockDescriptor::Htlc(HtlcLock {
            htlc_digest: digest,
            receiver_pk: rx_pk,
            locktime: 1_800_003_600,
            refund_pk: rf_pk,
        })
        .to_bytes();
        let m2 = extract_lock_meta(Some(&b3_bytes));
        assert_eq!(m2.lock_type.as_deref(), Some("htlc"));
        assert_eq!(m2.lock_tag, Some(LOCK_TAG_HTLC));
        assert_eq!(m2.htlc_digest_hex.as_deref(), Some(hex::encode(digest).as_str()));

        let sha_bytes = LockDescriptor::HtlcSha256(HtlcSha256Lock {
            htlc_digest: digest,
            receiver_pk: rx_pk,
            locktime: 1_800_007_200,
            refund_pk: rf_pk,
        })
        .to_bytes();
        let m3 = extract_lock_meta(Some(&sha_bytes));
        assert_eq!(m3.lock_type.as_deref(), Some("htlc_sha256"));
        assert_eq!(m3.lock_tag, Some(LOCK_TAG_HTLC_SHA256));
        assert_eq!(m3.htlc_digest_hex.as_deref(), Some(hex::encode(digest).as_str()));
        assert_eq!(m3.locktime, Some(1_800_007_200));
    }

    #[test]
    fn prepared_receive_secrets_store_and_status_work_end_to_end() {
        let unique = format!(
            "scruple-ecash-prepared-test-{}-{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        );
        let root_dir = std::env::temp_dir().join(&unique);
        let wallet_dir = root_dir.join("wallet");
        let prep_dir = root_dir.join("prepared");

        let (mut wallet, _mnemonic) = Wallet::init(&wallet_dir, Network::Testnet, None, None).unwrap();
        let (cold_pk, _) = scruple_cash_core::generate_keypair_from_seed([0x01u8; 32]);
        let (hot_pk, _) = scruple_cash_core::generate_keypair_from_seed([0x02u8; 32]);
        let guardian = scruple_cash_core::GuardianDescriptor {
            guardian_id: 0,
            name: "g0".into(),
            url: "https://prep.mint".into(),
            mldsa65_pk: vec![0x42u8; 1952],
            cold_master_pk: cold_pk,
            hot_master_pk: hot_pk,
        };
        let mut fed_rec = dummy_fed_record([0x55u8; 32], "https://prep.mint");
        fed_rec.info.custody.guardians = vec![guardian];
        // Compute genuine federation_id so PreparedReceiveBundle::validate() passes!
        let real_fed_id = scruple_cash_core::compute_federation_id(
            fed_rec.info.custody.threshold,
            fed_rec.info.custody.guardians_total,
            fed_rec.info.suite_id,
            &fed_rec.info.custody.guardians,
        )
        .unwrap();
        fed_rec.info.federation_id = real_fed_id;
        wallet
            .data_mut()
            .federations
            .insert(hex::encode(real_fed_id), fed_rec);
        wallet.save().unwrap();

        let bundle = wallet.prepare_receive_secrets(&real_fed_id, 6).unwrap();
        assert_eq!(bundle.secrets.len(), 6);

        let mut store = PreparedReceiveStore::open_or_create(&prep_dir, Network::Testnet, None).unwrap();
        let added = store.store_bundle(bundle).unwrap();
        assert_eq!(added, 6);

        let status = build_prepared_status(&store, &prep_dir, Some(real_fed_id));
        assert_eq!(status.available_secret_count, 6);
        assert_eq!(status.pending_receipt_count, 0);
        assert_eq!(status.pending_wal_count, 0);

        // Locked status query (fed_id_opt = None) MUST aggregate across all federations in store!
        let locked_status = build_prepared_status(&store, &prep_dir, None);
        assert_eq!(locked_status.available_secret_count, 6);
        assert_eq!(locked_status.pending_receipt_count, 0);
        assert_eq!(locked_status.pending_wal_count, 0);

        let _ = std::fs::remove_dir_all(&root_dir);
    }

    #[test]
    fn verify_opened_sub_seed_rejects_primary_wrong_index_and_wrong_seed() {
        let unique = format!(
            "scruple-ecash-subseed-verify-{}-{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        );
        let root_dir = std::env::temp_dir().join(&unique);
        let primary_a_dir = root_dir.join("primary_a");
        let primary_b_dir = root_dir.join("primary_b");
        let sub_a1_dir = root_dir.join("sub_a1");

        let (mut primary_a, _) = Wallet::init(&primary_a_dir, Network::Testnet, None, None).unwrap();
        let (mut primary_b, _) = Wallet::init(&primary_b_dir, Network::Testnet, None, None).unwrap();
        let token_a1 = primary_a.derive_sub_seed_token(1).unwrap();
        let token_a2 = primary_a.derive_sub_seed_token(2).unwrap();
        let token_b1 = primary_b.derive_sub_seed_token(1).unwrap();

        let dec_a1 = decode_sub_seed_token(&token_a1).unwrap();
        let dec_a2 = decode_sub_seed_token(&token_a2).unwrap();
        let dec_b1 = decode_sub_seed_token(&token_b1).unwrap();

        let sub_a1 = Wallet::from_sub_seed(&sub_a1_dir, Network::Testnet, &token_a1, None, None).unwrap();

        // Matching sub-seed succeeds
        assert!(verify_opened_sub_seed(&sub_a1, &dec_a1).is_ok());
        // Opening a primary mnemonic wallet dir as sub-seed fails
        assert!(verify_opened_sub_seed(&primary_a, &dec_a1).is_err());
        // Opening slot #1 with slot #2 token fails
        assert!(verify_opened_sub_seed(&sub_a1, &dec_a2).is_err());
        // Opening wallet A slot #1 with wallet B slot #1 token fails
        assert!(verify_opened_sub_seed(&sub_a1, &dec_b1).is_err());

        let _ = std::fs::remove_dir_all(&root_dir);
    }
}
