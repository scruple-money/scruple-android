package com.scruple.wallet.data.repository

import com.scruple.wallet.core.codec.HexCodec
import com.scruple.wallet.core.crypto.AddressCodec
import com.scruple.wallet.core.crypto.Bip39
import com.scruple.wallet.core.crypto.MultisigPairingCodec
import com.scruple.wallet.core.crypto.ScrupleHd
import com.scruple.wallet.core.crypto.NativeSqisignBackend
import com.scruple.wallet.core.crypto.SqisignBackend
import com.scruple.wallet.core.model.AddressInfo
import com.scruple.wallet.core.model.BalanceBreakdown
import com.scruple.wallet.core.model.CosignerRole
import com.scruple.wallet.core.model.FeeRatePresets
import com.scruple.wallet.core.model.KeyRecord
import com.scruple.wallet.core.model.MultisigConfig
import com.scruple.wallet.core.model.OutPoint
import com.scruple.wallet.core.model.PartialTx
import com.scruple.wallet.core.model.RescanSummary
import com.scruple.wallet.core.model.SavedMultisigVault
import com.scruple.wallet.core.model.VaultBackupConfig
import com.scruple.wallet.core.model.VaultCosigner
import com.scruple.wallet.core.model.SpendableUtxo
import com.scruple.wallet.core.model.Transaction
import com.scruple.wallet.core.model.TxBuildPreview
import com.scruple.wallet.core.model.TxBump
import com.scruple.wallet.core.model.TxOutput
import com.scruple.wallet.core.model.UnconfirmedTxInfo
import com.scruple.wallet.core.model.Utxo
import com.scruple.wallet.core.model.WalletData
import com.scruple.wallet.core.params.Network
import com.scruple.wallet.core.params.NetworkParams
import com.scruple.wallet.core.params.ScrupleConstants
import com.scruple.wallet.core.tx.CoinSelector
import com.scruple.wallet.core.tx.FeeEstimator
import com.scruple.wallet.core.tx.MultisigBuilder
import com.scruple.wallet.core.tx.MultisigSignatureProgress
import com.scruple.wallet.core.tx.RbfBuilder
import com.scruple.wallet.core.tx.WalletManager
import com.scruple.wallet.data.settings.SettingsRepository
import com.scruple.wallet.data.settings.PendingWalletRename
import com.scruple.wallet.data.store.FileWalletStore
import com.scruple.wallet.data.store.UnlockedWalletSession
import com.scruple.wallet.data.store.WalletFileInfo
import com.scruple.wallet.data.store.WalletStore
import com.scruple.wallet.miner.PayoutAddress
import com.scruple.wallet.network.dto.AddressHistoryEntryDto
import com.scruple.wallet.network.dto.BumpTxResultDto
import com.scruple.wallet.network.dto.DoubleSpendProofDto
import com.scruple.wallet.network.dto.HistoryInputDto
import com.scruple.wallet.network.dto.HistoryOutputDto
import com.scruple.wallet.network.dto.MempoolSummaryDto
import com.scruple.wallet.network.dto.OutPointDto
import com.scruple.wallet.network.dto.OutputDto
import com.scruple.wallet.network.dto.SpendableUtxoDto
import com.scruple.wallet.network.dto.SubmitTxResultDto
import com.scruple.wallet.network.dto.TxDetailDto
import com.scruple.wallet.network.dto.UtxoDto
import com.scruple.wallet.network.node.FeeRateTiers
import com.scruple.wallet.network.node.NodeManager
import com.scruple.wallet.network.rpc.ScrupleRpcApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Arrays

/**
 * Snapshot of active wallet session, balance breakdown, synced UTXOs, history, addresses,
 * live mempool fee presets, and double-spend alerts exposed by [WalletRepository].
 */
data class WalletRepoState(
    val isInitialized: Boolean = false,
    val wallets: List<WalletFileInfo> = emptyList(),
    val activeWalletName: String? = null,
    val isLocked: Boolean = true,
    val isEncrypted: Boolean = false,
    val activeWallet: WalletData? = null,
    val activeNetwork: Network = Network.MAINNET,
    val chainHeight: Long = 0L,
    val coinbaseMaturity: Long = NetworkParams.Mainnet.coinbaseMaturity,
    val utxos: List<SpendableUtxo> = emptyList(),
    val balance: BalanceBreakdown = BalanceBreakdown(),
    val history: List<AddressHistoryEntryDto> = emptyList(),
    val addresses: List<AddressInfo> = emptyList(),
    val feePresets: FeeRatePresets = FeeRatePresets(),
    val dsProofs: List<DoubleSpendProofDto> = emptyList(),
    val isSyncing: Boolean = false,
    val lastSyncedEpochMs: Long? = null,
    val lastError: String? = null,
) {
    val hasWallets: Boolean get() = wallets.isNotEmpty()
    val isUnlocked: Boolean get() = !isLocked && activeWallet != null
}

/** Result returned when creating a brand-new HD wallet (includes the one-time 24-word mnemonic). */
data class CreatedWalletResult(
    val info: WalletFileInfo,
    val wallet: WalletData,
    val mnemonic: String,
)

/** Result returned after signing and broadcasting a standard or coin-control transaction. */
data class SendTxResult(
    val tx: Transaction,
    val preview: TxBuildPreview,
    val rpcResult: SubmitTxResultDto,
)

/** Result returned after building and broadcasting an Ownership-Proven FSS-RBF fee bump. */
data class BumpFeeResult(
    val bump: TxBump,
    val preview: TxBuildPreview,
    val rpcResult: BumpTxResultDto,
)

/** Live confirmed + mempool balance, used-address, and activity snapshot for an `xsl2:` multisig vault. */
data class VaultBalanceSnapshot(
    val matureGrains: Long = 0L,
    val immatureGrains: Long = 0L,
    val unconfirmedIncomingGrains: Long = 0L,
    val pendingOutgoingGrains: Long = 0L,
    val utxoCount: Int = 0,
    val utxos: List<SpendableUtxo> = emptyList(),
    val recentActivity: List<AddressHistoryEntryDto> = emptyList(),
    val usedAddrHashes: Set<String> = emptySet(),
)

/**
 * Coordinates desktop-compatible multi-wallet storage ([WalletStore]), pure-Kotlin protocol
 * operations (`core/tx/`), persisted settings ([SettingsRepository]), and live node RPC sync
 * ([NodeManager] / [ScrupleRpcApi]).
 */
class WalletRepository(
    private val walletStore: WalletStore,
    private val nodeManager: NodeManager,
    private val settingsRepository: SettingsRepository,
    private val sqisignBackend: SqisignBackend = NativeSqisignBackend,
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
    private val ecashRepository: EcashRepository? = null,
) {
    private val mutex = Mutex()

    @Volatile
    private var unlockedSession: UnlockedWalletSession? = null

    @Volatile
    private var lastObservedNodeNetwork: Network? = nodeReportedNetworkOrNull()

    @Volatile
    private var explicitNetworkOverride: Network? = null

    @Volatile
    private var hasInitialized: Boolean = false

    @Volatile
    private var explicitlyLockedByUser: Boolean = false

    private var renameRecoveryRequired = false

    private val _state: MutableStateFlow<WalletRepoState> = run {
        val initialNetwork = lastObservedNodeNetwork ?: Network.MAINNET
        MutableStateFlow(
            WalletRepoState(
                activeNetwork = initialNetwork,
                coinbaseMaturity = resolveCoinbaseMaturity(initialNetwork),
            ),
        )
    }
    val state: StateFlow<WalletRepoState> = _state.asStateFlow()

    /** Lowercase 64-hex address hashes known to have been seen on-chain or holding live UTXOs. */
    private val knownUsedHashes = LinkedHashSet<String>()

    /** Bounded cache of decoded mempool transactions for fallback `get_tx` scanning. */
    private val mempoolTxCache = LinkedHashMap<String, TxDetailDto>()

    // -----------------------------------------------------------------------
    // Lifecycle & Multi-Wallet Management
    // -----------------------------------------------------------------------

    /**
     * Load available wallets from disk and restore the previously active wallet from settings
     * (auto-opening if unencrypted, or marking locked if passphrase-protected).
     */
    suspend fun initialize(): WalletRepoState = mutex.withLock {
        try {
            recoverPendingRenameLocked()
            renameRecoveryRequired = false
        } catch (failure: Throwable) {
            renameRecoveryRequired = true
            throw failure
        }
        val wallets = walletStore.listWallets()
        val savedName = settingsRepository.getSettings().activeWalletFilename
        val target = wallets.firstOrNull { it.name == savedName } ?: wallets.firstOrNull()
        val network = resolveActiveNetwork()
        val maturity = resolveCoinbaseMaturity(network)
        hasInitialized = true
        explicitlyLockedByUser = false

        if (target == null) {
            clearSessionLocked()
            _state.value = WalletRepoState(
                isInitialized = true,
                wallets = wallets,
                activeNetwork = network,
                coinbaseMaturity = maturity,
                feePresets = nodeManager.state.value.feeTiers.toCore(),
                dsProofs = nodeManager.state.value.dsProofs,
            )
            return@withLock _state.value
        }

        if (!target.encrypted) {
            val opened = runCatching { walletStore.openWallet(target.name, passphrase = null) }
            val session = opened.getOrNull()
            if (session != null) {
                replaceSessionLocked(session)
                settingsRepository.setActiveWalletFilename(session.name)
                knownUsedHashes.clear()
                _state.value = buildUnlockedStateLocked(
                    wallets = wallets,
                    session = session,
                    utxos = emptyList(),
                    history = emptyList(),
                    lastError = null,
                )
                return@withLock _state.value
            }
        }

        // Wallet is encrypted (or failed unencrypted auto-open): wait for user passphrase.
        clearSessionLocked()
        _state.value = WalletRepoState(
            isInitialized = true,
            wallets = wallets,
            activeWalletName = target.name,
            isLocked = true,
            isEncrypted = target.encrypted,
            activeWallet = null,
            activeNetwork = network,
            coinbaseMaturity = maturity,
            feePresets = nodeManager.state.value.feeTiers.toCore(),
            dsProofs = nodeManager.state.value.dsProofs,
        )
        _state.value
    }

    /**
     * Ensures local wallet state has been loaded at least once if it has not been initialized yet
     * and the user has not explicitly locked the wallet (prevents startup races with mining).
     */
    suspend fun ensureInitialized(): WalletRepoState {
        if (hasInitialized || explicitlyLockedByUser || _state.value.isUnlocked) {
            return _state.value
        }
        return initialize()
    }

    /** Reload wallet file list from storage without altering the unlocked session. */
    suspend fun refreshWalletList(): List<WalletFileInfo> = mutex.withLock {
        val wallets = walletStore.listWallets()
        _state.update { it.copy(wallets = wallets) }
        wallets
    }

    /**
     * Immediately apply a network switch (`MAINNET` / `TESTNET` / `DEVNET`) even while offline:
     * updates [WalletRepoState.activeNetwork] and `coinbaseMaturity`, re-encodes all wallet
     * [AddressInfo] Bech32m strings (`xsl1...` / `txsl1...` / `dxsl1...`), and when
     * [clearChainData] is `true` and the network actually changed, clears stale chain UTXOs,
     * history, double-spend proofs, and fee presets so funds from the prior chain never leak.
     */
    suspend fun onNetworkChanged(
        network: Network,
        clearChainData: Boolean = true,
    ): WalletRepoState = mutex.withLock {
        lastObservedNodeNetwork = nodeReportedNetworkOrNull()
        explicitNetworkOverride = network
        val cur = _state.value
        val networkChanged = cur.activeNetwork != network
        val shouldClear = clearChainData && networkChanged
        val maturity = NetworkParams.forNetwork(network).coinbaseMaturity

        if (shouldClear) {
            knownUsedHashes.clear()
            mempoolTxCache.clear()
        }

        val nextUtxos = if (shouldClear) emptyList() else cur.utxos
        val baseHistory = if (shouldClear) emptyList() else cur.history
        val nextDsProofs = if (shouldClear) emptyList() else cur.dsProofs
        val nextFeePresets = if (shouldClear) FeeRatePresets() else cur.feePresets
        val nextHeight = if (shouldClear) 0L else cur.chainHeight
        val nextSyncedAt = if (shouldClear) null else cur.lastSyncedEpochMs

        val wallet = unlockedSession?.wallet
        val utxoMap = nextUtxos.associate { it.outpoint to it.utxo }
        val nextHistory = if (wallet != null && !shouldClear) {
            mergeLocalPendingIntoHistory(wallet, utxoMap, baseHistory)
        } else {
            baseHistory
        }
        val unconfirmedTxs = extractUnconfirmedTxs(nextHistory)
        val nextBalance = if (wallet != null) {
            WalletManager.availableBalance(
                wallet = wallet,
                utxos = utxoMap,
                currentHeight = nextHeight,
                coinbaseMaturity = maturity,
                unconfirmedTxs = unconfirmedTxs,
            )
        } else {
            BalanceBreakdown()
        }
        val nextAddresses = if (wallet != null) {
            buildAddressInfoList(
                wallet = wallet,
                network = network,
                utxos = nextUtxos,
                usedHashes = knownUsedHashes,
            )
        } else {
            emptyList()
        }

        val updated = cur.copy(
            activeNetwork = network,
            chainHeight = nextHeight,
            coinbaseMaturity = maturity,
            utxos = nextUtxos,
            balance = nextBalance,
            history = nextHistory,
            addresses = nextAddresses,
            feePresets = nextFeePresets,
            dsProofs = nextDsProofs,
            lastSyncedEpochMs = nextSyncedAt,
            lastError = if (shouldClear) null else cur.lastError,
        )
        _state.value = updated
        updated
    }

    /** Create a new 24-word HD wallet (supporting optional 32-byte BYOE entropy and Argon2id passphrase). */
    suspend fun createWallet(
        name: String,
        entropy32: ByteArray? = null,
        passphrase: String? = null,
    ): Result<CreatedWalletResult> = mutex.withLock {
        runCatchingCancelSafe {
            check(!renameRecoveryRequired) { "Restart the app to recover the pending wallet rename" }
            val (wallet, mnemonic, info) = walletStore.createWallet(name, entropy32, passphrase)
            val session = UnlockedWalletSession(
                name = info.name,
                file = info.file,
                encrypted = info.encrypted,
                wallet = wallet,
                passphraseChars = passphrase?.takeIf { it.isNotEmpty() }?.toCharArray(),
            )
            replaceSessionLocked(session)
            hasInitialized = true
            explicitlyLockedByUser = false
            settingsRepository.setActiveWalletFilename(info.name)
            knownUsedHashes.clear()
            val wallets = walletStore.listWallets()
            _state.value = buildUnlockedStateLocked(
                wallets = wallets,
                session = session,
                utxos = emptyList(),
                history = emptyList(),
                lastError = null,
            )
            CreatedWalletResult(info = info, wallet = wallet, mnemonic = mnemonic)
        }.onFailure { err ->
            _state.update { it.copy(lastError = err.message ?: "Failed to create wallet") }
        }
    }

    /** Recover a deterministic HD wallet from a BIP-39 mnemonic phrase. */
    suspend fun recoverFromMnemonic(
        name: String,
        mnemonic: String,
        passphrase: String? = null,
        gapLimit: Int = ScrupleConstants.DEFAULT_GAP_LIMIT,
    ): Result<WalletFileInfo> = mutex.withLock {
        runCatchingCancelSafe {
            check(!renameRecoveryRequired) { "Restart the app to recover the pending wallet rename" }
            val (wallet, info) = walletStore.importWalletFromMnemonic(name, mnemonic, passphrase, gapLimit)
            val session = UnlockedWalletSession(
                name = info.name,
                file = info.file,
                encrypted = info.encrypted,
                wallet = wallet,
                passphraseChars = passphrase?.takeIf { it.isNotEmpty() }?.toCharArray(),
            )
            replaceSessionLocked(session)
            hasInitialized = true
            explicitlyLockedByUser = false
            settingsRepository.setActiveWalletFilename(info.name)
            knownUsedHashes.clear()
            val wallets = walletStore.listWallets()
            _state.value = buildUnlockedStateLocked(
                wallets = wallets,
                session = session,
                utxos = emptyList(),
                history = emptyList(),
                lastError = null,
            )
            info
        }.onFailure { err ->
            _state.update { it.copy(lastError = err.message ?: "Failed to recover wallet") }
        }
    }

    /**
     * Create or recover an isolated SIP-0003 sub-wallet from a portable `xslsubA...` envelope.
     */
    suspend fun recoverFromSubSeed(
        name: String,
        subSeedToken: String,
        passphrase: String? = null,
        gapLimit: Int = ScrupleConstants.DEFAULT_GAP_LIMIT,
    ): Result<WalletFileInfo> = mutex.withLock {
        runCatchingCancelSafe {
            check(!renameRecoveryRequired) { "Restart the app to recover the pending wallet rename" }
            val (wallet, info) = walletStore.importWalletFromSubSeed(name, subSeedToken, passphrase, gapLimit)
            val session = UnlockedWalletSession(
                name = info.name,
                file = info.file,
                encrypted = info.encrypted,
                wallet = wallet,
                passphraseChars = passphrase?.takeIf { it.isNotEmpty() }?.toCharArray(),
            )
            replaceSessionLocked(session)
            hasInitialized = true
            explicitlyLockedByUser = false
            settingsRepository.setActiveWalletFilename(info.name)
            knownUsedHashes.clear()
            val wallets = walletStore.listWallets()
            _state.value = buildUnlockedStateLocked(
                wallets = wallets,
                session = session,
                utxos = emptyList(),
                history = emptyList(),
                lastError = null,
            )
            info
        }.onFailure { err ->
            _state.update { it.copy(lastError = err.message ?: "Failed to import SIP-0003 sub-seed wallet") }
        }
    }

    /**
     * Derive a deterministic SIP-0003 `xslsubA...` envelope for child slot [slotIndex] (`>= 1`)
     * from the currently unlocked primary HD wallet. Refuses sub-seed and legacy non-HD wallets.
     */
    suspend fun deriveSubSeedToken(slotIndex: Long): Result<String> = mutex.withLock {
        runCatchingCancelSafe {
            val session = requireUnlockedSessionLocked()
            session.wallet.deriveSubSeedToken(slotIndex)
        }
    }

    /** Import an existing desktop `wallet.json` (encrypted v1 envelope or plaintext). */
    suspend fun importDesktopWalletJson(
        name: String,
        rawJson: String,
        passphrase: String? = null,
    ): Result<WalletFileInfo> = mutex.withLock {
        runCatchingCancelSafe {
            check(!renameRecoveryRequired) { "Restart the app to recover the pending wallet rename" }
            val (wallet, info) = walletStore.importDesktopWalletJson(name, rawJson, passphrase)
            val session = UnlockedWalletSession(
                name = info.name,
                file = info.file,
                encrypted = info.encrypted,
                wallet = wallet,
                passphraseChars = passphrase?.takeIf { it.isNotEmpty() }?.toCharArray(),
            )
            replaceSessionLocked(session)
            hasInitialized = true
            explicitlyLockedByUser = false
            settingsRepository.setActiveWalletFilename(info.name)
            knownUsedHashes.clear()
            val wallets = walletStore.listWallets()
            _state.value = buildUnlockedStateLocked(
                wallets = wallets,
                session = session,
                utxos = emptyList(),
                history = emptyList(),
                lastError = null,
            )
            info
        }.onFailure { err ->
            _state.update { it.copy(lastError = err.message ?: "Failed to import wallet JSON") }
        }
    }

    /** Export raw desktop-compatible JSON for [name] (defaults to the active wallet). */
    suspend fun exportWalletJson(name: String? = null): Result<String> = mutex.withLock {
        runCatchingCancelSafe {
            val target = name ?: _state.value.activeWalletName
                ?: throw IllegalStateException("No wallet selected for export")
            walletStore.exportWalletJson(target)
        }
    }

    /** Open/unlock a wallet by [name] using optional [passphrase]. */
    suspend fun openWallet(name: String, passphrase: String? = null): Result<WalletData> = mutex.withLock {
        runCatchingCancelSafe {
            check(!renameRecoveryRequired) { "Restart the app to recover the pending wallet rename" }
            val session = walletStore.openWallet(name, passphrase)
            val switching = unlockedSession?.name != session.name
            replaceSessionLocked(session)
            hasInitialized = true
            explicitlyLockedByUser = false
            settingsRepository.setActiveWalletFilename(session.name)
            if (switching) {
                knownUsedHashes.clear()
            }
            val wallets = walletStore.listWallets()
            _state.value = buildUnlockedStateLocked(
                wallets = wallets,
                session = session,
                utxos = if (switching) emptyList() else _state.value.utxos,
                history = if (switching) emptyList() else _state.value.history,
                lastError = null,
            )
            session.wallet
        }.onFailure { err ->
            _state.update { it.copy(lastError = err.message ?: "Failed to unlock wallet") }
        }
    }

    /** Return the unlocked wallet's passphrase (if encrypted) for co-encrypting companion eCash storage. */
    fun currentSessionPassphraseOrNull(): String? = unlockedSession?.passphraseOrNull()

    /** Lock the active wallet and zeroize in-memory passphrase characters. */
    suspend fun lockWallet() = mutex.withLock {
        explicitlyLockedByUser = true
        val activeName = _state.value.activeWalletName
        val encrypted = _state.value.isEncrypted
        val wallets = _state.value.wallets
        clearSessionLocked()
        knownUsedHashes.clear()
        mempoolTxCache.clear()
        val network = resolveActiveNetwork()
        _state.value = WalletRepoState(
            isInitialized = true,
            wallets = wallets,
            activeWalletName = activeName,
            isLocked = true,
            isEncrypted = encrypted,
            activeWallet = null,
            activeNetwork = network,
            coinbaseMaturity = resolveCoinbaseMaturity(network),
            feePresets = nodeManager.state.value.feeTiers.toCore(),
            dsProofs = nodeManager.state.value.dsProofs,
        )
    }

    /**
     * Switch the selected locked wallet without unlocking it, so the locked unlock card and
     * wallet-scoped prepared-receive status immediately reflect the chosen wallet (and clear any
     * previously selected wallet's prepared-receive pool).
     */
    suspend fun selectLockedWallet(name: String): Result<WalletRepoState> = mutex.withLock {
        runCatchingCancelSafe {
            check(!renameRecoveryRequired) { "Restart the app to recover the pending wallet rename" }
            val wallets = walletStore.listWallets()
            val target = wallets.firstOrNull { it.name == name }
                ?: throw IllegalArgumentException("Wallet '$name' not found")
            if (_state.value.isUnlocked) {
                throw IllegalStateException("Cannot select locked wallet while another wallet is unlocked")
            }
            settingsRepository.setActiveWalletFilename(target.name)
            val network = resolveActiveNetwork()
            val updated = WalletRepoState(
                isInitialized = true,
                wallets = wallets,
                activeWalletName = target.name,
                isLocked = true,
                isEncrypted = target.encrypted,
                activeWallet = null,
                activeNetwork = network,
                coinbaseMaturity = resolveCoinbaseMaturity(network),
                feePresets = nodeManager.state.value.feeTiers.toCore(),
                dsProofs = nodeManager.state.value.dsProofs,
            )
            _state.value = updated
            updated
        }
    }

    /** Encrypt an unencrypted wallet or rotate the Argon2id + ChaCha20-Poly1305 passphrase. */
    suspend fun encryptOrChangePassphrase(
        currentPassphrase: String? = null,
        newPassphrase: String,
        name: String? = null,
    ): Result<Unit> = mutex.withLock {
        runCatchingCancelSafe {
            check(!renameRecoveryRequired) { "Restart the app to recover the pending wallet rename" }
            val target = name ?: _state.value.activeWalletName
                ?: throw IllegalStateException("No active wallet selected")
            val effectiveCurrent = currentPassphrase ?: unlockedSession
                ?.takeIf { it.name == target }
                ?.passphraseOrNull()
            walletStore.encryptOrChangePassphrase(target, effectiveCurrent, newPassphrase)
            val refreshed = walletStore.openWallet(target, newPassphrase)
            replaceSessionLocked(refreshed)
            val wallets = walletStore.listWallets()
            _state.value = buildUnlockedStateLocked(
                wallets = wallets,
                session = refreshed,
                utxos = _state.value.utxos,
                history = _state.value.history,
                lastError = null,
            )
        }.onFailure { err ->
            _state.update { it.copy(lastError = err.message ?: "Failed to update wallet passphrase") }
        }
    }

    /**
     * Rename a local wallet and its exact seed-scoped eCash directory. The raw wallet file
     * is moved, not decrypted/re-encrypted or reconstructed. Inactive wallets stay inactive.
     */
    suspend fun renameWallet(name: String, requestedName: String, passphrase: String? = null): Result<WalletFileInfo> =
        mutex.withLock {
            val result = runCatchingCancelSafe {
                val store = walletStore as? FileWalletStore ?: error("Wallet renaming is unavailable")
                val ecash = ecashRepository ?: error("eCash storage is not configured for wallet renaming")
                check(settingsRepository.pendingWalletRename() == null) { "Restart the app to recover the pending wallet rename" }
                val (source, target) = store.prepareRename(name, requestedName)
                if (source == target) return@runCatchingCancelSafe source
                val session = unlockedSession?.takeIf { it.name == source.name }
                val secret = if (source.encrypted) session?.passphraseOrNull() ?: passphrase else null
                val wallet = session?.wallet ?: store.readForRename(source, secret)
                val active = _state.value.activeWalletName == source.name
                val renamedList = store.listWallets().map { if (it.name == source.name) target else it }
                    .sortedBy { it.name.lowercase() }
                // Do not suspend cancellably between the filesystem moves and the settings commit.
                withContext(NonCancellable) {
                    ecash.withRenameLock {
                        val dirs = ecash.prepareDirectoryRename(source.name, target.name, wallet)
                        val record = PendingWalletRename(
                            oldFile = source.file.name,
                            newFile = target.file.name,
                            oldEcashDirectory = dirs?.first,
                            newEcashDirectory = dirs?.second,
                            updateActiveWallet = active ||
                                settingsRepository.getSettings().activeWalletFilename == source.name,
                        )
                        ecash.closeForRename(source.name, dirs?.first)
                        settingsRepository.beginWalletRename(record)
                        try {
                            if (dirs != null) ecash.moveRenameDirectory(
                                ecash.renameDirectory(dirs.first), ecash.renameDirectory(dirs.second),
                            )
                            store.moveWalletFile(source.file, target.file)
                            ecash.updatePreparedIndexForRename(source.name, target.name, dirs?.second)
                            settingsRepository.finishWalletRename(record, committed = true)
                        } catch (failure: Throwable) {
                            try {
                                if (target.file.exists() && !source.file.exists()) {
                                    store.moveWalletFile(target.file, source.file)
                                }
                                reconcileEcashRenameLocked(ecash, record, committed = false)
                                settingsRepository.finishWalletRename(record, committed = false)
                            } catch (rollbackFailure: Throwable) {
                                // Keep the durable intent; initialization can recover without a passphrase.
                                failure.addSuppressed(rollbackFailure)
                                renameRecoveryRequired = true
                                clearSessionLocked()
                                explicitlyLockedByUser = true
                                _state.update { it.copy(activeWallet = null, isLocked = true) }
                            }
                            throw failure
                        }
                        val nextSession = session?.let {
                            UnlockedWalletSession(target.name, target.file, it.encrypted, it.wallet, secret?.toCharArray())
                        }
                        store.updateRenamedSession(source, target, secret)
                        if (nextSession != null) replaceSessionLocked(nextSession)
                        _state.update { current ->
                            current.copy(
                                wallets = renamedList,
                                activeWalletName = if (active) target.name else current.activeWalletName,
                                lastError = null,
                            )
                        }
                    }
                }
                target
            }.onFailure { err ->
                _state.update { it.copy(lastError = err.message ?: "Failed to rename wallet") }
            }
            // Reopen the companion only if this operation closed the selected wallet. Its
            // open failure is independent of the completed filesystem transaction.
            val current = _state.value
            val companion = ecashRepository
            if (companion != null && current.isUnlocked && !companion.state.value.isReady &&
                (current.activeWalletName == name || current.activeWalletName == result.getOrNull()?.name)) {
                companion.syncWithWalletSession(
                    current.activeWalletName, current.activeWallet, currentSessionPassphraseOrNull(), current.activeNetwork,
                )
            }
            result
        }

    /** At startup, complete or undo an interrupted operation based on the surviving wallet file. */
    private suspend fun recoverPendingRenameLocked() {
        val record = settingsRepository.pendingWalletRename() ?: return
        val store = walletStore as? FileWalletStore ?: error("Cannot recover wallet rename")
        val ecash = ecashRepository ?: error("Cannot recover eCash wallet rename")
        withContext(NonCancellable) {
            ecash.withRenameLock {
                val old = store.renameFile(record.oldFile)
                val new = store.renameFile(record.newFile)
                check(old.isFile xor new.isFile) { "Ambiguous interrupted wallet rename; files were preserved" }
                val committed = new.isFile
                reconcileEcashRenameLocked(ecash, record, committed = committed)
                if (committed) {
                    ecash.updatePreparedIndexForRename(
                        oldWalletName = old.nameWithoutExtension,
                        newWalletName = new.nameWithoutExtension,
                        newEcashDirName = record.newEcashDirectory,
                    )
                }
                settingsRepository.finishWalletRename(record, committed = committed)
            }
        }
    }

    private fun reconcileEcashRenameLocked(ecash: EcashRepository, record: PendingWalletRename, committed: Boolean) {
        val oldName = record.oldEcashDirectory ?: return
        val newName = checkNotNull(record.newEcashDirectory)
        val old = ecash.renameDirectory(oldName)
        val new = ecash.renameDirectory(newName)
        check(old.isDirectory xor new.isDirectory) { "Ambiguous interrupted eCash rename; directories were preserved" }
        val from = if (committed) old else new
        val to = if (committed) new else old
        if (from.isDirectory) ecash.moveRenameDirectory(from, to)
    }

    /** Delete a wallet file from local storage. */
    suspend fun deleteWallet(name: String): Result<Boolean> = mutex.withLock {
        runCatchingCancelSafe {
            check(!renameRecoveryRequired) { "Restart the app to recover the pending wallet rename" }
            val deleted = walletStore.deleteWallet(name)
            if (deleted) {
                ecashRepository?.forgetWalletPreparedIndex(name)
            }
            val wallets = walletStore.listWallets()
            if (_state.value.activeWalletName == name) {
                clearSessionLocked()
                knownUsedHashes.clear()
                val fallback = wallets.firstOrNull()
                settingsRepository.setActiveWalletFilename(fallback?.name)
                val network = resolveActiveNetwork()
                _state.value = WalletRepoState(
                    isInitialized = true,
                    wallets = wallets,
                    activeWalletName = fallback?.name,
                    isLocked = true,
                    isEncrypted = fallback?.encrypted ?: false,
                    activeNetwork = network,
                    coinbaseMaturity = resolveCoinbaseMaturity(network),
                    feePresets = nodeManager.state.value.feeTiers.toCore(),
                    dsProofs = nodeManager.state.value.dsProofs,
                )
            } else {
                _state.update { it.copy(wallets = wallets) }
            }
            deleted
        }
    }

    // -----------------------------------------------------------------------
    // Live RPC Sync & Dual-Chain BIP-44 Gap-Limit Rescan
    // -----------------------------------------------------------------------

    /**
     * Synchronize the unlocked wallet against the active node RPC:
     * 1. Fetch chain tip & network parameters (`info`).
     * 2. Run dual-chain even/odd gap-limit discovery (`utxos` + `seen_addresses`, auto-batched 1,000).
     * 3. Fetch paginated transaction history (`address_history`), mempool (`mempool`), & `dsproofs`.
     * 4. Reconcile `pendingSpent` & `txHistory`, persist any derived keys/reconciliation updates,
     *    and emit updated 5-part [BalanceBreakdown], [AddressInfo] list, and [FeeRatePresets].
     */
    suspend fun syncWallet(
        gapLimit: Int = ScrupleConstants.DEFAULT_GAP_LIMIT,
        historyLimit: Int = 100,
    ): Result<RescanSummary> = mutex.withLock {
        val session = unlockedSession
            ?: return@withLock Result.failure(IllegalStateException("Wallet is locked"))
        val rpc = resolveWalletRpcClient()
            ?: return@withLock Result.failure(IllegalStateException("No active Scruple node configured"))

        _state.update { it.copy(isSyncing = true, lastError = null) }

        val result = runCatchingCancelSafe {
            val chainInfo = rpc.getInfo().getOrThrow()
            val network = chainInfo.network
                .takeIf { it.isNotBlank() }
                ?.let { runCatching { Network.fromRpcName(it) }.getOrNull() }
                ?: resolveActiveNetwork()
            val maturity = chainInfo.coinbaseMaturity
                .takeIf { it > 0L }
                ?: NetworkParams.forNetwork(network).coinbaseMaturity

            val originalWallet = session.wallet
            val rescan = performDualChainRescan(
                wallet = originalWallet,
                rpc = rpc,
                gapLimit = gapLimit.coerceAtLeast(1),
            )

            val utxoMap = rescan.utxos.associate { it.outpoint to it.utxo }
            val allAddrHexes = rescan.wallet.keys.map { it.addrHashHex.lowercase() }.distinct()

            // Run mempool, address history, and double-spend proof queries concurrently to cut
            // sync round-trips by ~3x on remote RPC and Electrum endpoints.
            val (mempool, historyRes, dsProofs) = coroutineScope {
                val mempoolDeferred = async { rpc.getMempool().getOrNull() }
                val historyDeferred = if (allAddrHexes.isNotEmpty()) {
                    async {
                        rpc.getAddressHistory(
                            addrHashes = allAddrHexes,
                            includeMempool = true,
                            limit = historyLimit,
                            offset = 0,
                        )
                    }
                } else {
                    null
                }
                val dsDeferred = async {
                    rpc.getDsProofs().getOrDefault(nodeManager.state.value.effectiveDsProofs)
                }
                Triple(
                    mempoolDeferred.await(),
                    historyDeferred?.await(),
                    dsDeferred.await(),
                )
            }

            if (mempool != null) {
                val activeMempoolIds = mempool.txs.map { it.txid.lowercase() }.toHashSet()
                mempoolTxCache.keys.retainAll(activeMempoolIds)
            }

            val rpcHistory = if (allAddrHexes.isNotEmpty() && historyRes != null) {
                val baseHistory = historyRes.getOrElse {
                    fallbackMempoolHistoryFromGetTx(
                        rpc = rpc,
                        mempool = mempool,
                        wallet = rescan.wallet,
                        utxoMap = utxoMap,
                    )
                }
                // Supplement any live mempool transactions missed by `address_history` (e.g., non-txindex nodes).
                val seenTxids = baseHistory.map { it.txid.lowercase() }.toHashSet()
                val missingMempoolTxs = mempool?.txs.orEmpty()
                    .filter { it.txid.trim().lowercase() !in seenTxids }
                if (historyRes.isSuccess && missingMempoolTxs.isNotEmpty()) {
                    val supplemented = fallbackMempoolHistoryFromGetTx(
                        rpc = rpc,
                        mempool = mempool!!.copy(txs = missingMempoolTxs),
                        wallet = rescan.wallet,
                        utxoMap = utxoMap,
                    )
                    if (supplemented.isNotEmpty()) supplemented + baseHistory else baseHistory
                } else {
                    baseHistory
                }
            } else {
                emptyList()
            }

            val feePresets = mempool?.let { FeeRateTiers.fromMempool(it).toCore() }
                ?: nodeManager.state.value.effectiveFeeTiers.toCore()

            val confirmedTxids = rpcHistory
                .filter { it.blockHeight != null && it.confirmations > 0L }
                .map { it.txid.lowercase() }
                .toHashSet()
            val mempoolTxids = rpcHistory
                .filter { it.blockHeight == null }
                .map { it.txid.lowercase() }
                .toHashSet()

            val reconciledWallet = WalletManager.reconcileWithUtxos(
                wallet = rescan.wallet,
                utxos = utxoMap,
                isTxConfirmed = { txidHex ->
                    val lower = txidHex.lowercase()
                    when {
                        lower in confirmedTxids -> true
                        lower in mempoolTxids -> null
                        else -> null
                    }
                },
            )

            val finalSession = if (reconciledWallet != originalWallet) {
                persistActiveWalletLocked(reconciledWallet)
            } else {
                session
            }

            knownUsedHashes.clear()
            knownUsedHashes.addAll(rescan.usedHashes)

            val mergedHistory = mergeLocalPendingIntoHistory(
                wallet = reconciledWallet,
                utxos = utxoMap,
                baseHistory = rpcHistory,
            )
            val unconfirmedTxs = extractUnconfirmedTxs(mergedHistory)

            val balance = WalletManager.availableBalance(
                wallet = reconciledWallet,
                utxos = utxoMap,
                currentHeight = chainInfo.height,
                coinbaseMaturity = maturity,
                unconfirmedTxs = unconfirmedTxs,
            )
            val addresses = buildAddressInfoList(
                wallet = reconciledWallet,
                network = network,
                utxos = rescan.utxos,
                usedHashes = knownUsedHashes,
            )
            val syncedAt = clockEpochMs()

            _state.update { cur ->
                cur.copy(
                    activeWalletName = finalSession.name,
                    isLocked = false,
                    isEncrypted = finalSession.encrypted,
                    activeWallet = reconciledWallet,
                    activeNetwork = network,
                    chainHeight = chainInfo.height,
                    coinbaseMaturity = maturity,
                    utxos = rescan.utxos,
                    balance = balance,
                    history = mergedHistory,
                    addresses = addresses,
                    feePresets = feePresets,
                    dsProofs = dsProofs,
                    isSyncing = false,
                    lastSyncedEpochMs = syncedAt,
                    lastError = null,
                )
            }

            rescan.summary
        }

        result.onFailure { err ->
            _state.update {
                it.copy(
                    isSyncing = false,
                    lastError = err.message ?: "Wallet sync failed",
                )
            }
        }
        result
    }

    /** Explicit BIP-44 gap-limit rescan alias for UI "Rescan Wallet" actions. */
    suspend fun rescanWallet(gapLimit: Int = ScrupleConstants.DEFAULT_GAP_LIMIT): Result<RescanSummary> =
        syncWallet(gapLimit = gapLimit)

    // -----------------------------------------------------------------------
    // Coin Control, Labels & Receive/Change Addresses
    // -----------------------------------------------------------------------

    /** Freeze or unfreeze an individual UTXO outpoint (excluded from automatic coin selection). */
    suspend fun setUtxoFrozen(outpoint: OutPoint, frozen: Boolean): Result<WalletData> = mutex.withLock {
        runCatchingCancelSafe {
            val session = requireUnlockedSessionLocked()
            val updated = session.wallet.withFrozen(outpoint, frozen)
            val saved = persistActiveWalletLocked(updated)
            refreshDerivedStateLocked(saved)
            updated
        }
    }

    /** Set or clear a human-readable label on an address, outpoint (`h:t:o`), or txid. */
    suspend fun setLabel(key: String, label: String): Result<WalletData> = mutex.withLock {
        runCatchingCancelSafe {
            val session = requireUnlockedSessionLocked()
            val updated = session.wallet.withLabel(key, label)
            val saved = persistActiveWalletLocked(updated)
            refreshDerivedStateLocked(saved)
            updated
        }
    }

    /** Emergency unlock of locally cached `pendingSpent` & `pendingTxRaw` locks. */
    suspend fun clearPendingLocks(): Result<WalletData> = mutex.withLock {
        runCatchingCancelSafe {
            val session = requireUnlockedSessionLocked()
            val updated = WalletManager.clearPendingSpent(session.wallet)
            val saved = persistActiveWalletLocked(updated)
            refreshDerivedStateLocked(saved)
            updated
        }
    }

    /** Derive and persist the next even HD receive address (`0, 2, 4, ...`). */
    suspend fun generateNextReceiveAddress(skipUsed: Boolean = true): Result<AddressInfo> = mutex.withLock {
        runCatchingCancelSafe {
            val session = requireUnlockedSessionLocked()
            val usedSet = if (skipUsed) fetchUsedHashesBestEffort(session.wallet) else emptySet()
            val (updated, rec) = if (skipUsed) {
                WalletManager.nextUnusedReceiveAddress(
                    wallet = session.wallet,
                    isUsed = { h -> HexCodec.encode(h) in usedSet },
                    backend = sqisignBackend,
                )
            } else {
                WalletManager.nextReceiveAddress(session.wallet, sqisignBackend)
            }
            val saved = persistActiveWalletLocked(updated)
            refreshDerivedStateLocked(saved)
            val network = resolveActiveNetwork()
            toAddressInfo(rec, updated, network, emptyMap(), usedSet)
        }
    }

    /** Derive and persist the next odd HD change address (`1, 3, 5, ...`). */
    suspend fun generateNextChangeAddress(skipUsed: Boolean = true): Result<AddressInfo> = mutex.withLock {
        runCatchingCancelSafe {
            val session = requireUnlockedSessionLocked()
            val usedSet = if (skipUsed) fetchUsedHashesBestEffort(session.wallet) else emptySet()
            val (updated, rec) = if (skipUsed) {
                WalletManager.nextUnusedChangeAddress(
                    wallet = session.wallet,
                    isUsed = { h -> HexCodec.encode(h) in usedSet },
                    backend = sqisignBackend,
                )
            } else {
                WalletManager.nextChangeAddress(session.wallet, sqisignBackend)
            }
            val saved = persistActiveWalletLocked(updated)
            refreshDerivedStateLocked(saved)
            val network = resolveActiveNetwork()
            toAddressInfo(rec, updated, network, emptyMap(), usedSet)
        }
    }

    // -----------------------------------------------------------------------
    // Send (Auto, Manual Coin Control, Send Max, Fit-Max) & FSS-RBF Fee Bump
    // -----------------------------------------------------------------------

    /**
     * Dry-run exact serialized byte-size and fee preview before signing/broadcasting.
     * Pass `amount = null` for Send Max, and `selectedOutpoints` for explicit coin control.
     */
    suspend fun previewSend(
        recipientAddress: String,
        amount: Long?,
        feeRateGrainsPerByte: Long,
        selectedOutpoints: Set<OutPoint>? = null,
        feeOverride: Long? = null,
        fitMax: Boolean = false,
    ): Result<TxBuildPreview> = mutex.withLock {
        runCatchingCancelSafe {
            val session = requireUnlockedSessionLocked()
            val network = resolveActiveNetwork()
            val parsed = AddressCodec.parseAddressForNetwork(recipientAddress, network)
            val maturePairs = matureUtxoPairsLocked()

            when {
                selectedOutpoints != null -> {
                    val chosen = resolveSelectedUtxos(maturePairs, selectedOutpoints)
                    CoinSelector.previewCoinControlTx(
                        wallet = session.wallet,
                        selectedUtxos = chosen,
                        recipientVersion = parsed.version,
                        recipientHash = parsed.hash,
                        amount = amount,
                        feeRateGrainsPerByte = feeRateGrainsPerByte,
                        feeOverride = feeOverride,
                    )
                }
                amount == null && fitMax -> {
                    CoinSelector.selectMaxFittingCoins(
                        wallet = session.wallet,
                        spendable = maturePairs,
                        recipientVersion = parsed.version,
                        recipientHash = parsed.hash,
                        feeRateGrainsPerByte = feeRateGrainsPerByte,
                        feeOverride = feeOverride,
                    ).second
                }
                else -> {
                    CoinSelector.selectCoinsForFeeRate(
                        wallet = session.wallet,
                        spendable = maturePairs,
                        recipientVersion = parsed.version,
                        recipientHash = parsed.hash,
                        amount = amount,
                        feeRateGrainsPerByte = feeRateGrainsPerByte,
                        feeOverride = feeOverride,
                    ).second
                }
            }
        }
    }

    /**
     * Build, SQIsign-sign, broadcast (`submit_tx`), and persist a pending outgoing transaction.
     * Supports automatic coin selection, manual coin control (`selectedOutpoints`), Send Max
     * (`amount = null`), `--fit-max` consolidation, and Dandelion++ `fastFluff`.
     */
    suspend fun sendTransaction(
        recipientAddress: String,
        amount: Long?,
        feeRateGrainsPerByte: Long,
        selectedOutpoints: Set<OutPoint>? = null,
        feeOverride: Long? = null,
        fitMax: Boolean = false,
        fastFluff: Boolean = false,
    ): Result<SendTxResult> = mutex.withLock {
        runCatchingCancelSafe {
            val session = requireUnlockedSessionLocked()
            val rpc = requireActiveRpcClient()
            val network = resolveActiveNetwork()
            val parsed = AddressCodec.parseAddressForNetwork(recipientAddress, network)
            val maturePairs = matureUtxoPairsLocked()

            val usedSnapshot = knownUsedHashes.toHashSet()
            val isUsedAddr: (ByteArray) -> Boolean = { h -> HexCodec.encode(h) in usedSnapshot }

            val (walletWithChange, signedTx, preview) = when {
                selectedOutpoints != null -> {
                    val chosen = resolveSelectedUtxos(maturePairs, selectedOutpoints)
                    CoinSelector.buildAndSignTxCoinControl(
                        wallet = session.wallet,
                        selectedUtxos = chosen,
                        recipientVersion = parsed.version,
                        recipientHash = parsed.hash,
                        amount = amount,
                        feeRateGrainsPerByte = feeRateGrainsPerByte,
                        feeOverride = feeOverride,
                        isUsedAddr = isUsedAddr,
                        backend = sqisignBackend,
                    )
                }
                amount == null && fitMax -> {
                    val (fitting, _, _) = CoinSelector.selectMaxFittingCoins(
                        wallet = session.wallet,
                        spendable = maturePairs,
                        recipientVersion = parsed.version,
                        recipientHash = parsed.hash,
                        feeRateGrainsPerByte = feeRateGrainsPerByte,
                        feeOverride = feeOverride,
                    )
                    CoinSelector.buildAndSignTxCoinControl(
                        wallet = session.wallet,
                        selectedUtxos = fitting,
                        recipientVersion = parsed.version,
                        recipientHash = parsed.hash,
                        amount = null,
                        feeRateGrainsPerByte = feeRateGrainsPerByte,
                        feeOverride = feeOverride,
                        isUsedAddr = isUsedAddr,
                        backend = sqisignBackend,
                    )
                }
                else -> {
                    CoinSelector.buildAndSignAuto(
                        wallet = session.wallet,
                        spendable = maturePairs,
                        recipientVersion = parsed.version,
                        recipientHash = parsed.hash,
                        amount = amount,
                        feeRateGrainsPerByte = feeRateGrainsPerByte,
                        feeOverride = feeOverride,
                        isUsedAddr = isUsedAddr,
                        backend = sqisignBackend,
                    )
                }
            }

            val txHex = HexCodec.encode(signedTx.toBytes())
            val rpcResult = rpc.submitTx(txHex, fastFluff = fastFluff).getOrThrow()

            val recordedWallet = WalletManager.recordPendingTx(
                wallet = walletWithChange,
                tx = signedTx,
                recipientAddress = recipientAddress.trim(),
                amount = preview.sendAmount,
                fee = preview.fee,
                nowSecs = clockEpochMs() / 1_000L,
            )
            val saved = persistActiveWalletLocked(recordedWallet)
            refreshDerivedStateLocked(saved)

            SendTxResult(tx = signedTx, preview = preview, rpcResult = rpcResult)
        }.onFailure { err ->
            _state.update { it.copy(lastError = err.message ?: "Failed to send transaction") }
        }
    }

    /**
     * Build and broadcast an Ownership-Proven First-Seen-Safe RBF (`bump_tx`) replacement for an
     * unconfirmed outgoing transaction [oldTxidHex].
     */
    suspend fun bumpFee(
        oldTxidHex: String,
        newFeeRateGrainsPerByte: Long,
    ): Result<BumpFeeResult> = mutex.withLock {
        runCatchingCancelSafe {
            val session = requireUnlockedSessionLocked()
            val rpc = requireActiveRpcClient()
            val normalizedOldTxid = oldTxidHex.trim().lowercase()

            val rawHex = session.wallet.pendingTxRaw[normalizedOldTxid]
                ?: session.wallet.pendingTxRaw.entries
                    .firstOrNull { it.key.equals(normalizedOldTxid, ignoreCase = true) }
                    ?.value
                ?: rpc.getTx(normalizedOldTxid).getOrThrow().rawHex

            val oldTx = Transaction.fromBytes(HexCodec.decodeStrict(rawHex))
            val maturePairs = matureUtxoPairsLocked().ifEmpty {
                val addrHexes = session.wallet.keys.map { it.addrHashHex.lowercase() }.distinct()
                rpc.getUtxos(addrHexes).getOrThrow()
                    .map { it.toCore() }
                    .filter { it.mature }
                    .map { it.outpoint to it.utxo }
            }

            val usedSnapshot = knownUsedHashes.toHashSet()
            val (walletWithChange, bump, preview) = RbfBuilder.buildFeeBumpTx(
                wallet = session.wallet,
                oldTx = oldTx,
                spendable = maturePairs,
                newFeeRate = newFeeRateGrainsPerByte,
                isUsedAddr = { h -> HexCodec.encode(h) in usedSnapshot },
                backend = sqisignBackend,
            )

            val bumpHex = HexCodec.encode(bump.toBytes())
            val rpcResult = rpc.bumpTx(bumpHex).getOrThrow()

            val network = resolveActiveNetwork()
            val ownedHashes = walletWithChange.keys.map { it.addrHashHex.lowercase() }.toHashSet()
            val recipientAddress = walletWithChange.txHistory
                .firstOrNull { it.txidHex.equals(normalizedOldTxid, ignoreCase = true) }
                ?.recipientAddress
                ?: bump.tx.outputs
                    .firstOrNull { HexCodec.encode(it.addrHash) !in ownedHashes }
                    ?.let { AddressCodec.formatBech32m(network, it.addrVersion, it.addrHash) }
                ?: ""

            val recordedWallet = WalletManager.recordRbfBump(
                wallet = walletWithChange,
                oldTxid = oldTx.txid(),
                newTx = bump.tx,
                recipientAddress = recipientAddress,
                amount = preview.sendAmount,
                fee = preview.fee,
                nowSecs = clockEpochMs() / 1_000L,
            )
            val saved = persistActiveWalletLocked(recordedWallet)
            refreshDerivedStateLocked(saved)

            BumpFeeResult(bump = bump, preview = preview, rpcResult = rpcResult)
        }.onFailure { err ->
            _state.update { it.copy(lastError = err.message ?: "Failed to bump transaction fee") }
        }
    }

    // -----------------------------------------------------------------------
    // Native M-of-N Multisig (`xsl2:`) Vaults, QR Pairing & Offline Cosigning
    // -----------------------------------------------------------------------

    /**
     * Resolve and persist this device's primary cosigner key (HD index `0` receive key for HD
     * wallets, guaranteeing standard 24-word recovery always restores it; first key for legacy).
     */
    suspend fun ensureLocalCosignerKey(): Result<KeyRecord> = mutex.withLock {
        runCatchingCancelSafe {
            val session = requireUnlockedSessionLocked()
            val (updatedWallet, key) = resolveOrDerivePrimaryCosignerKeyLocked(session.wallet)
            if (updatedWallet != session.wallet) {
                val saved = persistActiveWalletLocked(updatedWallet)
                refreshDerivedStateLocked(saved)
            }
            key
        }
    }

    /**
     * Sign a QR pairing Response (`xslms1:r:...`) proving live possession of this phone's
     * persisted HD index-0 key and binding to the invite's `network`, `sessionId`, and `initiatorPubkey`.
     * When the invite requests a rotating keypool (`invite.effectivePoolSize > 1`) and this phone
     * holds an HD master seed, derives `invite.effectivePoolSize` public keys in parallel and signs
     * a v2 Proof-of-Possession binding the entire pool.
     * Returns `(encodedPayload, localCosignerPubkeyBytes)`.
     */
    suspend fun createSignedPairingResponse(
        invite: MultisigPairingCodec.Invite,
        phoneLabel: String = "My Phone",
        onPoolProgress: ((completed: Int, total: Int) -> Unit)? = null,
    ): Result<Pair<String, ByteArray>> = runCatchingCancelSafe {
        val (activeNetwork, key, masterSeedHex) = mutex.withLock {
            val session = requireUnlockedSessionLocked()
            val net = resolveActiveNetwork()
            require(invite.network == net) {
                "Network mismatch: invite is for ${invite.network.rpcName.uppercase()}, " +
                    "but this phone is on ${net.rpcName.uppercase()}. Switch network first."
            }
            val (updatedWallet, k) = resolveOrDerivePrimaryCosignerKeyLocked(session.wallet)
            if (updatedWallet != session.wallet) {
                val saved = persistActiveWalletLocked(updatedWallet)
                refreshDerivedStateLocked(saved)
            }
            Triple(net, k, updatedWallet.masterSeedHex)
        }
        val wantPool = invite.effectivePoolSize
        val useAccountDerivation = invite.account != 0L && !masterSeedHex.isNullOrBlank()
        val (pk, skForPop, extraPubkeys) = if (!masterSeedHex.isNullOrBlank() && (wantPool > 1 || useAccountDerivation)) {
            val seed = HexCodec.decodeStrict(masterSeedHex.trim())
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    val (pk0, sk0) = if (useAccountDerivation) {
                        ScrupleHd.deriveMultisigKeypair(seed, invite.account, 0L, sqisignBackend)
                    } else {
                        key.pubkeyBytes() to key.secretKeyBytes()
                    }
                    val extras = if (wantPool > 1) {
                        ScrupleHd.deriveMultisigPubkeyPool(
                            masterSeed64 = seed,
                            account = invite.account,
                            startIndex = 1L,
                            count = wantPool - 1,
                            backend = sqisignBackend,
                            onProgress = onPoolProgress,
                        )
                    } else {
                        emptyList()
                    }
                    Triple(pk0, sk0, extras)
                }
            } finally {
                Arrays.fill(seed, 0)
            }
        } else {
            Triple(key.pubkeyBytes(), key.secretKeyBytes(), emptyList())
        }
        val popSig = try {
            require(!pk.contentEquals(invite.initiatorPubkey)) {
                "This phone holds the exact same key as the PC wallet. Use a separate wallet on this phone for multisig security."
            }
            val popMsg = if (extraPubkeys.isEmpty()) {
                MultisigPairingCodec.computeResponsePopMessage(
                    network = activeNetwork,
                    sessionId = invite.sessionId,
                    initiatorPubkey = invite.initiatorPubkey,
                    cosignerPubkey = pk,
                )
            } else {
                MultisigPairingCodec.computeResponsePopMessageV2(
                    network = activeNetwork,
                    sessionId = invite.sessionId,
                    initiatorPubkey = invite.initiatorPubkey,
                    cosignerPubkey = pk,
                    extraPubkeys = extraPubkeys,
                )
            }
            sqisignBackend.sign(skForPop, popMsg)
        } finally {
            Arrays.fill(skForPop, 0)
        }
        val cleanLabel = MultisigPairingCodec.sanitizeLabelForWire(phoneLabel, "My Phone")
        val response = MultisigPairingCodec.Response(
            network = activeNetwork,
            sessionId = invite.sessionId.copyOf(),
            cosignerRole = CosignerRole.PHONE,
            cosignerLabel = cleanLabel,
            cosignerPubkey = pk,
            popSig = popSig,
            extraPubkeys = extraPubkeys,
        )
        MultisigPairingCodec.encodeResponse(response) to pk
    }

    /**
     * Sign a standalone Key Share (`xslms1:k:...`) for sharing this phone's key into a 3/5 or
     * existing multisig setup. Returns `(encodedPayload, localCosignerPubkeyBytes)`.
     */
    suspend fun createSignedKeyShare(
        phoneLabel: String = "My Phone",
    ): Result<Pair<String, ByteArray>> = mutex.withLock {
        runCatchingCancelSafe {
            val session = requireUnlockedSessionLocked()
            val activeNetwork = resolveActiveNetwork()
            val (updatedWallet, key) = resolveOrDerivePrimaryCosignerKeyLocked(session.wallet)
            if (updatedWallet != session.wallet) {
                val saved = persistActiveWalletLocked(updatedWallet)
                refreshDerivedStateLocked(saved)
            }
            val pk = key.pubkeyBytes()
            val popMsg = MultisigPairingCodec.computeKeySharePopMessage(
                network = activeNetwork,
                cosignerPubkey = pk,
            )
            val sk = key.secretKeyBytes()
            val popSig = try {
                sqisignBackend.sign(sk, popMsg)
            } finally {
                Arrays.fill(sk, 0)
            }
            val cleanLabel = MultisigPairingCodec.sanitizeLabelForWire(phoneLabel, "My Phone")
            val share = MultisigPairingCodec.KeyShare(
                network = activeNetwork,
                cosignerRole = CosignerRole.PHONE,
                cosignerLabel = cleanLabel,
                cosignerPubkey = pk,
                popSig = popSig,
            )
            MultisigPairingCodec.encodeKeyShare(share) to pk
        }
    }

    /** Validate and persist a [SavedMultisigVault] into the active wallet file (encrypted if wallet is encrypted). */
    suspend fun saveMultisigVault(vault: SavedMultisigVault): Result<SavedMultisigVault> = mutex.withLock {
        runCatchingCancelSafe {
            val session = requireUnlockedSessionLocked()
            val normalized = vault.validatedNormalized()
            val nextVaults = session.wallet.multisigVaults
                .filterNot { it.id.equals(normalized.id, ignoreCase = true) } + normalized
            val updatedWallet = session.wallet.copy(multisigVaults = nextVaults)
            val saved = persistActiveWalletLocked(updatedWallet)
            refreshDerivedStateLocked(saved)
            normalized
        }
    }

    /** Delete a persisted [SavedMultisigVault] by its 64-hex `id` (`addr_hash`) from the active wallet. */
    suspend fun deleteMultisigVault(vaultId: String): Result<Boolean> = mutex.withLock {
        runCatchingCancelSafe {
            val session = requireUnlockedSessionLocked()
            val remaining = session.wallet.multisigVaults
                .filterNot { it.id.equals(vaultId, ignoreCase = true) }
            val removed = remaining.size != session.wallet.multisigVaults.size
            if (removed) {
                val updatedWallet = session.wallet.copy(multisigVaults = remaining)
                val saved = persistActiveWalletLocked(updatedWallet)
                refreshDerivedStateLocked(saved)
            }
            removed
        }
    }

    /** Encode a saved vault as a standalone `xslms1:v:...` QR payload (`session_id = [0; 8]`). */
    fun encodeSavedVaultQr(vault: SavedMultisigVault, includeBackupReserve: Boolean = false): Result<String> = runCatching {
        val normalized = vault.validatedNormalized()
        val network = resolveActiveNetwork()
        val payload = MultisigPairingCodec.FinalVault(
            network = network,
            sessionId = ByteArray(MultisigPairingCodec.SESSION_ID_LEN),
            threshold = normalized.threshold,
            vaultName = MultisigPairingCodec.sanitizeLabelForWire(normalized.name, "Shared Vault"),
            account = normalized.account,
            cosigners = normalized.cosigners.map { c ->
                val pool = c.decodePubkeyPool()
                val reserve = if (includeBackupReserve) c.decodeBackupReserve() else emptyList()
                MultisigPairingCodec.FinalCosigner(
                    role = c.role,
                    label = MultisigPairingCodec.sanitizeLabelForWire(c.label, c.role.displayName),
                    pubkey = pool[0],
                    extraPubkeys = pool.drop(1),
                    backupReserve = reserve,
                )
            },
        )
        MultisigPairingCodec.encodeFinalVault(payload)
    }

    /** Export a self-verifying zero-secret `.scruple-vault.json` public vault config backup. */
    fun exportVaultBackupJson(vault: SavedMultisigVault): Result<String> = runCatching {
        val network = resolveActiveNetwork()
        val cfg = VaultBackupConfig.fromVault(network, vault)
        VaultBackupConfig.encodeJson(cfg)
    }

    /** Parse, validate (checksum + network + security code), and save a `.scruple-vault.json` backup. */
    suspend fun importVaultBackupJson(rawJson: String): Result<SavedMultisigVault> = runCatchingCancelSafe {
        val network = resolveActiveNetwork()
        val cfg = VaultBackupConfig.decodeJson(rawJson)
        val validated = cfg.intoValidatedVault(network)
        saveMultisigVault(validated).getOrThrow()
    }

    /** Persist a manually-rotated next receive index (`even`) on a saved multisig vault. */
    suspend fun advanceVaultReceiveIndex(vaultId: String, nextEvenIndex: Int): Result<SavedMultisigVault> =
        mutex.withLock {
            runCatchingCancelSafe {
                val session = requireUnlockedSessionLocked()
                val target = session.wallet.multisigVaults.firstOrNull {
                    it.id.equals(vaultId, ignoreCase = true)
                } ?: throw IllegalArgumentException("Vault not found")
                val cleanIdx = (nextEvenIndex and 1.inv()).coerceIn(0, (target.poolSize() - 1).coerceAtLeast(0))
                val updatedVault = target.copy(nextReceiveIndex = cleanIdx.toLong())
                val nextVaults = session.wallet.multisigVaults.map {
                    if (it.id.equals(vaultId, ignoreCase = true)) updatedVault else it
                }
                val saved = persistActiveWalletLocked(session.wallet.copy(multisigVaults = nextVaults))
                refreshDerivedStateLocked(saved)
                updatedVault
            }
        }

    /**
     * Recover a complete multisig vault purely from all N 24-word seed phrases (no config file
     * needed!), scanning the active node for used addresses and saving the recovered vault.
     */
    suspend fun recoverVaultFromAllMnemonics(
        name: String,
        threshold: Int,
        account: Long,
        cosignerPhrases: List<Triple<String, CosignerRole, String>>,
        minPoolSize: Int = VaultCosigner.DEFAULT_VAULT_POOL_SIZE,
    ): Result<Triple<SavedMultisigVault, Int?, Int>> = runCatchingCancelSafe {
        val rpc = runCatching { requireActiveRpcClient() }.getOrNull()
        val (vault, highestUsed, usedCount) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            MultisigBuilder.recoverVaultFromMnemonics(
                name = name,
                threshold = threshold,
                account = account,
                cosignerPhrases = cosignerPhrases,
                minPoolSize = minPoolSize,
                backend = sqisignBackend,
            ) { batchHashes ->
                if (rpc == null) {
                    emptySet()
                } else {
                    val used = HashSet<String>()
                    for (chunk in batchHashes.chunked(900)) {
                        rpc.getUtxos(chunk).getOrNull().orEmpty().forEach { u ->
                            used.add(HexCodec.encode(u.utxo.output.addrHash).lowercase())
                        }
                        rpc.getAddressHistory(chunk, includeMempool = true, limit = 1000, offset = 0)
                            .getOrNull().orEmpty().forEach { entry ->
                                entry.walletOutputs.forEach { used.add(it.addrHash.lowercase()) }
                                entry.walletInputs.forEach { used.add(it.addrHash.lowercase()) }
                            }
                    }
                    used
                }
            }
        }
        val saved = saveMultisigVault(vault).getOrThrow()
        Triple(saved, highestUsed, usedCount)
    }

    /** Emergency volatile-RAM cosigning of [partial] using a 24-word Paper Backup phrase. */
    suspend fun signPartialTxWithEphemeralMnemonic(
        partial: PartialTx,
        phrase: String,
        vault: SavedMultisigVault,
    ): Result<Pair<PartialTx, Int>> = runCatchingCancelSafe {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            MultisigBuilder.signWithEphemeralMnemonic(partial, phrase, vault, sqisignBackend)
        }
    }

    /** Return this wallet's verified 24-word mnemonic phrase (if stored & matching master seed). */
    suspend fun getLocalRecoveryMnemonicOrNull(): String? = mutex.withLock {
        val session = unlockedSession ?: return@withLock null
        runCatching { session.wallet.recoveryMnemonicWords()?.joinToString(" ") }.getOrNull()
    }

    private fun resolveOrDerivePrimaryCosignerKeyLocked(wallet: WalletData): Pair<WalletData, KeyRecord> {
        if (wallet.isHd) {
            wallet.keys.firstOrNull { it.index == 0L }?.let { return wallet to it }
            val key0 = WalletManager.deriveKeyAt(wallet, 0L, sqisignBackend)
            val nextRecv = maxOf(wallet.nextReceiveIndex, 2L)
            val updated = wallet.copy(
                keys = listOf(key0) + wallet.keys,
                nextReceiveIndex = nextRecv,
                nextIndex = maxOf(wallet.nextIndex, nextRecv),
            )
            return updated to key0
        }
        wallet.keys.firstOrNull()?.let { return wallet to it }
        return WalletManager.nextReceiveAddress(wallet, sqisignBackend)
    }

    /** Derive a canonical sorted M-of-N SQIsign multisig descriptor (`N <= 15`). */
    fun createMultisigVault(threshold: Int, pubkeyHexes: List<String>): Result<MultisigConfig> =
        runCatching { MultisigConfig.fromHex(threshold, pubkeyHexes) }

    /** Fetch live UTXOs belonging to an `xsl2:` multisig vault from the active node. */
    suspend fun fetchMultisigUtxos(config: MultisigConfig): Result<List<SpendableUtxo>> =
        runCatchingCancelSafe {
            config.validate()
            val rpc = requireActiveRpcClient()
            val addrHash = config.addrHash()
            val hashHex = HexCodec.encode(addrHash).lowercase()
            rpc.getUtxos(listOf(hashHex))
                .getOrThrow()
                .map { it.toCore() }
                .filter {
                    it.utxo.output.addrVersion == ScrupleConstants.ADDR_VERSION_MULTISIG_SQISIGN_L1 &&
                        it.utxo.output.addrHash.contentEquals(addrHash)
                }
        }

    /**
     * Fetch confirmed UTXOs, unconfirmed mempool incoming/outgoing activity, ever-used address
     * hashes, and recent vault transaction history across ALL active addresses of [vault].
     */
    suspend fun fetchSavedVaultBalance(vault: SavedMultisigVault): Result<VaultBalanceSnapshot> =
        runCatchingCancelSafe {
            val normalized = vault.validatedNormalized()
            val allDescs = normalized.allDescriptorsUpTo(normalized.poolSize())
            val hashHexList = allDescs.map { HexCodec.encode(it.second).lowercase() }
            fetchMultisigBalanceForHashes(hashHexList)
        }

    /**
     * Fetch confirmed UTXOs AND unconfirmed mempool incoming/outgoing activity for a single `xsl2:`
     * multisig descriptor so fresh 0-conf deposits and confirmed balances both appear immediately.
     */
    suspend fun fetchMultisigVaultBalance(config: MultisigConfig): Result<VaultBalanceSnapshot> =
        runCatchingCancelSafe {
            config.validate()
            val hashHex = HexCodec.encode(config.addrHash()).lowercase()
            fetchMultisigBalanceForHashes(listOf(hashHex))
        }

    private suspend fun fetchMultisigBalanceForHashes(
        hashHexList: List<String>,
    ): VaultBalanceSnapshot {
        val rpc = requireActiveRpcClient()
        val wantedSet = hashHexList.map { it.lowercase() }.toHashSet()
        if (wantedSet.isEmpty()) return VaultBalanceSnapshot()

        val utxos = ArrayList<SpendableUtxo>()
        val history = ArrayList<AddressHistoryEntryDto>()
        val seenTxids = HashSet<String>()

        for (chunk in hashHexList.chunked(900)) {
            val chunkUtxos = rpc.getUtxos(chunk)
                .getOrThrow()
                .map { it.toCore() }
                .filter {
                    it.utxo.output.addrVersion == ScrupleConstants.ADDR_VERSION_MULTISIG_SQISIGN_L1 &&
                        HexCodec.encode(it.utxo.output.addrHash).lowercase() in wantedSet
                }
            utxos.addAll(chunkUtxos)
        }
        val utxoMap = utxos.associate { it.outpoint to it.utxo }

        var historyFailed = false
        val pageSize = 250
        val maxEntriesPerChunk = 2_000
        for (chunk in hashHexList.chunked(900)) {
            var offset = 0
            while (offset < maxEntriesPerChunk) {
                val res = rpc.getAddressHistory(
                    addrHashes = chunk,
                    includeMempool = true,
                    limit = pageSize,
                    offset = offset,
                )
                val rows = res.getOrNull()
                if (rows == null) {
                    historyFailed = true
                    break
                }
                for (r in rows) {
                    if (seenTxids.add(r.txid.lowercase())) {
                        history.add(r)
                    }
                }
                if (rows.size < pageSize) break
                offset += pageSize
            }
            if (historyFailed) break
        }
        if (historyFailed) {
            val mempool = rpc.getMempool().getOrNull()
            val txs = mempool?.txs.orEmpty()
            var fetchedCount = 0
            for (entry in txs) {
                val txidLower = entry.txid.trim().lowercase()
                if (txidLower.isEmpty() || !seenTxids.add(txidLower)) continue
                val detail = mempoolTxCache[txidLower] ?: run {
                    if (fetchedCount >= MAX_UNCACHED_MEMPOOL_GET_TX) return@run null
                    fetchedCount++
                    rpc.getTx(txidLower).getOrNull()?.also { mempoolTxCache[txidLower] = it }
                } ?: continue
                txDetailToUnconfirmedHistoryEntry(detail, wantedSet, utxoMap)?.let {
                    history.add(it)
                }
            }
        }

        // Sort: mempool (blockHeight == null) first, then confirmed newest-to-oldest.
        history.sortWith(
            compareByDescending<AddressHistoryEntryDto> { it.blockHeight == null }
                .thenByDescending { it.blockHeight ?: Long.MAX_VALUE }
                .thenBy { it.txid }
        )

        val usedHashes = HashSet<String>()
        for (u in utxos) {
            usedHashes.add(HexCodec.encode(u.utxo.output.addrHash).lowercase())
        }
        for (entry in history) {
            for (o in entry.walletOutputs) {
                val h = o.addrHash.lowercase()
                if (h in wantedSet) usedHashes.add(h)
            }
            for (i in entry.walletInputs) {
                val h = i.addrHash.lowercase()
                if (h in wantedSet) usedHashes.add(h)
            }
        }

        val pendingSpentOutpoints = HashSet<OutPoint>()
        var unconfirmedIncoming = 0L
        var pendingNetOut = 0L
        for (entry in history) {
            if (entry.blockHeight != null) continue
            var entrySpent = 0L
            for (inp in entry.walletInputs) {
                if (inp.addrHash.lowercase() in wantedSet) {
                    val op = OutPoint(inp.outpoint.height, inp.outpoint.txIndex, inp.outpoint.outIndex)
                    if (pendingSpentOutpoints.add(op)) {
                        entrySpent = FeeEstimator.saturatingAddU64(entrySpent, inp.amount)
                    }
                }
            }
            var entryOut = 0L
            for (out in entry.walletOutputs) {
                if (out.addrHash.lowercase() in wantedSet && out.amount > 0L) {
                    entryOut = FeeEstimator.saturatingAddU64(entryOut, out.amount)
                }
            }
            unconfirmedIncoming = FeeEstimator.saturatingAddU64(unconfirmedIncoming, entryOut)
            if (entrySpent > 0L) {
                val netOut = (entrySpent - entryOut).coerceAtLeast(0L)
                pendingNetOut = FeeEstimator.saturatingAddU64(pendingNetOut, netOut)
            }
        }

        var mature = 0L
        var immature = 0L
        val spendableUtxos = ArrayList<SpendableUtxo>(utxos.size)
        for (u in utxos) {
            if (u.outpoint in pendingSpentOutpoints) continue
            val amt = u.utxo.output.amount
            if (u.mature) {
                mature = FeeEstimator.saturatingAddU64(mature, amt)
            } else {
                immature = FeeEstimator.saturatingAddU64(immature, amt)
            }
            spendableUtxos.add(u)
        }

        return VaultBalanceSnapshot(
            matureGrains = mature,
            immatureGrains = immature,
            unconfirmedIncomingGrains = unconfirmedIncoming,
            pendingOutgoingGrains = pendingNetOut,
            utxoCount = spendableUtxos.size,
            utxos = spendableUtxos,
            recentActivity = history.take(50),
            usedAddrHashes = usedHashes,
        )
    }

    /** Propose an unsigned [PartialTx] spending across all active rotating addresses of [vault]. */
    suspend fun proposeSavedVaultTx(
        vault: SavedMultisigVault,
        recipientAddress: String,
        amount: Long?,
        feeRateGrainsPerByte: Long,
        usedAddrHashes: Set<String> = emptySet(),
        feeOverride: Long? = null,
        selectedOutpoints: Set<OutPoint>? = null,
        explicitUtxos: List<SpendableUtxo>? = null,
    ): Result<Pair<PartialTx, TxBuildPreview>> = runCatchingCancelSafe {
        val normalized = vault.validatedNormalized()
        if (!normalized.isRotating()) {
            return@runCatchingCancelSafe proposeMultisigTx(
                config = normalized.toMultisigConfig(),
                recipientAddress = recipientAddress,
                amount = amount,
                feeRateGrainsPerByte = feeRateGrainsPerByte,
                feeOverride = feeOverride,
                selectedOutpoints = selectedOutpoints,
                explicitUtxos = explicitUtxos,
            ).getOrThrow()
        }
        val network = resolveActiveNetwork()
        val parsed = AddressCodec.parseAddressForNetwork(recipientAddress, network)
        val snap = if (explicitUtxos != null) null else fetchSavedVaultBalance(normalized).getOrThrow()
        val utxos = explicitUtxos ?: snap!!.utxos
        val effectiveUsed = usedAddrHashes + (snap?.usedAddrHashes.orEmpty())
        val maturePairs = utxos.filter { it.mature }.map { it.outpoint to it.utxo }
        val spendable = if (selectedOutpoints != null) {
            resolveSelectedUtxos(maturePairs, selectedOutpoints)
        } else {
            maturePairs
        }
        val allDescs = normalized.allDescriptorsUpTo(normalized.poolSize())
        val descMap = allDescs.associate { HexCodec.encode(it.second).lowercase() to it.third }
        val changeIdx = normalized.nextUnusedChangeIndex(effectiveUsed)
        val changeHash = normalized.addrHashAt(changeIdx)
        MultisigBuilder.proposeMultiWithFeeRate(
            descriptorsByHashHex = descMap,
            changeAddrHash = changeHash,
            spendable = spendable,
            recipientVersion = parsed.version,
            recipientHash = parsed.hash,
            amount = amount,
            feeRateGrainsPerByte = feeRateGrainsPerByte,
            feeOverride = feeOverride,
            explicitCoinControl = selectedOutpoints != null,
        )
    }

    /** Propose an unsigned [PartialTx] spending from an `xsl2:` multisig vault with exact byte-rate fee. */
    suspend fun proposeMultisigTx(
        config: MultisigConfig,
        recipientAddress: String,
        amount: Long?,
        feeRateGrainsPerByte: Long,
        feeOverride: Long? = null,
        selectedOutpoints: Set<OutPoint>? = null,
        explicitUtxos: List<SpendableUtxo>? = null,
    ): Result<Pair<PartialTx, TxBuildPreview>> = runCatchingCancelSafe {
        config.validate()
        val network = resolveActiveNetwork()
        val parsed = AddressCodec.parseAddressForNetwork(recipientAddress, network)
        val utxos = explicitUtxos ?: fetchMultisigUtxos(config).getOrThrow()
        val maturePairs = utxos.filter { it.mature }.map { it.outpoint to it.utxo }
        val spendable = if (selectedOutpoints != null) {
            resolveSelectedUtxos(maturePairs, selectedOutpoints)
        } else {
            maturePairs
        }
        MultisigBuilder.proposeWithFeeRate(
            descriptor = config,
            spendable = spendable,
            recipientVersion = parsed.version,
            recipientHash = parsed.hash,
            amount = amount,
            feeRateGrainsPerByte = feeRateGrainsPerByte,
            feeOverride = feeOverride,
            explicitCoinControl = selectedOutpoints != null,
        )
    }

    /** Offline-sign [partial] with any matching cosigner keys present in the unlocked wallet. */
    suspend fun signPartialTx(partial: PartialTx): Result<Pair<PartialTx, Int>> = mutex.withLock {
        runCatchingCancelSafe {
            val session = requireUnlockedSessionLocked()
            MultisigBuilder.signWithWallet(partial, session.wallet, sqisignBackend)
        }
    }

    /** Merge verified cosigner signatures from [other] into [target]. */
    fun mergePartialTx(target: PartialTx, other: PartialTx): Result<Pair<PartialTx, Int>> =
        runCatching { MultisigBuilder.mergeSignatures(target, other, sqisignBackend) }

    /** Inspect verified signature progress (`validSignatures / requiredSignatures`) for each spent address. */
    fun multisigSignatureProgress(partial: PartialTx): Result<List<MultisigSignatureProgress>> =
        runCatching { MultisigBuilder.signatureProgress(partial, sqisignBackend) }

    /** Return lowercase hex pubkeys that hold a verified signature over [partial]'s sighash. */
    fun validPartialTxSignerPubkeys(partial: PartialTx): Set<String> = runCatching {
        val sh = MultisigBuilder.sighash(partial)
        val out = LinkedHashSet<String>()
        for (ps in partial.signatures) {
            val pk = runCatching { HexCodec.decodeStrict(ps.pubkeyHex.trim()) }.getOrNull() ?: continue
            val sig = runCatching { HexCodec.decodeStrict(ps.sigHex.trim()) }.getOrNull() ?: continue
            if (pk.size == ScrupleConstants.PK_LEN &&
                sig.size == ScrupleConstants.SIG_LEN &&
                sqisignBackend.verify(pk, sh, sig)
            ) {
                out.add(HexCodec.encode(pk))
            }
        }
        out
    }.getOrDefault(emptySet())

    fun encodePartialTxJson(partial: PartialTx): String = MultisigBuilder.encodePartialTxJson(partial)

    fun encodePartialTxQr(partial: PartialTx): Result<String> = runCatching {
        val network = _state.value.activeNetwork
        MultisigPairingCodec.encodeCosignRequest(
            MultisigPairingCodec.CosignRequest(network = network, partialTx = partial),
        )
    }

    fun decodePartialTxJson(rawJson: String): Result<PartialTx> =
        runCatching { MultisigBuilder.decodePartialTxJson(rawJson) }

    /** Decode either a compact `xslms1:p:...` QR cosign payload (enforcing active network) or raw PartialTx JSON. */
    fun decodePartialTxInput(raw: String): Result<PartialTx> = runCatching {
        val trimmed = raw.trim()
        require(trimmed.isNotEmpty()) { "Empty cosign request" }
        if (MultisigPairingCodec.isPairingPayload(trimmed)) {
            val msg = MultisigPairingCodec.decode(trimmed)
            val req = msg as? MultisigPairingCodec.CosignRequest
                ?: throw IllegalArgumentException("QR code is not a vault spend cosign request (xslms1:p:)")
            val activeNet = _state.value.activeNetwork
            require(req.network == activeNet) {
                "Wrong network: QR is for ${req.network.name}, but this phone is on ${activeNet.name}. Switch network first."
            }
            req.partialTx
        } else {
            MultisigBuilder.decodePartialTxJson(trimmed)
        }
    }

    /** Verify threshold signatures, assemble the canonical [Transaction], and broadcast via `submit_tx`. */
    suspend fun finalizeAndBroadcastPartialTx(
        partial: PartialTx,
        fastFluff: Boolean = false,
    ): Result<Pair<Transaction, SubmitTxResultDto>> = runCatchingCancelSafe {
        val rpc = requireActiveRpcClient()
        val finalized = MultisigBuilder.finalize(partial, sqisignBackend)
        val rpcResult = rpc.submitTx(HexCodec.encode(finalized.toBytes()), fastFluff = fastFluff).getOrThrow()
        finalized to rpcResult
    }

    // -----------------------------------------------------------------------
    // Mining Payout Non-Burn Resolution & Post-Acceptance Rotation
    // -----------------------------------------------------------------------

    /**
     * Resolve the lowest unused even receive address (`0, 2, 4, ...`) for solo mining WITHOUT
     * burning it if mining stops or is cancelled. Only derives & persists a fresh key if every
     * existing receive key in the wallet is already used.
     */
    suspend fun peekUnusedMiningPayoutAddress(): Result<PayoutAddress> = mutex.withLock {
        runCatchingCancelSafe {
            val session = requireUnlockedSessionLocked()
            val usedSet = fetchUsedHashesBestEffort(session.wallet)
            val (updatedWallet, rec, derivedNew) = WalletManager.resolveUnusedMiningAddress(
                wallet = session.wallet,
                isUsed = { h -> HexCodec.encode(h) in usedSet },
                backend = sqisignBackend,
            )
            val activeSession = if (derivedNew) {
                val saved = persistActiveWalletLocked(updatedWallet)
                refreshDerivedStateLocked(saved)
                saved
            } else {
                session
            }
            val network = resolveActiveNetwork()
            PayoutAddress(
                hdIndex = rec.index?.toInt(),
                address = rec.address,
                displayAddress = rec.bech32mAddress(network),
            ).also {
                // Keep activeSession referenced so lint knows it was persisted intentionally.
                check(activeSession.name.isNotEmpty())
            }
        }
    }

    /**
     * Strictly called AFTER a mined block is accepted by the node:
     * auto-labels [payoutAddress] and coinbase outpoint `"<acceptedHeight>:0:0"` with
     * `"Mined block #<acceptedHeight>"`, rotates to the next unused even receive address,
     * and persists the updated wallet immediately.
     */
    suspend fun commitMinedBlockPayout(
        payoutAddress: PayoutAddress,
        acceptedHeight: Long,
    ): Result<PayoutAddress> = mutex.withLock {
        runCatchingCancelSafe {
            val session = requireUnlockedSessionLocked()
            val usedSet = fetchUsedHashesBestEffort(session.wallet).toMutableSet()
            runCatching { AddressCodec.parseAddress(payoutAddress.address).second }.getOrNull()?.let {
                val minedHex = HexCodec.encode(it)
                usedSet.add(minedHex)
                knownUsedHashes.add(minedHex)
            }
            val (updatedWallet, nextRec) = WalletManager.rotateMiningAddressAfterBlock(
                wallet = session.wallet,
                minedAddress = payoutAddress.address,
                height = acceptedHeight,
                isUsed = { h -> HexCodec.encode(h) in usedSet },
                backend = sqisignBackend,
            )
            val saved = persistActiveWalletLocked(updatedWallet)
            refreshDerivedStateLocked(saved)
            val network = resolveActiveNetwork()
            PayoutAddress(
                hdIndex = nextRec.index?.toInt(),
                address = nextRec.address,
                displayAddress = nextRec.bech32mAddress(network),
            )
        }
    }

    // -----------------------------------------------------------------------
    // Internal Helpers
    // -----------------------------------------------------------------------

    private data class RescanInternalResult(
        val wallet: WalletData,
        val utxos: List<SpendableUtxo>,
        val usedHashes: Set<String>,
        val summary: RescanSummary,
    )

    private suspend fun performDualChainRescan(
        wallet: WalletData,
        rpc: ScrupleRpcApi,
        gapLimit: Int,
    ): RescanInternalResult {
        val allFound = LinkedHashMap<OutPoint, SpendableUtxo>()
        val usedHashes = HashSet<String>()
        var derivedKeys = 0
        var highestUsedIndex: Long? = null
        val keys = wallet.keys.toMutableList()

        suspend fun queryBatch(addrHashes: List<String>) {
            if (addrHashes.isEmpty()) return
            val (utxoDtos, seen) = coroutineScope {
                val utxosDeferred = async { rpc.getUtxos(addrHashes) }
                val seenDeferred = async { rpc.getSeenAddresses(addrHashes) }
                utxosDeferred.await().getOrThrow() to seenDeferred.await().getOrThrow()
            }
            for (dto in utxoDtos) {
                val core = dto.toCore()
                usedHashes.add(HexCodec.encode(core.utxo.output.addrHash))
                allFound[core.outpoint] = core
            }
            for (h in seen) {
                usedHashes.add(h.trim().lowercase())
            }
        }

        queryBatch(keys.map { it.addrHashHex.lowercase() }.distinct())

        var nextRecv = wallet.nextReceiveIndex
        var nextChg = wallet.nextChangeIndex
        var nextIdx = wallet.nextIndex

        if (wallet.isHd) {
            val existingByIdx = HashMap<Long, String>(keys.size * 2)
            for (k in keys) {
                k.index?.let { existingByIdx[it] = k.addrHashHex.lowercase() }
            }
            val maxExistingEven = existingByIdx.keys.filter { (it and 1L) == 0L }.maxOrNull()
            val maxExistingOdd = existingByIdx.keys.filter { (it and 1L) == 1L }.maxOrNull()

            var curEven = 0L
            var curOdd = 1L
            var consecUnusedEven = 0
            var consecUnusedOdd = 0
            var highestUsedEven: Long? = null
            var highestUsedOdd: Long? = null

            while (existingByIdx.containsKey(curEven)) {
                val h = existingByIdx[curEven]!!
                if (h in usedHashes) {
                    consecUnusedEven = 0
                    highestUsedEven = curEven
                } else {
                    consecUnusedEven++
                }
                curEven = WalletData.checkedAddU32(curEven, 2L)
            }
            while (existingByIdx.containsKey(curOdd)) {
                val h = existingByIdx[curOdd]!!
                if (h in usedHashes) {
                    consecUnusedOdd = 0
                    highestUsedOdd = curOdd
                } else {
                    consecUnusedOdd++
                }
                curOdd = WalletData.checkedAddU32(curOdd, 2L)
            }

            while (consecUnusedEven < gapLimit ||
                consecUnusedOdd < gapLimit ||
                (maxExistingEven != null && curEven <= maxExistingEven) ||
                (maxExistingOdd != null && curOdd <= maxExistingOdd)
            ) {
                val needEven = when {
                    consecUnusedEven < gapLimit -> gapLimit - consecUnusedEven
                    maxExistingEven != null && curEven <= maxExistingEven ->
                        ((maxExistingEven - curEven) / 2L + 1L).toInt()
                    else -> 0
                }
                val needOdd = when {
                    consecUnusedOdd < gapLimit -> gapLimit - consecUnusedOdd
                    maxExistingOdd != null && curOdd <= maxExistingOdd ->
                        ((maxExistingOdd - curOdd) / 2L + 1L).toInt()
                    else -> 0
                }

                val evenBatch = ArrayList<Pair<Long, String>>(needEven.coerceAtMost(1024))
                val oddBatch = ArrayList<Pair<Long, String>>(needOdd.coerceAtMost(1024))
                val queryHexes = ArrayList<String>((needEven + needOdd).coerceAtMost(2048))

                repeat(needEven) {
                    val hHex = existingByIdx[curEven] ?: run {
                        val rec = WalletManager.deriveKeyAt(wallet, curEven, sqisignBackend)
                        keys.add(rec)
                        val lower = rec.addrHashHex.lowercase()
                        existingByIdx[curEven] = lower
                        derivedKeys++
                        queryHexes.add(lower)
                        lower
                    }
                    evenBatch.add(curEven to hHex)
                    curEven = WalletData.checkedAddU32(curEven, 2L)
                }

                repeat(needOdd) {
                    val hHex = existingByIdx[curOdd] ?: run {
                        val rec = WalletManager.deriveKeyAt(wallet, curOdd, sqisignBackend)
                        keys.add(rec)
                        val lower = rec.addrHashHex.lowercase()
                        existingByIdx[curOdd] = lower
                        derivedKeys++
                        queryHexes.add(lower)
                        lower
                    }
                    oddBatch.add(curOdd to hHex)
                    curOdd = WalletData.checkedAddU32(curOdd, 2L)
                }

                queryBatch(queryHexes)

                for ((idx, hHex) in evenBatch) {
                    if (hHex in usedHashes) {
                        consecUnusedEven = 0
                        highestUsedEven = idx
                    } else {
                        consecUnusedEven++
                    }
                }
                for ((idx, hHex) in oddBatch) {
                    if (hHex in usedHashes) {
                        consecUnusedOdd = 0
                        highestUsedOdd = idx
                    } else {
                        consecUnusedOdd++
                    }
                }
            }

            keys.sortWith(compareBy<KeyRecord> { it.index == null }.thenBy { it.index ?: Long.MAX_VALUE })

            nextRecv = when {
                highestUsedEven != null -> WalletData.checkedAddU32(highestUsedEven, 2L)
                existingByIdx.containsKey(0L) -> 2L
                else -> 0L
            }
            nextChg = when {
                highestUsedOdd != null -> WalletData.checkedAddU32(highestUsedOdd, 2L)
                else -> 1L
            }
            nextIdx = maxOf(nextRecv, nextChg)
            highestUsedIndex = listOfNotNull(highestUsedEven, highestUsedOdd).maxOrNull()
        }

        val updatedWallet = wallet.copy(
            keys = keys,
            nextReceiveIndex = nextRecv,
            nextChangeIndex = nextChg,
            nextIndex = nextIdx,
        )
        val sortedUtxos = allFound.values.sortedBy { it.outpoint }
        var totalBal = 0L
        for (u in sortedUtxos) {
            totalBal = FeeEstimator.saturatingAddU64(totalBal, u.utxo.output.amount)
        }
        return RescanInternalResult(
            wallet = updatedWallet,
            utxos = sortedUtxos,
            usedHashes = usedHashes,
            summary = RescanSummary(
                derivedKeys = derivedKeys,
                matchedUtxos = sortedUtxos.size,
                totalBalance = totalBal,
                highestUsedIndex = highestUsedIndex,
            ),
        )
    }

    private suspend fun fetchUsedHashesBestEffort(wallet: WalletData): Set<String> {
        val merged = HashSet<String>(knownUsedHashes)
        val rpc = resolveWalletRpcClient() ?: return merged
        val hashes = wallet.keys.map { it.addrHashHex.lowercase() }.distinct()
        if (hashes.isEmpty()) return merged
        val (seenList, utxoList) = coroutineScope {
            val seenDeferred = async { rpc.getSeenAddresses(hashes).getOrNull().orEmpty() }
            val utxoDeferred = async { rpc.getUtxos(hashes).getOrNull().orEmpty() }
            seenDeferred.await() to utxoDeferred.await()
        }
        seenList.forEach { h -> merged.add(h.trim().lowercase()) }
        utxoList.forEach { dto -> merged.add(dto.utxo.output.addrHashHex.lowercase()) }
        knownUsedHashes.addAll(merged)
        return merged
    }

    private suspend fun persistActiveWalletLocked(updated: WalletData): UnlockedWalletSession {
        val current = requireUnlockedSessionLocked()
        val passphrase = current.passphraseOrNull()
        walletStore.saveWallet(current.name, updated, passphrase)
        val nextSession = UnlockedWalletSession(
            name = current.name,
            file = current.file,
            encrypted = current.encrypted,
            wallet = updated,
            passphraseChars = passphrase?.toCharArray(),
        )
        replaceSessionLocked(nextSession)
        return nextSession
    }

    private fun refreshDerivedStateLocked(session: UnlockedWalletSession) {
        val cur = _state.value
        val network = resolveActiveNetwork()
        val maturity = resolveCoinbaseMaturity(network)
        val height = nodeManager.state.value.chainInfo?.height ?: cur.chainHeight
        val utxoMap = cur.utxos.associate { it.outpoint to it.utxo }
        val prunedBaseHistory = cur.history.filterNot { entry ->
            val id = entry.txid.lowercase()
            entry.blockHeight == null && (
                session.wallet.txStatuses[id]?.startsWith("replaced:") == true ||
                    session.wallet.txStatuses[id] == "dropped_reorg" ||
                    (session.wallet.pendingSpent.isEmpty() &&
                        session.wallet.pendingTxRaw.isEmpty() &&
                        !entry.direction.equals("received", ignoreCase = true))
                )
        }
        val mergedHistory = mergeLocalPendingIntoHistory(
            wallet = session.wallet,
            utxos = utxoMap,
            baseHistory = prunedBaseHistory,
        )
        val unconfirmedTxs = extractUnconfirmedTxs(mergedHistory)
        val balance = WalletManager.availableBalance(
            wallet = session.wallet,
            utxos = utxoMap,
            currentHeight = height,
            coinbaseMaturity = maturity,
            unconfirmedTxs = unconfirmedTxs,
        )
        val addresses = buildAddressInfoList(
            wallet = session.wallet,
            network = network,
            utxos = cur.utxos,
            usedHashes = knownUsedHashes,
        )
        _state.value = cur.copy(
            activeWalletName = session.name,
            isLocked = false,
            isEncrypted = session.encrypted,
            activeWallet = session.wallet,
            activeNetwork = network,
            chainHeight = height,
            coinbaseMaturity = maturity,
            balance = balance,
            history = mergedHistory,
            addresses = addresses,
            feePresets = nodeManager.state.value.feeTiers.toCore(),
            dsProofs = nodeManager.state.value.dsProofs,
            lastError = null,
        )
    }

    private fun buildUnlockedStateLocked(
        wallets: List<WalletFileInfo>,
        session: UnlockedWalletSession,
        utxos: List<SpendableUtxo>,
        history: List<AddressHistoryEntryDto>,
        lastError: String?,
    ): WalletRepoState {
        val network = resolveActiveNetwork()
        val maturity = resolveCoinbaseMaturity(network)
        val height = nodeManager.state.value.chainInfo?.height ?: 0L
        val utxoMap = utxos.associate { it.outpoint to it.utxo }
        val mergedHistory = mergeLocalPendingIntoHistory(
            wallet = session.wallet,
            utxos = utxoMap,
            baseHistory = history,
        )
        val unconfirmedTxs = extractUnconfirmedTxs(mergedHistory)
        val balance = WalletManager.availableBalance(
            wallet = session.wallet,
            utxos = utxoMap,
            currentHeight = height,
            coinbaseMaturity = maturity,
            unconfirmedTxs = unconfirmedTxs,
        )
        val addresses = buildAddressInfoList(
            wallet = session.wallet,
            network = network,
            utxos = utxos,
            usedHashes = knownUsedHashes,
        )
        return WalletRepoState(
            isInitialized = true,
            wallets = wallets,
            activeWalletName = session.name,
            isLocked = false,
            isEncrypted = session.encrypted,
            activeWallet = session.wallet,
            activeNetwork = network,
            chainHeight = height,
            coinbaseMaturity = maturity,
            utxos = utxos,
            balance = balance,
            history = mergedHistory,
            addresses = addresses,
            feePresets = nodeManager.state.value.feeTiers.toCore(),
            dsProofs = nodeManager.state.value.dsProofs,
            isSyncing = false,
            lastSyncedEpochMs = _state.value.lastSyncedEpochMs,
            lastError = lastError,
        )
    }

    private suspend fun fallbackMempoolHistoryFromGetTx(
        rpc: ScrupleRpcApi,
        mempool: MempoolSummaryDto?,
        wallet: WalletData,
        utxoMap: Map<OutPoint, Utxo>,
    ): List<AddressHistoryEntryDto> {
        val txs = mempool?.txs.orEmpty()
        if (txs.isEmpty()) return emptyList()

        val ownedHashes = wallet.keys.map { it.addrHashHex.lowercase() }.toHashSet()
        if (ownedHashes.isEmpty()) return emptyList()

        val out = ArrayList<AddressHistoryEntryDto>()
        var uncachedFetches = 0
        for (entry in txs) {
            val txidLower = entry.txid.trim().lowercase()
            if (txidLower.isEmpty()) continue
            val detail = mempoolTxCache[txidLower] ?: run {
                if (uncachedFetches >= MAX_UNCACHED_MEMPOOL_GET_TX) return@run null
                uncachedFetches++
                rpc.getTx(txidLower).getOrNull()?.also { fetched ->
                    mempoolTxCache[txidLower] = fetched
                }
            } ?: continue

            txDetailToUnconfirmedHistoryEntry(detail, ownedHashes, utxoMap)?.let { out.add(it) }
        }
        return out
    }

    private fun txDetailToUnconfirmedHistoryEntry(
        detail: TxDetailDto,
        ownedHashes: Set<String>,
        utxoMap: Map<OutPoint, Utxo>,
    ): AddressHistoryEntryDto? {
        val walletInputs = ArrayList<HistoryInputDto>()
        var walletInSum = 0L
        for (inp in detail.inputs) {
            val op = OutPoint(inp.height, inp.txIndex, inp.outIndex)
            val resolvedHash = inp.addrHash?.lowercase()
                ?: utxoMap[op]?.output?.addrHash?.let { HexCodec.encode(it) }
            val resolvedAmt = inp.amount ?: utxoMap[op]?.output?.amount ?: 0L
            if (resolvedHash != null && resolvedHash in ownedHashes) {
                walletInSum = FeeEstimator.saturatingAddU64(walletInSum, resolvedAmt)
                walletInputs.add(
                    HistoryInputDto(
                        outpoint = OutPointDto(inp.height, inp.txIndex, inp.outIndex),
                        addrHash = resolvedHash,
                        amount = resolvedAmt,
                    ),
                )
            }
        }

        val walletOutputs = ArrayList<HistoryOutputDto>()
        val externalOutputs = ArrayList<HistoryOutputDto>()
        var walletOutSum = 0L
        var externalOutSum = 0L
        for (o in detail.outputs) {
            val hLower = o.addrHash.lowercase()
            val item = HistoryOutputDto(outIndex = o.index, addrHash = hLower, amount = o.amount)
            if (hLower in ownedHashes) {
                walletOutSum = FeeEstimator.saturatingAddU64(walletOutSum, o.amount)
                walletOutputs.add(item)
            } else {
                externalOutSum = FeeEstimator.saturatingAddU64(externalOutSum, o.amount)
                externalOutputs.add(item)
            }
        }

        if (walletInputs.isEmpty() && walletOutputs.isEmpty()) return null

        val direction = when {
            walletInputs.isEmpty() -> "received"
            externalOutputs.isNotEmpty() -> "sent"
            else -> "self"
        }
        val displayAmount = when (direction) {
            "received" -> walletOutSum
            "sent" -> externalOutSum
            else -> walletOutSum
        }
        val fee = detail.fee ?: (walletInSum - walletOutSum - externalOutSum).coerceAtLeast(0L)
        return AddressHistoryEntryDto(
            txid = detail.txid.lowercase(),
            direction = direction,
            amount = displayAmount,
            fee = fee,
            blockHeight = null,
            timestamp = detail.timestamp,
            confirmations = 0L,
            coinbase = detail.isCoinbase,
            walletOutputs = walletOutputs,
            walletInputs = walletInputs,
            externalOutputs = externalOutputs,
            rawHex = detail.rawHex,
        )
    }

    internal fun mergeLocalPendingIntoHistory(
        wallet: WalletData,
        utxos: Map<OutPoint, Utxo>,
        baseHistory: List<AddressHistoryEntryDto>,
    ): List<AddressHistoryEntryDto> {
        val filteredBase = baseHistory.filterNot { entry ->
            val id = entry.txid.lowercase()
            entry.blockHeight == null && (
                wallet.txStatuses[id]?.startsWith("replaced:") == true ||
                    wallet.txStatuses[id] == "dropped_reorg"
                )
        }
        if (wallet.pendingTxRaw.isEmpty()) return filteredBase

        val ownedHashes = wallet.keys.map { it.addrHashHex.lowercase() }.toHashSet()
        if (ownedHashes.isEmpty()) return filteredBase

        val existingTxids = filteredBase.map { it.txid.lowercase() }.toHashSet()
        val localByTxid = wallet.txHistory.associateBy { it.txidHex.lowercase() }
        val syntheticRows = ArrayList<AddressHistoryEntryDto>()

        for ((rawTxid, rawHex) in wallet.pendingTxRaw) {
            val txidLower = rawTxid.trim().lowercase()
            if (txidLower.isEmpty() || txidLower in existingTxids) continue
            val status = wallet.txStatuses[txidLower]
            if (status != null && (status.startsWith("replaced:") || status == "dropped_reorg")) {
                continue
            }
            val localEntry = localByTxid[txidLower]
            if (localEntry?.confirmed == true) continue

            val tx = runCatching { Transaction.fromBytes(HexCodec.decodeStrict(rawHex)) }.getOrNull()
                ?: continue

            val walletInputs = ArrayList<HistoryInputDto>(tx.inputs.size)
            var walletInSum = 0L
            for (op in tx.inputs) {
                val u = utxos[op] ?: continue
                val hLower = HexCodec.encode(u.output.addrHash)
                if (hLower in ownedHashes) {
                    walletInSum = FeeEstimator.saturatingAddU64(walletInSum, u.output.amount)
                    walletInputs.add(
                        HistoryInputDto(
                            outpoint = OutPointDto(op.height, op.txIndex, op.outIndex),
                            addrHash = hLower,
                            amount = u.output.amount,
                        ),
                    )
                }
            }

            val walletOutputs = ArrayList<HistoryOutputDto>()
            val externalOutputs = ArrayList<HistoryOutputDto>()
            var walletOutSum = 0L
            var externalOutSum = 0L
            tx.outputs.forEachIndexed { idx, out ->
                val hLower = HexCodec.encode(out.addrHash)
                val item = HistoryOutputDto(outIndex = idx, addrHash = hLower, amount = out.amount)
                if (hLower in ownedHashes) {
                    walletOutSum = FeeEstimator.saturatingAddU64(walletOutSum, out.amount)
                    walletOutputs.add(item)
                } else {
                    externalOutSum = FeeEstimator.saturatingAddU64(externalOutSum, out.amount)
                    externalOutputs.add(item)
                }
            }

            val direction = when {
                walletInputs.isEmpty() && localEntry == null -> "received"
                externalOutputs.isNotEmpty() -> "sent"
                else -> "self"
            }
            val fee = localEntry?.fee ?: (walletInSum - walletOutSum - externalOutSum).coerceAtLeast(0L)
            val displayAmount = when (direction) {
                "received" -> walletOutSum
                "sent" -> externalOutSum.takeIf { it > 0L } ?: (localEntry?.amount ?: 0L)
                else -> walletOutSum
            }

            syntheticRows.add(
                AddressHistoryEntryDto(
                    txid = txidLower,
                    direction = direction,
                    amount = displayAmount,
                    fee = fee,
                    blockHeight = null,
                    timestamp = localEntry?.timestamp,
                    confirmations = 0L,
                    coinbase = false,
                    walletOutputs = walletOutputs,
                    walletInputs = walletInputs,
                    externalOutputs = externalOutputs,
                    rawHex = rawHex,
                ),
            )
            existingTxids.add(txidLower)
        }

        if (syntheticRows.isEmpty()) return filteredBase
        syntheticRows.sortByDescending { it.timestamp ?: 0L }
        return syntheticRows + filteredBase
    }

    private fun extractUnconfirmedTxs(history: List<AddressHistoryEntryDto>): List<UnconfirmedTxInfo> {
        val out = ArrayList<UnconfirmedTxInfo>()
        for (entry in history) {
            if (entry.blockHeight != null) continue
            val walletInputs = entry.walletInputs.map { it.outpoint.toCore() }
            val outputsSum = entry.walletOutputs.fold(0L) { acc, o ->
                FeeEstimator.saturatingAddU64(acc, o.amount)
            }
            val directionLower = entry.direction.lowercase()
            val walletOutTotal = if (outputsSum == 0L && directionLower == "received" && entry.amount > 0L) {
                entry.amount
            } else {
                outputsSum
            }
            out.add(
                UnconfirmedTxInfo(
                    txidHex = entry.txid.lowercase(),
                    direction = directionLower,
                    walletInputs = walletInputs,
                    walletOutputTotal = walletOutTotal,
                ),
            )
        }
        return out
    }

    private fun buildAddressInfoList(
        wallet: WalletData,
        network: Network,
        utxos: List<SpendableUtxo>,
        usedHashes: Set<String>,
    ): List<AddressInfo> {
        val balanceByHash = HashMap<String, Long>()
        for (u in utxos) {
            val h = HexCodec.encode(u.utxo.output.addrHash)
            balanceByHash[h] = FeeEstimator.saturatingAddU64(balanceByHash[h] ?: 0L, u.utxo.output.amount)
        }
        return wallet.keys.map { rec ->
            toAddressInfo(rec, wallet, network, balanceByHash, usedHashes)
        }
    }

    private fun toAddressInfo(
        rec: KeyRecord,
        wallet: WalletData,
        network: Network,
        balanceByHash: Map<String, Long>,
        usedHashes: Set<String>,
    ): AddressInfo {
        val hashLower = rec.addrHashHex.lowercase()
        val bech32m = rec.bech32mAddress(network)
        val label = wallet.getLabel(rec.address) ?: wallet.getLabel(bech32m)
        val balance = balanceByHash[hashLower] ?: 0L
        return AddressInfo(
            index = rec.index,
            isChange = rec.isChange,
            legacyAddress = rec.address,
            bech32mAddress = bech32m,
            addrHashHex = hashLower,
            pubkeyHex = rec.pubkeyHex.lowercase(),
            label = label,
            isUsed = hashLower in usedHashes || balance > 0L,
            balanceGrains = balance,
        )
    }

    private fun matureUtxoPairsLocked(): List<Pair<OutPoint, Utxo>> =
        _state.value.utxos.filter { it.mature }.map { it.outpoint to it.utxo }

    private fun resolveSelectedUtxos(
        maturePairs: List<Pair<OutPoint, Utxo>>,
        selectedOutpoints: Set<OutPoint>,
    ): List<Pair<OutPoint, Utxo>> {
        require(selectedOutpoints.isNotEmpty()) { "No UTXOs selected for coin control" }
        val byOp = maturePairs.toMap()
        return selectedOutpoints.map { op ->
            val u = byOp[op] ?: throw IllegalArgumentException(
                "Selected UTXO ${op.toKeyString()} is not available or not mature",
            )
            op to u
        }
    }

    private fun nodeReportedNetworkOrNull(): Network? {
        val nodeState = nodeManager.state.value
        val reported = nodeState.chainInfo?.network?.takeIf { it.isNotBlank() }
        if (reported != null) {
            runCatching { Network.fromRpcName(reported) }.getOrNull()?.let { return it }
        }
        val profileNet = nodeState.activeProfile?.network?.rpcName
        if (profileNet != null) {
            runCatching { Network.fromRpcName(profileNet) }.getOrNull()?.let { return it }
        }
        return null
    }

    private fun resolveActiveNetwork(): Network {
        val nodeNet = nodeReportedNetworkOrNull()
        if (nodeNet != null) {
            if (nodeNet != lastObservedNodeNetwork) {
                lastObservedNodeNetwork = nodeNet
                explicitNetworkOverride = null
            }
            return explicitNetworkOverride ?: nodeNet
        }
        return explicitNetworkOverride ?: _state.value.activeNetwork
    }

    private fun resolveCoinbaseMaturity(network: Network): Long {
        val chainInfo = nodeManager.state.value.chainInfo
        val reported = chainInfo?.coinbaseMaturity ?: 0L
        val chainMatches = chainInfo?.network?.takeIf { it.isNotBlank() }
            ?.let { runCatching { Network.fromRpcName(it) == network }.getOrDefault(false) }
            ?: false
        return if (reported > 0L && chainMatches) {
            reported
        } else {
            NetworkParams.forNetwork(network).coinbaseMaturity
        }
    }

    private fun requireUnlockedSessionLocked(): UnlockedWalletSession =
        unlockedSession ?: throw IllegalStateException("Wallet is locked")

    private fun resolveWalletRpcClient(): ScrupleRpcApi? =
        nodeManager.activeWalletClient.value ?: nodeManager.activeClient.value

    private fun requireActiveRpcClient(): ScrupleRpcApi =
        resolveWalletRpcClient() ?: throw IllegalStateException("No active Scruple node configured")

    private fun replaceSessionLocked(next: UnlockedWalletSession) {
        val prev = unlockedSession
        if (prev !== next) {
            prev?.zeroize()
            unlockedSession = next
        }
    }

    private fun clearSessionLocked() {
        unlockedSession?.zeroize()
        unlockedSession = null
        (walletStore as? FileWalletStore)?.lockActiveWallet()
    }

    private inline fun <T> runCatchingCancelSafe(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }

    companion object {
        private const val MAX_UNCACHED_MEMPOOL_GET_TX = 50

        fun OutPointDto.toCore(): OutPoint = OutPoint(
            height = height,
            txIndex = txIndex,
            outIndex = outIndex,
        )

        fun OutputDto.toCore(): TxOutput = TxOutput(
            addrVersion = addrVersion,
            addrHash = addrHash.copyOf(),
            amount = amount,
        )

        fun UtxoDto.toCore(): Utxo = Utxo(
            txid = txid.copyOf(),
            output = output.toCore(),
            isCoinbase = isCoinbase,
        )

        fun SpendableUtxoDto.toCore(): SpendableUtxo = SpendableUtxo(
            outpoint = outpoint.toCore(),
            utxo = utxo.toCore(),
            mature = mature,
        )

        fun FeeRateTiers.toCore(): FeeRatePresets = FeeRatePresets(
            min = minGrPerByte,
            normal = normalGrPerByte,
            priority = priorityGrPerByte,
            mempoolTxs = mempoolTxCount,
        )
    }
}
