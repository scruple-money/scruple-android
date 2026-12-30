package com.scruple.wallet.data.repository

import com.scruple.wallet.core.codec.HexCodec
import com.scruple.wallet.core.crypto.AddressCodec
import com.scruple.wallet.core.crypto.Blake3
import com.scruple.wallet.core.model.WalletData
import com.scruple.wallet.core.params.Network
import com.scruple.wallet.ecash.EcashAbsorbPreparedResultDto
import com.scruple.wallet.ecash.EcashActivityRecord
import com.scruple.wallet.ecash.EcashBackend
import com.scruple.wallet.ecash.EcashConstants
import com.scruple.wallet.ecash.EcashHtlcHashAlg
import com.scruple.wallet.ecash.EcashHtlcPreimageStatusDto
import com.scruple.wallet.ecash.EcashJoinResultDto
import com.scruple.wallet.ecash.EcashMeltPollResultDto
import com.scruple.wallet.ecash.EcashMeltSpeed
import com.scruple.wallet.ecash.EcashMeltSubmitResultDto
import com.scruple.wallet.ecash.EcashMigrateResultDto
import com.scruple.wallet.ecash.EcashMintClaimResultDto
import com.scruple.wallet.ecash.EcashMintQuoteResultDto
import com.scruple.wallet.ecash.EcashPreparedReceiveResultDto
import com.scruple.wallet.ecash.EcashPreparedReceiveStatusDto
import com.scruple.wallet.ecash.EcashProvisionSubSeedResultDto
import com.scruple.wallet.ecash.EcashReceiveResultDto
import com.scruple.wallet.ecash.EcashReclaimResultDto
import com.scruple.wallet.ecash.EcashRecoverPendingResultDto
import com.scruple.wallet.ecash.EcashRestoreResultDto
import com.scruple.wallet.ecash.EcashSendResultDto
import com.scruple.wallet.ecash.EcashSentTokenDto
import com.scruple.wallet.ecash.EcashSnapshotDto
import com.scruple.wallet.ecash.EcashSyncFederationResultDto
import com.scruple.wallet.ecash.EcashTokenPreviewDto
import com.scruple.wallet.ecash.NativeEcashBackend
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.util.UUID

/**
 * Snapshot of the SIP-0002 post-quantum federated eCash session exposed by [EcashRepository].
 */
data class EcashRepoState(
    val isAvailable: Boolean = true,
    val isReady: Boolean = false,
    val isBusy: Boolean = false,
    val busyMessage: String? = null,
    val walletName: String? = null,
    val network: Network = Network.MAINNET,
    val usesSharedWalletSeed: Boolean = true,
    val snapshot: EcashSnapshotDto = EcashSnapshotDto(),
    val preparedReceiveStatus: EcashPreparedReceiveStatusDto = EcashPreparedReceiveStatusDto(),
    val activityHistory: List<EcashActivityRecord> = emptyList(),
    val selectedFederationId: String? = null,
    val lastSyncedEpochMs: Long? = null,
    val lastError: String? = null,
) {
    val activeFederation
        get() = snapshot.federations.firstOrNull { it.federationId == selectedFederationId }
            ?: snapshot.federations.firstOrNull()

    /**
     * True when the eCash wallet has any in-flight write-ahead operation (interrupted send,
     * interrupted receive, non-terminal withdrawal, or non-terminal deposit quote) that
     * [EcashRepository.recoverPending] should resume/reconcile on session open.
     */
    val hasPendingOperations: Boolean
        get() = snapshot.pendingSends.isNotEmpty() ||
            snapshot.pendingReceiveCount > 0 ||
            snapshot.pendingMelts.any { !it.isTerminal } ||
            snapshot.pendingMintQuotes.any { !it.isTerminal }

    /**
     * [activityHistory] filtered to exclude any legacy `SENT` records already represented by
     * [EcashSnapshotDto.sentTokens], preventing duplicate "Sent eCash" entries in activity feeds.
     */
    val nonDuplicateActivityHistory: List<EcashActivityRecord>
        get() = EcashRepository.filterNonDuplicateActivity(activityHistory, snapshot.sentTokens)
}

/**
 * Coordinates the embedded `scruple-cash-wallet` Rust SDK (`EcashBackend`) with the active
 * Scruple wallet's 24-word BIP-39 recovery seed, passphrase, and network (`MAINNET` / `TESTNET` / `DEVNET`).
 *
 * Security invariants enforced per `docs/WALLET_INTEGRATION.md`:
 * - **Mainnet, Testnet, and Devnet support** with conservative per-mint soft balance caps (`100 XSL` default)
 *   and `https://scruple.grownostr.org` as the default Mainnet mint.
 * - **Per-wallet, per-network isolated directories** keyed by wallet name + seed fingerprint so
 *   re-creating a wallet never collides with old monotonic HD counters.
 * - **Mandatory swap-on-receipt** and **1,024-leaf privacy subtree sync** delegated to the
 *   `scruple-cash-wallet` Rust SDK.
 * - **Client-side Bech32m + network HRP + dust floor (`>= 5,000 grains`)** validation before melts.
 */
class EcashRepository(
    private val ecashBaseDir: File,
    private val backend: EcashBackend = NativeEcashBackend,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
) {
    private val mutex = Mutex()
    private val activityJson = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    @Volatile
    private var openWalletDir: File? = null

    @Volatile
    private var activeLockedPreparedDir: File? = null

    @Volatile
    private var openWalletKey: String? = null

    private val _state = MutableStateFlow(EcashRepoState(isAvailable = backend.isAvailable))
    val state: StateFlow<EcashRepoState> = _state.asStateFlow()

    /**
     * Synchronize the eCash session with the currently unlocked on-chain wallet and active network.
     *
     * Closes the eCash session if the wallet is locked.
     */
    suspend fun syncWithWalletSession(
        walletName: String?,
        wallet: WalletData?,
        passphrase: String?,
        network: Network,
        isCurrent: () -> Boolean = { true },
    ): Result<EcashRepoState> = mutex.withLock {
        // A queued UI sync must not reopen an old name after a concurrent rename.
        if (!isCurrent()) return@withLock Result.success(_state.value)
        if (!backend.isAvailable) {
            closeLocked()
            val next = EcashRepoState(
                isAvailable = false,
                isReady = false,
                walletName = walletName,
                network = network,
                lastError = "Native eCash engine is unavailable on this device.",
            )
            _state.value = next
            return@withLock Result.success(next)
        }

        if (walletName.isNullOrBlank() || wallet == null) {
            closeLocked()
            val lockedPrepDir = withContext(ioDispatcher) {
                resolveLockedPreparedReceiveDir(walletName, network)
            }
            activeLockedPreparedDir = lockedPrepDir
            val prepStatus = loadPreparedStatusBestEffort(lockedPrepDir, network, null)
            val next = EcashRepoState(
                isAvailable = true,
                isReady = false,
                walletName = walletName?.takeIf { it.isNotBlank() },
                network = network,
                preparedReceiveStatus = prepStatus,
            )
            _state.value = next
            return@withLock Result.success(next)
        }

        val dir = resolveWalletDir(walletName, wallet, network)
        val prepDir = resolvePreparedReceiveDir(dir)
        val sessionKey = "${dir.absolutePath}|${network.rpcName}|${passphrase.orEmpty().hashCode()}"
        if (openWalletKey == sessionKey && _state.value.isReady) {
            return@withLock Result.success(_state.value)
        }

        val isSubSeedWallet = wallet.isSubSeed
        val ownSubSeedToken = if (isSubSeedWallet) wallet.exportOwnSubSeedToken() else null
        val mnemonicWords = if (!isSubSeedWallet) wallet.recoveryMnemonicWords() else null
        val mnemonic = mnemonicWords?.joinToString(" ")

        runCatchingCancelSafe {
            var snap = withContext(ioDispatcher) {
                dir.mkdirs()
                if (isSubSeedWallet && ownSubSeedToken != null) {
                    backend.openOrInitSubSeed(
                        walletDir = dir.absolutePath,
                        network = network.rpcName,
                        subSeedToken = ownSubSeedToken,
                        passphrase = passphrase,
                        defaultSoftCapGrains = EcashConstants.DEFAULT_SOFT_BALANCE_CAP_GRAINS,
                    )
                } else {
                    backend.openOrInit(
                        walletDir = dir.absolutePath,
                        network = network.rpcName,
                        mnemonic = mnemonic,
                        passphrase = passphrase,
                        defaultSoftCapGrains = EcashConstants.DEFAULT_SOFT_BALANCE_CAP_GRAINS,
                    )
                }
            }
            openWalletDir = dir
            activeLockedPreparedDir = prepDir
            openWalletKey = sessionKey
            withContext(ioDispatcher) { recordWalletPreparedDir(walletName, dir) }
            // Best-effort absorb any seedless prepared receives claimed while wallet was locked.
            var absorbedRes: EcashAbsorbPreparedResultDto? = null
            if (prepDir.isDirectory) {
                runCatching {
                    val absorbed = withContext(ioDispatcher) {
                        backend.absorbPreparedReceipts(prepDir.absolutePath, network.rpcName)
                    }
                    absorbedRes = absorbed
                    snap = absorbed.snapshot
                }
            }
            if (snap.federations.isNotEmpty()) {
                withContext(ioDispatcher) { markDefaultMintBootstrapped(dir) }
            }
            val loadedActivity = withContext(ioDispatcher) { loadOrBackfillActivity(dir, snap) }
            val activity = absorbedRes?.let { absorbed ->
                withContext(ioDispatcher) {
                    upsertAbsorbedPreparedActivity(dir, loadedActivity, absorbed, snap)
                }
            } ?: loadedActivity
            val prevSelected = _state.value.selectedFederationId
            val resolvedSelected = snap.federations
                .firstOrNull { it.federationId == prevSelected }
                ?.federationId
                ?: snap.federations.firstOrNull()?.federationId
            val prepStatus = loadPreparedStatusBestEffort(prepDir, network, resolvedSelected)
            val next = EcashRepoState(
                isAvailable = true,
                isReady = true,
                walletName = walletName,
                network = network,
                usesSharedWalletSeed = (mnemonic != null) || (isSubSeedWallet && ownSubSeedToken != null),
                snapshot = snap,
                preparedReceiveStatus = prepStatus,
                activityHistory = activity,
                selectedFederationId = resolvedSelected,
                lastError = null,
            )
            _state.value = next
            next
        }.onFailure { err ->
            _state.update {
                it.copy(
                    isAvailable = backend.isAvailable,
                    isReady = false,
                    walletName = walletName,
                    network = network,
                    lastError = err.message ?: "Failed to open eCash wallet",
                )
            }
        }
    }

    /**
     * Auto-connects the default Mainnet mint ([EcashConstants.DEFAULT_MAINNET_MINT_URL]) once for
     * fresh Mainnet wallets that have no connected mints yet and have not previously bootstrapped
     * or removed a mint. Safe to call repeatedly; returns `true` only when a fresh auto-join
     * succeeded, and leaves the bootstrap marker unset on transient network failures so later
     * attempts can succeed once online.
     */
    suspend fun ensureDefaultMintConnected(): Result<Boolean> = mutex.withLock {
        val cur = _state.value
        val dir = openWalletDir
        if (!cur.isAvailable || !cur.isReady || dir == null) {
            return@withLock Result.success(false)
        }
        val defaultUrl = defaultMintUrlFor(cur.network)
            ?: return@withLock Result.success(false)
        if (cur.snapshot.federations.isNotEmpty()) {
            withContext(ioDispatcher) { markDefaultMintBootstrapped(dir) }
            return@withLock Result.success(false)
        }
        val alreadyBootstrapped = withContext(ioDispatcher) { defaultMintMarkerFile(dir).isFile }
        if (alreadyBootstrapped) {
            return@withLock Result.success(false)
        }

        _state.update {
            it.copy(
                isBusy = true,
                busyMessage = "Connecting to ${EcashConstants.DEFAULT_MAINNET_MINT_HOST}…",
                lastError = null,
            )
        }
        val joinResult = runCatchingCancelSafe {
            val res = withContext(ioDispatcher) {
                backend.joinFederation(
                    urls = listOf(defaultUrl),
                    softCapGrains = EcashConstants.DEFAULT_SOFT_BALANCE_CAP_GRAINS,
                )
            }
            withContext(ioDispatcher) { markDefaultMintBootstrapped(dir) }
            applySnapshotLocked(res.snapshot, selectFedId = res.federationId, markSynced = true)
            true
        }
        _state.update { it.copy(isBusy = false, busyMessage = null) }
        joinResult
    }

    /** Connect explicitly to the default Mainnet mint ([EcashConstants.DEFAULT_MAINNET_MINT_URL]). */
    suspend fun connectDefaultMint(): Result<EcashJoinResultDto> =
        joinFederation(
            urls = listOf(EcashConstants.DEFAULT_MAINNET_MINT_URL),
            softCapGrains = EcashConstants.DEFAULT_SOFT_BALANCE_CAP_GRAINS,
        )

    /** Close active eCash session and zeroize in-memory native seed material. */
    suspend fun close() = mutex.withLock {
        closeLocked()
        _state.update {
            EcashRepoState(
                isAvailable = backend.isAvailable,
                isReady = false,
                network = it.network,
            )
        }
    }

    /** Re-encrypt any existing eCash wallets for [walletName]/[wallet] after an on-chain passphrase change. */
    suspend fun rekeyPassphrase(
        walletName: String,
        wallet: WalletData,
        oldPassphrase: String?,
        newPassphrase: String?,
    ) = mutex.withLock {
        if (!backend.isAvailable) return@withLock
        for (net in Network.entries) {
            val dir = resolveWalletDir(walletName, wallet, net)
            if (File(dir, "wallet.json").isFile) {
                runCatching {
                    withContext(ioDispatcher) {
                        backend.rekeyPassphrase(dir.absolutePath, oldPassphrase, newPassphrase)
                    }
                }
            }
        }
        openWalletKey = null
    }

    fun selectFederation(fedIdHex: String) {
        _state.update { cur ->
            val exists = cur.snapshot.federations.any { it.federationId == fedIdHex }
            if (exists) cur.copy(selectedFederationId = fedIdHex) else cur
        }
    }

    /** Locally validate and decode a `scashA...` bearer token (zero network calls). */
    fun decodeTokenPreview(rawToken: String): Result<EcashTokenPreviewDto> {
        val cleaned = normalizeEcashTokenInput(rawToken)
        if (!backend.isAvailable) {
            return Result.failure(IllegalStateException("Native eCash engine unavailable"))
        }
        return runCatching { backend.decodeTokenPreview(cleaned) }
    }

    /** Join and verify an eCash mint. */
    suspend fun joinFederation(
        urls: List<String>,
        softCapGrains: Long? = null,
    ): Result<EcashJoinResultDto> = runBusyOperation("Connecting to mint…") {
        val cleaned = urls.map(::normalizeMintUrl).filter { it.isNotEmpty() }.distinct()
        require(cleaned.isNotEmpty()) { "Enter a mint address" }
        val res = withContext(ioDispatcher) { backend.joinFederation(cleaned, softCapGrains) }
        openWalletDir?.let { dir -> withContext(ioDispatcher) { markDefaultMintBootstrapped(dir) } }
        applySnapshotLocked(res.snapshot, selectFedId = res.federationId, markSynced = true)
        res
    }

    /**
     * Permanently remove a mint and all of its local notes, pending deposits, pending
     * withdrawals, and local activity records from this device — unconditionally, even if
     * an unspent or pending balance remains.
     */
    suspend fun removeFederation(
        fedIdHex: String,
    ): Result<EcashSnapshotDto> = runBusyOperation("Removing mint…") {
        val snap = withContext(ioDispatcher) { backend.removeFederation(fedIdHex) }
        openWalletDir?.let { dir -> withContext(ioDispatcher) { markDefaultMintBootstrapped(dir) } }
        val filteredActivity = _state.value.activityHistory.filterNot {
            it.fedId.equals(fedIdHex, ignoreCase = true)
        }
        if (filteredActivity.size != _state.value.activityHistory.size) {
            withContext(ioDispatcher) {
                openWalletDir?.let { dir -> saveActivityFile(activityFile(dir), filteredActivity) }
            }
        }
        applySnapshotLocked(snap, activityOverride = filteredActivity)
        snap
    }

    suspend fun setSoftBalanceCap(
        fedIdHex: String,
        capGrains: Long,
    ): Result<EcashSnapshotDto> = runBusyOperation("Updating balance limit…") {
        require(capGrains >= EcashConstants.DUST_FLOOR_GRAINS) {
            "Balance limit must be at least 0.00005 XSL"
        }
        val snap = withContext(ioDispatcher) { backend.setSoftBalanceCap(fedIdHex, capGrains) }
        applySnapshotLocked(snap)
        snap
    }

    suspend fun syncFederation(
        fedIdHex: String,
    ): Result<EcashSyncFederationResultDto> = runBusyOperation("Refreshing eCash balance…") {
        val res = withContext(ioDispatcher) { backend.syncFederation(fedIdHex) }
        applySnapshotLocked(res.snapshot, markSynced = true)
        res
    }

    suspend fun syncAllFederations(): Result<Int> = runBusyOperation("Refreshing eCash balance…") {
        val feds = _state.value.snapshot.federations.map { it.federationId }
        var syncedCount = 0
        var latestSnap = _state.value.snapshot
        for (fedId in feds) {
            val res = withContext(ioDispatcher) { backend.syncFederation(fedId) }
            latestSnap = res.snapshot
            syncedCount++
        }
        applySnapshotLocked(latestSnap, markSynced = true)
        syncedCount
    }

    suspend fun requestMintQuote(
        fedIdHex: String,
        amountGrains: Long,
    ): Result<EcashMintQuoteResultDto> = runBusyOperation("Creating deposit address…") {
        require(amountGrains >= EcashConstants.DUST_FLOOR_GRAINS) {
            "Minimum deposit is 0.00005 XSL"
        }
        val res = withContext(ioDispatcher) { backend.mintQuote(fedIdHex, amountGrains) }
        applySnapshotLocked(res.snapshot)
        res
    }

    suspend fun pollMintQuote(
        fedIdHex: String,
        quoteId: String,
    ): Result<EcashMintQuoteResultDto> = runBusyOperation("Checking deposit status…") {
        val res = withContext(ioDispatcher) { backend.pollMintQuote(fedIdHex, quoteId) }
        applySnapshotLocked(res.snapshot, markSynced = true)
        res
    }

    suspend fun claimMint(
        fedIdHex: String,
        quoteId: String,
    ): Result<EcashMintClaimResultDto> = runBusyOperation("Adding eCash to your balance…") {
        val res = withContext(ioDispatcher) { backend.mintClaim(fedIdHex, quoteId) }
        applySnapshotLocked(res.snapshot, markSynced = true)
        res
    }

    suspend fun send(
        fedIdHex: String,
        amountGrains: Long,
        memo: String = "",
    ): Result<EcashSendResultDto> = runBusyOperation("Preparing payment…") {
        require(amountGrains > 0L) { "Enter a valid amount" }
        val trimmedMemo = memo.trim()
        val res = withContext(ioDispatcher) { backend.send(fedIdHex, amountGrains, trimmedMemo) }
        val trackedInOutbox = res.sentId.isNotBlank() &&
            res.snapshot.sentTokens.any { it.id == res.sentId }
        if (trackedInOutbox) {
            applySnapshotLocked(res.snapshot, markSynced = true)
        } else {
            val record = EcashActivityRecord(
                id = "send_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                kind = "SENT",
                fedId = fedIdHex,
                amountGrains = res.amountGrains,
                feeGrains = res.feeGrains,
                memo = trimmedMemo,
                timestampEpochMs = clockEpochMs(),
                sentId = res.sentId.ifBlank { null },
            )
            val updatedActivity = withContext(ioDispatcher) { appendAndSaveActivity(record) }
            applySnapshotLocked(res.snapshot, activityOverride = updatedActivity, markSynced = true)
        }
        res
    }

    /** Claim incoming eCash payment code and swap it into your own wallet coins. */
    suspend fun receive(
        rawToken: String,
    ): Result<EcashReceiveResultDto> = runBusyOperation("Claiming eCash…") {
        val cleaned = normalizeEcashTokenInput(rawToken)
        require(cleaned.startsWith(EcashConstants.TOKEN_PREFIX)) {
            "Invalid eCash payment code"
        }
        val previewMemo = runCatching { backend.decodeTokenPreview(cleaned).memo.trim() }.getOrDefault("")
        val res = withContext(ioDispatcher) { backend.receive(cleaned) }
        val record = EcashActivityRecord(
            id = "recv_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            kind = "RECEIVED",
            fedId = res.fedId,
            amountGrains = res.amountGrains,
            feeGrains = 0L,
            memo = previewMemo,
            timestampEpochMs = clockEpochMs(),
        )
        val updatedActivity = withContext(ioDispatcher) { appendAndSaveActivity(record) }
        applySnapshotLocked(res.snapshot, selectFedId = res.fedId, activityOverride = updatedActivity, markSynced = true)
        res
    }

    /** Withdraw eCash back to a Scruple on-chain address. */
    suspend fun melt(
        fedIdHex: String,
        address: String,
        amountGrains: Long,
        speed: EcashMeltSpeed = EcashMeltSpeed.BATCHED,
        useRefundNote: Boolean = false,
    ): Result<EcashMeltSubmitResultDto> = runBusyOperation("Starting withdrawal…") {
        val trimmedAddr = address.trim()
        require(amountGrains >= EcashConstants.DUST_FLOOR_GRAINS) {
            "Minimum withdrawal is 0.00005 XSL"
        }
        val activeNet = _state.value.network
        val parsedAddr = AddressCodec.parseAddressWithNetwork(trimmedAddr)
        if (parsedAddr.network != null && parsedAddr.network != activeNet) {
            throw IllegalArgumentException(
                "Address is for ${parsedAddr.network.name}, but you are on ${activeNet.name}",
            )
        }
        val res = withContext(ioDispatcher) {
            backend.melt(fedIdHex, trimmedAddr, amountGrains, speed, useRefundNote)
        }
        applySnapshotLocked(res.snapshot, markSynced = true)
        res
    }

    suspend fun pollMelt(
        fedIdHex: String,
        quoteId: String,
    ): Result<EcashMeltPollResultDto> = runBusyOperation("Checking withdrawal status…") {
        val res = withContext(ioDispatcher) { backend.pollMelt(fedIdHex, quoteId) }
        applySnapshotLocked(res.snapshot, markSynced = true)
        res
    }

    suspend fun restoreFederation(
        fedIdHex: String,
        gapLimit: Int = EcashConstants.DEFAULT_RESTORE_GAP_LIMIT,
    ): Result<EcashRestoreResultDto> = runBusyOperation("Recovering eCash from your backup phrase…") {
        val res = withContext(ioDispatcher) { backend.restoreFederation(fedIdHex, gapLimit) }
        applySnapshotLocked(res.snapshot, markSynced = true)
        res
    }

    suspend fun migrateRetiredNotes(
        fedIdHex: String,
    ): Result<EcashMigrateResultDto> = runBusyOperation("Upgrading older eCash coins…") {
        val res = withContext(ioDispatcher) { backend.migrateRetiredNotes(fedIdHex) }
        applySnapshotLocked(res.snapshot, markSynced = true)
        res
    }

    /**
     * Resume and reconcile all interrupted write-ahead eCash operations (interrupted sends,
     * receives, melts, and paid deposits). Interrupted sends that completed on the mint are
     * persisted into [EcashSnapshotDto.sentTokens] so they can be shared or reclaimed anytime.
     */
    suspend fun recoverPending(): Result<EcashRecoverPendingResultDto> =
        runBusyOperation("Recovering pending eCash…") {
            val res = withContext(ioDispatcher) { backend.recoverPending() }
            applySnapshotLocked(res.snapshot, markSynced = true)
            res
        }

    /**
     * Swap an unclaimed outgoing bearer payment (`sent_tokens`) back into this wallet's spendable
     * eCash balance. If the recipient already claimed the payment, refreshes the local snapshot so
     * the status updates to `CLAIMED` before returning the failure.
     */
    suspend fun reclaimSentToken(
        sentId: String,
    ): Result<EcashReclaimResultDto> = runBusyOperation("Reclaiming eCash to your balance…") {
        val trimmedId = sentId.trim()
        require(trimmedId.isNotEmpty()) { "Invalid sent payment reference" }
        try {
            val res = withContext(ioDispatcher) { backend.reclaimSentToken(trimmedId) }
            applySnapshotLocked(res.snapshot, selectFedId = res.fedId, markSynced = true)
            res
        } catch (err: Throwable) {
            if (err is CancellationException) throw err
            // If the SDK detected the recipient already claimed the token and updated state to
            // CLAIMED on disk before returning an error, pull the fresh snapshot immediately.
            runCatching { withContext(ioDispatcher) { backend.getSnapshot() } }
                .getOrNull()
                ?.let { freshSnap -> applySnapshotLocked(freshSnap, markSynced = true) }
            throw err
        }
    }

    /**
     * Dismiss a terminal (`CLAIMED` or `RECLAIMED`) sent payment record from the local outbox.
     * Unclaimed sent tokens cannot be dismissed until claimed or reclaimed.
     */
    suspend fun dismissSentToken(
        sentId: String,
    ): Result<EcashSnapshotDto> = runBusyOperation("Removing payment from history…") {
        val trimmedId = sentId.trim()
        require(trimmedId.isNotEmpty()) { "Invalid sent payment reference" }
        val snap = withContext(ioDispatcher) { backend.dismissSentToken(trimmedId) }
        val filteredActivity = _state.value.activityHistory.filterNot {
            it.sentId != null && it.sentId == trimmedId
        }
        if (filteredActivity.size != _state.value.activityHistory.size) {
            withContext(ioDispatcher) {
                openWalletDir?.let { dir -> saveActivityFile(activityFile(dir), filteredActivity) }
            }
        }
        applySnapshotLocked(snap, activityOverride = filteredActivity)
        snap
    }

    /**
     * Export the active eCash wallet's 24-word BIP-39 recovery phrase strictly for wallets that
     * do NOT share the main on-chain wallet seed (`!state.usesSharedWalletSeed`).
     *
     * Never persisted in [EcashRepoState], snapshots, or logs.
     */
    suspend fun exportMnemonic(): Result<String> = mutex.withLock {
        val cur = _state.value
        if (!cur.isAvailable) {
            return@withLock Result.failure(IllegalStateException("Native eCash engine is unavailable"))
        }
        if (!cur.isReady) {
            return@withLock Result.failure(IllegalStateException("Unlock a Scruple wallet to export eCash backup phrase"))
        }
        if (cur.snapshot.isSubSeed) {
            return@withLock Result.failure(
                IllegalStateException("SIP-0003 sub-seed wallets do not store a 24-word recovery phrase"),
            )
        }
        if (cur.usesSharedWalletSeed) {
            return@withLock Result.failure(
                IllegalStateException("eCash already uses your main wallet recovery phrase"),
            )
        }
        runCatchingCancelSafe {
            val phrase = withContext(ioDispatcher) { backend.exportMnemonic().trim() }
            check(phrase.isNotEmpty()) { "eCash backup phrase is unavailable" }
            phrase
        }
    }

    // -----------------------------------------------------------------------
    // SIP-0003 Sub-Seed Provisioning & Slot Management (Primary Wallets Only)
    // -----------------------------------------------------------------------

    suspend fun confirmNextSubSeedIndex(minNextIndex: Int): Result<EcashSnapshotDto> =
        runBusyOperation("Confirming sub-seed slot index…") {
            require(minNextIndex >= 1) { "Sub-seed slot index must be >= 1" }
            val snap = withContext(ioDispatcher) { backend.confirmNextSubSeedIndex(minNextIndex) }
            applySnapshotLocked(snap)
            snap
        }

    suspend fun provisionNextSubSeed(label: String? = null): Result<EcashProvisionSubSeedResultDto> =
        runBusyOperation("Provisioning SIP-0003 sub-seed…") {
            val res = withContext(ioDispatcher) {
                backend.provisionNextSubSeed(label?.trim()?.takeIf { it.isNotEmpty() })
            }
            applySnapshotLocked(res.snapshot)
            res
        }

    suspend fun deriveSubSeedToken(subseedIndex: Int): Result<EcashProvisionSubSeedResultDto> =
        runBusyOperation("Deriving SIP-0003 sub-seed…") {
            require(subseedIndex >= 1) { "Sub-seed slot index must be >= 1" }
            val res = withContext(ioDispatcher) { backend.deriveSubSeedToken(subseedIndex) }
            applySnapshotLocked(res.snapshot)
            res
        }

    suspend fun setSubSeedStatus(
        subseedIndex: Int,
        status: String,
        label: String? = null,
    ): Result<EcashSnapshotDto> = runBusyOperation("Updating sub-seed slot status…") {
        require(subseedIndex >= 1) { "Sub-seed slot index must be >= 1" }
        val snap = withContext(ioDispatcher) {
            backend.setSubSeedStatus(subseedIndex, status, label?.trim()?.takeIf { it.isNotEmpty() })
        }
        applySnapshotLocked(snap)
        snap
    }

    // -----------------------------------------------------------------------
    // Conditional Locks: P2PK (0x01), BLAKE3 HTLC (0x02), SHA-256 HTLC (0x03)
    // -----------------------------------------------------------------------

    suspend fun sendP2pk(
        fedIdHex: String,
        amountGrains: Long,
        receiverPkHex: String,
        locktimeOffsetSecs: Long = 0L,
        memo: String = "",
    ): Result<EcashSendResultDto> = runBusyOperation("Creating P2PK-locked payment…") {
        require(amountGrains > 0L) { "Enter a valid amount" }
        require(locktimeOffsetSecs >= 0L) { "Locktime offset cannot be negative" }
        val trimmedMemo = memo.trim()
        val res = withContext(ioDispatcher) {
            backend.sendP2pk(fedIdHex, amountGrains, receiverPkHex.trim(), locktimeOffsetSecs, trimmedMemo)
        }
        applySnapshotLocked(res.snapshot, markSynced = true)
        res
    }

    suspend fun sendHtlc(
        fedIdHex: String,
        amountGrains: Long,
        hashAlg: EcashHtlcHashAlg,
        digestHex: String,
        receiverPkHex: String,
        locktimeOffsetSecs: Long,
        memo: String = "",
    ): Result<EcashSendResultDto> = runBusyOperation("Creating HTLC-locked payment…") {
        require(amountGrains > 0L) { "Enter a valid amount" }
        require(locktimeOffsetSecs > 0L) { "HTLC timeout must be greater than 0 seconds" }
        val trimmedMemo = memo.trim()
        val res = withContext(ioDispatcher) {
            backend.sendHtlc(
                fedIdHex = fedIdHex,
                amountGrains = amountGrains,
                hashAlg = hashAlg,
                digestHex = digestHex.trim(),
                receiverPkHex = receiverPkHex.trim(),
                locktimeOffsetSecs = locktimeOffsetSecs,
                memo = trimmedMemo,
            )
        }
        applySnapshotLocked(res.snapshot, markSynced = true)
        res
    }

    suspend fun receiveHtlcClaim(
        rawToken: String,
        preimageHex: String,
    ): Result<EcashReceiveResultDto> = runBusyOperation("Claiming HTLC payment…") {
        val cleaned = normalizeEcashTokenInput(rawToken)
        require(cleaned.startsWith(EcashConstants.TOKEN_PREFIX)) { "Invalid eCash payment code" }
        val previewMemo = runCatching { backend.decodeTokenPreview(cleaned).memo.trim() }.getOrDefault("")
        val res = withContext(ioDispatcher) {
            backend.receiveHtlcClaim(cleaned, preimageHex.trim())
        }
        val record = EcashActivityRecord(
            id = "recv_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            kind = "RECEIVED",
            fedId = res.fedId,
            amountGrains = res.amountGrains,
            feeGrains = 0L,
            memo = previewMemo,
            timestampEpochMs = clockEpochMs(),
        )
        val updatedActivity = withContext(ioDispatcher) { appendAndSaveActivity(record) }
        applySnapshotLocked(res.snapshot, selectFedId = res.fedId, activityOverride = updatedActivity, markSynced = true)
        res
    }

    suspend fun receiveHtlcRefund(
        rawToken: String,
    ): Result<EcashReceiveResultDto> = runBusyOperation("Refunding expired locked payment…") {
        val cleaned = normalizeEcashTokenInput(rawToken)
        require(cleaned.startsWith(EcashConstants.TOKEN_PREFIX)) { "Invalid eCash payment code" }
        val previewMemo = runCatching { backend.decodeTokenPreview(cleaned).memo.trim() }.getOrDefault("")
        val res = withContext(ioDispatcher) { backend.receiveHtlcRefund(cleaned) }
        val memoLabel = if (previewMemo.isNotBlank()) "Refund · $previewMemo" else "Locked payment refund"
        val record = EcashActivityRecord(
            id = "refund_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            kind = "RECEIVED",
            fedId = res.fedId,
            amountGrains = res.amountGrains,
            feeGrains = 0L,
            memo = memoLabel,
            timestampEpochMs = clockEpochMs(),
        )
        val updatedActivity = withContext(ioDispatcher) { appendAndSaveActivity(record) }
        applySnapshotLocked(res.snapshot, selectFedId = res.fedId, activityOverride = updatedActivity, markSynced = true)
        res
    }

    suspend fun checkHtlcPreimage(rawToken: String): Result<EcashHtlcPreimageStatusDto> =
        runBusyOperation("Checking HTLC preimage…") {
            val cleaned = normalizeEcashTokenInput(rawToken)
            require(cleaned.startsWith(EcashConstants.TOKEN_PREFIX)) { "Invalid eCash payment code" }
            withContext(ioDispatcher) { backend.checkHtlcPreimage(cleaned) }
        }

    suspend fun checkSentHtlcPreimage(sentId: String): Result<EcashHtlcPreimageStatusDto> =
        runBusyOperation("Checking claimed HTLC preimage…") {
            val trimmed = sentId.trim()
            require(trimmed.isNotEmpty()) { "Invalid sent payment reference" }
            withContext(ioDispatcher) { backend.checkSentHtlcPreimage(trimmed) }
        }

    // -----------------------------------------------------------------------
    // SIP-0002 §3.6 Prepared Receive Secrets (Seedless Bearer Receive)
    // -----------------------------------------------------------------------

    suspend fun prepareReceiveSecrets(
        fedIdHex: String,
        targetCount: Int = DEFAULT_PREPARED_RECEIVE_TARGET,
    ): Result<EcashPreparedReceiveStatusDto> = runBusyOperation("Preparing seedless receive pool…") {
        val dir = openWalletDir ?: throw IllegalStateException("eCash wallet directory unavailable")
        val prepDir = resolvePreparedReceiveDir(dir)
        val net = _state.value.network
        val status = withContext(ioDispatcher) {
            prepDir.mkdirs()
            _state.value.walletName?.takeIf { it.isNotBlank() }?.let { recordWalletPreparedDir(it, dir) }
            backend.prepareReceiveSecrets(fedIdHex, targetCount, prepDir.absolutePath, net.rpcName)
        }
        activeLockedPreparedDir = prepDir
        _state.update { it.copy(preparedReceiveStatus = status) }
        status
    }

    suspend fun refreshPreparedReceiveStatus(
        fedIdHex: String? = _state.value.selectedFederationId,
    ): Result<EcashPreparedReceiveStatusDto> = mutex.withLock {
        val cur = _state.value
        val dir = openWalletDir?.let(::resolvePreparedReceiveDir)
            ?: activeLockedPreparedDir
            ?: withContext(ioDispatcher) { resolveLockedPreparedReceiveDir(cur.walletName, cur.network) }
            ?: return@withLock Result.success(EcashPreparedReceiveStatusDto(network = cur.network.rpcName))
        val net = cur.network
        runCatchingCancelSafe {
            val status = loadPreparedStatusBestEffort(dir, net, fedIdHex)
            _state.update { it.copy(preparedReceiveStatus = status) }
            status
        }
    }

    /**
     * Claim a plain bearer `scashA...` payment immediately while the wallet is locked using
     * pre-derived SIP-0002 §3.6 Prepared Receive Secrets (no seed unlock required).
     */
    suspend fun receivePreparedWhileLocked(
        rawToken: String,
    ): Result<EcashPreparedReceiveResultDto> = mutex.withLock {
        if (!backend.isAvailable) {
            return@withLock Result.failure(IllegalStateException("Native eCash engine is unavailable"))
        }
        val cur = _state.value
        val prepDir = openWalletDir?.let(::resolvePreparedReceiveDir)
            ?: activeLockedPreparedDir
            ?: withContext(ioDispatcher) { resolveLockedPreparedReceiveDir(cur.walletName, cur.network) }
            ?: return@withLock Result.failure(
                IllegalStateException("Unlock your wallet once and prepare seedless receive secrets first"),
            )
        activeLockedPreparedDir = prepDir
        val net = cur.network
        val cleaned = normalizeEcashTokenInput(rawToken)
        if (!cleaned.startsWith(EcashConstants.TOKEN_PREFIX)) {
            return@withLock Result.failure(IllegalArgumentException("Invalid eCash payment code"))
        }
        val previewMemo = runCatching { backend.decodeTokenPreview(cleaned).memo.trim() }.getOrDefault("")
        _state.update { it.copy(isBusy = true, busyMessage = "Claiming bearer eCash (seedless)…", lastError = null) }
        val res = runCatchingCancelSafe {
            val received = withContext(ioDispatcher) {
                backend.receivePrepared(prepDir.absolutePath, net.rpcName, cleaned)
            }
            val walletNetDir = prepDir.parentFile
            val memoLabel = previewMemo.ifBlank { "Seedless receive (locked)" }
            val record = EcashActivityRecord(
                id = "prep_${received.receiptId}",
                kind = "RECEIVED",
                fedId = received.fedId,
                amountGrains = received.amountGrains,
                feeGrains = 0L,
                memo = memoLabel,
                timestampEpochMs = clockEpochMs(),
            )
            val updatedActivity = if (walletNetDir != null) {
                withContext(ioDispatcher) { upsertActivityToDir(walletNetDir, listOf(record)) }
            } else {
                _state.value.activityHistory
            }
            val statusFed = if (openWalletDir != null) _state.value.selectedFederationId else null
            val updatedStatus = loadPreparedStatusBestEffort(prepDir, net, statusFed)
            _state.update {
                it.copy(
                    preparedReceiveStatus = updatedStatus,
                    activityHistory = updatedActivity,
                    lastError = null,
                )
            }
            received
        }
        _state.update {
            it.copy(
                isBusy = false,
                busyMessage = null,
                lastError = res.exceptionOrNull()?.message,
            )
        }
        res
    }

    /**
     * Recover any interrupted pre-swap WAL entries (`pending_wal_count > 0`) in the SIP-0002 §3.6
     * Prepared Receive Store. Works both while the wallet is locked and while unlocked.
     */
    suspend fun recoverPreparedPending(
        fedIdHex: String? = if (_state.value.isReady) _state.value.selectedFederationId else null,
    ): Result<EcashPreparedReceiveStatusDto> = mutex.withLock {
        if (!backend.isAvailable) {
            return@withLock Result.failure(IllegalStateException("Native eCash engine is unavailable"))
        }
        val cur = _state.value
        val prepDir = openWalletDir?.let(::resolvePreparedReceiveDir)
            ?: activeLockedPreparedDir
            ?: withContext(ioDispatcher) { resolveLockedPreparedReceiveDir(cur.walletName, cur.network) }
            ?: return@withLock Result.success(EcashPreparedReceiveStatusDto(network = cur.network.rpcName))
        if (!prepDir.isDirectory) {
            return@withLock Result.success(EcashPreparedReceiveStatusDto(network = cur.network.rpcName))
        }
        activeLockedPreparedDir = prepDir
        val net = cur.network
        _state.update { it.copy(isBusy = true, busyMessage = "Recovering pending seedless receives…", lastError = null) }
        val res = runCatchingCancelSafe {
            val status = withContext(ioDispatcher) {
                backend.recoverPreparedPending(prepDir.absolutePath, net.rpcName, fedIdHex)
            }
            _state.update { it.copy(preparedReceiveStatus = status, lastError = null) }
            status
        }
        _state.update {
            it.copy(
                isBusy = false,
                busyMessage = null,
                lastError = res.exceptionOrNull()?.message,
            )
        }
        res
    }

    suspend fun absorbPreparedReceipts(): Result<EcashAbsorbPreparedResultDto> =
        runBusyOperation("Importing prepared eCash receipts…") {
            val dir = openWalletDir ?: throw IllegalStateException("eCash wallet directory unavailable")
            val prepDir = resolvePreparedReceiveDir(dir)
            val net = _state.value.network
            val res = withContext(ioDispatcher) {
                prepDir.mkdirs()
                backend.absorbPreparedReceipts(prepDir.absolutePath, net.rpcName)
            }
            val updatedActivity = withContext(ioDispatcher) {
                upsertAbsorbedPreparedActivity(dir, _state.value.activityHistory, res, res.snapshot)
            }
            val updatedStatus = loadPreparedStatusBestEffort(prepDir, net, _state.value.selectedFederationId)
            _state.update { it.copy(preparedReceiveStatus = updatedStatus) }
            applySnapshotLocked(res.snapshot, activityOverride = updatedActivity, markSynced = true)
            res
        }

    private suspend fun <T> runBusyOperation(
        message: String,
        block: suspend () -> T,
    ): Result<T> = mutex.withLock {
        val cur = _state.value
        if (!cur.isAvailable) {
            return@withLock Result.failure(IllegalStateException("Native eCash engine is unavailable"))
        }
        if (!cur.isReady) {
            return@withLock Result.failure(IllegalStateException("Unlock a Scruple wallet to use eCash"))
        }
        _state.update { it.copy(isBusy = true, busyMessage = message, lastError = null) }
        val result = runCatchingCancelSafe { block() }
        result.onFailure { err ->
            _state.update {
                it.copy(
                    isBusy = false,
                    busyMessage = null,
                    lastError = err.message ?: "eCash operation failed",
                )
            }
        }
        result.onSuccess {
            _state.update { it.copy(isBusy = false, busyMessage = null, lastError = null) }
        }
        result
    }

    private fun applySnapshotLocked(
        snapshot: EcashSnapshotDto,
        selectFedId: String? = null,
        activityOverride: List<EcashActivityRecord>? = null,
        markSynced: Boolean = false,
    ) {
        _state.update { cur ->
            val resolvedFed = when {
                selectFedId != null && snapshot.federations.any { it.federationId == selectFedId } -> selectFedId
                cur.selectedFederationId != null &&
                    snapshot.federations.any { it.federationId == cur.selectedFederationId } -> cur.selectedFederationId
                else -> snapshot.federations.firstOrNull()?.federationId
            }
            cur.copy(
                snapshot = snapshot,
                activityHistory = activityOverride ?: cur.activityHistory,
                selectedFederationId = resolvedFed,
                lastSyncedEpochMs = if (markSynced) clockEpochMs() else cur.lastSyncedEpochMs,
                lastError = null,
            )
        }
    }

    private fun activityFile(dir: File): File = File(dir, ACTIVITY_FILE_NAME)

    private fun defaultMintMarkerFile(dir: File): File = File(dir, DEFAULT_MINT_MARKER_FILE_NAME)

    private fun markDefaultMintBootstrapped(dir: File) {
        runCatching {
            dir.mkdirs()
            val marker = defaultMintMarkerFile(dir)
            if (!marker.exists()) {
                marker.writeText("1", Charsets.UTF_8)
            }
        }
    }

    private fun loadOrBackfillActivity(dir: File, snap: EcashSnapshotDto): List<EcashActivityRecord> {
        val file = activityFile(dir)
        if (file.isFile) {
            val loaded = runCatching {
                activityJson.decodeFromString<List<EcashActivityRecord>>(file.readText(Charsets.UTF_8))
            }.getOrNull()
            if (loaded != null) return loaded
        }
        val backfilled = backfillSentActivityFromSnapshot(snap)
        if (backfilled.isNotEmpty()) {
            saveActivityFile(file, backfilled)
        }
        return backfilled
    }

    private fun appendAndSaveActivity(record: EcashActivityRecord): List<EcashActivityRecord> {
        val updated = listOf(record) + _state.value.activityHistory
        openWalletDir?.let { dir ->
            saveActivityFile(activityFile(dir), updated)
        }
        return updated
    }

    private fun upsertActivityToDir(
        walletNetDir: File,
        newRecords: List<EcashActivityRecord>,
    ): List<EcashActivityRecord> {
        val file = activityFile(walletNetDir)
        val existing = if (file.isFile) {
            runCatching {
                activityJson.decodeFromString<List<EcashActivityRecord>>(file.readText(Charsets.UTF_8))
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val existingIds = existing.mapTo(HashSet()) { it.id }
        val toPrepend = newRecords.filter { it.id !in existingIds }
        if (toPrepend.isEmpty()) return existing
        val updated = toPrepend + existing
        saveActivityFile(file, updated)
        return updated
    }

    private fun upsertAbsorbedPreparedActivity(
        walletNetDir: File,
        baseActivity: List<EcashActivityRecord>,
        absorbed: EcashAbsorbPreparedResultDto,
        snap: EcashSnapshotDto,
    ): List<EcashActivityRecord> {
        if (absorbed.importedCount <= 0 && absorbed.importedReceipts.isEmpty()) return baseActivity
        val now = clockEpochMs()
        val records = if (absorbed.importedReceipts.isNotEmpty()) {
            absorbed.importedReceipts.map { rec ->
                EcashActivityRecord(
                    id = "prep_${rec.receiptId}",
                    kind = "RECEIVED",
                    fedId = rec.fedId,
                    amountGrains = rec.amountGrains,
                    feeGrains = 0L,
                    memo = "Seedless receive (imported)",
                    timestampEpochMs = now,
                )
            }
        } else if (absorbed.totalImportedGrains > 0L) {
            val fallbackFed = _state.value.selectedFederationId
                ?: snap.federations.firstOrNull()?.federationId
                ?: ""
            listOf(
                EcashActivityRecord(
                    id = "prep_batch_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                    kind = "RECEIVED",
                    fedId = fallbackFed,
                    amountGrains = absorbed.totalImportedGrains,
                    feeGrains = 0L,
                    memo = "Seedless receive (imported)",
                    timestampEpochMs = now,
                ),
            )
        } else {
            emptyList()
        }
        if (records.isEmpty()) return baseActivity
        val existingIds = baseActivity.mapTo(HashSet()) { it.id }
        val toPrepend = records.filter { it.id !in existingIds }
        if (toPrepend.isEmpty()) return baseActivity
        val updated = toPrepend + baseActivity
        saveActivityFile(activityFile(walletNetDir), updated)
        return updated
    }

    private fun saveActivityFile(file: File, records: List<EcashActivityRecord>) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(activityJson.encodeToString(records), Charsets.UTF_8)
            tmp.setReadable(false, false)
            tmp.setReadable(true, true)
            tmp.setWritable(false, false)
            tmp.setWritable(true, true)
            if (!tmp.renameTo(file)) {
                file.writeText(activityJson.encodeToString(records), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    /**
     * One-time best-effort backfill of earlier eCash sends from spent notes that existed before
     * `activity.json` was introduced, skipping spent notes accounted for by withdrawals.
     */
    private fun backfillSentActivityFromSnapshot(snap: EcashSnapshotDto): List<EcashActivityRecord> {
        val reconstructed = ArrayList<EcashActivityRecord>()
        for (fed in snap.federations) {
            val fedNotes = snap.notes
                .filter { it.fedId == fed.federationId }
                .sortedBy { it.id }
            if (fedNotes.none { it.state.equals("SPENT", ignoreCase = true) }) continue

            val meltDebits = snap.pendingMelts
                .filter {
                    it.fedId == fed.federationId &&
                        !it.state.equals("REFUNDED", ignoreCase = true) &&
                        !it.state.equals("EXPIRED", ignoreCase = true)
                }
                .map { it.amountGrains + it.feeReserveGrains }
                .toMutableList()

            val depositAmounts = snap.pendingMintQuotes
                .filter { it.fedId == fed.federationId && it.isIssued }
                .map { it.creditedGrains.takeIf { c -> c > 0L } ?: it.amountGrains }
                .toMutableList()

            val trackedSentAmounts = snap.sentTokens
                .filter { it.fedId == fed.federationId }
                .map { it.amountGrains }
                .toMutableList()

            val swapFee = fed.swapFeeGrains
            for (i in fedNotes.indices) {
                val cur = fedNotes[i]
                if (!cur.state.equals("SPENT", ignoreCase = true)) continue

                val next = fedNotes.getOrNull(i + 1)
                val nextIsDeposit = next != null && depositAmounts.contains(next.amount)
                val diff = if (next != null && !nextIsDeposit && next.amount < cur.amount) {
                    cur.amount - next.amount
                } else {
                    cur.amount
                }

                // Skip if this spent transition matches a recorded withdrawal (melt)
                val meltMatchIdx = meltDebits.indexOfFirst { debit ->
                    diff == debit || (diff >= debit && diff <= debit + swapFee)
                }
                if (meltMatchIdx >= 0) {
                    meltDebits.removeAt(meltMatchIdx)
                    continue
                }

                val sentGrains = (diff - swapFee).coerceAtLeast(1L)
                // Skip if already represented in the canonical `sent_tokens` outbox
                val sentMatchIdx = trackedSentAmounts.indexOfFirst { it == sentGrains }
                if (sentMatchIdx >= 0) {
                    trackedSentAmounts.removeAt(sentMatchIdx)
                    continue
                }
                reconstructed.add(
                    EcashActivityRecord(
                        id = "backfill_${cur.id}",
                        kind = "SENT",
                        fedId = fed.federationId,
                        amountGrains = sentGrains,
                        feeGrains = swapFee,
                        memo = "",
                        timestampEpochMs = 0L,
                        backfilled = true,
                    ),
                )
            }
        }
        // Newest reconstructed payments first
        return reconstructed.reversed()
    }

    /** WalletRepository holds its wallet mutex first; never acquire it from eCash code. */
    internal suspend fun <T> withRenameLock(block: suspend () -> T): T = mutex.withLock { block() }

    internal fun prepareDirectoryRename(oldName: String, newName: String, wallet: WalletData): Pair<String, String>? {
        val old = resolveWalletDir(oldName, wallet, Network.MAINNET).parentFile!!
        val new = resolveWalletDir(newName, wallet, Network.MAINNET).parentFile!!
        if (old == new) return null
        require(!new.exists() && !Files.isSymbolicLink(new.toPath())) {
            "eCash storage for '$newName' already exists; choose a different name"
        }
        if (!old.exists() && !Files.isSymbolicLink(old.toPath())) return null
        require(old.isDirectory && !Files.isSymbolicLink(old.toPath())) { "Invalid eCash storage directory" }
        return old.name to new.name
    }

    /** Must be called under the rename lock. Close successfully before moving native files. */
    internal suspend fun closeForRename(walletName: String, directoryName: String?) {
        if (_state.value.walletName != walletName &&
            (directoryName == null || openWalletDir?.parentFile?.name != directoryName)) return
        if (openWalletDir != null) {
            withContext(ioDispatcher) { backend.close() }
        }
        openWalletDir = null
        activeLockedPreparedDir = null
        openWalletKey = null
        _state.update { it.copy(isReady = false) }
    }

    internal fun updatePreparedIndexForRename(
        oldWalletName: String,
        newWalletName: String,
        newEcashDirName: String?,
    ) {
        if (oldWalletName == newWalletName && newEcashDirName == null) return
        val current = readPreparedIndex().toMutableMap()
        val prevDir = current.remove(oldWalletName)
        val resolved = newEcashDirName ?: prevDir
        if (!resolved.isNullOrBlank()) {
            current[newWalletName] = resolved
        }
        writePreparedIndex(current)
    }

    internal suspend fun forgetWalletPreparedIndex(walletName: String) = mutex.withLock {
        withContext(ioDispatcher) {
            val current = readPreparedIndex().toMutableMap()
            if (current.remove(walletName) != null) {
                writePreparedIndex(current)
            }
        }
        if (_state.value.walletName == walletName && !_state.value.isReady) {
            activeLockedPreparedDir = null
            _state.update {
                it.copy(
                    walletName = null,
                    preparedReceiveStatus = EcashPreparedReceiveStatusDto(network = it.network.rpcName),
                )
            }
        }
    }

    internal fun renameDirectory(name: String): File {
        require(name == File(name).name && name.matches(ECASH_DIR_NAME_REGEX)) {
            "Invalid eCash directory name"
        }
        return File(ecashBaseDir, name)
    }

    internal fun moveRenameDirectory(from: File, to: File) {
        require(from.isDirectory && !Files.isSymbolicLink(from.toPath())) { "Invalid eCash source directory" }
        Files.move(from.toPath(), to.toPath())
    }

    private fun closeLocked() {
        runCatching { backend.close() }
        openWalletDir = null
        openWalletKey = null
    }

    private fun resolvePreparedReceiveDir(walletNetDir: File): File =
        File(walletNetDir, PREPARED_RECEIVE_DIR_NAME)

    private fun preparedIndexFile(): File = File(ecashBaseDir, PREPARED_INDEX_FILE_NAME)

    private fun readPreparedIndex(): Map<String, String> {
        val f = preparedIndexFile()
        if (!f.isFile) return emptyMap()
        return runCatching {
            activityJson.decodeFromString(
                MapSerializer(String.serializer(), String.serializer()),
                f.readText(Charsets.UTF_8),
            )
        }.getOrDefault(emptyMap())
    }

    private fun writePreparedIndex(index: Map<String, String>) {
        runCatching {
            val f = preparedIndexFile()
            if (index.isEmpty()) {
                f.delete()
                return
            }
            ecashBaseDir.mkdirs()
            val encoded = activityJson.encodeToString(
                MapSerializer(String.serializer(), String.serializer()),
                index,
            )
            val tmp = File(ecashBaseDir, "${f.name}.tmp")
            tmp.writeText(encoded, Charsets.UTF_8)
            tmp.setReadable(false, false)
            tmp.setReadable(true, true)
            tmp.setWritable(false, false)
            tmp.setWritable(true, true)
            if (!tmp.renameTo(f)) {
                f.writeText(encoded, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun recordWalletPreparedDir(walletName: String, walletNetDir: File) {
        val dirName = walletNetDir.parentFile?.name ?: return
        if (!dirName.matches(ECASH_DIR_NAME_REGEX)) return
        val current = readPreparedIndex().toMutableMap()
        if (current[walletName] == dirName) return
        current[walletName] = dirName
        writePreparedIndex(current)
    }

    private fun resolveLockedPreparedReceiveDir(walletName: String?, network: Network): File? {
        if (walletName.isNullOrBlank()) return null
        val indexedDirName = readPreparedIndex()[walletName]
        if (!indexedDirName.isNullOrBlank() && indexedDirName.matches(ECASH_DIR_NAME_REGEX)) {
            val walletRoot = File(ecashBaseDir, indexedDirName)
            if (walletRoot.isDirectory && !Files.isSymbolicLink(walletRoot.toPath())) {
                val prepDir = File(File(walletRoot, network.rpcName), PREPARED_RECEIVE_DIR_NAME)
                if (prepDir.isDirectory && !Files.isSymbolicLink(prepDir.toPath())) {
                    return prepDir
                }
            }
        }
        // Fallback for upgrades prior to `.prepared_index.json`: only resolve if there is a unique
        // `<safeName>_<12hex>` companion directory containing a prepared store for `network`.
        val safeName = walletName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "wallet" }
        val prefix = "${safeName}_"
        val matches = ecashBaseDir.listFiles().orEmpty().mapNotNull { candidate ->
            if (!candidate.isDirectory || Files.isSymbolicLink(candidate.toPath())) return@mapNotNull null
            if (!candidate.name.startsWith(prefix) || !candidate.name.matches(ECASH_DIR_NAME_REGEX)) {
                return@mapNotNull null
            }
            val prepDir = File(File(candidate, network.rpcName), PREPARED_RECEIVE_DIR_NAME)
            if (prepDir.isDirectory && !Files.isSymbolicLink(prepDir.toPath())) prepDir else null
        }
        return matches.singleOrNull()
    }

    private suspend fun loadPreparedStatusBestEffort(
        prepDir: File?,
        network: Network,
        fedIdHex: String?,
    ): EcashPreparedReceiveStatusDto {
        if (prepDir == null || !prepDir.isDirectory || !backend.isAvailable) {
            return EcashPreparedReceiveStatusDto(network = network.rpcName)
        }
        return runCatching {
            withContext(ioDispatcher) {
                backend.getPreparedReceiveStatus(prepDir.absolutePath, network.rpcName, fedIdHex)
            }
        }.getOrDefault(EcashPreparedReceiveStatusDto(network = network.rpcName))
    }

    private fun resolveWalletDir(walletName: String, wallet: WalletData, network: Network): File {
        val safeName = walletName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "wallet" }
        val seedSource = wallet.mnemonicEntropyHex
            ?: wallet.masterSeedHex
            ?: wallet.keys.firstOrNull()?.addrHashHex
            ?: safeName
        val fp = HexCodec.encode(
            Blake3.hash("scruple-android-ecash-dir-v1:$seedSource".toByteArray(Charsets.UTF_8)),
        ).take(12)
        return File(File(ecashBaseDir, "${safeName}_$fp"), network.rpcName)
    }

    companion object {
        private const val ACTIVITY_FILE_NAME = "activity.json"
        private const val DEFAULT_MINT_MARKER_FILE_NAME = "default_mint.marker"
        private const val PREPARED_RECEIVE_DIR_NAME = "prepared_receive"
        private const val PREPARED_INDEX_FILE_NAME = ".prepared_index.json"
        private val ECASH_DIR_NAME_REGEX = Regex("[A-Za-z0-9._-]+_[0-9a-f]{12}")
        const val DEFAULT_PREPARED_RECEIVE_TARGET = 8

        fun defaultMintUrlFor(network: Network): String? = when (network) {
            Network.MAINNET -> EcashConstants.DEFAULT_MAINNET_MINT_URL
            Network.TESTNET, Network.DEVNET -> null
        }

        /** Normalizes a user-entered mint address, defaulting bare hostnames to `https://`. */
        fun normalizeMintUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return ""
            val lower = trimmed.lowercase()
            if (lower.startsWith("https://") || lower.startsWith("http://")) {
                return trimmed
            }
            val isLoopback = lower.startsWith("127.0.0.1") ||
                lower.startsWith("localhost") ||
                lower.startsWith("[::1]")
            return if (isLoopback) "http://$trimmed" else "https://$trimmed"
        }

        /** Strips optional URI scheme prefixes (`scruple:`, `ecash:`, `scash:`) around a `scashA...` token. */
        fun normalizeEcashTokenInput(raw: String): String {
            var s = raw.trim()
            val lower = s.lowercase()
            s = when {
                lower.startsWith("scruple://ecash/") -> s.substring("scruple://ecash/".length)
                lower.startsWith("scruple:ecash:") -> s.substring("scruple:ecash:".length)
                lower.startsWith("scruple:") -> s.substring("scruple:".length).removePrefix("//")
                lower.startsWith("ecash:") -> s.substring("ecash:".length).removePrefix("//")
                lower.startsWith("scash:") -> s.substring("scash:".length).removePrefix("//")
                else -> s
            }
            return s.trim()
        }

        fun looksLikeEcashToken(raw: String): Boolean =
            normalizeEcashTokenInput(raw).startsWith(EcashConstants.TOKEN_PREFIX)

        /**
         * Filters legacy/received `activity.json` records against the canonical `sent_tokens`
         * outbox so Sent eCash rows are never duplicated while preserving RECEIVED rows and
         * pre-upgrade historical SENT rows that have no outbox entry.
         */
        fun filterNonDuplicateActivity(
            activityHistory: List<EcashActivityRecord>,
            sentTokens: List<EcashSentTokenDto>,
        ): List<EcashActivityRecord> {
            if (activityHistory.isEmpty() || sentTokens.isEmpty()) return activityHistory
            val sentById = sentTokens.associateBy { it.id }
            val consumedIndices = HashSet<Int>()
            val indexById = sentTokens.withIndex().associate { (idx, st) -> st.id to idx }

            // Pass 1: reserve exact `sentId` matches first so they never shadow heuristic matches.
            val exactDroppedRecordIndices = HashSet<Int>()
            activityHistory.forEachIndexed { recIdx, rec ->
                if (rec.kind.equals("SENT", ignoreCase = true)) {
                    val sid = rec.sentId
                    if (sid != null && sentById.containsKey(sid)) {
                        exactDroppedRecordIndices.add(recIdx)
                        indexById[sid]?.let { consumedIndices.add(it) }
                    }
                }
            }

            // Pass 2: keep all non-SENT records and any legacy SENT record without a 1-to-1 match.
            val result = ArrayList<EcashActivityRecord>(activityHistory.size)
            activityHistory.forEachIndexed { recIdx, rec ->
                if (recIdx in exactDroppedRecordIndices) return@forEachIndexed
                if (!rec.kind.equals("SENT", ignoreCase = true)) {
                    result.add(rec)
                    return@forEachIndexed
                }
                val matchIdx = sentTokens.indices.firstOrNull { idx ->
                    if (idx in consumedIndices) return@firstOrNull false
                    val st = sentTokens[idx]
                    if (!st.fedId.equals(rec.fedId, ignoreCase = true)) return@firstOrNull false
                    if (st.amountGrains != rec.amountGrains) return@firstOrNull false
                    if (rec.backfilled) return@firstOrNull true
                    val recSec = rec.timestampEpochMs / 1_000L
                    if (st.createdUnix > 0L && recSec > 0L) {
                        st.memo.trim() == rec.memo.trim() && abs(recSec - st.createdUnix) <= 120L
                    } else {
                        // One side lacks timestamp (e.g. BIP-39 restored sent token); allow blank
                        // memo on the restored record, otherwise require memo agreement.
                        st.memo.isBlank() || st.memo.trim() == rec.memo.trim()
                    }
                }
                if (matchIdx != null) {
                    consumedIndices.add(matchIdx)
                } else {
                    result.add(rec)
                }
            }
            return result
        }
    }
}

private inline fun <T> runCatchingCancelSafe(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        Result.failure(t)
    }
