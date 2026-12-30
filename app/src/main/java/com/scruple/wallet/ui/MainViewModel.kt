package com.scruple.wallet.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.scruple.wallet.ScrupleDestination
import com.scruple.wallet.core.codec.HexCodec
import com.scruple.wallet.core.crypto.AddressCodec
import com.scruple.wallet.core.crypto.ByoeEntropy
import com.scruple.wallet.core.crypto.EntropySource
import com.scruple.wallet.core.crypto.MultisigPairingCodec
import com.scruple.wallet.core.model.CosignerRole
import com.scruple.wallet.core.model.MultisigConfig
import com.scruple.wallet.core.model.OutPoint
import com.scruple.wallet.core.model.PartialTx
import com.scruple.wallet.core.model.SavedMultisigVault
import com.scruple.wallet.core.model.SpendableUtxo
import com.scruple.wallet.core.model.TxBuildPreview
import com.scruple.wallet.core.model.VaultCosigner
import com.scruple.wallet.core.params.Network
import com.scruple.wallet.core.params.NetworkParams
import com.scruple.wallet.core.params.ScrupleConstants
import com.scruple.wallet.core.tx.Sighash
import com.scruple.wallet.data.repository.AppContainer
import com.scruple.wallet.data.repository.EcashRepoState
import com.scruple.wallet.data.repository.EcashRepository
import com.scruple.wallet.data.repository.MinerRepository.Companion.toMinerConfig
import com.scruple.wallet.data.repository.VaultBalanceSnapshot
import com.scruple.wallet.data.repository.WalletRepoState
import com.scruple.wallet.data.settings.AppSettings
import com.scruple.wallet.data.settings.MinerPreferences
import com.scruple.wallet.data.settings.ThemeMode
import com.scruple.wallet.ecash.EcashConstants
import com.scruple.wallet.ecash.EcashHtlcHashAlg
import com.scruple.wallet.ecash.EcashMeltSpeed
import com.scruple.wallet.ecash.EcashSendLockMode
import com.scruple.wallet.miner.MinerConfig
import com.scruple.wallet.miner.MinerTelemetry
import com.scruple.wallet.miner.MiningMode
import com.scruple.wallet.miner.PayoutAddress
import com.scruple.wallet.miner.pool.MiningTargetMode
import com.scruple.wallet.miner.pool.PoolDirectoryLogic
import com.scruple.wallet.miner.pool.PoolDirectorySnapshot
import com.scruple.wallet.miner.pool.PoolProtocol
import com.scruple.wallet.miner.pool.PoolRestOverview
import com.scruple.wallet.miner.pool.PoolUrlValidator
import com.scruple.wallet.miner.pool.SavedPoolProfile
import com.scruple.wallet.miner.pow.MemoryGuard
import com.scruple.wallet.network.dto.AddressHistoryEntryDto
import com.scruple.wallet.network.node.ConnectionStatus
import com.scruple.wallet.network.node.EmbeddedNodeState
import com.scruple.wallet.network.node.EmbeddedNodeStatus
import com.scruple.wallet.network.node.NetworkType
import com.scruple.wallet.network.node.NodeConnectionState
import com.scruple.wallet.network.node.NodeMode
import com.scruple.wallet.network.node.NodeProfile
import com.scruple.wallet.network.rpc.RpcEndpointConfig
import com.scruple.wallet.ui.coins.ActivityFilterUi
import com.scruple.wallet.ui.coins.AddressFilterUi
import com.scruple.wallet.ui.coins.AddressItemUi
import com.scruple.wallet.ui.coins.CoinsActions
import com.scruple.wallet.ui.coins.CoinsSegment
import com.scruple.wallet.ui.coins.CoinsSourceFilterUi
import com.scruple.wallet.ui.coins.CoinsUiState
import com.scruple.wallet.ui.coins.CosignSignerStatusUi
import com.scruple.wallet.ui.coins.CosignSpendSheetUi
import com.scruple.wallet.ui.coins.EcashActivityItemUi
import com.scruple.wallet.ui.coins.ExportVaultQrUi
import com.scruple.wallet.ui.coins.MultisigPairingStep
import com.scruple.wallet.ui.coins.MultisigPairingUiState
import com.scruple.wallet.ui.coins.MultisigUiState
import com.scruple.wallet.ui.coins.MultisigVaultUi
import com.scruple.wallet.ui.coins.PairingCosignerUi
import com.scruple.wallet.ui.coins.PartialTxOutputUi
import com.scruple.wallet.ui.coins.PartialTxSummaryUi
import com.scruple.wallet.ui.coins.SignatureProgressUi
import com.scruple.wallet.ui.coins.TxDetailUi
import com.scruple.wallet.ui.coins.TxIoItemUi
import com.scruple.wallet.ui.coins.UtxoItemUi
import com.scruple.wallet.ui.coins.VaultRecoveryMode
import com.scruple.wallet.ui.coins.VaultRecoverySheetUi
import com.scruple.wallet.ui.components.ScrupleDeepLink
import com.scruple.wallet.ui.components.ScrupleDeepLinkParser
import com.scruple.wallet.ui.components.ScrupleQrParser
import com.scruple.wallet.ui.components.StatusTone
import com.scruple.wallet.ui.components.truncateMiddle
import com.scruple.wallet.ui.ecash.EcashActions
import com.scruple.wallet.ui.ecash.EcashBackupMnemonicUiState
import com.scruple.wallet.ui.ecash.EcashFedDetailUiState
import com.scruple.wallet.ui.ecash.EcashFederationItemUi
import com.scruple.wallet.ui.ecash.EcashJoinFormUiState
import com.scruple.wallet.ui.ecash.EcashMeltFormUiState
import com.scruple.wallet.ui.ecash.EcashMeltItemUi
import com.scruple.wallet.ui.ecash.EcashMintFormUiState
import com.scruple.wallet.ui.ecash.EcashMintQuoteItemUi
import com.scruple.wallet.ui.ecash.EcashNoteItemUi
import com.scruple.wallet.ui.ecash.EcashPendingSendItemUi
import com.scruple.wallet.ui.ecash.EcashReceiveFormUiState
import com.scruple.wallet.ui.ecash.EcashSendFormUiState
import com.scruple.wallet.ui.ecash.EcashSentTokenDetailUiState
import com.scruple.wallet.ui.ecash.EcashSentTokenItemUi
import com.scruple.wallet.ui.ecash.EcashSheetMode
import com.scruple.wallet.ui.ecash.EcashUiState
import com.scruple.wallet.ui.ecash.WalletLayerMode
import com.scruple.wallet.ui.miner.MinerActions
import com.scruple.wallet.ui.miner.MinerUiState
import com.scruple.wallet.ui.miner.PoolDirectoryEntryUi
import com.scruple.wallet.ui.miner.PoolDirectoryUiState
import com.scruple.wallet.ui.miner.PoolMinerUiState
import com.scruple.wallet.ui.miner.PoolProfileDraftUi
import com.scruple.wallet.ui.miner.PoolProfileItemUi
import com.scruple.wallet.ui.miner.PoolWorkerItemUi
import com.scruple.wallet.ui.node.NodeActions
import com.scruple.wallet.ui.node.NodeBanItemUi
import com.scruple.wallet.ui.node.NodeBlockItemUi
import com.scruple.wallet.ui.node.NodeConnectionBadge
import com.scruple.wallet.ui.node.NodeFeeTiersUi
import com.scruple.wallet.ui.node.NodeMempoolTxItemUi
import com.scruple.wallet.ui.node.NodeNetworkBadge
import com.scruple.wallet.ui.node.NodePeerItemUi
import com.scruple.wallet.ui.node.NodeProfileDraft
import com.scruple.wallet.ui.node.NodeProfileItemUi
import com.scruple.wallet.ui.node.NodeSubTab
import com.scruple.wallet.ui.node.NodeUiState
import com.scruple.wallet.ui.node.ThemeOption
import com.scruple.wallet.ui.wallet.ActiveMinerBannerUi
import com.scruple.wallet.ui.wallet.BalanceBreakdownUi
import com.scruple.wallet.ui.wallet.ByoeSourceUi
import com.scruple.wallet.ui.wallet.ByoeStatusUi
import com.scruple.wallet.ui.wallet.FeePresetsUi
import com.scruple.wallet.ui.wallet.NodeStatusUi
import com.scruple.wallet.ui.wallet.ProvisionedSubSeedItemUi
import com.scruple.wallet.ui.wallet.ReceiveUiState
import com.scruple.wallet.ui.wallet.RecentAddressUi
import com.scruple.wallet.ui.wallet.RecipientValidationUi
import com.scruple.wallet.ui.wallet.RecoverImportMode
import com.scruple.wallet.ui.wallet.SendFormUiState
import com.scruple.wallet.ui.wallet.TxPreviewUi
import com.scruple.wallet.ui.wallet.WalletActions
import com.scruple.wallet.ui.wallet.WalletActivityRowUi
import com.scruple.wallet.ui.wallet.WalletHistoryKind
import com.scruple.wallet.ui.wallet.WalletOnboardingUiState
import com.scruple.wallet.ui.wallet.WalletSheetMode
import com.scruple.wallet.ui.wallet.WalletSummaryUi
import com.scruple.wallet.ui.wallet.WalletUiState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Arrays
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Event emitted when the ViewModel requests copying text to the Android system clipboard. */
data class ClipboardEvent(
    val label: String,
    val text: String,
    val sensitive: Boolean = false,
)

/** Event emitted when the ViewModel requests opening the Android system share sheet. */
data class ShareTextEvent(
    val subject: String,
    val text: String,
    val chooserTitle: String = "Share to PC",
)

enum class QrScannerTarget {
    SEND_ADDRESS,
    MULTISIG_INVITE_OR_VAULT,
    MULTISIG_FINAL_VAULT,
    MULTISIG_COSIGN_SPEND,
    ECASH_RECEIVE_TOKEN,
    ECASH_MELT_ADDRESS,
}

data class QrScannerUiConfig(
    val target: QrScannerTarget,
    val caption: String,
    val rationale: String,
)

/**
 * Primary application ViewModel connecting [AppContainer] (`WalletRepository`, `MinerRepository`,
 * `NodeManager`, `SettingsRepository`) to all four Jetpack Compose screens and modal sheets.
 */
class MainViewModel(
    private val container: AppContainer,
    private val memoryAssessment: MemoryGuard.MemoryAssessment? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    private val _selectedDestination = MutableStateFlow(ScrupleDestination.WALLET)
    val selectedDestination: StateFlow<ScrupleDestination> = _selectedDestination.asStateFlow()

    private val _screenCaptureProtection = MutableStateFlow(true)
    val screenCaptureProtection: StateFlow<Boolean> = _screenCaptureProtection.asStateFlow()

    private val _qrScannerConfig = MutableStateFlow<QrScannerUiConfig?>(null)
    val qrScannerConfig: StateFlow<QrScannerUiConfig?> = _qrScannerConfig.asStateFlow()

    private val _showQrScanner = MutableStateFlow(false)
    val showQrScanner: StateFlow<Boolean> = _showQrScanner.asStateFlow()

    private fun setQrScannerConfig(config: QrScannerUiConfig?) {
        _qrScannerConfig.value = config
        _showQrScanner.value = config != null
    }

    private val _snackbarMessages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val snackbarMessages: SharedFlow<String> = _snackbarMessages.asSharedFlow()

    private val _clipboardEvents = MutableSharedFlow<ClipboardEvent>(extraBufferCapacity = 8)
    val clipboardEvents: SharedFlow<ClipboardEvent> = _clipboardEvents.asSharedFlow()

    private val _shareEvents = MutableSharedFlow<ShareTextEvent>(extraBufferCapacity = 8)
    val shareEvents: SharedFlow<ShareTextEvent> = _shareEvents.asSharedFlow()

    private val _openUrlEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val openUrlEvents: SharedFlow<String> = _openUrlEvents.asSharedFlow()

    private val _requestNotificationPermissionEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val requestNotificationPermissionEvents: SharedFlow<Unit> =
        _requestNotificationPermissionEvents.asSharedFlow()

    // Local UI interaction state slices merged with repository streams
    private val _walletLocal = MutableStateFlow(WalletLocalState())
    private val _ecashLocal = MutableStateFlow(EcashLocalState())
    private val _coinsLocal = MutableStateFlow(CoinsLocalState())
    private val _nodeLocal = MutableStateFlow(NodeLocalState())
    private val _poolLocal = MutableStateFlow(PoolLocalState())
    private val _fallbackPayout = MutableStateFlow<PayoutAddress?>(null)

    private val vaultConfigs = java.util.concurrent.ConcurrentHashMap<String, MultisigConfig>()
    private val vaultUtxosCache = java.util.concurrent.ConcurrentHashMap<String, List<SpendableUtxo>>()
    private val vaultBalancesCache = MutableStateFlow<Map<String, VaultBalanceSnapshot>>(emptyMap())
    private val minerPrefsMutex = Mutex()
    private val networkTransitionMutex = Mutex()
    private var parsedPartialTx: PartialTx? = null
    private var activePairingInvite: MultisigPairingCodec.Invite? = null
    private var activePairingSessionId: ByteArray? = null
    private var activePairingPhonePubkey: ByteArray? = null
    private var activePairingPhoneExtraPubkeys: List<ByteArray>? = null
    private var activePairingExpectedAccount: Long? = null
    private var pendingFinalVault: MultisigPairingCodec.FinalVault? = null
    private var lanFinalVaultPollJob: Job? = null
    private var phoneLanServer: com.scruple.wallet.network.pairing.PhoneLanPairingServer? = null
    private var previewJob: Job? = null
    private var deepLinkJob: Job? = null
    private var poolStatsPollJob: Job? = null
    private var periodicRescanJob: Job? = null
    private var pendingDeepLink: ScrupleDeepLink? = null
    private var lastSyncedTipHeight: Long = -1L
    private var lastSyncedTipHash: String = ""
    private var lastSyncedWasLocalIbd: Boolean = false
    private var lastSyncedMempoolSig: String = ""
    private var lastSyncedUsingElectrum: Boolean = false
    private var lastSyncedWalletName: String? = null
    private var lastAppliedNetwork: Network? = null
    private var poolDirectoryPrepopulateAttempted: Boolean = false

    private val settingsState: StateFlow<AppSettings> = container.settingsRepository.settings
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = AppSettings(),
        )

    val themeMode: StateFlow<ThemeMode> = settingsState
        .map { it.themeMode }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = ThemeMode.DARK,
        )

    /**
     * True whenever `FLAG_SECURE` must be enforced on `MainActivity` — either because the user's
     * screen-capture protection setting is enabled OR because a sensitive seed/passphrase flow is open.
     */
    val requireFlagSecure: StateFlow<Boolean> = combine(
        _screenCaptureProtection,
        _walletLocal.map { it.activeSheet }.distinctUntilChanged(),
        _ecashLocal.map { it.activeSheet in SENSITIVE_ECASH_SHEETS }.distinctUntilChanged(),
        _coinsLocal.map { it.multisig.pairing.visible && it.multisig.pairing.step == MultisigPairingStep.BACKUP_PHONE_SEED }
            .distinctUntilChanged(),
        container.walletRepository.state.map { !it.isUnlocked && it.wallets.any { w -> w.encrypted } }
            .distinctUntilChanged(),
    ) { globalEnabled, sheet, showingEcashBackup, showingPairingSeed, showingInlineUnlock ->
        globalEnabled || sheet in SENSITIVE_SHEETS || showingEcashBackup || showingPairingSeed || showingInlineUnlock
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = true,
    )

    private val ecashUiStateFlow: StateFlow<EcashUiState> = combine(
        container.ecashRepository.state,
        _ecashLocal,
    ) { ecashRepo, ecashLocal ->
        buildEcashUiState(ecashRepo, ecashLocal)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = EcashUiState(),
    )

    val walletUiState: StateFlow<WalletUiState> = combine(
        combine(
            container.walletRepository.state,
            container.nodeManager.state,
            container.minerRepository.telemetry,
            _walletLocal,
            _coinsLocal,
        ) { repo, node, miner, local, coinsLocal ->
            buildWalletUiState(repo, node, miner, local, coinsLocal)
        },
        ecashUiStateFlow,
    ) { baseWallet, ecashUi ->
        baseWallet.copy(ecashState = ecashUi)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = WalletUiState(),
    )

    val coinsUiState: StateFlow<CoinsUiState> = combine(
        container.walletRepository.state,
        container.nodeManager.state,
        _coinsLocal,
        vaultBalancesCache,
        ecashUiStateFlow,
    ) { repo, node, local, vaultBalances, ecashUi ->
        buildCoinsUiState(repo, node, local, vaultBalances, ecashUi)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = CoinsUiState(),
    )

    private val poolDirectoryBundle: StateFlow<PoolDirectoryBundle> = combine(
        container.minerRepository.poolDirectory,
        container.minerRepository.poolDirectoryError,
        container.minerRepository.poolDirectoryLoading,
    ) { snap, err, loading ->
        PoolDirectoryBundle(snapshot = snap, error = err, loading = loading)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = PoolDirectoryBundle(),
    )

    private val poolStatsBundle: StateFlow<PoolStatsBundle> = combine(
        container.minerRepository.poolRestOverview,
        container.minerRepository.poolRestError,
        container.minerRepository.poolRestRefreshing,
        _poolLocal,
        poolDirectoryBundle,
    ) { overview, err, refreshing, local, dirBundle ->
        PoolStatsBundle(
            overview = overview,
            error = err,
            refreshing = refreshing,
            local = local,
            directory = dirBundle,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = PoolStatsBundle(),
    )

    val minerUiState: StateFlow<MinerUiState> = combine(
        combine(
            container.minerRepository.telemetry,
            settingsState,
            container.walletRepository.state,
            container.nodeManager.state,
            _fallbackPayout,
        ) { telemetry, appSettings, walletState, nodeState, fallbackPayout ->
            MinerBaseInputs(telemetry, appSettings, walletState, nodeState, fallbackPayout)
        },
        poolStatsBundle,
    ) { base, poolBundle ->
        buildMinerUiState(
            telemetry = base.telemetry,
            appSettings = base.appSettings,
            walletState = base.walletState,
            nodeState = base.nodeState,
            fallbackPayout = base.fallbackPayout,
            poolBundle = poolBundle,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = MinerUiState(),
    )

    val nodeUiState: StateFlow<NodeUiState> = combine(
        container.nodeManager.state,
        container.nodeManager.embeddedNodeState,
        settingsState,
        _screenCaptureProtection,
        _nodeLocal,
    ) { nodeState, embeddedState, appSettings, flagSecure, local ->
        buildNodeUiState(nodeState, embeddedState, appSettings, flagSecure, local)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = NodeUiState(),
    )

    init {
        // Watch node network transitions (activeProfile.network & chainInfo.network) so switching
        // or editing profiles immediately re-encodes addresses/vaults/payout even while offline.
        viewModelScope.launch {
            container.nodeManager.state
                .map { node ->
                    val reportedNet = node.chainInfo?.network
                        ?.takeIf { it.isNotBlank() }
                        ?.let { runCatching { Network.fromRpcName(it) }.getOrNull() }
                    reportedNet ?: node.activeProfile?.network?.toCoreNetwork()
                }
                .distinctUntilChanged()
                .collect { effectiveNetwork ->
                    if (effectiveNetwork != null) {
                        val shouldClear = lastAppliedNetwork != null && lastAppliedNetwork != effectiveNetwork
                        applyNetworkTransition(effectiveNetwork, clearChainData = shouldClear)
                    }
                }
        }

        // Keep the SIP-0002 eCash companion wallet synchronized with the active unlocked wallet & network.
        viewModelScope.launch {
            container.walletRepository.state
                .map { st ->
                    EcashSyncTrigger(
                        isUnlocked = st.isUnlocked,
                        walletName = st.activeWalletName,
                        seedFingerprint = st.activeWallet?.mnemonicEntropyHex
                            ?: st.activeWallet?.masterSeedHex
                            ?: st.activeWallet?.keys?.firstOrNull()?.addrHashHex,
                        network = st.activeNetwork,
                    )
                }
                .distinctUntilChanged()
                .collect { trigger ->
                    val repoState = container.walletRepository.state.value
                    val passphrase = container.walletRepository.currentSessionPassphraseOrNull()
                    val synced = container.ecashRepository.syncWithWalletSession(
                        walletName = repoState.activeWalletName,
                        wallet = if (repoState.isUnlocked) repoState.activeWallet else null,
                        passphrase = if (repoState.isUnlocked) passphrase else null,
                        network = repoState.activeNetwork,
                        isCurrent = { isCurrentEcashSession(repoState) },
                    )
                    val syncedState = synced.getOrNull()
                    if (!trigger.isUnlocked) {
                        _ecashLocal.update { cur ->
                            cur.copy(
                                activeSheet = if (cur.activeSheet in SENSITIVE_ECASH_SHEETS) EcashSheetMode.NONE else cur.activeSheet,
                                backupMnemonic = EcashBackupMnemonicUiState(),
                            )
                        }
                    } else if (syncedState?.isReady == true) {
                        launch {
                            if (syncedState.hasPendingOperations) {
                                runAutoRecoverPending()
                            }
                            container.ecashRepository.ensureDefaultMintConnected()
                        }
                    }
                }
        }

        // Automatically sync wallet when the node (or Electrum fallback) is ready, chain tip advances, or live mempool changes.
        viewModelScope.launch {
            combine(
                container.nodeManager.state.map { node ->
                    val mempoolSig = if (node.electrumFallbackActive) {
                        "electrum:${node.electrumChainHeight ?: 0L}:${node.electrumFeeTiers?.mempoolTxCount ?: 0}"
                    } else {
                        node.mempool?.txs
                            ?.map { tx -> tx.txid.lowercase() }
                            ?.sorted()
                            ?.joinToString(",")
                            ?: "len:${node.chainInfo?.mempoolLen ?: 0}"
                    }
                    val isLocalIbd = !node.electrumFallbackActive &&
                        node.status == ConnectionStatus.SYNCING &&
                        node.activeProfile?.isEmbeddedManaged == true
                    NodeSyncSignal(
                        isConnected = node.isWalletReady,
                        height = node.effectiveWalletHeight,
                        tipHash = node.chainInfo?.tipHash.orEmpty(),
                        activeProfileId = node.activeProfile?.id,
                        effectiveNetwork = node.chainInfo?.network
                            ?.takeIf { n -> n.isNotBlank() }
                            ?: node.activeProfile?.network?.rpcName,
                        mempoolTxSignature = mempoolSig,
                        usingElectrumFallback = node.electrumFallbackActive,
                        isLocalIbd = isLocalIbd,
                    )
                }.distinctUntilChanged(),
                container.walletRepository.state.map { it.isUnlocked to it.activeWalletName }
                    .distinctUntilChanged(),
            ) { signal, walletPair ->
                signal to walletPair
            }.collect { (signal, walletPair) ->
                val (unlocked, walletName) = walletPair
                if (unlocked && walletName != null) {
                    refreshFallbackMiningPayout()
                    parsedPartialTx?.let { pendingPartial ->
                        if (_coinsLocal.value.multisig.cosignSheet.visible) {
                            applyParsedPartialTx(
                                partial = pendingPartial,
                                encodedJson = container.walletRepository.encodePartialTxJson(pendingPartial),
                                openCosignSheet = true,
                            )
                        }
                    }
                    // When Electrum fallback is disabled and the embedded node is actively doing IBD,
                    // avoid hammering the local node's ChainState lock with repeated full wallet rescans
                    // on every intermediate block height tick. Sync once on connect and again once caught up.
                    val ibdJustFinished = lastSyncedWasLocalIbd && !signal.isLocalIbd
                    val skipIntermediateIbdSync = signal.isLocalIbd &&
                        walletName == lastSyncedWalletName &&
                        lastSyncedTipHeight >= 0L &&
                        signal.usingElectrumFallback == lastSyncedUsingElectrum
                    if (signal.isConnected &&
                        !skipIntermediateIbdSync &&
                        (signal.height != lastSyncedTipHeight ||
                            signal.tipHash != lastSyncedTipHash ||
                            ibdJustFinished ||
                            signal.mempoolTxSignature != lastSyncedMempoolSig ||
                            signal.usingElectrumFallback != lastSyncedUsingElectrum ||
                            walletName != lastSyncedWalletName)
                    ) {
                        lastSyncedTipHeight = signal.height
                        lastSyncedTipHash = signal.tipHash
                        lastSyncedWasLocalIbd = signal.isLocalIbd
                        lastSyncedMempoolSig = signal.mempoolTxSignature
                        lastSyncedUsingElectrum = signal.usingElectrumFallback
                        lastSyncedWalletName = walletName
                        withContext(ioDispatcher) {
                            container.walletRepository.syncWallet()
                        }
                        refreshAllMultisigVaultBalances()
                    } else if (signal.isConnected && !signal.isLocalIbd) {
                        lastSyncedWasLocalIbd = false
                        val savedVaults = container.walletRepository.state.value.activeWallet?.multisigVaults.orEmpty()
                        if (savedVaults.any { it.id !in vaultBalancesCache.value }) {
                            refreshAllMultisigVaultBalances()
                        }
                    } else {
                        lastSyncedWasLocalIbd = signal.isLocalIbd
                    }

                    // Keep a lightweight background HD rescan running periodically (with exponential
                    // error backoff) so multi-device shared-seed / SIP-0003 wallets never drift.
                    if (signal.isConnected && !signal.isLocalIbd) {
                        if (periodicRescanJob?.isActive != true) {
                            periodicRescanJob = viewModelScope.launch(ioDispatcher) {
                                var backoffMs = BACKGROUND_RESCAN_INTERVAL_MS
                                while (true) {
                                    delay(backoffMs)
                                    val wState = container.walletRepository.state.value
                                    val nState = container.nodeManager.state.value
                                    if (!wState.isUnlocked || !nState.isWalletReady) break
                                    val res = container.walletRepository.syncWallet()
                                    backoffMs = if (res.isSuccess) {
                                        BACKGROUND_RESCAN_INTERVAL_MS
                                    } else {
                                        (backoffMs * 2L).coerceAtMost(BACKGROUND_RESCAN_MAX_BACKOFF_MS)
                                    }
                                }
                            }
                        }
                    } else {
                        periodicRescanJob?.cancel()
                        periodicRescanJob = null
                    }
                } else {
                    periodicRescanJob?.cancel()
                    periodicRescanJob = null
                    _fallbackPayout.value = null
                    lastSyncedWalletName = null
                    lastSyncedTipHash = ""
                    lastSyncedWasLocalIbd = false
                    lastSyncedMempoolSig = ""
                    lastSyncedUsingElectrum = false
                }
            }
        }

        // Apply any queued `scruple:` deep link once the wallet is unlocked and any onboarding,
        // unlock, or seed-backup sheet has closed (`WalletSheetMode.NONE`).
        viewModelScope.launch {
            combine(
                container.walletRepository.state.map { it.isUnlocked }.distinctUntilChanged(),
                _walletLocal.map { it.activeSheet }.distinctUntilChanged(),
            ) { unlocked, sheet -> unlocked to sheet }
                .collect { (unlocked, sheet) ->
                    val queued = pendingDeepLink ?: return@collect
                    if (unlocked && sheet == WalletSheetMode.NONE) {
                        pendingDeepLink = null
                        applyUnlockedDeepLink(queued)
                    }
                }
        }

        // Lightweight periodic pool REST stats refresh (only while viewing Pool tab or actively pool mining).
        viewModelScope.launch {
            combine(
                _selectedDestination,
                settingsState.map { Triple(it.miningTargetMode, it.poolProfiles, it.activePoolId) }.distinctUntilChanged(),
                container.minerRepository.telemetry.map { it.isPoolMode && it.status.isRunningOrPaused }.distinctUntilChanged(),
                _poolLocal.map { it.walletStatsOptInUrl }.distinctUntilChanged(),
                container.walletRepository.state.map { it.activeNetwork to it.isUnlocked }.distinctUntilChanged(),
            ) { dest, settingsTriple, poolActive, optInUrl, netPair ->
                val (targetMode, profiles, activeId) = settingsTriple
                val selected = profiles.firstOrNull { it.id == activeId } ?: profiles.firstOrNull()
                val shouldPoll = selected != null && (poolActive || (dest == ScrupleDestination.MINER && targetMode == MiningTargetMode.POOL))
                PoolPollSignal(
                    shouldPoll = shouldPoll,
                    profile = selected,
                    includeWallet = poolActive || (selected != null && optInUrl == selected.url),
                    network = netPair.first,
                )
            }.distinctUntilChanged().collect { signal ->
                poolStatsPollJob?.cancel()
                poolStatsPollJob = null
                val profile = signal.profile
                if (signal.shouldPoll && profile != null) {
                    poolStatsPollJob = viewModelScope.launch(ioDispatcher) {
                        while (true) {
                            container.minerRepository.refreshPoolStats(
                                profile = profile,
                                includeWalletAddress = signal.includeWallet,
                                expectedNetwork = signal.network,
                            )
                            delay(POOL_STATS_POLL_INTERVAL_MS)
                        }
                    }
                }
            }
        }
        // First-launch Mainnet pool directory prepopulation (non-blocking, matches scruple PR #70)
        // and automatic directory refresh when navigating to Mine -> Pool.
        viewModelScope.launch(ioDispatcher) {
            combine(
                _selectedDestination,
                settingsState.map { it.miningTargetMode to it.poolDirectoryPrepopulated }.distinctUntilChanged(),
                container.walletRepository.state.map { it.activeNetwork }.distinctUntilChanged(),
            ) { dest, modePair, net ->
                Triple(dest, modePair, net)
            }.collect { (dest, modePair, net) ->
                val (targetMode, prepopulated) = modePair
                if (net == Network.MAINNET && !prepopulated && !poolDirectoryPrepopulateAttempted) {
                    poolDirectoryPrepopulateAttempted = true
                    container.minerRepository.prepopulateMainnetPoolsIfNeeded()
                }
                if (dest == ScrupleDestination.MINER &&
                    targetMode == MiningTargetMode.POOL &&
                    net == Network.MAINNET &&
                    container.minerRepository.poolDirectory.value == null &&
                    !container.minerRepository.poolDirectoryLoading.value
                ) {
                    container.minerRepository.refreshPoolDirectory(net)
                }
            }
        }
    }

    fun selectDestination(destination: ScrupleDestination) {
        _selectedDestination.value = destination
        if (destination == ScrupleDestination.WALLET) {
            walletActions.onSelectLayerMode(WalletLayerMode.ECASH)
        }
    }

    /**
     * Handles an incoming external `scruple:` URI (e.g. from Android `ACTION_VIEW` deep links).
     *
     * Returns `true` if [rawUri] had the `scruple:` scheme and was handled (including invalid-link
     * toast feedback), or `false` if it was not a `scruple:` URI.
     */
    fun onDeepLinkUri(rawUri: String?): Boolean {
        val parsed = ScrupleDeepLinkParser.parse(rawUri) ?: return false
        deepLinkJob?.cancel()
        setQrScannerConfig(null)
        _selectedDestination.value = ScrupleDestination.WALLET

        when (parsed) {
            is ScrupleDeepLink.Invalid -> {
                postToast(parsed.reason)
                return true
            }
            ScrupleDeepLink.OpenWallet -> {
                pendingDeepLink = null
                return true
            }
            is ScrupleDeepLink.Send,
            ScrupleDeepLink.Receive,
            -> {
                val currentRepo = container.walletRepository.state.value
                if (currentRepo.isUnlocked) {
                    handleUnlockedOrDeferDuringBackup(parsed)
                } else {
                    deepLinkJob = viewModelScope.launch {
                        val repoState = withContext(ioDispatcher) {
                            container.walletRepository.ensureInitialized()
                        }
                        if (repoState.isUnlocked) {
                            handleUnlockedOrDeferDuringBackup(parsed)
                        } else {
                            pendingDeepLink = parsed
                            promptWalletAccessForDeepLink(repoState, parsed)
                        }
                    }
                }
                return true
            }
        }
    }

    private fun handleUnlockedOrDeferDuringBackup(link: ScrupleDeepLink) {
        val currentSheet = _walletLocal.value.activeSheet
        if (currentSheet == WalletSheetMode.BACKUP || currentSheet == WalletSheetMode.VIEW_SEED_PHRASE) {
            pendingDeepLink = link
            postToast("Finish seed backup to continue Scruple link")
        } else {
            pendingDeepLink = null
            applyUnlockedDeepLink(link)
        }
    }

    private fun promptWalletAccessForDeepLink(repoState: WalletRepoState, link: ScrupleDeepLink) {
        if (repoState.wallets.isEmpty()) {
            walletActions.onOpenSheet(WalletSheetMode.CREATE)
            postToast(
                when (link) {
                    is ScrupleDeepLink.Receive -> "Create or recover a wallet to receive XSL"
                    else -> "Create or recover a wallet to continue Scruple payment"
                },
            )
            return
        }

        val summaries = repoState.wallets.map { fileInfo ->
            WalletSummaryUi(
                id = fileInfo.name,
                name = fileInfo.name,
                filePath = fileInfo.file.absolutePath,
                isEncrypted = fileInfo.encrypted,
                isActive = fileInfo.name == repoState.activeWalletName,
            )
        }
        val target = summaries.firstOrNull { it.isActive && it.isEncrypted }
            ?: summaries.firstOrNull { it.isEncrypted }
            ?: summaries.firstOrNull { it.isActive }
            ?: summaries.firstOrNull()

        if (target != null && !target.isEncrypted) {
            walletActions.onSelectWallet(target)
        } else {
            _walletLocal.update {
                it.copy(
                    activeSheet = WalletSheetMode.UNLOCK,
                    onboarding = WalletOnboardingUiState(unlockTarget = target),
                )
            }
            postToast(
                when (link) {
                    is ScrupleDeepLink.Receive -> "Unlock wallet to view receive address"
                    else -> "Unlock wallet to continue Scruple payment"
                },
            )
        }
    }

    private fun applyUnlockedDeepLink(link: ScrupleDeepLink) {
        _selectedDestination.value = ScrupleDestination.WALLET
        when (link) {
            is ScrupleDeepLink.Send -> openSendSheetFromDeepLink(link)
            ScrupleDeepLink.Receive -> openReceiveSheet()
            ScrupleDeepLink.OpenWallet -> Unit
            is ScrupleDeepLink.Invalid -> postToast(link.reason)
        }
    }

    private fun openSendSheetFromDeepLink(link: ScrupleDeepLink.Send) {
        val presets = container.walletRepository.state.value.feePresets
        val defaultRate = presets.normal.coerceAtLeast(ScrupleConstants.MIN_RELAY_FEE_PER_BYTE)
        _walletLocal.update { cur ->
            cur.copy(
                activeSheet = WalletSheetMode.SEND,
                sendRecipient = link.address.orEmpty(),
                sendAmount = link.amount.orEmpty(),
                sendMax = false,
                sendFeeRateGrPerByte = defaultRate,
                sendCustomFeeText = defaultRate.toString(),
                sendUseCoinControl = false,
                sendPreview = null,
                sendPreviewError = null,
                sendShowConfirm = false,
            )
        }
        scheduleSendPreview()
        val detail = link.label ?: link.message
        val toast = when {
            detail != null && link.address != null -> "Payment request: $detail"
            link.address != null && link.amount != null -> "Loaded payment address & amount"
            link.address != null -> "Loaded payment address"
            else -> "Opened Send"
        }
        postToast(toast)
    }

    fun onQrScannerDismissed() {
        setQrScannerConfig(null)
    }

    fun onQrCodeScanned(raw: String) {
        val currentTarget = _qrScannerConfig.value?.target ?: QrScannerTarget.SEND_ADDRESS
        setQrScannerConfig(null)
        val trimmed = raw.trim()

        // Universal routing for `scashA...` eCash bearer tokens
        if (currentTarget == QrScannerTarget.ECASH_RECEIVE_TOKEN ||
            EcashRepository.looksLikeEcashToken(trimmed)
        ) {
            _selectedDestination.value = ScrupleDestination.WALLET
            _walletLocal.update {
                it.copy(
                    layerMode = WalletLayerMode.ECASH,
                    activeSheet = WalletSheetMode.NONE,
                )
            }
            _ecashLocal.update {
                it.copy(
                    activeSheet = EcashSheetMode.RECEIVE,
                    receiveForm = EcashReceiveFormUiState(),
                )
            }
            ecashActions.onReceiveTokenChanged(trimmed)
            postToast("Scanned eCash token — review & swap on receipt")
            return
        }

        if (currentTarget == QrScannerTarget.ECASH_MELT_ADDRESS) {
            val parsed = ScrupleQrParser.parse(trimmed)
            if (parsed.address.isBlank()) {
                postToast("QR code did not contain a Scruple L1 address")
                return
            }
            ecashActions.onMeltAddressChanged(parsed.address)
            parsed.amount?.takeIf { it.isNotBlank() }?.let { ecashActions.onMeltAmountChanged(it) }
            postToast("Scanned L1 destination address")
            return
        }

        // Universal routing: any `xslms1:p:...` cosign QR (or scan started from "Scan Spend QR")
        // opens the plain-English Approve Vault Spend sheet immediately on Wallet -> Vaults!
        if (currentTarget == QrScannerTarget.MULTISIG_COSIGN_SPEND ||
            trimmed.startsWith("${MultisigPairingCodec.SCHEME}:p:", ignoreCase = true)
        ) {
            _selectedDestination.value = ScrupleDestination.WALLET
            _walletLocal.update { it.copy(layerMode = WalletLayerMode.VAULTS, activeSheet = WalletSheetMode.NONE) }
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        pairing = it.multisig.pairing.copy(visible = false),
                    ),
                )
            }
            handleCosignQrInput(trimmed)
            return
        }

        if (currentTarget == QrScannerTarget.MULTISIG_INVITE_OR_VAULT ||
            currentTarget == QrScannerTarget.MULTISIG_FINAL_VAULT ||
            MultisigPairingCodec.isPairingPayload(trimmed)
        ) {
            if (currentTarget == QrScannerTarget.SEND_ADDRESS) {
                _selectedDestination.value = ScrupleDestination.WALLET
                _walletLocal.update { it.copy(layerMode = WalletLayerMode.VAULTS, activeSheet = WalletSheetMode.NONE) }
                _coinsLocal.update {
                    it.copy(
                        multisig = it.multisig.copy(
                            pairing = it.multisig.pairing.copy(visible = true, errorMessage = null),
                        ),
                    )
                }
            }
            handlePairingQrInput(
                raw = trimmed,
                expectFinalOnly = currentTarget == QrScannerTarget.MULTISIG_FINAL_VAULT,
            )
            return
        }

        val parsed = ScrupleQrParser.parse(trimmed)
        if (parsed.address.isBlank()) {
            postToast("QR code did not contain a Scruple address")
            return
        }
        walletActions.onSendRecipientChanged(parsed.address)
        val amount = parsed.amount
        if (!amount.isNullOrBlank()) {
            walletActions.onSendAmountChanged(amount)
            postToast("Scanned address & amount")
        } else {
            postToast("Scanned recipient address")
        }
    }

    // -----------------------------------------------------------------------
    // WalletActions Implementation
    // -----------------------------------------------------------------------

    private fun isCurrentEcashSession(previous: WalletRepoState): Boolean {
        val current = container.walletRepository.state.value
        return current.activeWalletName == previous.activeWalletName &&
            current.isUnlocked == previous.isUnlocked &&
            current.activeNetwork == previous.activeNetwork &&
            current.activeWallet?.mnemonicEntropyHex == previous.activeWallet?.mnemonicEntropyHex &&
            current.activeWallet?.masterSeedHex == previous.activeWallet?.masterSeedHex &&
            current.activeWallet?.keys?.firstOrNull()?.addrHashHex == previous.activeWallet?.keys?.firstOrNull()?.addrHashHex
    }

    val walletActions: WalletActions = object : WalletActions {
        override fun onToggleUnit() {
            _walletLocal.update { it.copy(showGrainsUnit = !it.showGrainsUnit) }
        }

        override fun onSelectLayerMode(mode: WalletLayerMode) {
            _walletLocal.update { it.copy(layerMode = mode, bannerMessage = null) }
            when (mode) {
                WalletLayerMode.ECASH -> {
                    val repo = container.walletRepository.state.value
                    if (repo.isUnlocked) {
                        viewModelScope.launch {
                            if (!container.ecashRepository.state.value.isReady) {
                                container.ecashRepository.syncWithWalletSession(
                                    walletName = repo.activeWalletName,
                                    wallet = repo.activeWallet,
                                    passphrase = container.walletRepository.currentSessionPassphraseOrNull(),
                                    network = repo.activeNetwork,
                                    isCurrent = { isCurrentEcashSession(repo) },
                                )
                            }
                            container.ecashRepository.ensureDefaultMintConnected()
                        }
                    }
                }
                WalletLayerMode.ON_CHAIN -> {
                    if (container.walletRepository.state.value.isUnlocked &&
                        container.nodeManager.state.value.isConnected
                    ) {
                        viewModelScope.launch(ioDispatcher) {
                            container.walletRepository.syncWallet()
                        }
                    }
                }
                WalletLayerMode.VAULTS -> {
                    refreshAllMultisigVaultBalances()
                }
            }
        }

        override fun onSelectNetwork(networkLabel: String) {
            val target = NetworkType.fromRpcName(networkLabel) ?: return
            selectNetwork(target)
        }

        override fun onOpenSheet(mode: WalletSheetMode) {
            when (mode) {
                WalletSheetMode.SEND -> openSendSheet(prefillRecipient = null, enableCoinControl = false)
                WalletSheetMode.RECEIVE -> openReceiveSheet()
                WalletSheetMode.SWITCHER -> {
                    viewModelScope.launch(ioDispatcher) {
                        container.walletRepository.refreshWalletList()
                    }
                    _walletLocal.update { it.copy(activeSheet = mode, bannerMessage = null) }
                }
                WalletSheetMode.CREATE -> {
                    _walletLocal.update {
                        it.copy(
                            activeSheet = mode,
                            onboarding = WalletOnboardingUiState(
                                byoeSource = ByoeSourceUi.OS_RANDOM,
                                mixOsRng = true,
                                byoeStatus = evaluateByoeStatus(ByoeSourceUi.OS_RANDOM, "", true),
                            ),
                        )
                    }
                }
                WalletSheetMode.RECOVER -> {
                    _walletLocal.update {
                        it.copy(
                            activeSheet = mode,
                            onboarding = WalletOnboardingUiState(),
                        )
                    }
                }
                WalletSheetMode.ENCRYPT -> {
                    _walletLocal.update {
                        it.copy(
                            activeSheet = mode,
                            onboarding = WalletOnboardingUiState(),
                        )
                    }
                }
                WalletSheetMode.UNLOCK -> {
                    val activeSummary = walletUiState.value.activeWallet
                        ?: walletUiState.value.wallets.firstOrNull { it.isActive }
                        ?: walletUiState.value.wallets.firstOrNull()
                    _walletLocal.update {
                        it.copy(
                            activeSheet = mode,
                            onboarding = WalletOnboardingUiState(unlockTarget = activeSummary),
                        )
                    }
                }
                else -> _walletLocal.update { it.copy(activeSheet = mode) }
            }
        }

        override fun onDismissSheet() {
            if (_walletLocal.value.activeSheet == WalletSheetMode.RENAME && _walletLocal.value.onboarding.isWorking) return
            previewJob?.cancel()
            setQrScannerConfig(null)
            _walletLocal.update {
                it.copy(
                    activeSheet = WalletSheetMode.NONE,
                    sendShowConfirm = false,
                    onboarding = WalletOnboardingUiState(),
                )
            }
        }

        override fun onNavigateToCoinsActivity() {
            _coinsLocal.update { it.copy(activeSegment = CoinsSegment.ACTIVITY) }
            _selectedDestination.value = ScrupleDestination.COINS
        }

        override fun onNavigateToCoinsUtxos() {
            _coinsLocal.update { it.copy(activeSegment = CoinsSegment.UTXOS) }
            _selectedDestination.value = ScrupleDestination.COINS
        }

        override fun onNavigateToMultisigVaults() {
            _selectedDestination.value = ScrupleDestination.WALLET
            _walletLocal.update { it.copy(layerMode = WalletLayerMode.VAULTS, activeSheet = WalletSheetMode.NONE) }
            refreshAllMultisigVaultBalances()
        }

        override fun onOpenMultisigPairing() {
            _selectedDestination.value = ScrupleDestination.WALLET
            _walletLocal.update { it.copy(layerMode = WalletLayerMode.VAULTS, activeSheet = WalletSheetMode.NONE) }
            coinsActions.onOpenMultisigPairing()
        }

        override fun onNavigateToMiner() {
            _selectedDestination.value = ScrupleDestination.MINER
        }

        override fun onNavigateToNode() {
            _selectedDestination.value = ScrupleDestination.NODE
        }

        override fun onStopMinerQuick() {
            container.minerRepository.stopMining()
            postToast("Solo miner stopped")
        }

        override fun onOpenTxDetail(txidHex: String) {
            _coinsLocal.update { it.copy(activeSegment = CoinsSegment.ACTIVITY) }
            _selectedDestination.value = ScrupleDestination.COINS
            coinsActions.onOpenTxDetail(txidHex)
        }

        override fun onClearPendingLocks() {
            viewModelScope.launch(ioDispatcher) {
                container.walletRepository.clearPendingLocks().fold(
                    onSuccess = { postToast("Pending outgoing locks cleared") },
                    onFailure = { postToast(it.message ?: "Failed to clear pending locks") },
                )
            }
        }

        // --- Send Sheet ---

        override fun onSendRecipientChanged(value: String) {
            _walletLocal.update {
                it.copy(
                    sendRecipient = value,
                    sendPreviewError = null,
                    sendShowConfirm = false,
                )
            }
            scheduleSendPreview()
        }

        override fun onSendScanQr() {
            setQrScannerConfig(
                QrScannerUiConfig(
                    target = QrScannerTarget.SEND_ADDRESS,
                    caption = "Scan Scruple address",
                    rationale = "Grant camera access to scan Scruple addresses and payment QR codes directly into Send.",
                ),
            )
        }

        override fun onSendAmountChanged(value: String) {
            _walletLocal.update {
                it.copy(
                    sendAmount = value,
                    sendMax = false,
                    sendPreviewError = null,
                    sendShowConfirm = false,
                )
            }
            scheduleSendPreview()
        }

        override fun onSendMaxToggled() {
            _walletLocal.update { cur ->
                val nextMax = !cur.sendMax
                cur.copy(
                    sendMax = nextMax,
                    sendAmount = if (nextMax) "" else cur.sendAmount,
                    sendPreviewError = null,
                    sendShowConfirm = false,
                )
            }
            scheduleSendPreview()
        }

        override fun onSendFeeRateChanged(grPerByte: Long) {
            val clamped = grPerByte.coerceAtLeast(ScrupleConstants.MIN_RELAY_FEE_PER_BYTE)
            _walletLocal.update {
                it.copy(
                    sendFeeRateGrPerByte = clamped,
                    sendCustomFeeText = clamped.toString(),
                    sendShowConfirm = false,
                )
            }
            scheduleSendPreview()
        }

        override fun onSendCustomFeeTextChanged(value: String) {
            val parsed = value.trim().toLongOrNull()?.takeIf { it >= ScrupleConstants.MIN_RELAY_FEE_PER_BYTE }
            _walletLocal.update { cur ->
                cur.copy(
                    sendCustomFeeText = value,
                    sendFeeRateGrPerByte = parsed ?: cur.sendFeeRateGrPerByte,
                    sendShowConfirm = false,
                )
            }
            if (parsed != null) {
                scheduleSendPreview()
            }
        }

        override fun onSendCoinControlToggled(enabled: Boolean) {
            _walletLocal.update {
                it.copy(
                    sendUseCoinControl = enabled,
                    sendShowConfirm = false,
                )
            }
            scheduleSendPreview()
        }

        override fun onSendReviewClicked() {
            if (walletUiState.value.sendState.canReview) {
                _walletLocal.update { it.copy(sendShowConfirm = true) }
            }
        }

        override fun onSendConfirmDismissed() {
            _walletLocal.update { it.copy(sendShowConfirm = false) }
        }

        override fun onSendBroadcastConfirmed() {
            val local = _walletLocal.value
            val selectedOutpoints = resolveSelectedOutpoints(local.sendUseCoinControl)
            val parsedAmount = if (local.sendMax) {
                null
            } else {
                runCatching { ScrupleConstants.parseXslToGrains(local.sendAmount) }.getOrElse { err ->
                    _walletLocal.update {
                        it.copy(
                            sendShowConfirm = false,
                            sendPreviewError = err.message ?: "Invalid amount",
                        )
                    }
                    return
                }
            }

            _walletLocal.update { it.copy(sendIsBroadcasting = true, sendPreviewError = null) }
            viewModelScope.launch {
                val res = withContext(defaultDispatcher) {
                    container.walletRepository.sendTransaction(
                        recipientAddress = local.sendRecipient.trim(),
                        amount = parsedAmount,
                        feeRateGrainsPerByte = local.sendFeeRateGrPerByte,
                        selectedOutpoints = selectedOutpoints,
                    )
                }
                res.fold(
                    onSuccess = { sent ->
                        _coinsLocal.update { it.copy(selectedUtxoKeys = emptySet(), activeSegment = CoinsSegment.ACTIVITY) }
                        _walletLocal.update {
                            it.copy(
                                activeSheet = WalletSheetMode.NONE,
                                sendRecipient = "",
                                sendAmount = "",
                                sendMax = false,
                                sendUseCoinControl = false,
                                sendPreview = null,
                                sendPreviewError = null,
                                sendShowConfirm = false,
                                sendIsBroadcasting = false,
                                bannerMessage = "Broadcast tx ${sent.rpcResult.txid.take(12)}… (${sent.preview.exactBytes} B, fee ${sent.preview.fee} gr)",
                                bannerIsError = false,
                            )
                        }
                        postToast("Transaction broadcast: ${sent.rpcResult.txid.take(12)}…")
                        _selectedDestination.value = ScrupleDestination.COINS
                        launch(ioDispatcher) { container.walletRepository.syncWallet() }
                    },
                    onFailure = { err ->
                        val msg = err.message ?: "Failed to broadcast transaction"
                        _walletLocal.update {
                            it.copy(
                                sendIsBroadcasting = false,
                                sendShowConfirm = false,
                                sendPreviewError = msg,
                            )
                        }
                        postToast(msg)
                    },
                )
            }
        }

        // --- Receive Sheet ---

        override fun onReceiveFormatToggled(preferBech32m: Boolean) {
            _walletLocal.update { it.copy(receivePreferBech32m = preferBech32m) }
        }

        override fun onReceiveLabelChanged(value: String) {
            _walletLocal.update { it.copy(receiveLabelInput = value) }
        }

        override fun onReceiveLabelSaved() {
            val receive = walletUiState.value.receiveState
            val key = receive.legacyAddress.ifBlank { receive.activeAddress }
            if (key.isBlank()) return
            val label = _walletLocal.value.receiveLabelInput
            viewModelScope.launch(ioDispatcher) {
                container.walletRepository.setLabel(key, label).fold(
                    onSuccess = { postToast(if (label.isBlank()) "Label cleared" else "Address label saved") },
                    onFailure = { postToast(it.message ?: "Failed to save label") },
                )
            }
        }

        override fun onReceiveDeriveNext() {
            viewModelScope.launch(defaultDispatcher) {
                container.walletRepository.generateNextReceiveAddress(skipUsed = true).fold(
                    onSuccess = { info ->
                        _walletLocal.update {
                            it.copy(
                                receiveSelectedLegacyAddress = info.legacyAddress,
                                receiveLabelInput = info.label.orEmpty(),
                            )
                        }
                        postToast("Derived receive address #${info.index ?: 0}")
                    },
                    onFailure = { postToast(it.message ?: "Failed to derive receive address") },
                )
            }
        }

        override fun onReceiveShowChangeToggled(show: Boolean) {
            _walletLocal.update { it.copy(receiveShowChange = show) }
        }

        override fun onReceiveSelectRecent(address: RecentAddressUi) {
            _walletLocal.update {
                it.copy(
                    receiveSelectedLegacyAddress = address.legacyAddress,
                    receiveLabelInput = address.label.orEmpty(),
                )
            }
        }

        // --- Wallet Switcher & Onboarding ---

        override fun onSelectWallet(wallet: WalletSummaryUi) {
            if (wallet.isActive && container.walletRepository.state.value.isUnlocked) {
                _walletLocal.update { it.copy(activeSheet = WalletSheetMode.NONE) }
                return
            }
            if (wallet.isEncrypted) {
                if (!container.walletRepository.state.value.isUnlocked &&
                    container.walletRepository.state.value.activeWalletName != wallet.name
                ) {
                    viewModelScope.launch(ioDispatcher) {
                        container.walletRepository.selectLockedWallet(wallet.name)
                    }
                }
                _walletLocal.update {
                    it.copy(
                        activeSheet = WalletSheetMode.UNLOCK,
                        onboarding = WalletOnboardingUiState(unlockTarget = wallet),
                    )
                }
                return
            }
            viewModelScope.launch(ioDispatcher) {
                container.walletRepository.openWallet(wallet.name, passphrase = null).fold(
                    onSuccess = {
                        _coinsLocal.update { it.copy(selectedUtxoKeys = emptySet()) }
                        _walletLocal.update {
                            it.copy(
                                activeSheet = WalletSheetMode.NONE,
                                receiveSelectedLegacyAddress = null,
                                bannerMessage = null,
                            )
                        }
                        postToast("Opened wallet '${wallet.name}'")
                        if (hasWalletRpcClient()) {
                            container.walletRepository.syncWallet()
                        }
                    },
                    onFailure = { postToast(it.message ?: "Failed to open wallet") },
                )
            }
        }

        override fun onRescanWallet() {
            _walletLocal.update { it.copy(activeSheet = WalletSheetMode.NONE) }
            viewModelScope.launch(ioDispatcher) {
                container.walletRepository.rescanWallet().fold(
                    onSuccess = { summary ->
                        postToast(
                            "Rescan complete: +${summary.derivedKeys} keys, ${summary.matchedUtxos} UTXOs",
                        )
                    },
                    onFailure = { postToast(it.message ?: "Wallet rescan failed") },
                )
            }
        }

        override fun onLockWallet() {
            if (container.minerRepository.isActive) {
                container.minerRepository.stopMining()
            }
            viewModelScope.launch(ioDispatcher) {
                container.walletRepository.lockWallet()
                _coinsLocal.update { it.copy(selectedUtxoKeys = emptySet(), selectedTxDetail = null) }
                _walletLocal.update {
                    it.copy(
                        activeSheet = WalletSheetMode.NONE,
                        onboarding = WalletOnboardingUiState(),
                        receiveSelectedLegacyAddress = null,
                        sendPreview = null,
                    )
                }
                postToast("Wallet locked and secrets zeroized")
            }
        }

        override fun onExportWalletJson() {
            viewModelScope.launch(ioDispatcher) {
                container.walletRepository.exportWalletJson().fold(
                    onSuccess = { rawJson ->
                        _clipboardEvents.tryEmit(
                            ClipboardEvent(
                                label = "Scruple Wallet JSON",
                                text = rawJson,
                                sensitive = true,
                            ),
                        )
                        postToast("Desktop-compatible wallet JSON copied to clipboard")
                    },
                    onFailure = { postToast(it.message ?: "Failed to export wallet JSON") },
                )
            }
        }

        override fun onStartRenameWallet(wallet: WalletSummaryUi) {
            val repo = container.walletRepository.state.value
            _walletLocal.update {
                it.copy(
                    activeSheet = WalletSheetMode.RENAME,
                    onboarding = WalletOnboardingUiState(
                        walletName = wallet.name,
                        renameTarget = wallet,
                        renameRequiresPassphrase = wallet.isEncrypted &&
                            !(repo.isUnlocked && repo.activeWalletName == wallet.name),
                    ),
                )
            }
        }

        override fun onRenameWalletConfirmed() {
            val onboarding = _walletLocal.value.onboarding
            val target = onboarding.renameTarget ?: return
            if (onboarding.isWorking) return
            _walletLocal.update { it.copy(onboarding = it.onboarding.copy(isWorking = true, errorMessage = null)) }
            viewModelScope.launch(ioDispatcher) {
                if (container.walletRepository.state.value.activeWalletName == target.name &&
                    container.minerRepository.isActive) {
                    container.minerRepository.stopMining()
                }
                val result = container.walletRepository.renameWallet(
                    target.name, onboarding.walletName, onboarding.passphrase.takeIf { it.isNotEmpty() },
                )
                result.fold(
                    onSuccess = { renamed ->
                        _walletLocal.update {
                            it.copy(activeSheet = WalletSheetMode.SWITCHER, onboarding = WalletOnboardingUiState())
                        }
                        postToast("Wallet renamed to '${renamed.name}'")
                    },
                    onFailure = { err ->
                        _walletLocal.update {
                            it.copy(onboarding = it.onboarding.copy(isWorking = false, passphrase = "",
                                errorMessage = err.message ?: "Failed to rename wallet"))
                        }
                    },
                )
            }
        }

        override fun onStartDeleteWallet(wallet: WalletSummaryUi) {
            _walletLocal.update {
                it.copy(
                    activeSheet = WalletSheetMode.DELETE,
                    onboarding = WalletOnboardingUiState(deleteTarget = wallet),
                )
            }
        }

        override fun onOnboardingNameChanged(value: String) {
            _walletLocal.update { it.copy(onboarding = it.onboarding.copy(walletName = value, errorMessage = null)) }
        }

        override fun onOnboardingPassphraseChanged(value: String) {
            _walletLocal.update { it.copy(onboarding = it.onboarding.copy(passphrase = value, errorMessage = null)) }
        }

        override fun onOnboardingConfirmPassphraseChanged(value: String) {
            _walletLocal.update {
                it.copy(onboarding = it.onboarding.copy(confirmPassphrase = value, errorMessage = null))
            }
        }

        override fun onByoeSourceSelected(source: ByoeSourceUi) {
            _walletLocal.update { cur ->
                val mix = cur.onboarding.mixOsRng
                cur.copy(
                    onboarding = cur.onboarding.copy(
                        byoeSource = source,
                        byoeInput = "",
                        byoeStatus = evaluateByoeStatus(source, "", mix),
                        errorMessage = null,
                    ),
                )
            }
        }

        override fun onByoeInputChanged(value: String) {
            _walletLocal.update { cur ->
                val ob = cur.onboarding
                cur.copy(
                    onboarding = ob.copy(
                        byoeInput = value,
                        byoeStatus = evaluateByoeStatus(ob.byoeSource, value, ob.mixOsRng),
                        errorMessage = null,
                    ),
                )
            }
        }

        override fun onByoeAppendToken(token: String) {
            val current = _walletLocal.value.onboarding.byoeInput
            onByoeInputChanged(current + token)
        }

        override fun onByoeUndo() {
            val current = _walletLocal.value.onboarding.byoeInput
            if (current.isNotEmpty()) {
                onByoeInputChanged(current.dropLast(1))
            }
        }

        override fun onByoeClear() {
            onByoeInputChanged("")
        }

        override fun onByoeMixOsRngToggled(mix: Boolean) {
            _walletLocal.update { cur ->
                val ob = cur.onboarding
                cur.copy(
                    onboarding = ob.copy(
                        mixOsRng = mix,
                        byoeStatus = evaluateByoeStatus(ob.byoeSource, ob.byoeInput, mix),
                        errorMessage = null,
                    ),
                )
            }
        }

        override fun onCreateWalletSubmit() {
            val ob = _walletLocal.value.onboarding
            val name = ob.walletName.trim().ifBlank { "wallet" }
            if (ob.passphrase.isNotEmpty() && ob.passphrase != ob.confirmPassphrase) {
                _walletLocal.update {
                    it.copy(onboarding = it.onboarding.copy(errorMessage = "Passphrases do not match"))
                }
                return
            }
            if (!ob.byoeStatus.ready) {
                _walletLocal.update {
                    it.copy(onboarding = it.onboarding.copy(errorMessage = ob.byoeStatus.message))
                }
                return
            }

            _walletLocal.update { it.copy(onboarding = it.onboarding.copy(isWorking = true, errorMessage = null)) }
            viewModelScope.launch {
                val res = withContext(defaultDispatcher) {
                    val entropy32 = runCatching {
                        ByoeEntropy.deriveEntropy32(
                            source = ob.byoeSource.toCore(),
                            input = ob.byoeInput,
                            mixOsRng = ob.mixOsRng,
                        )
                    }.getOrElse { return@withContext Result.failure(it) }
                    try {
                        container.walletRepository.createWallet(
                            name = name,
                            entropy32 = entropy32,
                            passphrase = ob.passphrase.takeIf { it.isNotEmpty() },
                        )
                    } finally {
                        Arrays.fill(entropy32, 0)
                    }
                }
                res.fold(
                    onSuccess = { created ->
                        _coinsLocal.update { it.copy(selectedUtxoKeys = emptySet()) }
                        _walletLocal.update {
                            it.copy(
                                activeSheet = WalletSheetMode.BACKUP,
                                receiveSelectedLegacyAddress = null,
                                onboarding = WalletOnboardingUiState(
                                    backupWalletName = created.info.name,
                                    backupWords = created.mnemonic.trim().split(Regex("\\s+")),
                                ),
                            )
                        }
                        postToast("Created wallet '${created.info.name}' — back up your 24 words")
                    },
                    onFailure = { err ->
                        _walletLocal.update {
                            it.copy(
                                onboarding = it.onboarding.copy(
                                    isWorking = false,
                                    errorMessage = err.message ?: "Failed to create wallet",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onBackupConfirmed() {
            _walletLocal.update {
                it.copy(
                    activeSheet = WalletSheetMode.NONE,
                    onboarding = WalletOnboardingUiState(),
                )
            }
            if (hasWalletRpcClient()) {
                viewModelScope.launch(ioDispatcher) {
                    container.walletRepository.syncWallet()
                }
            }
        }

        override fun onOpenRecoveryPhraseBackup() {
            val repo = container.walletRepository.state.value
            val wallet = repo.activeWallet
            val walletName = repo.activeWalletName.orEmpty()
            val words = runCatching { wallet?.recoveryMnemonicWords() }.getOrNull().orEmpty()
            val unavailableReason = when {
                wallet == null -> "Unlock a wallet first to back up its recovery phrase."
                wallet.isSubSeed ->
                    "This is an isolated SIP-0003 sub-seed wallet (slot #${wallet.subseedIndex ?: 1}) and does not store a 24-word master recovery phrase. Re-derive slot #${wallet.subseedIndex ?: 1} from your primary master wallet or export wallet.json to back it up."
                words.isEmpty() && !wallet.isHd ->
                    "This is a legacy non-HD wallet and does not have a 24-word recovery phrase. Export wallet.json from the Wallets menu to back it up."
                words.isEmpty() ->
                    "This wallet was created before recovery-phrase viewing was saved. Use the 24-word paper backup you wrote down at creation, or export wallet.json from the Wallets menu."
                else -> null
            }
            _walletLocal.update {
                it.copy(
                    activeSheet = WalletSheetMode.VIEW_SEED_PHRASE,
                    onboarding = WalletOnboardingUiState(
                        backupWalletName = walletName,
                        backupWords = words,
                        backupPhraseUnavailableReason = unavailableReason,
                    ),
                )
            }
        }

        override fun onRecoverModeChanged(isJson: Boolean) {
            _walletLocal.update {
                it.copy(
                    onboarding = it.onboarding.copy(
                        recoverTabJson = isJson,
                        recoverMode = if (isJson) RecoverImportMode.JSON else RecoverImportMode.MNEMONIC,
                        errorMessage = null,
                    ),
                )
            }
        }

        override fun onRecoverImportModeChanged(mode: RecoverImportMode) {
            _walletLocal.update {
                it.copy(
                    onboarding = it.onboarding.copy(
                        recoverMode = mode,
                        recoverTabJson = mode == RecoverImportMode.JSON,
                        errorMessage = null,
                    ),
                )
            }
        }

        override fun onRecoverMnemonicChanged(value: String) {
            _walletLocal.update {
                it.copy(onboarding = it.onboarding.copy(recoverMnemonicInput = value, errorMessage = null))
            }
        }

        override fun onRecoverSubSeedChanged(value: String) {
            _walletLocal.update {
                it.copy(onboarding = it.onboarding.copy(recoverSubSeedInput = value, errorMessage = null))
            }
        }

        override fun onRecoverJsonChanged(value: String) {
            _walletLocal.update {
                it.copy(onboarding = it.onboarding.copy(recoverJsonInput = value, errorMessage = null))
            }
        }

        override fun onRecoverWalletSubmit() {
            val ob = _walletLocal.value.onboarding
            val activeMode = if (ob.recoverTabJson && ob.recoverMode == RecoverImportMode.MNEMONIC) {
                RecoverImportMode.JSON
            } else {
                ob.recoverMode
            }
            val name = ob.walletName.trim().ifBlank {
                if (activeMode == RecoverImportMode.SUBSEED) "subseed-wallet" else "recovered-wallet"
            }
            if (activeMode != RecoverImportMode.JSON && ob.passphrase.isNotEmpty() && ob.passphrase != ob.confirmPassphrase) {
                _walletLocal.update {
                    it.copy(onboarding = it.onboarding.copy(errorMessage = "Passphrases do not match"))
                }
                return
            }

            _walletLocal.update { it.copy(onboarding = it.onboarding.copy(isWorking = true, errorMessage = null)) }
            viewModelScope.launch {
                val res = withContext(defaultDispatcher) {
                    when (activeMode) {
                        RecoverImportMode.JSON -> container.walletRepository.importDesktopWalletJson(
                            name = name,
                            rawJson = ob.recoverJsonInput.trim(),
                            passphrase = ob.passphrase.takeIf { it.isNotEmpty() },
                        )
                        RecoverImportMode.SUBSEED -> container.walletRepository.recoverFromSubSeed(
                            name = name,
                            subSeedToken = ob.recoverSubSeedInput.trim(),
                            passphrase = ob.passphrase.takeIf { it.isNotEmpty() },
                        )
                        RecoverImportMode.MNEMONIC -> container.walletRepository.recoverFromMnemonic(
                            name = name,
                            mnemonic = ob.recoverMnemonicInput.trim(),
                            passphrase = ob.passphrase.takeIf { it.isNotEmpty() },
                        )
                    }
                }
                res.fold(
                    onSuccess = { info ->
                        _coinsLocal.update { it.copy(selectedUtxoKeys = emptySet()) }
                        _walletLocal.update {
                            it.copy(
                                activeSheet = WalletSheetMode.NONE,
                                receiveSelectedLegacyAddress = null,
                                onboarding = WalletOnboardingUiState(),
                            )
                        }
                        postToast("Imported wallet '${info.name}'")
                        if (hasWalletRpcClient()) {
                            launch(ioDispatcher) { container.walletRepository.rescanWallet() }
                        }
                    },
                    onFailure = { err ->
                        _walletLocal.update {
                            it.copy(
                                onboarding = it.onboarding.copy(
                                    isWorking = false,
                                    errorMessage = err.message ?: "Failed to recover wallet",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onOpenSubSeedProvision() {
            val ecashSnap = container.ecashRepository.state.value.snapshot
            val nextIdx = ecashSnap.nextSubseedIndex.coerceAtLeast(1)
            val provisioned = ecashSnap.provisionedSubseeds.map {
                ProvisionedSubSeedItemUi(
                    subseedIndex = it.subseedIndex,
                    label = it.label,
                    status = it.status,
                )
            }
            _walletLocal.update {
                it.copy(
                    activeSheet = WalletSheetMode.SUBSEED_PROVISION,
                    onboarding = WalletOnboardingUiState(
                        subSeedSlotInput = nextIdx.toString(),
                        ecashSubSeedAllocationConfirmed = ecashSnap.subseedAllocationConfirmed,
                        ecashNextSubSeedIndex = nextIdx,
                        ecashProvisionedSubSeeds = provisioned,
                    ),
                )
            }
        }

        override fun onSubSeedSlotInputChanged(value: String) {
            val digitsOnly = value.filter { it.isDigit() }.take(10)
            _walletLocal.update {
                it.copy(onboarding = it.onboarding.copy(subSeedSlotInput = digitsOnly, errorMessage = null))
            }
        }

        override fun onSubSeedLabelInputChanged(value: String) {
            _walletLocal.update {
                it.copy(onboarding = it.onboarding.copy(subSeedLabelInput = value, errorMessage = null))
            }
        }

        override fun onDeriveSubSeedSubmit() {
            val slot = _walletLocal.value.onboarding.subSeedSlotInput.trim().toLongOrNull()
            if (slot == null || slot < 1L) {
                _walletLocal.update {
                    it.copy(onboarding = it.onboarding.copy(errorMessage = "Enter a valid sub-seed slot index >= 1"))
                }
                return
            }
            val label = _walletLocal.value.onboarding.subSeedLabelInput.trim()
            _walletLocal.update { it.copy(onboarding = it.onboarding.copy(isWorking = true, errorMessage = null)) }
            viewModelScope.launch {
                val res = withContext(defaultDispatcher) {
                    container.walletRepository.deriveSubSeedToken(slot)
                }
                res.fold(
                    onSuccess = { token ->
                        // Best-effort record the provisioned slot on the shared eCash companion wallet too.
                        val ecashState = container.ecashRepository.state.value
                        if (ecashState.isReady && ecashState.usesSharedWalletSeed && !ecashState.snapshot.isSubSeed && slot <= Int.MAX_VALUE) {
                            container.ecashRepository.deriveSubSeedToken(slot.toInt())
                            if (label.isNotEmpty()) {
                                container.ecashRepository.setSubSeedStatus(slot.toInt(), "ACTIVE", label)
                            }
                        }
                        val updatedSnap = container.ecashRepository.state.value.snapshot
                        _walletLocal.update {
                            it.copy(
                                onboarding = it.onboarding.copy(
                                    isWorking = false,
                                    derivedSubSeedIndex = slot,
                                    derivedSubSeedToken = token,
                                    ecashSubSeedAllocationConfirmed = updatedSnap.subseedAllocationConfirmed,
                                    ecashNextSubSeedIndex = updatedSnap.nextSubseedIndex.coerceAtLeast(1),
                                    ecashProvisionedSubSeeds = updatedSnap.provisionedSubseeds.map { s ->
                                        ProvisionedSubSeedItemUi(s.subseedIndex, s.label, s.status)
                                    },
                                    errorMessage = null,
                                ),
                            )
                        }
                        postToast("Derived SIP-0003 sub-seed slot #$slot")
                    },
                    onFailure = { err ->
                        _walletLocal.update {
                            it.copy(
                                onboarding = it.onboarding.copy(
                                    isWorking = false,
                                    errorMessage = err.message ?: "Failed to derive sub-seed",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onConfirmEcashSubSeedIndex(minNextIndex: Int) {
            _walletLocal.update { it.copy(onboarding = it.onboarding.copy(isWorking = true, errorMessage = null)) }
            viewModelScope.launch {
                container.ecashRepository.confirmNextSubSeedIndex(minNextIndex).fold(
                    onSuccess = { snap ->
                        _walletLocal.update {
                            it.copy(
                                onboarding = it.onboarding.copy(
                                    isWorking = false,
                                    subSeedSlotInput = snap.nextSubseedIndex.coerceAtLeast(1).toString(),
                                    ecashSubSeedAllocationConfirmed = snap.subseedAllocationConfirmed,
                                    ecashNextSubSeedIndex = snap.nextSubseedIndex.coerceAtLeast(1),
                                    ecashProvisionedSubSeeds = snap.provisionedSubseeds.map { s ->
                                        ProvisionedSubSeedItemUi(s.subseedIndex, s.label, s.status)
                                    },
                                ),
                            )
                        }
                        postToast("Confirmed next sub-seed slot #${snap.nextSubseedIndex}")
                    },
                    onFailure = { err ->
                        _walletLocal.update {
                            it.copy(
                                onboarding = it.onboarding.copy(
                                    isWorking = false,
                                    errorMessage = err.message ?: "Failed to confirm sub-seed slot index",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onProvisionNextEcashSubSeed() {
            val label = _walletLocal.value.onboarding.subSeedLabelInput.trim()
            _walletLocal.update { it.copy(onboarding = it.onboarding.copy(isWorking = true, errorMessage = null)) }
            viewModelScope.launch {
                container.ecashRepository.provisionNextSubSeed(label.ifEmpty { null }).fold(
                    onSuccess = { res ->
                        _walletLocal.update {
                            it.copy(
                                onboarding = it.onboarding.copy(
                                    isWorking = false,
                                    subSeedSlotInput = res.snapshot.nextSubseedIndex.coerceAtLeast(1).toString(),
                                    derivedSubSeedIndex = res.subseedIndex.toLong(),
                                    derivedSubSeedToken = res.token,
                                    ecashSubSeedAllocationConfirmed = res.snapshot.subseedAllocationConfirmed,
                                    ecashNextSubSeedIndex = res.snapshot.nextSubseedIndex.coerceAtLeast(1),
                                    ecashProvisionedSubSeeds = res.snapshot.provisionedSubseeds.map { s ->
                                        ProvisionedSubSeedItemUi(s.subseedIndex, s.label, s.status)
                                    },
                                    errorMessage = null,
                                ),
                            )
                        }
                        postToast("Provisioned sub-seed slot #${res.subseedIndex}")
                    },
                    onFailure = { err ->
                        _walletLocal.update {
                            it.copy(
                                onboarding = it.onboarding.copy(
                                    isWorking = false,
                                    errorMessage = err.message ?: "Failed to provision next sub-seed",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onSetEcashSubSeedStatus(subseedIndex: Int, status: String) {
            _walletLocal.update { it.copy(onboarding = it.onboarding.copy(isWorking = true, errorMessage = null)) }
            viewModelScope.launch {
                container.ecashRepository.setSubSeedStatus(subseedIndex, status).fold(
                    onSuccess = { snap ->
                        _walletLocal.update {
                            it.copy(
                                onboarding = it.onboarding.copy(
                                    isWorking = false,
                                    ecashSubSeedAllocationConfirmed = snap.subseedAllocationConfirmed,
                                    ecashNextSubSeedIndex = snap.nextSubseedIndex.coerceAtLeast(1),
                                    ecashProvisionedSubSeeds = snap.provisionedSubseeds.map { s ->
                                        ProvisionedSubSeedItemUi(s.subseedIndex, s.label, s.status)
                                    },
                                ),
                            )
                        }
                        postToast("Slot #$subseedIndex marked $status")
                    },
                    onFailure = { err ->
                        _walletLocal.update {
                            it.copy(
                                onboarding = it.onboarding.copy(
                                    isWorking = false,
                                    errorMessage = err.message ?: "Failed to update slot status",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onCopySubSeedToken(token: String) {
            _clipboardEvents.tryEmit(ClipboardEvent("SIP-0003 Sub-Seed Envelope", token, sensitive = true))
            postToast("Copied sub-seed envelope (sensitive)")
        }

        override fun onUnlockWalletSubmit() {
            val ob = _walletLocal.value.onboarding
            val repoState = container.walletRepository.state.value
            val targetName = ob.unlockTarget?.name
                ?: repoState.activeWalletName
                ?: repoState.wallets.singleOrNull()?.name
                ?: repoState.wallets.firstOrNull()?.name
                ?: return
            _walletLocal.update { it.copy(onboarding = it.onboarding.copy(isWorking = true, errorMessage = null)) }
            viewModelScope.launch {
                val res = withContext(defaultDispatcher) {
                    container.walletRepository.openWallet(targetName, ob.passphrase)
                }
                res.fold(
                    onSuccess = {
                        _coinsLocal.update { it.copy(selectedUtxoKeys = emptySet()) }
                        _walletLocal.update {
                            it.copy(
                                activeSheet = WalletSheetMode.NONE,
                                receiveSelectedLegacyAddress = null,
                                onboarding = WalletOnboardingUiState(),
                            )
                        }
                        postToast("Unlocked '$targetName'")
                        if (hasWalletRpcClient()) {
                            launch(ioDispatcher) { container.walletRepository.syncWallet() }
                        }
                    },
                    onFailure = { err ->
                        _walletLocal.update {
                            it.copy(
                                onboarding = it.onboarding.copy(
                                    isWorking = false,
                                    errorMessage = err.message ?: "Incorrect passphrase",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onEncryptWalletSubmit() {
            val ob = _walletLocal.value.onboarding
            if (ob.passphrase.isBlank()) {
                _walletLocal.update {
                    it.copy(onboarding = it.onboarding.copy(errorMessage = "Passphrase cannot be empty"))
                }
                return
            }
            if (ob.passphrase != ob.confirmPassphrase) {
                _walletLocal.update {
                    it.copy(onboarding = it.onboarding.copy(errorMessage = "Passphrases do not match"))
                }
                return
            }
            _walletLocal.update { it.copy(onboarding = it.onboarding.copy(isWorking = true, errorMessage = null)) }
            viewModelScope.launch {
                val prevName = container.walletRepository.state.value.activeWalletName
                val prevWallet = container.walletRepository.state.value.activeWallet
                val prevPass = container.walletRepository.currentSessionPassphraseOrNull()
                val res = withContext(defaultDispatcher) {
                    container.walletRepository.encryptOrChangePassphrase(newPassphrase = ob.passphrase)
                }
                res.fold(
                    onSuccess = {
                        if (prevName != null && prevWallet != null) {
                            container.ecashRepository.rekeyPassphrase(
                                walletName = prevName,
                                wallet = prevWallet,
                                oldPassphrase = prevPass,
                                newPassphrase = ob.passphrase,
                            )
                        }
                        _walletLocal.update {
                            it.copy(
                                activeSheet = WalletSheetMode.NONE,
                                onboarding = WalletOnboardingUiState(),
                            )
                        }
                        postToast("Wallet encrypted with Argon2id + ChaCha20-Poly1305")
                    },
                    onFailure = { err ->
                        _walletLocal.update {
                            it.copy(
                                onboarding = it.onboarding.copy(
                                    isWorking = false,
                                    errorMessage = err.message ?: "Encryption failed",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onDeleteWalletConfirmed() {
            val target = _walletLocal.value.onboarding.deleteTarget ?: return
            _walletLocal.update { it.copy(onboarding = it.onboarding.copy(isWorking = true, errorMessage = null)) }
            viewModelScope.launch(ioDispatcher) {
                if (target.isActive && container.minerRepository.isActive) {
                    container.minerRepository.stopMining()
                }
                container.walletRepository.deleteWallet(target.name).fold(
                    onSuccess = {
                        _coinsLocal.update { it.copy(selectedUtxoKeys = emptySet(), selectedTxDetail = null) }
                        _walletLocal.update {
                            it.copy(
                                activeSheet = WalletSheetMode.NONE,
                                onboarding = WalletOnboardingUiState(),
                            )
                        }
                        postToast("Deleted wallet '${target.name}'")
                    },
                    onFailure = { err ->
                        _walletLocal.update {
                            it.copy(
                                onboarding = it.onboarding.copy(
                                    isWorking = false,
                                    errorMessage = err.message ?: "Failed to delete wallet",
                                ),
                            )
                        }
                    },
                )
            }
        }
    }

    // -----------------------------------------------------------------------
    // EcashActions Implementation (SIP-0002 Post-Quantum Federated eCash)
    // -----------------------------------------------------------------------

    val ecashActions: EcashActions = object : EcashActions {
        override fun onOpenSheet(mode: EcashSheetMode) {
            val existing = _ecashLocal.value
            if (existing.activeSheet == EcashSheetMode.SEND && existing.sendForm.isProving) {
                return
            }
            if (mode == EcashSheetMode.BACKUP_MNEMONIC) {
                onOpenBackupMnemonic()
                return
            }
            val activeFed = container.ecashRepository.state.value.activeFederation
            _ecashLocal.update { cur ->
                when (mode) {
                    EcashSheetMode.JOIN_FEDERATION -> {
                        val repoState = container.ecashRepository.state.value
                        val defaultMintUrl = EcashRepository.defaultMintUrlFor(repoState.network)
                        val alreadyHasDefault = defaultMintUrl != null && repoState.snapshot.federations.any { fed ->
                            fed.guardianUrls.any { url ->
                                url.contains(EcashConstants.DEFAULT_MAINNET_MINT_HOST, ignoreCase = true)
                            }
                        }
                        cur.copy(
                            activeSheet = mode,
                            joinForm = EcashJoinFormUiState(
                                urlsInput = if (defaultMintUrl != null && !alreadyHasDefault) defaultMintUrl else "",
                            ),
                            backupMnemonic = EcashBackupMnemonicUiState(),
                            bannerMessage = null,
                        )
                    }
                    EcashSheetMode.SEND -> cur.copy(
                        activeSheet = mode,
                        sendForm = EcashSendFormUiState(selectedFedId = activeFed?.federationId),
                        backupMnemonic = EcashBackupMnemonicUiState(),
                        bannerMessage = null,
                    )
                    EcashSheetMode.RECEIVE -> cur.copy(
                        activeSheet = mode,
                        receiveForm = EcashReceiveFormUiState(),
                        backupMnemonic = EcashBackupMnemonicUiState(),
                        bannerMessage = null,
                    )
                    EcashSheetMode.MINT -> cur.copy(
                        activeSheet = mode,
                        mintForm = EcashMintFormUiState(selectedFedId = activeFed?.federationId),
                        backupMnemonic = EcashBackupMnemonicUiState(),
                        bannerMessage = null,
                    )
                    EcashSheetMode.MELT -> cur.copy(
                        activeSheet = mode,
                        meltForm = EcashMeltFormUiState(selectedFedId = activeFed?.federationId),
                        backupMnemonic = EcashBackupMnemonicUiState(),
                        bannerMessage = null,
                    )
                    EcashSheetMode.FEDERATION_DETAIL -> {
                        val capXsl = activeFed?.softBalanceCapGrains?.let {
                            ScrupleConstants.formatXsl(it, trimTrailingZeros = true)
                        }.orEmpty()
                        cur.copy(
                            activeSheet = mode,
                            fedDetail = EcashFedDetailUiState(
                                federationId = activeFed?.federationId,
                                softCapXslInput = capXsl,
                            ),
                            backupMnemonic = EcashBackupMnemonicUiState(),
                        )
                    }
                    EcashSheetMode.SENT_TOKEN_DETAIL -> cur.copy(
                        activeSheet = mode,
                        backupMnemonic = EcashBackupMnemonicUiState(),
                    )
                    EcashSheetMode.BACKUP_MNEMONIC -> cur
                    EcashSheetMode.NONE -> cur.copy(
                        activeSheet = EcashSheetMode.NONE,
                        sentTokenDetail = EcashSentTokenDetailUiState(),
                        backupMnemonic = EcashBackupMnemonicUiState(),
                    )
                }
            }
        }

        override fun onDismissSheet() {
            val cur = _ecashLocal.value
            if (cur.activeSheet == EcashSheetMode.SEND && cur.sendForm.isProving) {
                return
            }
            _ecashLocal.update {
                it.copy(
                    activeSheet = EcashSheetMode.NONE,
                    sentTokenDetail = EcashSentTokenDetailUiState(),
                    backupMnemonic = EcashBackupMnemonicUiState(),
                )
            }
        }

        override fun onSelectFederation(fedId: String) {
            container.ecashRepository.selectFederation(fedId)
        }

        override fun onOpenFederationDetail(fedId: String) {
            container.ecashRepository.selectFederation(fedId)
            viewModelScope.launch {
                container.ecashRepository.refreshPreparedReceiveStatus(fedId)
            }
            val fed = container.ecashRepository.state.value.snapshot.federations
                .firstOrNull { it.federationId == fedId }
            val capXsl = fed?.softBalanceCapGrains?.let {
                ScrupleConstants.formatXsl(it, trimTrailingZeros = true)
            }.orEmpty()
            _ecashLocal.update {
                it.copy(
                    activeSheet = EcashSheetMode.FEDERATION_DETAIL,
                    fedDetail = EcashFedDetailUiState(
                        federationId = fedId,
                        softCapXslInput = capXsl,
                    ),
                )
            }
        }

        override fun onSyncAll() {
            viewModelScope.launch {
                container.ecashRepository.syncAllFederations().fold(
                    onSuccess = {
                        _ecashLocal.update {
                            it.copy(
                                bannerMessage = "eCash balance refreshed",
                                bannerIsError = false,
                            )
                        }
                    },
                    onFailure = { err ->
                        _ecashLocal.update {
                            it.copy(
                                bannerMessage = err.message ?: "Couldn't refresh eCash balance",
                                bannerIsError = true,
                            )
                        }
                    },
                )
            }
        }

        override fun onSyncFederation(fedId: String) {
            _ecashLocal.update {
                it.copy(fedDetail = it.fedDetail.copy(isWorking = true, errorMessage = null, statusMessage = null))
            }
            viewModelScope.launch {
                container.ecashRepository.syncFederation(fedId).fold(
                    onSuccess = { res ->
                        val extras = buildList {
                            if (res.recoveredPendingCount > 0) {
                                add("recovered ${res.recoveredPendingCount} pending op(s)")
                            }
                            if (res.updatedSentTokens > 0) {
                                add("${res.updatedSentTokens} sent payment(s) updated")
                            }
                        }
                        val msg = if (extras.isEmpty()) {
                            "Mint refreshed"
                        } else {
                            "Mint refreshed · ${extras.joinToString(", ")}"
                        }
                        _ecashLocal.update {
                            it.copy(
                                bannerMessage = msg,
                                bannerIsError = false,
                                fedDetail = it.fedDetail.copy(isWorking = false, statusMessage = msg, errorMessage = null),
                            )
                        }
                    },
                    onFailure = { err ->
                        val msg = err.message ?: "Couldn't refresh mint"
                        _ecashLocal.update {
                            it.copy(
                                bannerMessage = msg,
                                bannerIsError = true,
                                fedDetail = it.fedDetail.copy(isWorking = false, errorMessage = msg),
                            )
                        }
                    },
                )
            }
        }

        override fun onConnectDefaultMint() {
            viewModelScope.launch {
                container.ecashRepository.connectDefaultMint().fold(
                    onSuccess = {
                        val msg = "Connected to ${EcashConstants.DEFAULT_MAINNET_MINT_HOST}"
                        _ecashLocal.update {
                            it.copy(
                                bannerMessage = msg,
                                bannerIsError = false,
                            )
                        }
                        postToast(msg)
                    },
                    onFailure = { err ->
                        val msg = err.message ?: "Couldn't connect to ${EcashConstants.DEFAULT_MAINNET_MINT_HOST}"
                        _ecashLocal.update {
                            it.copy(
                                bannerMessage = msg,
                                bannerIsError = true,
                            )
                        }
                    },
                )
            }
        }

        // --- Join Federation ---
        override fun onJoinUrlsChanged(value: String) {
            _ecashLocal.update { it.copy(joinForm = it.joinForm.copy(urlsInput = value, errorMessage = null)) }
        }

        override fun onJoinSoftCapChanged(value: String) {
            _ecashLocal.update { it.copy(joinForm = it.joinForm.copy(softCapXslInput = value, errorMessage = null)) }
        }

        override fun onJoinRestoreToggled(enabled: Boolean) {
            _ecashLocal.update { it.copy(joinForm = it.joinForm.copy(restoreFromSeed = enabled, errorMessage = null)) }
        }

        override fun onJoinGapLimitChanged(value: String) {
            _ecashLocal.update { it.copy(joinForm = it.joinForm.copy(gapLimitInput = value, errorMessage = null)) }
        }

        override fun onJoinFederationSubmit() {
            val form = _ecashLocal.value.joinForm
            val urls = form.urlsInput
                .split(',', '\n', '\r', ' ')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            if (urls.isEmpty()) {
                _ecashLocal.update {
                    it.copy(joinForm = it.joinForm.copy(errorMessage = "Enter at least one guardian URL"))
                }
                return
            }
            val capGrains = if (form.softCapXslInput.isBlank()) {
                null
            } else {
                val parsed = runCatching { ScrupleConstants.parseXslToGrains(form.softCapXslInput.trim()) }.getOrNull()
                if (parsed == null || parsed < EcashConstants.DUST_FLOOR_GRAINS) {
                    _ecashLocal.update {
                        it.copy(joinForm = it.joinForm.copy(errorMessage = "Enter a valid soft cap in XSL (>= 0.00005)"))
                    }
                    return
                }
                parsed
            }
            val gapLimit = form.gapLimitInput.trim().toIntOrNull()?.coerceIn(1, 5_000)
                ?: EcashConstants.DEFAULT_RESTORE_GAP_LIMIT

            _ecashLocal.update { it.copy(joinForm = it.joinForm.copy(isWorking = true, errorMessage = null)) }
            viewModelScope.launch {
                container.ecashRepository.joinFederation(urls, capGrains).fold(
                    onSuccess = { joined ->
                        if (form.restoreFromSeed) {
                            container.ecashRepository.restoreFederation(joined.federationId, gapLimit).fold(
                                onSuccess = { restored ->
                                    val msg = formatRestoreSummaryMessage(
                                        prefix = "Joined & restored",
                                        unspentNotes = restored.unspentNotesRestored,
                                        unspentGrains = restored.restoredBalanceGrains,
                                        unclaimedSentCount = restored.unclaimedSentTokensRestored,
                                        unclaimedSentGrains = restored.unclaimedSentGrains,
                                    )
                                    _ecashLocal.update {
                                        it.copy(
                                            activeSheet = EcashSheetMode.NONE,
                                            joinForm = EcashJoinFormUiState(),
                                            bannerMessage = msg,
                                            bannerIsError = false,
                                        )
                                    }
                                    postToast(msg)
                                },
                                onFailure = { err ->
                                    _ecashLocal.update {
                                        it.copy(
                                            joinForm = it.joinForm.copy(
                                                isWorking = false,
                                                errorMessage = "Joined federation, but seed restore failed: ${err.message}",
                                            ),
                                        )
                                    }
                                },
                            )
                        } else {
                            val msg = "Verified & joined federation ${joined.federationId.take(12)}…"
                            _ecashLocal.update {
                                it.copy(
                                    activeSheet = EcashSheetMode.NONE,
                                    joinForm = EcashJoinFormUiState(),
                                    bannerMessage = msg,
                                    bannerIsError = false,
                                )
                            }
                            postToast(msg)
                        }
                    },
                    onFailure = { err ->
                        _ecashLocal.update {
                            it.copy(
                                joinForm = it.joinForm.copy(
                                    isWorking = false,
                                    errorMessage = err.message ?: "Failed to join federation",
                                ),
                            )
                        }
                    },
                )
            }
        }

        // --- Send eCash ---
        override fun onSendFedSelected(fedId: String) {
            container.ecashRepository.selectFederation(fedId)
            _ecashLocal.update { it.copy(sendForm = it.sendForm.copy(selectedFedId = fedId, errorMessage = null)) }
        }

        override fun onSendAmountChanged(value: String) {
            _ecashLocal.update { it.copy(sendForm = it.sendForm.copy(amountInput = value, errorMessage = null)) }
        }

        override fun onSendMemoChanged(value: String) {
            _ecashLocal.update { it.copy(sendForm = it.sendForm.copy(memoInput = value, errorMessage = null)) }
        }

        override fun onSendLockModeChanged(mode: EcashSendLockMode) {
            _ecashLocal.update { it.copy(sendForm = it.sendForm.copy(lockMode = mode, errorMessage = null)) }
        }

        override fun onSendReceiverPkChanged(value: String) {
            _ecashLocal.update { it.copy(sendForm = it.sendForm.copy(receiverPkInput = value, errorMessage = null)) }
        }

        override fun onSendHtlcDigestChanged(value: String) {
            _ecashLocal.update { it.copy(sendForm = it.sendForm.copy(htlcDigestInput = value, errorMessage = null)) }
        }

        override fun onSendLocktimeSecsChanged(value: String) {
            val digits = value.filter { it.isDigit() }.take(10)
            _ecashLocal.update { it.copy(sendForm = it.sendForm.copy(locktimeSecsInput = digits, errorMessage = null)) }
        }

        override fun onSendSubmit() {
            val form = _ecashLocal.value.sendForm
            val fedId = form.selectedFedId ?: container.ecashRepository.state.value.activeFederation?.federationId
            if (fedId.isNullOrBlank()) {
                _ecashLocal.update { it.copy(sendForm = it.sendForm.copy(errorMessage = "Select a federation first")) }
                return
            }
            val amountGrains = runCatching { ScrupleConstants.parseXslToGrains(form.amountInput.trim()) }.getOrNull()
            if (amountGrains == null || amountGrains <= 0L) {
                _ecashLocal.update { it.copy(sendForm = it.sendForm.copy(errorMessage = "Enter a valid positive XSL amount")) }
                return
            }
            val locktimeSecs = form.locktimeSecsInput.trim().toLongOrNull() ?: 0L
            if (form.lockMode != EcashSendLockMode.BEARER) {
                if (form.receiverPkInput.trim().length != 166) {
                    _ecashLocal.update {
                        it.copy(sendForm = it.sendForm.copy(errorMessage = "Enter a valid 83-byte (166 hex) recipient SQIsign public key"))
                    }
                    return
                }
                if (form.lockMode == EcashSendLockMode.HTLC_SHA256 || form.lockMode == EcashSendLockMode.HTLC_BLAKE3) {
                    if (form.htlcDigestInput.trim().length != 64) {
                        _ecashLocal.update {
                            it.copy(sendForm = it.sendForm.copy(errorMessage = "Enter a valid 32-byte (64 hex) HTLC payment hash"))
                        }
                        return
                    }
                    if (locktimeSecs <= 0L) {
                        _ecashLocal.update {
                            it.copy(sendForm = it.sendForm.copy(errorMessage = "HTLC refund timeout must be > 0 seconds"))
                        }
                        return
                    }
                }
            }
            _ecashLocal.update { it.copy(sendForm = it.sendForm.copy(isProving = true, errorMessage = null)) }
            viewModelScope.launch {
                val sendRes = when (form.lockMode) {
                    EcashSendLockMode.BEARER -> container.ecashRepository.send(fedId, amountGrains, form.memoInput)
                    EcashSendLockMode.P2PK -> container.ecashRepository.sendP2pk(
                        fedIdHex = fedId,
                        amountGrains = amountGrains,
                        receiverPkHex = form.receiverPkInput,
                        locktimeOffsetSecs = locktimeSecs,
                        memo = form.memoInput,
                    )
                    EcashSendLockMode.HTLC_SHA256 -> container.ecashRepository.sendHtlc(
                        fedIdHex = fedId,
                        amountGrains = amountGrains,
                        hashAlg = EcashHtlcHashAlg.SHA256,
                        digestHex = form.htlcDigestInput,
                        receiverPkHex = form.receiverPkInput,
                        locktimeOffsetSecs = locktimeSecs,
                        memo = form.memoInput,
                    )
                    EcashSendLockMode.HTLC_BLAKE3 -> container.ecashRepository.sendHtlc(
                        fedIdHex = fedId,
                        amountGrains = amountGrains,
                        hashAlg = EcashHtlcHashAlg.BLAKE3,
                        digestHex = form.htlcDigestInput,
                        receiverPkHex = form.receiverPkInput,
                        locktimeOffsetSecs = locktimeSecs,
                        memo = form.memoInput,
                    )
                }
                sendRes.fold(
                    onSuccess = { res ->
                        _ecashLocal.update {
                            it.copy(
                                sendForm = it.sendForm.copy(
                                    isProving = false,
                                    isReclaiming = false,
                                    generatedSentId = res.sentId.ifBlank { null },
                                    generatedToken = res.token,
                                    generatedAmountGrains = res.amountGrains,
                                    generatedFeeGrains = res.feeGrains,
                                    generatedChangeGrains = res.changeGrains,
                                    errorMessage = null,
                                ),
                                bannerMessage = "Created payment for ℈${ScrupleConstants.formatXsl(res.amountGrains, true)} XSL",
                                bannerIsError = false,
                            )
                        }
                        postToast("eCash payment ready to share")
                    },
                    onFailure = { err ->
                        _ecashLocal.update {
                            it.copy(
                                sendForm = it.sendForm.copy(
                                    isProving = false,
                                    errorMessage = err.message ?: "Failed to create eCash token",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onSendCopyToken(token: String) {
            _clipboardEvents.tryEmit(ClipboardEvent("Scruple eCash Payment", token, sensitive = true))
            postToast("Copied eCash payment code")
        }

        override fun onSendShareToken(token: String) {
            _shareEvents.tryEmit(
                ShareTextEvent(
                    subject = "Scruple eCash Payment",
                    text = token,
                    chooserTitle = "Share eCash Payment",
                ),
            )
        }

        override fun onSendReset() {
            val activeFed = container.ecashRepository.state.value.activeFederation
            _ecashLocal.update {
                it.copy(sendForm = EcashSendFormUiState(selectedFedId = activeFed?.federationId))
            }
        }

        // --- Receive eCash (Mandatory Swap-on-Receipt) ---
        override fun onReceiveTokenChanged(value: String) {
            val trimmed = value.trim()
            if (trimmed.isEmpty()) {
                _ecashLocal.update {
                    it.copy(receiveForm = EcashReceiveFormUiState())
                }
                return
            }
            val previewRes = container.ecashRepository.decodeTokenPreview(trimmed)
            _ecashLocal.update { cur ->
                cur.copy(
                    receiveForm = cur.receiveForm.copy(
                        tokenInput = value,
                        preview = previewRes.getOrNull(),
                        previewError = previewRes.exceptionOrNull()?.message,
                        errorMessage = null,
                    ),
                )
            }
        }

        override fun onReceiveScanQr() {
            setQrScannerConfig(
                QrScannerUiConfig(
                    target = QrScannerTarget.ECASH_RECEIVE_TOKEN,
                    caption = "Scan eCash payment QR",
                    rationale = "Grant camera access to scan an eCash payment QR code.",
                ),
            )
        }

        override fun onReceiveClaimSubmit() {
            val raw = _ecashLocal.value.receiveForm.tokenInput.trim()
            if (raw.isEmpty()) return
            _ecashLocal.update { it.copy(receiveForm = it.receiveForm.copy(isSwapping = true, errorMessage = null)) }
            viewModelScope.launch {
                container.ecashRepository.receive(raw).fold(
                    onSuccess = { res ->
                        val msg = "Added ℈${ScrupleConstants.formatXsl(res.amountGrains, true)} XSL to your eCash balance"
                        _ecashLocal.update {
                            it.copy(
                                activeSheet = EcashSheetMode.NONE,
                                receiveForm = EcashReceiveFormUiState(),
                                bannerMessage = msg,
                                bannerIsError = false,
                            )
                        }
                        postToast(msg)
                    },
                    onFailure = { err ->
                        _ecashLocal.update {
                            it.copy(
                                receiveForm = it.receiveForm.copy(
                                    isSwapping = false,
                                    errorMessage = err.message ?: "Couldn't claim eCash payment",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onReceiveHtlcPreimageChanged(value: String) {
            _ecashLocal.update {
                it.copy(receiveForm = it.receiveForm.copy(htlcPreimageInput = value, errorMessage = null))
            }
        }

        override fun onReceiveHtlcClaimSubmit() {
            val form = _ecashLocal.value.receiveForm
            val raw = form.tokenInput.trim()
            val preimage = form.htlcPreimageInput.trim()
            if (raw.isEmpty() || preimage.length != 64) return
            _ecashLocal.update { it.copy(receiveForm = it.receiveForm.copy(isSwapping = true, errorMessage = null)) }
            viewModelScope.launch {
                container.ecashRepository.receiveHtlcClaim(raw, preimage).fold(
                    onSuccess = { res ->
                        val msg = "Claimed HTLC ℈${ScrupleConstants.formatXsl(res.amountGrains, true)} XSL"
                        _ecashLocal.update {
                            it.copy(
                                activeSheet = EcashSheetMode.NONE,
                                receiveForm = EcashReceiveFormUiState(),
                                bannerMessage = msg,
                                bannerIsError = false,
                            )
                        }
                        postToast(msg)
                    },
                    onFailure = { err ->
                        _ecashLocal.update {
                            it.copy(
                                receiveForm = it.receiveForm.copy(
                                    isSwapping = false,
                                    errorMessage = err.message ?: "Couldn't claim HTLC payment",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onReceiveHtlcRefundSubmit() {
            val raw = _ecashLocal.value.receiveForm.tokenInput.trim()
            if (raw.isEmpty()) return
            _ecashLocal.update { it.copy(receiveForm = it.receiveForm.copy(isSwapping = true, errorMessage = null)) }
            viewModelScope.launch {
                container.ecashRepository.receiveHtlcRefund(raw).fold(
                    onSuccess = { res ->
                        val msg = "Refunded ℈${ScrupleConstants.formatXsl(res.amountGrains, true)} XSL to your balance"
                        _ecashLocal.update {
                            it.copy(
                                activeSheet = EcashSheetMode.NONE,
                                receiveForm = EcashReceiveFormUiState(),
                                bannerMessage = msg,
                                bannerIsError = false,
                            )
                        }
                        postToast(msg)
                    },
                    onFailure = { err ->
                        _ecashLocal.update {
                            it.copy(
                                receiveForm = it.receiveForm.copy(
                                    isSwapping = false,
                                    errorMessage = err.message ?: "Couldn't refund locked token",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onReceivePreparedWhileLockedSubmit(rawToken: String) {
            val raw = rawToken.trim()
            if (raw.isEmpty()) return
            viewModelScope.launch {
                container.ecashRepository.receivePreparedWhileLocked(raw).fold(
                    onSuccess = { res ->
                        val msg = "Claimed ℈${ScrupleConstants.formatXsl(res.amountGrains, true)} XSL (seedless; ${res.remainingAvailableCount} secret(s) left)"
                        postToast(msg)
                    },
                    onFailure = { err ->
                        postToast(err.message ?: "Couldn't claim prepared eCash while locked")
                    },
                )
            }
        }

        // --- Mint (L1 -> eCash) ---
        override fun onMintFedSelected(fedId: String) {
            container.ecashRepository.selectFederation(fedId)
            _ecashLocal.update { it.copy(mintForm = it.mintForm.copy(selectedFedId = fedId, errorMessage = null)) }
        }

        override fun onMintAmountChanged(value: String) {
            _ecashLocal.update { it.copy(mintForm = it.mintForm.copy(amountInput = value, errorMessage = null)) }
        }

        override fun onMintCreateQuote() {
            val form = _ecashLocal.value.mintForm
            val fedId = form.selectedFedId ?: container.ecashRepository.state.value.activeFederation?.federationId
            if (fedId.isNullOrBlank()) {
                _ecashLocal.update { it.copy(mintForm = it.mintForm.copy(errorMessage = "Select a federation first")) }
                return
            }
            val amountGrains = runCatching { ScrupleConstants.parseXslToGrains(form.amountInput.trim()) }.getOrNull()
            if (amountGrains == null || amountGrains < EcashConstants.DUST_FLOOR_GRAINS) {
                _ecashLocal.update {
                    it.copy(mintForm = it.mintForm.copy(errorMessage = "Minimum deposit is 0.00005 XSL (5,000 grains)"))
                }
                return
            }
            _ecashLocal.update { it.copy(mintForm = it.mintForm.copy(isWorking = true, errorMessage = null)) }
            viewModelScope.launch {
                container.ecashRepository.requestMintQuote(fedId, amountGrains).fold(
                    onSuccess = { res ->
                        val fedName = container.ecashRepository.state.value.snapshot.federations
                            .firstOrNull { it.federationId == fedId }?.displayName ?: fedId.take(12)
                        _ecashLocal.update {
                            it.copy(
                                mintForm = it.mintForm.copy(
                                    isWorking = false,
                                    activeQuote = EcashMintQuoteItemUi(
                                        fedId = res.quote.fedId,
                                        fedDisplayName = fedName,
                                        quoteId = res.quote.quoteId,
                                        address = res.quote.address,
                                        amountGrains = res.quote.amountGrains,
                                        creditedGrains = res.quote.creditedGrains,
                                        confirmations = res.quote.confirmations,
                                        requiredConfirmations = res.quote.requiredConfirmations,
                                        state = res.quote.state,
                                        l1Txid = res.quote.l1Txid,
                                    ),
                                    errorMessage = null,
                                ),
                            )
                        }
                    },
                    onFailure = { err ->
                        _ecashLocal.update {
                            it.copy(
                                mintForm = it.mintForm.copy(
                                    isWorking = false,
                                    errorMessage = err.message ?: "Failed to create mint quote",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onMintOpenQuote(quote: EcashMintQuoteItemUi) {
            _ecashLocal.update {
                it.copy(
                    activeSheet = EcashSheetMode.MINT,
                    mintForm = EcashMintFormUiState(
                        selectedFedId = quote.fedId,
                        activeQuote = quote,
                    ),
                )
            }
        }

        override fun onMintPollQuote(fedId: String, quoteId: String) {
            _ecashLocal.update { it.copy(mintForm = it.mintForm.copy(isWorking = true, errorMessage = null)) }
            viewModelScope.launch {
                container.ecashRepository.pollMintQuote(fedId, quoteId).fold(
                    onSuccess = { res ->
                        val fedName = container.ecashRepository.state.value.snapshot.federations
                            .firstOrNull { it.federationId == fedId }?.displayName ?: fedId.take(12)
                        val updatedQuote = EcashMintQuoteItemUi(
                            fedId = res.quote.fedId,
                            fedDisplayName = fedName,
                            quoteId = res.quote.quoteId,
                            address = res.quote.address,
                            amountGrains = res.quote.amountGrains,
                            creditedGrains = res.quote.creditedGrains,
                            confirmations = res.quote.confirmations,
                            requiredConfirmations = res.quote.requiredConfirmations,
                            state = res.quote.state,
                            l1Txid = res.quote.l1Txid,
                        )
                        _ecashLocal.update { cur ->
                            cur.copy(
                                mintForm = cur.mintForm.copy(
                                    isWorking = false,
                                    activeQuote = if (cur.mintForm.activeQuote?.quoteId == quoteId) updatedQuote else cur.mintForm.activeQuote,
                                ),
                                bannerMessage = "Deposit: ${updatedQuote.displayStatus} (${res.quote.confirmations}/${res.quote.requiredConfirmations})",
                                bannerIsError = false,
                            )
                        }
                    },
                    onFailure = { err ->
                        _ecashLocal.update {
                            it.copy(
                                mintForm = it.mintForm.copy(isWorking = false, errorMessage = err.message),
                                bannerMessage = err.message ?: "Failed to poll mint quote",
                                bannerIsError = true,
                            )
                        }
                    },
                )
            }
        }

        override fun onMintClaimQuote(fedId: String, quoteId: String) {
            _ecashLocal.update { it.copy(mintForm = it.mintForm.copy(isWorking = true, errorMessage = null)) }
            viewModelScope.launch {
                container.ecashRepository.claimMint(fedId, quoteId).fold(
                    onSuccess = { res ->
                        val msg = "Added ℈${ScrupleConstants.formatXsl(res.amountGrains, true)} XSL to your eCash balance"
                        _ecashLocal.update {
                            it.copy(
                                activeSheet = EcashSheetMode.NONE,
                                mintForm = EcashMintFormUiState(),
                                bannerMessage = msg,
                                bannerIsError = false,
                            )
                        }
                        postToast(msg)
                    },
                    onFailure = { err ->
                        _ecashLocal.update {
                            it.copy(
                                mintForm = it.mintForm.copy(
                                    isWorking = false,
                                    errorMessage = err.message ?: "Claim failed",
                                ),
                                bannerMessage = err.message ?: "Claim failed",
                                bannerIsError = true,
                            )
                        }
                    },
                )
            }
        }

        override fun onMintPayFromOnChain(address: String, amountGrains: Long) {
            val formattedXsl = ScrupleConstants.formatXsl(amountGrains, trimTrailingZeros = true)
            _ecashLocal.update { it.copy(activeSheet = EcashSheetMode.NONE) }
            _walletLocal.update {
                it.copy(
                    layerMode = WalletLayerMode.ON_CHAIN,
                    sendRecipient = address,
                    sendAmount = formattedXsl,
                    sendMax = false,
                )
            }
            openSendSheet(prefillRecipient = address, enableCoinControl = false)
            postToast("Review & broadcast L1 deposit — then switch back to eCash to claim")
        }

        // --- Melt (eCash -> L1) ---
        override fun onMeltFedSelected(fedId: String) {
            container.ecashRepository.selectFederation(fedId)
            _ecashLocal.update { it.copy(meltForm = it.meltForm.copy(selectedFedId = fedId, errorMessage = null)) }
        }

        override fun onMeltAddressChanged(value: String) {
            _ecashLocal.update { it.copy(meltForm = it.meltForm.copy(addressInput = value, errorMessage = null)) }
        }

        override fun onMeltUseOwnAddress() {
            val repo = container.walletRepository.state.value
            val nextAddr = repo.addresses.firstOrNull { !it.isChange && !it.isUsed }?.bech32mAddress
                ?: repo.addresses.lastOrNull { !it.isChange }?.bech32mAddress
                ?: repo.addresses.firstOrNull()?.bech32mAddress
            if (nextAddr.isNullOrBlank()) {
                postToast("No on-chain receive address available yet")
                return
            }
            _ecashLocal.update { it.copy(meltForm = it.meltForm.copy(addressInput = nextAddr, errorMessage = null)) }
        }

        override fun onMeltScanQr() {
            setQrScannerConfig(
                QrScannerUiConfig(
                    target = QrScannerTarget.ECASH_MELT_ADDRESS,
                    caption = "Scan Scruple L1 withdrawal address",
                    rationale = "Grant camera access to scan a Scruple L1 Bech32m address.",
                ),
            )
        }

        override fun onMeltAmountChanged(value: String) {
            _ecashLocal.update { it.copy(meltForm = it.meltForm.copy(amountInput = value, errorMessage = null)) }
        }

        override fun onMeltSpeedChanged(speed: EcashMeltSpeed) {
            _ecashLocal.update { it.copy(meltForm = it.meltForm.copy(speed = speed, errorMessage = null)) }
        }

        override fun onMeltUseRefundNoteToggled(useRefundNote: Boolean) {
            _ecashLocal.update { it.copy(meltForm = it.meltForm.copy(useRefundNote = useRefundNote, errorMessage = null)) }
        }

        override fun onMeltSubmit() {
            val form = _ecashLocal.value.meltForm
            val fedId = form.selectedFedId ?: container.ecashRepository.state.value.activeFederation?.federationId
            if (fedId.isNullOrBlank()) {
                _ecashLocal.update { it.copy(meltForm = it.meltForm.copy(errorMessage = "Select a federation first")) }
                return
            }
            val amountGrains = runCatching { ScrupleConstants.parseXslToGrains(form.amountInput.trim()) }.getOrNull()
            if (amountGrains == null || amountGrains < EcashConstants.DUST_FLOOR_GRAINS) {
                _ecashLocal.update {
                    it.copy(meltForm = it.meltForm.copy(errorMessage = "Minimum melt is 0.00005 XSL (5,000 grains)"))
                }
                return
            }
            _ecashLocal.update { it.copy(meltForm = it.meltForm.copy(isProving = true, errorMessage = null)) }
            viewModelScope.launch {
                container.ecashRepository.melt(
                    fedIdHex = fedId,
                    address = form.addressInput,
                    amountGrains = amountGrains,
                    speed = form.speed,
                    useRefundNote = form.useRefundNote,
                ).fold(
                    onSuccess = { res ->
                        val fedName = container.ecashRepository.state.value.snapshot.federations
                            .firstOrNull { it.federationId == fedId }?.displayName ?: fedId.take(12)
                        val item = EcashMeltItemUi(
                            fedId = fedId,
                            fedDisplayName = fedName,
                            quoteId = res.quoteId,
                            requestId = res.requestId,
                            targetAddress = res.address,
                            amountGrains = res.amountGrains,
                            feeReserveGrains = res.feeReserveGrains,
                            pendingChangeGrains = res.changeGrains,
                            state = res.state,
                            l1Txid = res.l1Txid,
                        )
                        _ecashLocal.update {
                            it.copy(
                                meltForm = it.meltForm.copy(isProving = false, activeMelt = item, errorMessage = null),
                                bannerMessage = "Withdrawal started (${item.displayStatus})",
                                bannerIsError = false,
                            )
                        }
                        postToast("Withdrawal started (${item.displayStatus})")
                    },
                    onFailure = { err ->
                        _ecashLocal.update {
                            it.copy(
                                meltForm = it.meltForm.copy(
                                    isProving = false,
                                    errorMessage = err.message ?: "Withdrawal failed",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onMeltPollStatus(fedId: String, quoteId: String) {
            _ecashLocal.update { it.copy(meltForm = it.meltForm.copy(isProving = true, errorMessage = null)) }
            viewModelScope.launch {
                container.ecashRepository.pollMelt(fedId, quoteId).fold(
                    onSuccess = { res ->
                        val fedName = container.ecashRepository.state.value.snapshot.federations
                            .firstOrNull { it.federationId == fedId }?.displayName ?: fedId.take(12)
                        val statusUi = EcashMeltItemUi(
                            fedId = fedId,
                            fedDisplayName = fedName,
                            quoteId = quoteId,
                            requestId = "",
                            targetAddress = res.address,
                            amountGrains = res.amountGrains,
                            feeReserveGrains = res.feeReserveGrains,
                            state = res.state,
                            l1Txid = res.l1Txid,
                        )
                        _ecashLocal.update { cur ->
                            val updatedActive = cur.meltForm.activeMelt
                                ?.takeIf { it.quoteId == quoteId }
                                ?.copy(state = res.state, l1Txid = res.l1Txid, fedDisplayName = fedName)
                            cur.copy(
                                meltForm = cur.meltForm.copy(isProving = false, activeMelt = updatedActive),
                                bannerMessage = "Withdrawal: ${statusUi.displayStatus}",
                                bannerIsError = false,
                            )
                        }
                        postToast("Withdrawal: ${statusUi.displayStatus}")
                    },
                    onFailure = { err ->
                        _ecashLocal.update {
                            it.copy(
                                meltForm = it.meltForm.copy(isProving = false, errorMessage = err.message),
                                bannerMessage = err.message ?: "Couldn't check withdrawal status",
                                bannerIsError = true,
                            )
                        }
                    },
                )
            }
        }

        // --- Federation Detail ---
        override fun onFedDetailSoftCapChanged(value: String) {
            _ecashLocal.update {
                it.copy(fedDetail = it.fedDetail.copy(softCapXslInput = value, errorMessage = null, statusMessage = null))
            }
        }

        override fun onFedDetailSaveSoftCap() {
            val detail = _ecashLocal.value.fedDetail
            val fedId = detail.federationId ?: return
            val capGrains = runCatching { ScrupleConstants.parseXslToGrains(detail.softCapXslInput.trim()) }.getOrNull()
            if (capGrains == null || capGrains < EcashConstants.DUST_FLOOR_GRAINS) {
                _ecashLocal.update {
                    it.copy(fedDetail = it.fedDetail.copy(errorMessage = "Enter a valid soft cap (>= 0.00005 XSL)"))
                }
                return
            }
            _ecashLocal.update { it.copy(fedDetail = it.fedDetail.copy(isWorking = true, errorMessage = null)) }
            viewModelScope.launch {
                container.ecashRepository.setSoftBalanceCap(fedId, capGrains).fold(
                    onSuccess = {
                        val msg = "Soft balance cap updated to ℈${ScrupleConstants.formatXsl(capGrains, true)} XSL"
                        _ecashLocal.update {
                            it.copy(fedDetail = it.fedDetail.copy(isWorking = false, statusMessage = msg))
                        }
                        postToast(msg)
                    },
                    onFailure = { err ->
                        _ecashLocal.update {
                            it.copy(fedDetail = it.fedDetail.copy(isWorking = false, errorMessage = err.message))
                        }
                    },
                )
            }
        }

        override fun onFedDetailGapLimitChanged(value: String) {
            _ecashLocal.update {
                it.copy(fedDetail = it.fedDetail.copy(gapLimitInput = value, errorMessage = null, statusMessage = null))
            }
        }

        override fun onFedDetailRestoreFromSeed() {
            val detail = _ecashLocal.value.fedDetail
            val fedId = detail.federationId ?: return
            val gap = detail.gapLimitInput.trim().toIntOrNull()?.coerceIn(1, 5_000)
                ?: EcashConstants.DEFAULT_RESTORE_GAP_LIMIT
            _ecashLocal.update { it.copy(fedDetail = it.fedDetail.copy(isWorking = true, errorMessage = null, statusMessage = null)) }
            viewModelScope.launch {
                container.ecashRepository.restoreFederation(fedId, gap).fold(
                    onSuccess = { res ->
                        val msg = formatRestoreSummaryMessage(
                            prefix = "Restored",
                            unspentNotes = res.unspentNotesRestored,
                            unspentGrains = res.restoredBalanceGrains,
                            unclaimedSentCount = res.unclaimedSentTokensRestored,
                            unclaimedSentGrains = res.unclaimedSentGrains,
                        )
                        _ecashLocal.update {
                            it.copy(
                                fedDetail = it.fedDetail.copy(isWorking = false, statusMessage = msg),
                                bannerMessage = msg,
                                bannerIsError = false,
                            )
                        }
                        postToast(msg)
                    },
                    onFailure = { err ->
                        _ecashLocal.update {
                            it.copy(fedDetail = it.fedDetail.copy(isWorking = false, errorMessage = err.message))
                        }
                    },
                )
            }
        }

        override fun onFedDetailMigrateRetiredNotes() {
            val fedId = _ecashLocal.value.fedDetail.federationId ?: return
            _ecashLocal.update { it.copy(fedDetail = it.fedDetail.copy(isWorking = true, errorMessage = null, statusMessage = null)) }
            viewModelScope.launch {
                container.ecashRepository.migrateRetiredNotes(fedId).fold(
                    onSuccess = { res ->
                        val msg = "Migrated ${res.migratedCount} note(s) to the active Merkle tree"
                        _ecashLocal.update {
                            it.copy(
                                fedDetail = it.fedDetail.copy(isWorking = false, statusMessage = msg),
                                bannerMessage = msg,
                                bannerIsError = false,
                            )
                        }
                        postToast(msg)
                    },
                    onFailure = { err ->
                        _ecashLocal.update {
                            it.copy(fedDetail = it.fedDetail.copy(isWorking = false, errorMessage = err.message))
                        }
                    },
                )
            }
        }

        override fun onRequestRemoveFederation(fedId: String) {
            _ecashLocal.update { it.copy(removeFederationTargetId = fedId) }
        }

        override fun onDismissRemoveFederation() {
            _ecashLocal.update { it.copy(removeFederationTargetId = null) }
        }

        override fun onConfirmRemoveFederation() {
            val fedId = _ecashLocal.value.removeFederationTargetId ?: return
            val mintName = container.ecashRepository.state.value.snapshot.federations
                .firstOrNull { it.federationId == fedId }?.displayName ?: fedId.take(12)
            _ecashLocal.update {
                it.copy(
                    removeFederationTargetId = null,
                    fedDetail = if (it.fedDetail.federationId == fedId) {
                        it.fedDetail.copy(isWorking = true, errorMessage = null, statusMessage = null)
                    } else {
                        it.fedDetail
                    },
                )
            }
            viewModelScope.launch {
                container.ecashRepository.removeFederation(fedId).fold(
                    onSuccess = {
                        val msg = "Removed '$mintName'"
                        _ecashLocal.update { cur ->
                            val shouldCloseDetail = cur.activeSheet == EcashSheetMode.FEDERATION_DETAIL &&
                                cur.fedDetail.federationId == fedId
                            val shouldCloseSent = cur.activeSheet == EcashSheetMode.SENT_TOKEN_DETAIL &&
                                container.ecashRepository.state.value.snapshot.sentTokens
                                    .none { it.id == cur.sentTokenDetail.sentId }
                            cur.copy(
                                activeSheet = if (shouldCloseDetail || shouldCloseSent) EcashSheetMode.NONE else cur.activeSheet,
                                fedDetail = if (shouldCloseDetail) EcashFedDetailUiState() else cur.fedDetail,
                                sentTokenDetail = if (shouldCloseSent) EcashSentTokenDetailUiState() else cur.sentTokenDetail,
                                bannerMessage = msg,
                                bannerIsError = false,
                            )
                        }
                        postToast(msg)
                    },
                    onFailure = { err ->
                        val msg = err.message ?: "Couldn't remove mint"
                        _ecashLocal.update { cur ->
                            cur.copy(
                                fedDetail = cur.fedDetail.copy(isWorking = false, errorMessage = msg),
                                bannerMessage = msg,
                                bannerIsError = true,
                            )
                        }
                    },
                )
            }
        }

        override fun onOpenSentTokenDetail(sentId: String) {
            _ecashLocal.update {
                it.copy(
                    activeSheet = EcashSheetMode.SENT_TOKEN_DETAIL,
                    sentTokenDetail = EcashSentTokenDetailUiState(sentId = sentId),
                    backupMnemonic = EcashBackupMnemonicUiState(),
                )
            }
        }

        override fun onCheckSentTokenStatus(fedId: String) {
            _ecashLocal.update {
                it.copy(
                    sentTokenDetail = it.sentTokenDetail.copy(
                        isWorking = true,
                        statusMessage = null,
                        errorMessage = null,
                    ),
                )
            }
            viewModelScope.launch {
                container.ecashRepository.syncFederation(fedId).fold(
                    onSuccess = { res ->
                        val sentId = _ecashLocal.value.sentTokenDetail.sentId
                        val updatedToken = res.snapshot.sentTokens.firstOrNull { it.id == sentId }
                        val msg = when {
                            updatedToken?.isClaimed == true -> "Payment has been claimed by the recipient"
                            updatedToken?.isReclaimed == true -> "Payment was already reclaimed"
                            res.updatedSentTokens > 0 -> "Updated status for ${res.updatedSentTokens} sent payment(s)"
                            else -> "Still unclaimed — you can share or reclaim anytime"
                        }
                        _ecashLocal.update {
                            it.copy(
                                sentTokenDetail = it.sentTokenDetail.copy(
                                    isWorking = false,
                                    statusMessage = msg,
                                    errorMessage = null,
                                ),
                                bannerMessage = msg,
                                bannerIsError = false,
                            )
                        }
                        postToast(msg)
                    },
                    onFailure = { err ->
                        val msg = err.message ?: "Couldn't check payment status"
                        _ecashLocal.update {
                            it.copy(
                                sentTokenDetail = it.sentTokenDetail.copy(
                                    isWorking = false,
                                    errorMessage = msg,
                                ),
                                bannerMessage = msg,
                                bannerIsError = true,
                            )
                        }
                    },
                )
            }
        }

        override fun onReclaimSentToken(sentId: String) {
            val fromSendSheet = _ecashLocal.value.activeSheet == EcashSheetMode.SEND &&
                _ecashLocal.value.sendForm.generatedSentId == sentId
            _ecashLocal.update { cur ->
                cur.copy(
                    sentTokenDetail = if (cur.sentTokenDetail.sentId == sentId) {
                        cur.sentTokenDetail.copy(isWorking = true, statusMessage = null, errorMessage = null)
                    } else {
                        cur.sentTokenDetail
                    },
                    sendForm = if (fromSendSheet) {
                        cur.sendForm.copy(isReclaiming = true, errorMessage = null)
                    } else {
                        cur.sendForm
                    },
                )
            }
            viewModelScope.launch {
                container.ecashRepository.reclaimSentToken(sentId).fold(
                    onSuccess = { res ->
                        val msg = "Reclaimed ℈${ScrupleConstants.formatXsl(res.amountGrains, true)} XSL back to your eCash balance"
                        _ecashLocal.update { cur ->
                            val closeSendSheet = cur.activeSheet == EcashSheetMode.SEND &&
                                cur.sendForm.generatedSentId == sentId
                            cur.copy(
                                activeSheet = if (closeSendSheet) EcashSheetMode.NONE else cur.activeSheet,
                                sendForm = if (closeSendSheet) {
                                    EcashSendFormUiState(selectedFedId = res.fedId)
                                } else {
                                    cur.sendForm.copy(isReclaiming = false)
                                },
                                sentTokenDetail = if (cur.sentTokenDetail.sentId == sentId) {
                                    cur.sentTokenDetail.copy(
                                        isWorking = false,
                                        statusMessage = msg,
                                        errorMessage = null,
                                    )
                                } else {
                                    cur.sentTokenDetail
                                },
                                bannerMessage = msg,
                                bannerIsError = false,
                            )
                        }
                        postToast(msg)
                    },
                    onFailure = { err ->
                        val msg = err.message ?: "Couldn't reclaim payment"
                        _ecashLocal.update { cur ->
                            cur.copy(
                                sendForm = if (cur.sendForm.generatedSentId == sentId) {
                                    cur.sendForm.copy(isReclaiming = false, errorMessage = msg)
                                } else {
                                    cur.sendForm
                                },
                                sentTokenDetail = if (cur.sentTokenDetail.sentId == sentId) {
                                    cur.sentTokenDetail.copy(isWorking = false, errorMessage = msg)
                                } else {
                                    cur.sentTokenDetail
                                },
                                bannerMessage = msg,
                                bannerIsError = true,
                            )
                        }
                        postToast(msg)
                    },
                )
            }
        }

        override fun onDismissSentTokenRecord(sentId: String) {
            _ecashLocal.update { cur ->
                cur.copy(
                    sentTokenDetail = if (cur.sentTokenDetail.sentId == sentId) {
                        cur.sentTokenDetail.copy(isWorking = true, errorMessage = null)
                    } else {
                        cur.sentTokenDetail
                    },
                )
            }
            viewModelScope.launch {
                container.ecashRepository.dismissSentToken(sentId).fold(
                    onSuccess = {
                        val msg = "Removed sent payment from history"
                        _ecashLocal.update { cur ->
                            val closing = cur.activeSheet == EcashSheetMode.SENT_TOKEN_DETAIL &&
                                cur.sentTokenDetail.sentId == sentId
                            cur.copy(
                                activeSheet = if (closing) EcashSheetMode.NONE else cur.activeSheet,
                                sentTokenDetail = if (closing) EcashSentTokenDetailUiState() else cur.sentTokenDetail,
                                bannerMessage = msg,
                                bannerIsError = false,
                            )
                        }
                        postToast(msg)
                    },
                    onFailure = { err ->
                        val msg = err.message ?: "Couldn't remove sent payment"
                        _ecashLocal.update { cur ->
                            cur.copy(
                                sentTokenDetail = cur.sentTokenDetail.copy(
                                    isWorking = false,
                                    errorMessage = msg,
                                ),
                                bannerMessage = msg,
                                bannerIsError = true,
                            )
                        }
                    },
                )
            }
        }

        override fun onRecoverPending() {
            viewModelScope.launch {
                runRecoverPending(userInitiated = true)
            }
        }

        override fun onOpenBackupMnemonic() {
            // Switch sheet to BACKUP_MNEMONIC immediately so FLAG_SECURE is enforced before words load
            _ecashLocal.update {
                it.copy(
                    activeSheet = EcashSheetMode.BACKUP_MNEMONIC,
                    backupMnemonic = EcashBackupMnemonicUiState(isLoading = true),
                )
            }
            viewModelScope.launch {
                container.ecashRepository.exportMnemonic().fold(
                    onSuccess = { phrase ->
                        val words = phrase.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                        _ecashLocal.update { cur ->
                            if (cur.activeSheet != EcashSheetMode.BACKUP_MNEMONIC) {
                                cur.copy(backupMnemonic = EcashBackupMnemonicUiState())
                            } else {
                                cur.copy(
                                    backupMnemonic = EcashBackupMnemonicUiState(
                                        words = words,
                                        isLoading = false,
                                    ),
                                )
                            }
                        }
                    },
                    onFailure = { err ->
                        _ecashLocal.update { cur ->
                            cur.copy(
                                backupMnemonic = EcashBackupMnemonicUiState(
                                    isLoading = false,
                                    errorMessage = err.message ?: "Couldn't load eCash backup phrase",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onCheckSentHtlcPreimage(sentId: String) {
            _ecashLocal.update {
                it.copy(
                    sentTokenDetail = it.sentTokenDetail.copy(
                        isWorking = true,
                        errorMessage = null,
                    ),
                )
            }
            viewModelScope.launch {
                container.ecashRepository.checkSentHtlcPreimage(sentId).fold(
                    onSuccess = { status ->
                        val msg = if (status.isClaimed) {
                            "Claimed HTLC preimage disclosed & verified"
                        } else {
                            "HTLC status: ${status.status}"
                        }
                        _ecashLocal.update {
                            it.copy(
                                sentTokenDetail = it.sentTokenDetail.copy(
                                    isWorking = false,
                                    preimageStatus = status.status,
                                    disclosedPreimageHex = status.preimageHex,
                                    statusMessage = msg,
                                    errorMessage = null,
                                ),
                            )
                        }
                        postToast(msg)
                    },
                    onFailure = { err ->
                        _ecashLocal.update {
                            it.copy(
                                sentTokenDetail = it.sentTokenDetail.copy(
                                    isWorking = false,
                                    errorMessage = err.message ?: "Couldn't check HTLC preimage",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onCopyDisclosedPreimage(preimageHex: String) {
            _clipboardEvents.tryEmit(ClipboardEvent("HTLC Preimage", preimageHex, sensitive = true))
            postToast("Copied HTLC preimage")
        }

        override fun onRefundSentLockedToken(token: String) {
            _ecashLocal.update {
                it.copy(
                    sentTokenDetail = it.sentTokenDetail.copy(
                        isWorking = true,
                        statusMessage = null,
                        errorMessage = null,
                    ),
                )
            }
            viewModelScope.launch {
                container.ecashRepository.receiveHtlcRefund(token).fold(
                    onSuccess = { res ->
                        val msg = "Refunded ℈${ScrupleConstants.formatXsl(res.amountGrains, true)} XSL back to your balance"
                        _ecashLocal.update {
                            it.copy(
                                sentTokenDetail = it.sentTokenDetail.copy(
                                    isWorking = false,
                                    statusMessage = msg,
                                    errorMessage = null,
                                ),
                                bannerMessage = msg,
                                bannerIsError = false,
                            )
                        }
                        postToast(msg)
                    },
                    onFailure = { err ->
                        _ecashLocal.update {
                            it.copy(
                                sentTokenDetail = it.sentTokenDetail.copy(
                                    isWorking = false,
                                    errorMessage = err.message ?: "Couldn't refund locked token",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onPrepareReceiveSecrets(fedId: String) {
            _ecashLocal.update {
                it.copy(fedDetail = it.fedDetail.copy(isWorking = true, errorMessage = null, statusMessage = null))
            }
            viewModelScope.launch {
                container.ecashRepository.prepareReceiveSecrets(fedId).fold(
                    onSuccess = { status ->
                        val msg = "Seedless receive pool ready (${status.availableSecretCount} secret(s))"
                        _ecashLocal.update {
                            it.copy(
                                fedDetail = it.fedDetail.copy(isWorking = false, statusMessage = msg),
                                bannerMessage = msg,
                                bannerIsError = false,
                            )
                        }
                        postToast(msg)
                    },
                    onFailure = { err ->
                        _ecashLocal.update {
                            it.copy(
                                fedDetail = it.fedDetail.copy(
                                    isWorking = false,
                                    errorMessage = err.message ?: "Couldn't prepare receive secrets",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onRecoverPreparedPending(fedId: String?) {
            val unlocked = container.ecashRepository.state.value.isReady
            if (unlocked) {
                _ecashLocal.update {
                    it.copy(fedDetail = it.fedDetail.copy(isWorking = true, errorMessage = null, statusMessage = null))
                }
            }
            viewModelScope.launch {
                container.ecashRepository.recoverPreparedPending(fedId).fold(
                    onSuccess = { status ->
                        if (unlocked && status.pendingReceiptCount > 0) {
                            container.ecashRepository.absorbPreparedReceipts().fold(
                                onSuccess = { absorbed ->
                                    val msg = if (absorbed.importedCount > 0) {
                                        "Recovered & imported ${absorbed.importedCount} seedless receipt(s) (+℈${ScrupleConstants.formatXsl(absorbed.totalImportedGrains, true)} XSL)"
                                    } else {
                                        "Prepared receive recovery complete (${status.pendingWalCount} pending swap(s))"
                                    }
                                    _ecashLocal.update {
                                        it.copy(
                                            fedDetail = it.fedDetail.copy(isWorking = false, statusMessage = msg),
                                            bannerMessage = msg,
                                            bannerIsError = false,
                                        )
                                    }
                                    postToast(msg)
                                },
                                onFailure = { err ->
                                    val msg = err.message ?: "Recovered pending swap, but couldn't import receipts"
                                    _ecashLocal.update {
                                        it.copy(fedDetail = it.fedDetail.copy(isWorking = false, errorMessage = msg))
                                    }
                                    postToast(msg)
                                },
                            )
                        } else {
                            val msg = when {
                                status.pendingReceiptCount > 0 ->
                                    "Recovered ${status.pendingReceiptCount} seedless receipt(s) — unlock wallet to import"
                                status.pendingWalCount == 0 ->
                                    "Pending seedless swap recovery complete"
                                else ->
                                    "${status.pendingWalCount} pending swap(s) still awaiting mint confirmation"
                            }
                            if (unlocked) {
                                _ecashLocal.update {
                                    it.copy(
                                        fedDetail = it.fedDetail.copy(isWorking = false, statusMessage = msg),
                                        bannerMessage = msg,
                                        bannerIsError = false,
                                    )
                                }
                            }
                            postToast(msg)
                        }
                    },
                    onFailure = { err ->
                        val msg = err.message ?: "Couldn't recover pending seedless swap"
                        if (unlocked) {
                            _ecashLocal.update {
                                it.copy(fedDetail = it.fedDetail.copy(isWorking = false, errorMessage = msg))
                            }
                        }
                        postToast(msg)
                    },
                )
            }
        }

        override fun onAbsorbPreparedReceipts() {
            _ecashLocal.update {
                it.copy(fedDetail = it.fedDetail.copy(isWorking = true, errorMessage = null, statusMessage = null))
            }
            viewModelScope.launch {
                container.ecashRepository.absorbPreparedReceipts().fold(
                    onSuccess = { res ->
                        val msg = if (res.importedCount > 0) {
                            "Imported ${res.importedCount} prepared receipt(s) (+℈${ScrupleConstants.formatXsl(res.totalImportedGrains, true)} XSL)"
                        } else {
                            "No pending prepared receipts to import"
                        }
                        _ecashLocal.update {
                            it.copy(
                                fedDetail = it.fedDetail.copy(isWorking = false, statusMessage = msg),
                                bannerMessage = msg,
                                bannerIsError = false,
                            )
                        }
                        postToast(msg)
                    },
                    onFailure = { err ->
                        _ecashLocal.update {
                            it.copy(
                                fedDetail = it.fedDetail.copy(
                                    isWorking = false,
                                    errorMessage = err.message ?: "Couldn't import prepared receipts",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onCopyOwnSqisignPubkey(pubkeyHex: String) {
            _clipboardEvents.tryEmit(ClipboardEvent("eCash SQIsign Public Key", pubkeyHex, sensitive = false))
            postToast("Copied your eCash SQIsign public key")
        }
    }

    private suspend fun runAutoRecoverPending() {
        runRecoverPending(userInitiated = false)
    }

    private suspend fun runRecoverPending(userInitiated: Boolean) {
        if (container.ecashRepository.state.value.preparedReceiveStatus.pendingWalCount > 0) {
            container.ecashRepository.recoverPreparedPending()
            if (container.ecashRepository.state.value.preparedReceiveStatus.pendingReceiptCount > 0) {
                container.ecashRepository.absorbPreparedReceipts()
            }
        }
        container.ecashRepository.recoverPending().fold(
            onSuccess = { res ->
                val summary = formatRecoverySummaryMessage(res)
                if (summary != null) {
                    _ecashLocal.update {
                        it.copy(
                            bannerMessage = summary,
                            bannerIsError = false,
                        )
                    }
                    postToast(summary)
                } else if (userInitiated) {
                    val msg = if (res.errors.isNotEmpty()) {
                        res.errors.first()
                    } else {
                        "No pending eCash operations needed recovery"
                    }
                    val isErr = res.errors.isNotEmpty()
                    _ecashLocal.update {
                        it.copy(
                            bannerMessage = msg,
                            bannerIsError = isErr,
                        )
                    }
                    postToast(msg)
                }
            },
            onFailure = { err ->
                if (userInitiated) {
                    val msg = err.message ?: "Couldn't recover pending eCash operations"
                    _ecashLocal.update {
                        it.copy(
                            bannerMessage = msg,
                            bannerIsError = true,
                        )
                    }
                    postToast(msg)
                }
            },
        )
    }

    private fun formatRecoverySummaryMessage(
        res: com.scruple.wallet.ecash.EcashRecoverPendingResultDto,
    ): String? {
        if (res.totalRecoveredCount <= 0) return null
        val parts = buildList {
            if (res.recoveredSends.isNotEmpty()) {
                val n = res.recoveredSends.size
                add("$n interrupted send${if (n == 1) "" else "s"} into Unclaimed Sent Payments")
            }
            if (res.recoveredMints.isNotEmpty()) {
                val n = res.recoveredMints.size
                add("$n deposit${if (n == 1) "" else "s"}")
            }
            if (res.recoveredReceives.isNotEmpty()) {
                val n = res.recoveredReceives.size
                add("$n received payment${if (n == 1) "" else "s"}")
            }
            if (res.recoveredMelts.isNotEmpty()) {
                val n = res.recoveredMelts.size
                add("$n withdrawal${if (n == 1) "" else "s"}")
            }
        }
        return "Recovered ${parts.joinToString(", ")}"
    }

    private fun formatRestoreSummaryMessage(
        prefix: String,
        unspentNotes: Int,
        unspentGrains: Long,
        unclaimedSentCount: Int,
        unclaimedSentGrains: Long,
    ): String {
        val base = "$prefix $unspentNotes note(s) (℈${ScrupleConstants.formatXsl(unspentGrains, true)} XSL)"
        return if (unclaimedSentCount > 0) {
            "$base and $unclaimedSentCount unclaimed sent payment${if (unclaimedSentCount == 1) "" else "s"} " +
                "(℈${ScrupleConstants.formatXsl(unclaimedSentGrains, true)} XSL — view or reclaim in Pending Transfers)"
        } else {
            base
        }
    }

    // -----------------------------------------------------------------------
    // CoinsActions Implementation
    // -----------------------------------------------------------------------

    val coinsActions: CoinsActions = object : CoinsActions {
        override fun onSelectSegment(segment: CoinsSegment) {
            _coinsLocal.update { it.copy(activeSegment = segment) }
            if (segment == CoinsSegment.MULTISIG) {
                refreshAllMultisigVaultBalances()
            }
        }

        override fun onActivityQueryChanged(query: String) {
            _coinsLocal.update { it.copy(activityQuery = query) }
        }

        override fun onActivityFilterSelected(filter: ActivityFilterUi) {
            _coinsLocal.update { it.copy(activityFilter = filter) }
        }

        override fun onCoinsSourceFilterSelected(filter: CoinsSourceFilterUi) {
            _coinsLocal.update { it.copy(coinsSourceFilter = filter) }
        }

        override fun onOpenTxDetail(txidHex: String) {
            val repo = container.walletRepository.state.value
            val detail = buildTxDetailUi(repo, txidHex) ?: return
            _coinsLocal.update {
                it.copy(
                    selectedTxDetail = detail,
                    rbfFeeRateInput = detail.suggestedBumpFeeRateGrPerByte.toString(),
                )
            }
        }

        override fun onDismissTxDetail() {
            _coinsLocal.update { it.copy(selectedTxDetail = null) }
        }

        override fun onOpenEcashSentToken(sentId: String) {
            ecashActions.onOpenSentTokenDetail(sentId)
        }

        override fun onDismissEcashSentToken() {
            ecashActions.onDismissSheet()
        }

        override fun onCopyEcashSentToken(token: String) {
            ecashActions.onSendCopyToken(token)
        }

        override fun onShareEcashSentToken(token: String) {
            ecashActions.onSendShareToken(token)
        }

        override fun onCheckEcashSentTokenStatus(fedId: String) {
            ecashActions.onCheckSentTokenStatus(fedId)
        }

        override fun onReclaimEcashSentToken(sentId: String) {
            ecashActions.onReclaimSentToken(sentId)
        }

        override fun onDismissEcashSentTokenHistory(sentId: String) {
            ecashActions.onDismissSentTokenRecord(sentId)
        }

        override fun onRbfFeeRateChanged(value: String) {
            _coinsLocal.update { it.copy(rbfFeeRateInput = value) }
        }

        override fun onBumpFeeConfirm(txidHex: String, newFeeRateGrPerByte: Long) {
            viewModelScope.launch {
                val res = withContext(defaultDispatcher) {
                    container.walletRepository.bumpFee(txidHex, newFeeRateGrPerByte)
                }
                res.fold(
                    onSuccess = { bumped ->
                        _coinsLocal.update {
                            it.copy(
                                selectedTxDetail = null,
                                statusBanner = "Fee bumped to ${bumped.preview.fee} gr (${bumped.rpcResult.txid.take(12)}…)",
                                statusIsError = false,
                            )
                        }
                        postToast("RBF replacement broadcast: ${bumped.rpcResult.txid.take(12)}…")
                        launch(ioDispatcher) { container.walletRepository.syncWallet() }
                    },
                    onFailure = { err ->
                        val msg = err.message ?: "FSS-RBF fee bump failed"
                        _coinsLocal.update { it.copy(statusBanner = msg, statusIsError = true) }
                        postToast(msg)
                    },
                )
            }
        }

        override fun onToggleUtxoSelection(outpointKey: String) {
            _coinsLocal.update { cur ->
                val next = cur.selectedUtxoKeys.toMutableSet()
                if (!next.add(outpointKey)) next.remove(outpointKey)
                cur.copy(selectedUtxoKeys = next)
            }
        }

        override fun onSelectAllSpendable() {
            val selectable = coinsUiState.value.utxos
                .filter { it.isSelectable }
                .map { it.outpointKey }
                .toSet()
            _coinsLocal.update { it.copy(selectedUtxoKeys = selectable) }
        }

        override fun onClearUtxoSelection() {
            _coinsLocal.update { it.copy(selectedUtxoKeys = emptySet()) }
        }

        override fun onToggleFreezeUtxo(outpointKey: String) {
            val outpoint = runCatching { OutPoint.parse(outpointKey) }.getOrNull() ?: return
            val currentlyFrozen = container.walletRepository.state.value.activeWallet
                ?.frozenOutpoints
                ?.contains(outpoint) == true
            val nextFrozen = !currentlyFrozen
            viewModelScope.launch(ioDispatcher) {
                container.walletRepository.setUtxoFrozen(outpoint, nextFrozen).fold(
                    onSuccess = {
                        if (nextFrozen) {
                            _coinsLocal.update { cur ->
                                cur.copy(selectedUtxoKeys = cur.selectedUtxoKeys - outpointKey)
                            }
                        }
                        postToast(if (nextFrozen) "UTXO $outpointKey frozen" else "UTXO $outpointKey unfrozen")
                    },
                    onFailure = { postToast(it.message ?: "Failed to update UTXO freeze state") },
                )
            }
        }

        override fun onSendSelectedUtxos() {
            if (_coinsLocal.value.selectedUtxoKeys.isEmpty()) return
            _selectedDestination.value = ScrupleDestination.WALLET
            openSendSheet(prefillRecipient = null, enableCoinControl = true)
        }

        override fun onAddressQueryChanged(query: String) {
            _coinsLocal.update { it.copy(addressQuery = query) }
        }

        override fun onAddressFilterSelected(filter: AddressFilterUi) {
            _coinsLocal.update { it.copy(addressFilter = filter) }
        }

        override fun onAddressUnusedOnlyToggled(unusedOnly: Boolean) {
            _coinsLocal.update { it.copy(addressUnusedOnly = unusedOnly) }
        }

        override fun onDeriveNextReceiveAddress() {
            viewModelScope.launch(defaultDispatcher) {
                container.walletRepository.generateNextReceiveAddress(skipUsed = true).fold(
                    onSuccess = { info -> postToast("Derived receive address #${info.index ?: 0}") },
                    onFailure = { postToast(it.message ?: "Failed to derive address") },
                )
            }
        }

        override fun onOpenAddressQr(address: String) {
            _coinsLocal.update { it.copy(qrAddressModal = address) }
        }

        override fun onDismissAddressQr() {
            _coinsLocal.update { it.copy(qrAddressModal = null) }
        }

        override fun onStartEditLabel(key: String, title: String, currentLabel: String) {
            _coinsLocal.update {
                it.copy(
                    editingLabelTargetKey = key,
                    editingLabelTitle = title,
                    editingLabelDraft = currentLabel,
                )
            }
        }

        override fun onLabelDraftChanged(value: String) {
            _coinsLocal.update { it.copy(editingLabelDraft = value) }
        }

        override fun onCommitLabelEdit() {
            val local = _coinsLocal.value
            val key = local.editingLabelTargetKey ?: return
            val draft = local.editingLabelDraft
            _coinsLocal.update {
                it.copy(editingLabelTargetKey = null, editingLabelTitle = "", editingLabelDraft = "")
            }
            viewModelScope.launch(ioDispatcher) {
                container.walletRepository.setLabel(key, draft).fold(
                    onSuccess = { postToast(if (draft.isBlank()) "Label removed" else "Label updated") },
                    onFailure = { postToast(it.message ?: "Failed to save label") },
                )
            }
        }

        override fun onDismissLabelEdit() {
            _coinsLocal.update {
                it.copy(editingLabelTargetKey = null, editingLabelTitle = "", editingLabelDraft = "")
            }
        }

        // --- Guided Multisig QR Pairing & Persisted Vault Management ---

        override fun onOpenMultisigPairing() {
            resetActivePairingSession()
            val repo = container.walletRepository.state.value
            _coinsLocal.update {
                it.copy(
                    activeSegment = CoinsSegment.MULTISIG,
                    multisig = it.multisig.copy(
                        pairing = MultisigPairingUiState(
                            visible = true,
                            step = MultisigPairingStep.SCAN_INVITE,
                            networkLabel = repo.activeNetwork.name,
                            walletReady = repo.isUnlocked,
                            hasExistingWallets = repo.wallets.isNotEmpty(),
                            phoneLabelInput = "My Phone",
                        ),
                    ),
                )
            }
        }

        override fun onOpenSharePhoneKey() {
            resetActivePairingSession()
            val repo = container.walletRepository.state.value
            _coinsLocal.update {
                it.copy(
                    activeSegment = CoinsSegment.MULTISIG,
                    multisig = it.multisig.copy(
                        pairing = MultisigPairingUiState(
                            visible = true,
                            step = MultisigPairingStep.SHARE_MY_KEY,
                            networkLabel = repo.activeNetwork.name,
                            walletReady = repo.isUnlocked,
                            hasExistingWallets = repo.wallets.isNotEmpty(),
                            phoneLabelInput = "My Phone",
                            isBusy = repo.isUnlocked,
                        ),
                    ),
                )
            }
            if (repo.isUnlocked) {
                refreshSignedKeyShare()
            }
        }

        override fun onDismissMultisigPairing() {
            resetActivePairingSession()
            setQrScannerConfig(null)
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        pairing = MultisigPairingUiState(visible = false),
                    ),
                )
            }
        }

        override fun onMultisigQuickCreatePhoneWallet() {
            val targetAfterBackup = if (_coinsLocal.value.multisig.pairing.step == MultisigPairingStep.SHARE_MY_KEY) {
                MultisigPairingStep.SHARE_MY_KEY
            } else {
                MultisigPairingStep.SCAN_INVITE
            }
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        pairing = it.multisig.pairing.copy(
                            isBusy = true,
                            errorMessage = null,
                            postSeedBackupTargetStep = targetAfterBackup,
                        ),
                    ),
                )
            }
            viewModelScope.launch {
                val res = withContext(defaultDispatcher) {
                    container.walletRepository.createWallet(
                        name = "phone-wallet",
                        entropy32 = null,
                        passphrase = null,
                    )
                }
                res.fold(
                    onSuccess = { created ->
                        _coinsLocal.update {
                            it.copy(
                                multisig = it.multisig.copy(
                                    pairing = it.multisig.pairing.copy(
                                        walletReady = true,
                                        step = MultisigPairingStep.BACKUP_PHONE_SEED,
                                        createdPhoneWalletName = created.info.name,
                                        createdPhoneMnemonicWords = created.mnemonic.split(' '),
                                        postSeedBackupTargetStep = targetAfterBackup,
                                        isBusy = false,
                                        errorMessage = null,
                                    ),
                                ),
                            )
                        }
                        postToast("Phone wallet created — write down your 24 recovery words")
                    },
                    onFailure = { err ->
                        _coinsLocal.update {
                            it.copy(
                                multisig = it.multisig.copy(
                                    pairing = it.multisig.pairing.copy(
                                        isBusy = false,
                                        errorMessage = err.message ?: "Could not create phone wallet",
                                    ),
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onMultisigPhoneSeedBackupConfirmed() {
            val nextStep = _coinsLocal.value.multisig.pairing.postSeedBackupTargetStep
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        pairing = it.multisig.pairing.copy(
                            step = nextStep,
                            createdPhoneWalletName = "",
                            createdPhoneMnemonicWords = emptyList(),
                            errorMessage = null,
                        ),
                    ),
                )
            }
            postToast("Recovery phrase backed up — ready to pair with PC")
            if (nextStep == MultisigPairingStep.SHARE_MY_KEY) {
                refreshSignedKeyShare()
            }
        }

        override fun onMultisigUnlockExistingWallet() {
            onDismissMultisigPairing()
            _selectedDestination.value = ScrupleDestination.WALLET
            walletActions.onOpenSheet(WalletSheetMode.SWITCHER)
        }

        override fun onMultisigScanInviteQr() {
            setQrScannerConfig(
                QrScannerUiConfig(
                    target = QrScannerTarget.MULTISIG_INVITE_OR_VAULT,
                    caption = "Point at the QR code on your PC",
                    rationale = "Grant camera access to scan the Shared Vault QR code displayed on your PC.",
                ),
            )
        }

        override fun onMultisigScanFinalVaultQr() {
            setQrScannerConfig(
                QrScannerUiConfig(
                    target = QrScannerTarget.MULTISIG_FINAL_VAULT,
                    caption = "Scan Final Vault QR on your PC",
                    rationale = "Grant camera access to scan the Final Vault QR code displayed on your PC.",
                ),
            )
        }

        override fun onMultisigManualCodeChanged(value: String) {
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        pairing = it.multisig.pairing.copy(manualCodeInput = value, errorMessage = null),
                    ),
                )
            }
        }

        override fun onMultisigSubmitManualCode() {
            val pairing = _coinsLocal.value.multisig.pairing
            val raw = pairing.manualCodeInput.trim()
            if (raw.isEmpty()) return
            handlePairingQrInput(
                raw = raw,
                expectFinalOnly = pairing.step == MultisigPairingStep.SCAN_FINAL_VAULT,
            )
        }

        override fun onMultisigPhoneLabelChanged(value: String) {
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        pairing = it.multisig.pairing.copy(phoneLabelInput = value, errorMessage = null),
                    ),
                )
            }
        }

        override fun onMultisigApprovePairing() {
            val invite = activePairingInvite ?: run {
                _coinsLocal.update {
                    it.copy(
                        multisig = it.multisig.copy(
                            pairing = it.multisig.pairing.copy(errorMessage = "Please scan the PC invite QR code first."),
                        ),
                    )
                }
                return
            }
            val phoneLabel = _coinsLocal.value.multisig.pairing.phoneLabelInput
            val expectedPool = invite.effectivePoolSize
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        pairing = it.multisig.pairing.copy(
                            isBusy = true,
                            poolDeriveCompleted = 0,
                            poolDeriveTotal = if (expectedPool > 1) expectedPool - 1 else 0,
                            errorMessage = null,
                        ),
                    ),
                )
            }
            viewModelScope.launch {
                val signedRes = withContext(defaultDispatcher) {
                    container.walletRepository.createSignedPairingResponse(
                        invite = invite,
                        phoneLabel = phoneLabel,
                        onPoolProgress = if (expectedPool > 1) {
                            { done, total ->
                                _coinsLocal.update { cur ->
                                    cur.copy(
                                        multisig = cur.multisig.copy(
                                            pairing = cur.multisig.pairing.copy(
                                                poolDeriveCompleted = done,
                                                poolDeriveTotal = total,
                                            ),
                                        ),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                    )
                }
                signedRes.fold(
                    onSuccess = { (encodedResponse, phonePk) ->
                        activePairingSessionId = invite.sessionId.copyOf()
                        activePairingPhonePubkey = phonePk.copyOf()
                        activePairingExpectedAccount = invite.account
                        activePairingPhoneExtraPubkeys = runCatching {
                            (MultisigPairingCodec.decode(encodedResponse) as? MultisigPairingCodec.Response)
                                ?.extraPubkeys
                                ?.map { it.copyOf() }
                        }.getOrNull() ?: emptyList()
                        val qrFrames = runCatching {
                            MultisigPairingCodec.encodeChunkedQr(encodedResponse)
                        }.getOrDefault(listOf(encodedResponse))
                        val cbUrl = invite.callbackUrl
                        if (!cbUrl.isNullOrBlank()) {
                            _coinsLocal.update {
                                it.copy(
                                    multisig = it.multisig.copy(
                                        pairing = it.multisig.pairing.copy(
                                            isBusy = false,
                                            isSendingLan = true,
                                            poolDeriveCompleted = 0,
                                            poolDeriveTotal = 0,
                                            responsePayload = encodedResponse,
                                            responseQrFrames = qrFrames,
                                            lanDelivered = false,
                                            lanWaitingForFinalVault = false,
                                            lanStatusNote = null,
                                            errorMessage = null,
                                        ),
                                    ),
                                )
                            }
                            deliverPairingResponseOverLan(cbUrl, encodedResponse)
                        } else {
                            val handoffQr = startPhoneLanHandoffServer(
                                sessionId = invite.sessionId,
                                responsePayload = encodedResponse,
                                preferredPeerUrl = null,
                            )
                            _coinsLocal.update {
                                it.copy(
                                    multisig = it.multisig.copy(
                                        pairing = it.multisig.pairing.copy(
                                            step = MultisigPairingStep.SEND_RESPONSE,
                                            isBusy = false,
                                            isSendingLan = false,
                                            poolDeriveCompleted = 0,
                                            poolDeriveTotal = 0,
                                            responsePayload = encodedResponse,
                                            responseQrFrames = qrFrames,
                                            lanHandoffQr = handoffQr,
                                            lanDelivered = false,
                                            lanWaitingForFinalVault = false,
                                            lanStatusNote = null,
                                            errorMessage = null,
                                        ),
                                    ),
                                )
                            }
                        }
                    },
                    onFailure = { err ->
                        _coinsLocal.update {
                            it.copy(
                                multisig = it.multisig.copy(
                                    pairing = it.multisig.pairing.copy(
                                        isBusy = false,
                                        isSendingLan = false,
                                        poolDeriveCompleted = 0,
                                        poolDeriveTotal = 0,
                                        errorMessage = err.message ?: "Could not sign pairing approval",
                                    ),
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onMultisigRetryLanDelivery() {
            val cbUrl = activePairingInvite?.callbackUrl ?: return
            val responsePayload = _coinsLocal.value.multisig.pairing.responsePayload
            if (responsePayload.isBlank()) return
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        pairing = it.multisig.pairing.copy(isSendingLan = true, errorMessage = null),
                    ),
                )
            }
            viewModelScope.launch {
                deliverPairingResponseOverLan(cbUrl, responsePayload)
            }
        }

        override fun onMultisigCopyResponseCode() {
            val code = _coinsLocal.value.multisig.pairing.responsePayload
            if (code.isBlank()) return
            _clipboardEvents.tryEmit(
                ClipboardEvent(label = "Scruple Phone Pairing Code", text = code, sensitive = false),
            )
            postToast("Phone approval code copied")
        }

        override fun onMultisigShareResponseCode() {
            val code = _coinsLocal.value.multisig.pairing.responsePayload
            if (code.isBlank()) return
            _shareEvents.tryEmit(
                ShareTextEvent(
                    subject = "Scruple Shared Vault Pairing Code",
                    text = code,
                    chooserTitle = "Share Pairing Code to PC",
                ),
            )
        }

        override fun onMultisigAdvanceToScanFinal() {
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        pairing = it.multisig.pairing.copy(
                            step = MultisigPairingStep.SCAN_FINAL_VAULT,
                            manualCodeInput = "",
                            errorMessage = null,
                        ),
                    ),
                )
            }
        }

        override fun onMultisigConfirmSavePairedVault() {
            val finalVault = pendingFinalVault ?: return
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        pairing = it.multisig.pairing.copy(isBusy = true, errorMessage = null),
                    ),
                )
            }
            viewModelScope.launch {
                val res = withContext(ioDispatcher) {
                    runCatching {
                        val savedVaultModel = finalVault.toSavedVault()
                        container.walletRepository.saveMultisigVault(savedVaultModel).getOrThrow()
                    }
                }
                res.fold(
                    onSuccess = { saved ->
                        vaultConfigs[saved.id] = saved.toMultisigConfig()
                        resetActivePairingSession()
                        _coinsLocal.update { cur ->
                            cur.copy(
                                activeSegment = CoinsSegment.MULTISIG,
                                multisig = cur.multisig.copy(
                                    activeVault = mapSavedVaultToUi(
                                        saved = saved,
                                        network = container.walletRepository.state.value.activeNetwork,
                                        ownedPubkeyHexes = ownedPubkeyHexSet(),
                                        balanceEntry = vaultBalancesCache.value[saved.id],
                                    ),
                                    pairing = MultisigPairingUiState(visible = false),
                                    vaultError = null,
                                ),
                                statusBanner = "Saved Shared Vault '${saved.name}' (${saved.threshold} of ${saved.cosigners.size})",
                                statusIsError = false,
                            )
                        }
                        postToast("Shared Vault '${saved.name}' saved!")
                        refreshAllMultisigVaultBalances(targetVaultId = saved.id)
                    },
                    onFailure = { err ->
                        _coinsLocal.update {
                            it.copy(
                                multisig = it.multisig.copy(
                                    pairing = it.multisig.pairing.copy(
                                        isBusy = false,
                                        errorMessage = err.message ?: "Failed to save Shared Vault",
                                    ),
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onMultisigCancelSecurityMismatch() {
            resetActivePairingSession()
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        pairing = MultisigPairingUiState(visible = false),
                    ),
                    statusBanner = "Pairing cancelled — Security Code was not confirmed. Nothing was saved.",
                    statusIsError = true,
                )
            }
            postToast("Pairing cancelled — vault not saved")
        }

        override fun onMultisigRefreshKeyShare() {
            refreshSignedKeyShare()
        }

        override fun onMultisigCopyKeyShare() {
            val code = _coinsLocal.value.multisig.pairing.keySharePayload
            if (code.isBlank()) return
            _clipboardEvents.tryEmit(
                ClipboardEvent(label = "Scruple Phone Key Share", text = code, sensitive = false),
            )
            postToast("Phone key code copied")
        }

        override fun onMultisigShareKeyShare() {
            val code = _coinsLocal.value.multisig.pairing.keySharePayload
            if (code.isBlank()) return
            _shareEvents.tryEmit(
                ShareTextEvent(
                    subject = "Scruple Phone Key Share",
                    text = code,
                    chooserTitle = "Share Phone Key",
                ),
            )
        }

        override fun onMultisigExportVaultQr(vault: MultisigVaultUi) {
            val saved = container.walletRepository.state.value.activeWallet
                ?.multisigVaults
                ?.firstOrNull { it.id.equals(vault.id, ignoreCase = true) }
            if (saved == null) {
                postToast("Vault is not persisted yet")
                return
            }
            viewModelScope.launch {
                val encodedRes = withContext(defaultDispatcher) {
                    container.walletRepository.encodeSavedVaultQr(saved, includeBackupReserve = false)
                        .map { payload ->
                            val frames = if (payload.length <= MultisigPairingCodec.MAX_SINGLE_QR_CHARS) {
                                listOf(payload)
                            } else {
                                runCatching {
                                    MultisigPairingCodec.encodeChunkedQr(payload)
                                }.getOrDefault(emptyList())
                            }
                            payload to frames
                        }
                }
                encodedRes.fold(
                    onSuccess = { (payload, frames) ->
                        _coinsLocal.update {
                            it.copy(
                                multisig = it.multisig.copy(
                                    exportVaultQrModal = ExportVaultQrUi(
                                        vaultName = vault.name,
                                        threshold = vault.threshold,
                                        totalCosigners = vault.totalCosigners,
                                        securityCode = vault.securityCode,
                                        vaultAddress = vault.vaultAddress,
                                        qrPayload = payload,
                                        qrFrames = frames,
                                    ),
                                ),
                            )
                        }
                    },
                    onFailure = { err -> postToast(err.message ?: "Unable to export vault QR") },
                )
            }
        }

        override fun onMultisigDismissExportVaultQr() {
            _coinsLocal.update {
                it.copy(multisig = it.multisig.copy(exportVaultQrModal = null))
            }
        }

        override fun onMultisigCopyExportVaultQr() {
            val payload = _coinsLocal.value.multisig.exportVaultQrModal?.qrPayload ?: return
            _clipboardEvents.tryEmit(
                ClipboardEvent(label = "Scruple Shared Vault Code", text = payload, sensitive = false),
            )
            postToast("Shared Vault code copied")
        }

        override fun onMultisigShareExportVaultQr() {
            val modal = _coinsLocal.value.multisig.exportVaultQrModal ?: return
            _shareEvents.tryEmit(
                ShareTextEvent(
                    subject = "Scruple Shared Vault: ${modal.vaultName}",
                    text = modal.qrPayload,
                    chooserTitle = "Share Vault Code",
                ),
            )
        }

        override fun onMultisigRequestDeleteVault(vault: MultisigVaultUi) {
            _coinsLocal.update {
                it.copy(multisig = it.multisig.copy(deleteVaultTarget = vault))
            }
        }

        override fun onMultisigDismissDeleteVault() {
            _coinsLocal.update {
                it.copy(multisig = it.multisig.copy(deleteVaultTarget = null))
            }
        }

        override fun onMultisigConfirmDeleteVault() {
            val target = _coinsLocal.value.multisig.deleteVaultTarget ?: return
            _coinsLocal.update {
                it.copy(multisig = it.multisig.copy(deleteVaultTarget = null, isBusy = true))
            }
            viewModelScope.launch(ioDispatcher) {
                container.walletRepository.deleteMultisigVault(target.id).fold(
                    onSuccess = {
                        vaultConfigs.remove(target.id)
                        vaultUtxosCache.remove(target.id)
                        vaultBalancesCache.update { it - target.id }
                        _coinsLocal.update { cur ->
                            cur.copy(
                                multisig = cur.multisig.copy(
                                    activeVault = if (cur.multisig.activeVault?.id == target.id) null else cur.multisig.activeVault,
                                    isBusy = false,
                                ),
                            )
                        }
                        postToast("Removed '${target.name}'")
                    },
                    onFailure = { err ->
                        _coinsLocal.update {
                            it.copy(multisig = it.multisig.copy(isBusy = false, vaultError = err.message))
                        }
                    },
                )
            }
        }

        // --- Native M-of-N Multisig (`xsl2:`) Advanced / Manual ---

        override fun onOpenCreateVaultSheet() {
            _coinsLocal.update {
                it.copy(multisig = it.multisig.copy(showCreateVaultSheet = true, vaultError = null))
            }
        }

        override fun onDismissCreateVaultSheet() {
            _coinsLocal.update {
                it.copy(multisig = it.multisig.copy(showCreateVaultSheet = false, vaultError = null))
            }
        }

        override fun onMultisigLocalKeySelected(index: Int) {
            _coinsLocal.update {
                it.copy(multisig = it.multisig.copy(selectedLocalKeyIndex = index))
            }
        }

        override fun onMultisigAddLocalPubkey() {
            val keys = coinsUiState.value.multisig.localCosignerKeys
            val idx = _coinsLocal.value.multisig.selectedLocalKeyIndex.coerceIn(0, (keys.size - 1).coerceAtLeast(0))
            val pkHex = keys.getOrNull(idx)?.pubkeyHex?.trim().orEmpty()
            if (pkHex.isBlank()) {
                postToast("No local wallet key available")
                return
            }
            _coinsLocal.update { cur ->
                val existingLines = parsePubkeyLines(cur.multisig.cosignerPubkeysInput)
                if (existingLines.any { it.equals(pkHex, ignoreCase = true) }) {
                    cur
                } else {
                    val updated = if (cur.multisig.cosignerPubkeysInput.isBlank()) {
                        pkHex
                    } else {
                        cur.multisig.cosignerPubkeysInput.trimEnd() + "\n" + pkHex
                    }
                    cur.copy(multisig = cur.multisig.copy(cosignerPubkeysInput = updated, vaultError = null))
                }
            }
        }

        override fun onMultisigThresholdChanged(threshold: Int) {
            val clamped = threshold.coerceIn(1, ScrupleConstants.MAX_MULTISIG_KEYS)
            _coinsLocal.update {
                it.copy(multisig = it.multisig.copy(threshold = clamped, vaultError = null))
            }
        }

        override fun onMultisigPubkeysInputChanged(value: String) {
            _coinsLocal.update {
                it.copy(multisig = it.multisig.copy(cosignerPubkeysInput = value, vaultError = null))
            }
        }

        override fun onMultisigDeriveVault() {
            val ms = _coinsLocal.value.multisig
            val pubkeys = parsePubkeyLines(ms.cosignerPubkeysInput)
            container.walletRepository.createMultisigVault(ms.threshold, pubkeys).fold(
                onSuccess = { cfg ->
                    val network = container.walletRepository.state.value.activeNetwork
                    val ownedSet = ownedPubkeyHexSet()
                    val cosigners = cfg.pubkeys.mapIndexed { idx, pk ->
                        val pkHex = HexCodec.encode(pk)
                        val isPhone = pkHex in ownedSet
                        VaultCosigner(
                            label = if (isPhone) "My Phone" else "Cosigner #${idx + 1}",
                            role = if (isPhone) CosignerRole.PHONE else CosignerRole.OTHER,
                            pubkeyHex = pkHex,
                        )
                    }
                    val savedVault = SavedMultisigVault.create(
                        name = "${cfg.threshold}-of-${cfg.pubkeys.size} Vault",
                        threshold = cfg.threshold,
                        cosigners = cosigners,
                    )
                    vaultConfigs[savedVault.id] = cfg
                    val vaultUi = mapSavedVaultToUi(
                        saved = savedVault,
                        network = network,
                        ownedPubkeyHexes = ownedSet,
                        balanceEntry = vaultBalancesCache.value[savedVault.id],
                    )
                    viewModelScope.launch(ioDispatcher) {
                        container.walletRepository.saveMultisigVault(savedVault)
                    }
                    _coinsLocal.update { cur ->
                        cur.copy(
                            multisig = cur.multisig.copy(
                                activeVault = vaultUi,
                                showCreateVaultSheet = false,
                                vaultError = null,
                            ),
                        )
                    }
                    postToast("Saved ${cfg.threshold}-of-${cfg.pubkeys.size} Shared Vault")
                    refreshAllMultisigVaultBalances(targetVaultId = savedVault.id)
                },
                onFailure = { err ->
                    _coinsLocal.update {
                        it.copy(multisig = it.multisig.copy(vaultError = err.message ?: "Invalid multisig configuration"))
                    }
                },
            )
        }

        override fun onMultisigSelectVault(vault: MultisigVaultUi) {
            _coinsLocal.update {
                it.copy(multisig = it.multisig.copy(activeVault = vault, vaultError = null))
            }
            refreshAllMultisigVaultBalances(targetVaultId = vault.id)
        }

        override fun onMultisigRefreshVaultUtxos() {
            val activeVault = coinsUiState.value.multisig.activeVault
            refreshAllMultisigVaultBalances(targetVaultId = activeVault?.id)
        }

        override fun onMultisigFundVault(vaultAddress: String) {
            _selectedDestination.value = ScrupleDestination.WALLET
            openSendSheet(prefillRecipient = vaultAddress, enableCoinControl = false)
        }

        override fun onMultisigProposeRecipientChanged(value: String) {
            _coinsLocal.update { it.copy(multisig = it.multisig.copy(proposeRecipient = value, partialError = null)) }
        }

        override fun onMultisigProposeAmountChanged(value: String) {
            _coinsLocal.update { it.copy(multisig = it.multisig.copy(proposeAmount = value, partialError = null)) }
        }

        override fun onMultisigProposeFeeRateChanged(rate: Long) {
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        proposeFeeRateGrPerByte = rate.coerceAtLeast(ScrupleConstants.MIN_RELAY_FEE_PER_BYTE),
                    ),
                )
            }
        }

        override fun onMultisigProposePartialTx() {
            val ms = _coinsLocal.value.multisig
            val activeVault = coinsUiState.value.multisig.activeVault ?: return
            val savedVault = container.walletRepository.state.value.activeWallet
                ?.multisigVaults
                ?.firstOrNull { it.id.equals(activeVault.id, ignoreCase = true) }
            val cfg = resolveMultisigConfig(activeVault.id) ?: return
            val amountGrains = runCatching {
                ms.proposeAmount.trim().takeIf { it.isNotEmpty() }?.let { ScrupleConstants.parseXslToGrains(it) }
            }.getOrElse { err ->
                _coinsLocal.update { it.copy(multisig = it.multisig.copy(partialError = err.message)) }
                return
            }

            _coinsLocal.update { it.copy(multisig = it.multisig.copy(isBusy = true, partialError = null)) }
            viewModelScope.launch(defaultDispatcher) {
                val res = if (savedVault != null && savedVault.isRotating()) {
                    val used = vaultBalancesCache.value[savedVault.id]?.usedAddrHashes.orEmpty()
                    container.walletRepository.proposeSavedVaultTx(
                        vault = savedVault,
                        recipientAddress = ms.proposeRecipient.trim(),
                        amount = amountGrains,
                        feeRateGrainsPerByte = ms.proposeFeeRateGrPerByte,
                        usedAddrHashes = used,
                        explicitUtxos = vaultUtxosCache[activeVault.id],
                    )
                } else {
                    container.walletRepository.proposeMultisigTx(
                        config = cfg,
                        recipientAddress = ms.proposeRecipient.trim(),
                        amount = amountGrains,
                        feeRateGrainsPerByte = ms.proposeFeeRateGrPerByte,
                        explicitUtxos = vaultUtxosCache[activeVault.id],
                    )
                }
                res.fold(
                    onSuccess = { (partial, _) ->
                        val encoded = container.walletRepository.encodePartialTxJson(partial)
                        applyParsedPartialTx(partial, encoded, openCosignSheet = true)
                        postToast("Created vault spend — approve to sign & share QR")
                    },
                    onFailure = { err ->
                        _coinsLocal.update {
                            it.copy(
                                multisig = it.multisig.copy(
                                    isBusy = false,
                                    partialError = err.message ?: "Failed to propose PartialTx",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onMultisigPartialJsonChanged(value: String) {
            _coinsLocal.update { it.copy(multisig = it.multisig.copy(partialJsonInput = value, partialError = null)) }
        }

        override fun onMultisigParsePartialJson() {
            val raw = _coinsLocal.value.multisig.partialJsonInput.trim()
            if (raw.isEmpty()) return
            container.walletRepository.decodePartialTxInput(raw).fold(
                onSuccess = { partial ->
                    applyParsedPartialTx(
                        partial = partial,
                        encodedJson = container.walletRepository.encodePartialTxJson(partial),
                        openCosignSheet = MultisigPairingCodec.isPairingPayload(raw),
                    )
                    postToast("Parsed cosign request")
                },
                onFailure = { err ->
                    _coinsLocal.update {
                        it.copy(multisig = it.multisig.copy(partialError = err.message ?: "Invalid PartialTx JSON or cosign code"))
                    }
                },
            )
        }

        override fun onMultisigSignPartialTx() {
            val current = resolveCurrentPartialTx() ?: return
            _coinsLocal.update { it.copy(multisig = it.multisig.copy(isBusy = true, partialError = null)) }
            viewModelScope.launch(defaultDispatcher) {
                container.walletRepository.signPartialTx(current).fold(
                    onSuccess = { (signed, added) ->
                        val encoded = container.walletRepository.encodePartialTxJson(signed)
                        applyParsedPartialTx(signed, encoded)
                        postToast("Added $added SQIsign signature(s)")
                    },
                    onFailure = { err ->
                        _coinsLocal.update {
                            it.copy(
                                multisig = it.multisig.copy(
                                    isBusy = false,
                                    partialError = err.message ?: "Failed to sign PartialTx",
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onMultisigMergeJsonChanged(value: String) {
            _coinsLocal.update { it.copy(multisig = it.multisig.copy(mergeJsonInput = value, partialError = null)) }
        }

        override fun onMultisigMergeCosignerJson() {
            val target = resolveCurrentPartialTx() ?: return
            val mergeRaw = _coinsLocal.value.multisig.mergeJsonInput.trim()
            if (mergeRaw.isEmpty()) return
            val other = container.walletRepository.decodePartialTxInput(mergeRaw).getOrElse { err ->
                _coinsLocal.update {
                    it.copy(multisig = it.multisig.copy(partialError = err.message ?: "Invalid cosigner JSON or code"))
                }
                return
            }
            container.walletRepository.mergePartialTx(target, other).fold(
                onSuccess = { (merged, added) ->
                    val encoded = container.walletRepository.encodePartialTxJson(merged)
                    applyParsedPartialTx(merged, encoded, clearMerge = true)
                    postToast("Merged $added cosigner signature(s)")
                },
                onFailure = { err ->
                    _coinsLocal.update {
                        it.copy(multisig = it.multisig.copy(partialError = err.message ?: "Merge failed"))
                    }
                },
            )
        }

        override fun onMultisigFinalizeAndBroadcast() {
            val current = resolveCurrentPartialTx() ?: return
            _coinsLocal.update { it.copy(multisig = it.multisig.copy(isBusy = true, partialError = null)) }
            viewModelScope.launch(defaultDispatcher) {
                container.walletRepository.finalizeAndBroadcastPartialTx(current).fold(
                    onSuccess = { (_, rpcResult) ->
                        parsedPartialTx = null
                        _coinsLocal.update {
                            it.copy(
                                multisig = it.multisig.copy(
                                    partialJsonInput = "",
                                    mergeJsonInput = "",
                                    partialSummary = null,
                                    partialError = null,
                                    isBusy = false,
                                    cosignSheet = it.multisig.cosignSheet.copy(
                                        broadcastTxid = rpcResult.txid,
                                        isBusy = false,
                                        busyLabel = "",
                                        errorMessage = null,
                                    ),
                                ),
                            )
                        }
                        postToast("Multisig tx broadcast: ${rpcResult.txid.take(12)}…")
                        launch(ioDispatcher) {
                            container.walletRepository.syncWallet()
                            refreshAllMultisigVaultBalances()
                        }
                    },
                    onFailure = { err ->
                        _coinsLocal.update {
                            it.copy(
                                multisig = it.multisig.copy(
                                    isBusy = false,
                                    partialError = err.message ?: "Failed to finalize multisig tx",
                                    cosignSheet = it.multisig.cosignSheet.copy(
                                        isBusy = false,
                                        busyLabel = "",
                                        errorMessage = err.message ?: "Failed to broadcast multisig transaction",
                                    ),
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onMultisigScanCosignQr() {
            setQrScannerConfig(
                QrScannerUiConfig(
                    target = QrScannerTarget.MULTISIG_COSIGN_SPEND,
                    caption = "Point camera at the Spend QR on your PC",
                    rationale = "Grant camera access to scan vault spend QR codes from your Scruple Desktop PC.",
                ),
            )
        }

        override fun onMultisigOpenCosignSheet() {
            val current = parsedPartialTx ?: return
            applyParsedPartialTx(
                partial = current,
                encodedJson = container.walletRepository.encodePartialTxJson(current),
                openCosignSheet = true,
            )
        }

        override fun onMultisigDismissCosignSheet() {
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        cosignSheet = it.multisig.cosignSheet.copy(
                            visible = false,
                            broadcastTxid = null,
                            errorMessage = null,
                        ),
                    ),
                )
            }
        }

        override fun onMultisigApproveAndBroadcastCosign() {
            val current = resolveCurrentPartialTx() ?: return
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        isBusy = true,
                        partialError = null,
                        cosignSheet = it.multisig.cosignSheet.copy(
                            visible = true,
                            isBusy = true,
                            busyLabel = "Signing with SQIsign…",
                            errorMessage = null,
                        ),
                    ),
                )
            }
            viewModelScope.launch(defaultDispatcher) {
                val (signed, added) = container.walletRepository.signPartialTx(current).getOrElse { err ->
                    _coinsLocal.update {
                        it.copy(
                            multisig = it.multisig.copy(
                                isBusy = false,
                                partialError = err.message ?: "Failed to sign vault spend",
                                cosignSheet = it.multisig.cosignSheet.copy(
                                    isBusy = false,
                                    busyLabel = "",
                                    errorMessage = err.message ?: "Failed to sign vault spend",
                                ),
                            ),
                        )
                    }
                    return@launch
                }

                // Persist the updated signed PartialTx right away so even if broadcast fails,
                // the phone's signature is never lost and the signed QR is immediately available.
                val encodedJson = container.walletRepository.encodePartialTxJson(signed)
                applyParsedPartialTx(signed, encodedJson, openCosignSheet = true)

                val ready = _coinsLocal.value.multisig.partialSummary?.readyToFinalize == true
                if (!ready) {
                    postToast("Added $added approval(s) — scan updated QR with next cosigner")
                    return@launch
                }

                _coinsLocal.update {
                    it.copy(
                        multisig = it.multisig.copy(
                            isBusy = true,
                            cosignSheet = it.multisig.cosignSheet.copy(
                                isBusy = true,
                                busyLabel = "Broadcasting to network…",
                                errorMessage = null,
                            ),
                        ),
                    )
                }

                container.walletRepository.finalizeAndBroadcastPartialTx(signed).fold(
                    onSuccess = { (_, rpcResult) ->
                        parsedPartialTx = null
                        _coinsLocal.update {
                            it.copy(
                                multisig = it.multisig.copy(
                                    partialJsonInput = "",
                                    mergeJsonInput = "",
                                    partialSummary = null,
                                    partialError = null,
                                    isBusy = false,
                                    cosignSheet = it.multisig.cosignSheet.copy(
                                        visible = true,
                                        broadcastTxid = rpcResult.txid,
                                        isBusy = false,
                                        busyLabel = "",
                                        errorMessage = null,
                                    ),
                                ),
                            )
                        }
                        postToast("Vault spend broadcast: ${rpcResult.txid.take(12)}…")
                        launch(ioDispatcher) {
                            container.walletRepository.syncWallet()
                            refreshAllMultisigVaultBalances()
                        }
                    },
                    onFailure = { err ->
                        val msg = "Signed successfully, but broadcast failed (${err.message ?: "node unavailable"}). " +
                            "Retry below, or scan the signed QR with your Desktop PC to broadcast."
                        _coinsLocal.update {
                            it.copy(
                                multisig = it.multisig.copy(
                                    isBusy = false,
                                    partialError = msg,
                                    cosignSheet = it.multisig.cosignSheet.copy(
                                        isBusy = false,
                                        busyLabel = "",
                                        errorMessage = msg,
                                    ),
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onMultisigApproveOnlyCosign() {
            val current = resolveCurrentPartialTx() ?: return
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        isBusy = true,
                        partialError = null,
                        cosignSheet = it.multisig.cosignSheet.copy(
                            visible = true,
                            isBusy = true,
                            busyLabel = "Signing with SQIsign…",
                            errorMessage = null,
                        ),
                    ),
                )
            }
            viewModelScope.launch(defaultDispatcher) {
                container.walletRepository.signPartialTx(current).fold(
                    onSuccess = { (signed, added) ->
                        val encoded = container.walletRepository.encodePartialTxJson(signed)
                        applyParsedPartialTx(signed, encoded, openCosignSheet = true)
                        postToast("Added $added SQIsign approval(s)")
                    },
                    onFailure = { err ->
                        _coinsLocal.update {
                            it.copy(
                                multisig = it.multisig.copy(
                                    isBusy = false,
                                    partialError = err.message ?: "Failed to sign vault spend",
                                    cosignSheet = it.multisig.cosignSheet.copy(
                                        isBusy = false,
                                        busyLabel = "",
                                        errorMessage = err.message ?: "Failed to sign vault spend",
                                    ),
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onMultisigBroadcastReadyCosign() {
            val current = resolveCurrentPartialTx() ?: return
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        isBusy = true,
                        partialError = null,
                        cosignSheet = it.multisig.cosignSheet.copy(
                            visible = true,
                            isBusy = true,
                            busyLabel = "Broadcasting to network…",
                            errorMessage = null,
                        ),
                    ),
                )
            }
            viewModelScope.launch(defaultDispatcher) {
                container.walletRepository.finalizeAndBroadcastPartialTx(current).fold(
                    onSuccess = { (_, rpcResult) ->
                        parsedPartialTx = null
                        _coinsLocal.update {
                            it.copy(
                                multisig = it.multisig.copy(
                                    partialJsonInput = "",
                                    mergeJsonInput = "",
                                    partialSummary = null,
                                    partialError = null,
                                    isBusy = false,
                                    cosignSheet = it.multisig.cosignSheet.copy(
                                        visible = true,
                                        broadcastTxid = rpcResult.txid,
                                        isBusy = false,
                                        busyLabel = "",
                                        errorMessage = null,
                                    ),
                                ),
                            )
                        }
                        postToast("Vault spend broadcast: ${rpcResult.txid.take(12)}…")
                        launch(ioDispatcher) {
                            container.walletRepository.syncWallet()
                            refreshAllMultisigVaultBalances()
                        }
                    },
                    onFailure = { err ->
                        _coinsLocal.update {
                            it.copy(
                                multisig = it.multisig.copy(
                                    isBusy = false,
                                    partialError = err.message ?: "Broadcast failed",
                                    cosignSheet = it.multisig.cosignSheet.copy(
                                        isBusy = false,
                                        busyLabel = "",
                                        errorMessage = err.message ?: "Broadcast failed",
                                    ),
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onMultisigCopyCosignQrCode() {
            val code = _coinsLocal.value.multisig.cosignSheet.qrPayload
            if (code.isBlank()) return
            _clipboardEvents.tryEmit(ClipboardEvent("Scruple Cosign Code", code, sensitive = false))
            postToast("Copied cosign code")
        }

        override fun onMultisigShareCosignQrCode() {
            val code = _coinsLocal.value.multisig.cosignSheet.qrPayload
            if (code.isBlank()) return
            _shareEvents.tryEmit(
                ShareTextEvent(
                    subject = "Scruple Vault Cosign Request",
                    text = code,
                    chooserTitle = "Share Cosign Code",
                ),
            )
        }

        override fun onMultisigRotateReceiveAddress(vault: MultisigVaultUi) {
            if (!vault.isRotating) return
            val nextEven = vault.activeReceiveIndex + 2
            if (nextEven >= vault.poolSize) {
                postToast("Reached end of this vault's address pool")
                return
            }
            viewModelScope.launch(ioDispatcher) {
                container.walletRepository.advanceVaultReceiveIndex(vault.id, nextEven).fold(
                    onSuccess = { postToast("Switched to fresh receive address #$nextEven") },
                    onFailure = { err -> postToast(err.message ?: "Could not rotate address") },
                )
            }
        }

        override fun onMultisigShareVaultBackupJson(vault: MultisigVaultUi) {
            val saved = container.walletRepository.state.value.activeWallet
                ?.multisigVaults
                ?.firstOrNull { it.id.equals(vault.id, ignoreCase = true) }
                ?: return
            container.walletRepository.exportVaultBackupJson(saved).fold(
                onSuccess = { json ->
                    _shareEvents.tryEmit(
                        ShareTextEvent(
                            subject = "${saved.name}.scruple-vault.json",
                            text = json,
                            chooserTitle = "Save Public Vault Config Backup (.json)",
                        ),
                    )
                },
                onFailure = { err -> postToast(err.message ?: "Could not export vault config") },
            )
        }

        override fun onMultisigCopyVaultBackupJson(vault: MultisigVaultUi) {
            val saved = container.walletRepository.state.value.activeWallet
                ?.multisigVaults
                ?.firstOrNull { it.id.equals(vault.id, ignoreCase = true) }
                ?: return
            container.walletRepository.exportVaultBackupJson(saved).fold(
                onSuccess = { json ->
                    _clipboardEvents.tryEmit(
                        ClipboardEvent(
                            label = "Scruple Vault Config Backup",
                            text = json,
                            sensitive = false,
                        ),
                    )
                    postToast("Public vault config copied (zero secrets)")
                },
                onFailure = { err -> postToast(err.message ?: "Could not copy vault config") },
            )
        }

        override fun onMultisigOpenVaultTxDetail(txidHex: String) {
            val activeVault = coinsUiState.value.multisig.activeVault ?: return
            val snap = vaultBalancesCache.value[activeVault.id]
            val entry = snap?.recentActivity?.firstOrNull { it.txid.equals(txidHex, ignoreCase = true) }
            if (entry != null) {
                val network = container.walletRepository.state.value.activeNetwork
                val kind = entry.direction.toHistoryKind()
                val walletInputs = entry.walletInputs.map { inp ->
                    TxIoItemUi(
                        idLabel = "${inp.outpoint.height}:${inp.outpoint.txIndex}:${inp.outpoint.outIndex}",
                        addressOrHash = formatHashAsMultisigOrRaw(network, inp.addrHash),
                        amountGrains = inp.amount,
                    )
                }
                val walletOutputs = entry.walletOutputs.map { out ->
                    TxIoItemUi(
                        idLabel = "#${out.outIndex}",
                        addressOrHash = formatHashAsMultisigOrRaw(network, out.addrHash),
                        amountGrains = out.amount,
                    )
                }
                val externalOutputs = entry.externalOutputs.map { out ->
                    TxIoItemUi(
                        idLabel = "#${out.outIndex}",
                        addressOrHash = runCatching {
                            AddressCodec.formatBech32m(
                                network,
                                ScrupleConstants.ADDR_VERSION_SQISIGN_L1,
                                HexCodec.decodeStrict(out.addrHash),
                            )
                        }.getOrDefault(out.addrHash),
                        amountGrains = out.amount,
                    )
                }
                val confirmed = entry.blockHeight != null && entry.confirmations > 0L
                val amountGrains = when (kind) {
                    WalletHistoryKind.SENT -> externalOutputs.sumOf { it.amountGrains }.takeIf { it > 0L } ?: kotlin.math.abs(entry.amount)
                    WalletHistoryKind.RECEIVED, WalletHistoryKind.MINED -> entry.amount.coerceAtLeast(0L)
                    WalletHistoryKind.SELF_TRANSFER -> walletOutputs.sumOf { it.amountGrains }
                }
                _coinsLocal.update {
                    it.copy(
                        selectedTxDetail = TxDetailUi(
                            txidHex = entry.txid,
                            kind = kind,
                            amountGrains = amountGrains,
                            netAmountGrains = entry.amount,
                            feeGrains = entry.fee,
                            bytes = entry.rawHex.length / 2,
                            confirmed = confirmed,
                            blockHeight = entry.blockHeight,
                            confirmations = entry.confirmations,
                            timestampLabel = formatTimestamp(entry.timestamp),
                            isCoinbase = entry.coinbase,
                            walletInputs = walletInputs,
                            walletOutputs = walletOutputs,
                            externalOutputs = externalOutputs,
                            rawHex = entry.rawHex,
                            canBumpFee = false,
                        ),
                    )
                }
            } else {
                onOpenTxDetail(txidHex)
            }
        }

        override fun onMultisigOpenRestoreSheet() {
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        recoverySheet = VaultRecoverySheetUi(visible = true),
                    ),
                )
            }
        }

        override fun onMultisigDismissRestoreSheet() {
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        recoverySheet = VaultRecoverySheetUi(visible = false),
                    ),
                )
            }
        }

        override fun onMultisigRestoreModeChanged(mode: VaultRecoveryMode) {
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        recoverySheet = it.multisig.recoverySheet.copy(mode = mode, errorMessage = null),
                    ),
                )
            }
        }

        override fun onMultisigRestoreConfigJsonChanged(value: String) {
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        recoverySheet = it.multisig.recoverySheet.copy(configJsonInput = value, errorMessage = null),
                    ),
                )
            }
        }

        override fun onMultisigRestoreFromConfigJson() {
            val raw = _coinsLocal.value.multisig.recoverySheet.configJsonInput.trim()
            if (raw.isEmpty()) {
                _coinsLocal.update {
                    it.copy(
                        multisig = it.multisig.copy(
                            recoverySheet = it.multisig.recoverySheet.copy(
                                errorMessage = "Paste your .scruple-vault.json backup content first.",
                            ),
                        ),
                    )
                }
                return
            }
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        recoverySheet = it.multisig.recoverySheet.copy(
                            isBusy = true,
                            busyLabel = "Verifying vault config…",
                            errorMessage = null,
                        ),
                    ),
                )
            }
            viewModelScope.launch(ioDispatcher) {
                container.walletRepository.importVaultBackupJson(raw).fold(
                    onSuccess = { saved ->
                        vaultConfigs[saved.id] = saved.toMultisigConfig()
                        _coinsLocal.update { cur ->
                            cur.copy(
                                activeSegment = CoinsSegment.MULTISIG,
                                multisig = cur.multisig.copy(
                                    activeVault = mapSavedVaultToUi(
                                        saved = saved,
                                        network = container.walletRepository.state.value.activeNetwork,
                                        ownedPubkeyHexes = ownedPubkeyHexSet(),
                                        balanceEntry = vaultBalancesCache.value[saved.id],
                                    ),
                                    recoverySheet = VaultRecoverySheetUi(visible = false),
                                ),
                                statusBanner = "Restored vault '${saved.name}' from config backup ✓",
                                statusIsError = false,
                            )
                        }
                        postToast("Restored '${saved.name}'!")
                        refreshAllMultisigVaultBalances(targetVaultId = saved.id)
                    },
                    onFailure = { err ->
                        _coinsLocal.update {
                            it.copy(
                                multisig = it.multisig.copy(
                                    recoverySheet = it.multisig.recoverySheet.copy(
                                        isBusy = false,
                                        busyLabel = "",
                                        errorMessage = err.message ?: "Invalid vault config backup",
                                    ),
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onMultisigRestoreSeedNameChanged(value: String) {
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        recoverySheet = it.multisig.recoverySheet.copy(seedVaultName = value, errorMessage = null),
                    ),
                )
            }
        }

        override fun onMultisigRestoreSeedPolicyChanged(threshold: Int, total: Int) {
            val cleanTotal = total.coerceIn(2, ScrupleConstants.MAX_MULTISIG_KEYS)
            val cleanThreshold = threshold.coerceIn(1, cleanTotal)
            _coinsLocal.update { cur ->
                val prev = cur.multisig.recoverySheet.seedPhrases
                val resized = List(cleanTotal) { idx -> prev.getOrElse(idx) { "" } }
                cur.copy(
                    multisig = cur.multisig.copy(
                        recoverySheet = cur.multisig.recoverySheet.copy(
                            seedThreshold = cleanThreshold,
                            seedTotal = cleanTotal,
                            seedPhrases = resized,
                            errorMessage = null,
                        ),
                    ),
                )
            }
        }

        override fun onMultisigRestoreIncludePhoneChanged(include: Boolean) {
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        recoverySheet = it.multisig.recoverySheet.copy(includeLocalPhoneSeed = include, errorMessage = null),
                    ),
                )
            }
        }

        override fun onMultisigRestoreSeedPhraseChanged(index: Int, value: String) {
            _coinsLocal.update { cur ->
                val list = cur.multisig.recoverySheet.seedPhrases.toMutableList()
                if (index in list.indices) list[index] = value
                cur.copy(
                    multisig = cur.multisig.copy(
                        recoverySheet = cur.multisig.recoverySheet.copy(seedPhrases = list, errorMessage = null),
                    ),
                )
            }
        }

        override fun onMultisigRestoreFromAllSeeds() {
            val rec = _coinsLocal.value.multisig.recoverySheet
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        recoverySheet = rec.copy(
                            isBusy = true,
                            busyLabel = "Deriving deterministic keys & scanning node…",
                            errorMessage = null,
                        ),
                    ),
                )
            }
            viewModelScope.launch(defaultDispatcher) {
                val localPhrase = if (rec.includeLocalPhoneSeed) {
                    container.walletRepository.getLocalRecoveryMnemonicOrNull()
                } else {
                    null
                }
                if (rec.includeLocalPhoneSeed && localPhrase.isNullOrBlank()) {
                    _coinsLocal.update {
                        it.copy(
                            multisig = it.multisig.copy(
                                recoverySheet = it.multisig.recoverySheet.copy(
                                    isBusy = false,
                                    busyLabel = "",
                                    errorMessage = "This phone wallet has no stored recovery phrase — uncheck 'Use this phone wallet' and enter all phrases.",
                                ),
                            ),
                        )
                    }
                    return@launch
                }
                val triples = ArrayList<Triple<String, CosignerRole, String>>(rec.seedTotal)
                for (i in 0 until rec.seedTotal) {
                    val role = when (i) {
                        0 -> CosignerRole.PHONE
                        1 -> CosignerRole.DESKTOP
                        2 -> CosignerRole.OFFLINE_BACKUP
                        else -> CosignerRole.OTHER
                    }
                    val label = role.displayName
                    val phrase = if (i == 0 && rec.includeLocalPhoneSeed) {
                        localPhrase!!
                    } else {
                        rec.seedPhrases.getOrElse(i) { "" }.trim()
                    }
                    if (phrase.isEmpty()) {
                        _coinsLocal.update {
                            it.copy(
                                multisig = it.multisig.copy(
                                    recoverySheet = it.multisig.recoverySheet.copy(
                                        isBusy = false,
                                        busyLabel = "",
                                        errorMessage = "Enter the 24-word seed phrase for cosigner #${i + 1} ($label).",
                                    ),
                                ),
                            )
                        }
                        return@launch
                    }
                    triples.add(Triple(label, role, phrase))
                }
                container.walletRepository.recoverVaultFromAllMnemonics(
                    name = rec.seedVaultName.ifBlank { "Recovered Vault" },
                    threshold = rec.seedThreshold,
                    account = 0L,
                    cosignerPhrases = triples,
                ).fold(
                    onSuccess = { (saved, _, usedCount) ->
                        vaultConfigs[saved.id] = saved.toMultisigConfig()
                        _coinsLocal.update { cur ->
                            cur.copy(
                                activeSegment = CoinsSegment.MULTISIG,
                                multisig = cur.multisig.copy(
                                    activeVault = mapSavedVaultToUi(
                                        saved = saved,
                                        network = container.walletRepository.state.value.activeNetwork,
                                        ownedPubkeyHexes = ownedPubkeyHexSet(),
                                        balanceEntry = vaultBalancesCache.value[saved.id],
                                    ),
                                    recoverySheet = VaultRecoverySheetUi(visible = false),
                                ),
                                statusBanner = "Recovered '${saved.name}' ($usedCount used address${if (usedCount == 1) "" else "es"} found)",
                                statusIsError = false,
                            )
                        }
                        postToast("Recovered '${saved.name}' from seed phrases!")
                        refreshAllMultisigVaultBalances(targetVaultId = saved.id)
                    },
                    onFailure = { err ->
                        _coinsLocal.update {
                            it.copy(
                                multisig = it.multisig.copy(
                                    recoverySheet = it.multisig.recoverySheet.copy(
                                        isBusy = false,
                                        busyLabel = "",
                                        errorMessage = err.message ?: "Failed to recover vault from seed phrases",
                                    ),
                                ),
                            )
                        }
                    },
                )
            }
        }

        override fun onMultisigToggleEmergencyPaperSign() {
            _coinsLocal.update { cur ->
                val next = !cur.multisig.cosignSheet.showEmergencyPaperSign
                cur.copy(
                    multisig = cur.multisig.copy(
                        cosignSheet = cur.multisig.cosignSheet.copy(
                            showEmergencyPaperSign = next,
                            emergencyPaperPhrase = if (next) cur.multisig.cosignSheet.emergencyPaperPhrase else "",
                            errorMessage = null,
                        ),
                    ),
                )
            }
        }

        override fun onMultisigEmergencyPaperPhraseChanged(value: String) {
            _coinsLocal.update { cur ->
                cur.copy(
                    multisig = cur.multisig.copy(
                        cosignSheet = cur.multisig.cosignSheet.copy(
                            emergencyPaperPhrase = value,
                            errorMessage = null,
                        ),
                    ),
                )
            }
        }

        override fun onMultisigSignWithEmergencyPaper() {
            val partial = resolveCurrentPartialTx() ?: return
            val sheet = _coinsLocal.value.multisig.cosignSheet
            val phrase = sheet.emergencyPaperPhrase.trim()
            val vaultId = sheet.matchedVaultId ?: coinsUiState.value.multisig.activeVault?.id
            val vault = container.walletRepository.state.value.activeWallet
                ?.multisigVaults
                ?.firstOrNull { it.id.equals(vaultId, ignoreCase = true) }
            if (vault == null) {
                _coinsLocal.update {
                    it.copy(
                        multisig = it.multisig.copy(
                            cosignSheet = it.multisig.cosignSheet.copy(
                                errorMessage = "Save or restore this vault first so Paper Backup indices can be matched.",
                            ),
                        ),
                    )
                }
                return
            }
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        cosignSheet = it.multisig.cosignSheet.copy(
                            isBusy = true,
                            busyLabel = "Signing with Paper Backup in RAM…",
                            errorMessage = null,
                        ),
                    ),
                )
            }
            viewModelScope.launch(defaultDispatcher) {
                container.walletRepository.signPartialTxWithEphemeralMnemonic(partial, phrase, vault).fold(
                    onSuccess = { (signed, added) ->
                        _coinsLocal.update { cur ->
                            cur.copy(
                                multisig = cur.multisig.copy(
                                    cosignSheet = cur.multisig.cosignSheet.copy(
                                        emergencyPaperPhrase = "",
                                    ),
                                ),
                            )
                        }
                        applyParsedPartialTx(
                            partial = signed,
                            encodedJson = container.walletRepository.encodePartialTxJson(signed),
                            openCosignSheet = true,
                        )
                        postToast(
                            if (added > 0) "Signed with Paper Backup ($added sig) & erased from RAM ✓"
                            else "Paper Backup already signed this spend",
                        )
                    },
                    onFailure = { err ->
                        _coinsLocal.update {
                            it.copy(
                                multisig = it.multisig.copy(
                                    cosignSheet = it.multisig.cosignSheet.copy(
                                        isBusy = false,
                                        busyLabel = "",
                                        errorMessage = err.message ?: "Paper Backup signing failed",
                                    ),
                                ),
                            )
                        }
                    },
                )
            }
        }
    }

    // -----------------------------------------------------------------------
    // MinerActions Implementation
    // -----------------------------------------------------------------------

    val minerActions: MinerActions = MinerActions(
        onSelectTargetMode = { targetMode ->
            if (!container.minerRepository.isActive) {
                viewModelScope.launch(ioDispatcher) {
                    container.minerRepository.setMiningTargetMode(targetMode)
                }
            }
        },
        onStartContinuous = { startSoloMining(MiningMode.CONTINUOUS) },
        onStartSingleBlock = { startSoloMining(MiningMode.SINGLE_BLOCK) },
        onStartPoolMining = { startPoolMining() },
        onStop = {
            val wasPool = container.minerRepository.telemetry.value.isPoolMode
            container.minerRepository.stopMining()
            postToast(if (wasPool) "Pool mining stopped" else "Solo mining stopped")
        },
        onPause = {
            container.minerRepository.pauseMining()
        },
        onResume = {
            container.minerRepository.resumeMining()
        },
        onThreadsChanged = { threads ->
            val clamped = threads.coerceIn(1, MinerConfig.maxThreads())
            updateMinerPreferencesSerialized { it.copy(threads = clamped) }
        },
        onFullMemoryChanged = { enabled ->
            val allowed = !enabled || (memoryAssessment?.fullMemorySupported != false)
            if (!allowed) {
                postToast(memoryAssessment?.warningReason ?: "Device requires >= 6 GB RAM for Full-Memory RandomX")
            } else {
                updateMinerPreferencesSerialized { it.copy(fullMemory = enabled) }
            }
        },
        onRequireChargingChanged = { enabled ->
            updateMinerPreferencesSerialized { it.copy(chargingOnly = enabled) }
        },
        onPauseOnThermalChanged = { enabled ->
            updateMinerPreferencesSerialized { it.copy(pauseOnThermal = enabled) }
        },
        onCopyPayoutAddress = { address ->
            _clipboardEvents.tryEmit(ClipboardEvent("Mining Payout Address", address, sensitive = false))
            postToast("Mining payout address copied")
        },
        onOpenWallet = {
            _selectedDestination.value = ScrupleDestination.WALLET
            val repoState = container.walletRepository.state.value
            if (repoState.wallets.isEmpty()) {
                walletActions.onOpenSheet(WalletSheetMode.CREATE)
            } else if (!repoState.isUnlocked) {
                val walletsUi = walletUiState.value.wallets
                val target = walletsUi.firstOrNull { it.isActive && it.isEncrypted }
                    ?: walletsUi.firstOrNull { it.isEncrypted }
                    ?: walletsUi.firstOrNull { it.isActive }
                    ?: walletsUi.firstOrNull()
                if (target != null && !target.isEncrypted) {
                    walletActions.onSelectWallet(target)
                } else {
                    _walletLocal.update {
                        it.copy(
                            activeSheet = WalletSheetMode.UNLOCK,
                            onboarding = WalletOnboardingUiState(unlockTarget = target),
                        )
                    }
                }
            }
        },
        onSelectPool = { poolId ->
            if (!container.minerRepository.isActive) {
                viewModelScope.launch(ioDispatcher) {
                    container.minerRepository.selectActivePool(poolId).onFailure { err ->
                        postToast(err.message ?: "Failed to select pool")
                    }
                }
            }
        },
        onOpenAddPool = {
            _poolLocal.update { cur ->
                cur.copy(
                    editorOpen = true,
                    editingPoolId = null,
                    draftName = "",
                    draftUrl = "",
                    draftWorker = PoolProtocol.DEFAULT_WORKER_NAME,
                    draftCustomAddress = "",
                )
            }
        },
        onOpenEditPool = { poolId ->
            val existing = settingsState.value.poolProfiles.firstOrNull { it.id == poolId }
            if (existing != null) {
                _poolLocal.update { cur ->
                    cur.copy(
                        editorOpen = true,
                        editingPoolId = existing.id,
                        draftName = existing.name,
                        draftUrl = existing.url,
                        draftWorker = existing.worker.ifBlank { PoolProtocol.DEFAULT_WORKER_NAME },
                        draftCustomAddress = existing.customAddress,
                    )
                }
            }
        },
        onCancelPoolEditor = {
            _poolLocal.update { cur -> cur.copy(editorOpen = false, editingPoolId = null) }
        },
        onPoolDraftChanged = { name, url, worker, customAddress ->
            _poolLocal.update { cur ->
                cur.copy(
                    draftName = name,
                    draftUrl = url,
                    draftWorker = worker,
                    draftCustomAddress = customAddress,
                )
            }
        },
        onSavePoolProfile = {
            val local = _poolLocal.value
            val profile = SavedPoolProfile(
                id = local.editingPoolId ?: UUID.randomUUID().toString(),
                name = local.draftName,
                url = local.draftUrl,
                worker = local.draftWorker,
                customAddress = local.draftCustomAddress,
            )
            viewModelScope.launch(ioDispatcher) {
                container.minerRepository.savePoolProfile(profile, selectAsActive = true).fold(
                    onSuccess = { saved ->
                        _poolLocal.update { cur -> cur.copy(editorOpen = false, editingPoolId = null) }
                        postToast("Saved pool '${saved.name}'")
                    },
                    onFailure = { err ->
                        postToast(err.message ?: "Failed to save pool profile")
                    },
                )
            }
        },
        onRemovePoolProfile = { poolId ->
            if (!container.minerRepository.isActive) {
                viewModelScope.launch(ioDispatcher) {
                    container.minerRepository.removePoolProfile(poolId).fold(
                        onSuccess = {
                            _poolLocal.update { cur ->
                                if (cur.editingPoolId == poolId) {
                                    cur.copy(editorOpen = false, editingPoolId = null)
                                } else {
                                    cur
                                }
                            }
                            postToast("Removed pool profile")
                        },
                        onFailure = { err ->
                            postToast(err.message ?: "Failed to remove pool profile")
                        },
                    )
                }
            }
        },
        onRefreshPoolStats = {
            val settings = settingsState.value
            val selected = settings.poolProfiles.firstOrNull { it.id == settings.activePoolId }
                ?: settings.poolProfiles.firstOrNull()
            if (selected != null) {
                val tel = container.minerRepository.telemetry.value
                val includeWallet = (tel.isPoolMode && tel.status.isRunningOrPaused) ||
                    _poolLocal.value.walletStatsOptInUrl == selected.url
                viewModelScope.launch(ioDispatcher) {
                    container.minerRepository.refreshPoolStats(
                        profile = selected,
                        includeWalletAddress = includeWallet,
                        expectedNetwork = container.walletRepository.state.value.activeNetwork,
                    ).onFailure { err ->
                        postToast(err.message ?: "Failed to refresh pool stats")
                    }
                }
            }
        },
        onLoadWalletPoolStats = {
            val settings = settingsState.value
            val selected = settings.poolProfiles.firstOrNull { it.id == settings.activePoolId }
                ?: settings.poolProfiles.firstOrNull()
            if (selected != null && !selected.isUnencryptedRemote) {
                _poolLocal.update { it.copy(walletStatsOptInUrl = selected.url) }
                viewModelScope.launch(ioDispatcher) {
                    container.minerRepository.refreshPoolStats(
                        profile = selected,
                        includeWalletAddress = true,
                        expectedNetwork = container.walletRepository.state.value.activeNetwork,
                    ).onFailure { err ->
                        postToast(err.message ?: "Failed to load wallet pool stats")
                    }
                }
            }
        },
        onOpenPoolsDirectory = {
            _openUrlEvents.tryEmit(PoolProtocol.POOLS_DIRECTORY_URL)
        },
        onRefreshPoolDirectory = {
            val activeNet = container.walletRepository.state.value.activeNetwork
            if (activeNet != Network.MAINNET) {
                postToast("Live pool directory is available on Mainnet only")
            } else {
                viewModelScope.launch(ioDispatcher) {
                    container.minerRepository.refreshPoolDirectory(activeNet).onFailure { err ->
                        postToast(err.message ?: "Failed to refresh pool directory")
                    }
                }
            }
        },
        onPickDecentralizedPool = {
            val activeNet = container.walletRepository.state.value.activeNetwork
            if (activeNet != Network.MAINNET) {
                postToast("Live pool directory is available on Mainnet only")
            } else if (!container.minerRepository.isActive) {
                viewModelScope.launch(ioDispatcher) {
                    container.minerRepository.pickAndSelectDecentralizedPool().fold(
                        onSuccess = { saved ->
                            postToast("Selected decentralized pool '${saved.name}'")
                        },
                        onFailure = { err ->
                            postToast(err.message ?: "No decentralized pool available")
                        },
                    )
                }
            }
        },
        onSyncRecommendedPools = {
            val activeNet = container.walletRepository.state.value.activeNetwork
            if (activeNet != Network.MAINNET) {
                postToast("Live pool directory is available on Mainnet only")
            } else if (!container.minerRepository.isActive) {
                viewModelScope.launch(ioDispatcher) {
                    container.minerRepository.syncRecommendedDirectoryPools().fold(
                        onSuccess = { added ->
                            postToast(
                                if (added > 0) "Added $added recommended pool(s) to Saved Pools"
                                else "All recommended pools are already saved",
                            )
                        },
                        onFailure = { err ->
                            postToast(err.message ?: "Failed to sync recommended pools")
                        },
                    )
                }
            }
        },
        onToggleDirectoryUnder25Filter = { under25Only ->
            _poolLocal.update { it.copy(directoryFilterUnder25Only = under25Only) }
        },
        onUseDirectoryPool = { entryId ->
            if (container.walletRepository.state.value.activeNetwork == Network.MAINNET &&
                !container.minerRepository.isActive
            ) {
                val entry = container.minerRepository.poolDirectory.value?.pools
                    ?.firstOrNull { it.id == entryId }
                if (entry != null) {
                    viewModelScope.launch(ioDispatcher) {
                        container.minerRepository.saveDirectoryPool(entry, selectAsActive = true).fold(
                            onSuccess = { saved -> postToast("Switched active pool to '${saved.name}'") },
                            onFailure = { err -> postToast(err.message ?: "Failed to select pool") },
                        )
                    }
                }
            }
        },
        onSaveDirectoryPool = { entryId ->
            if (container.walletRepository.state.value.activeNetwork == Network.MAINNET &&
                !container.minerRepository.isActive
            ) {
                val entry = container.minerRepository.poolDirectory.value?.pools
                    ?.firstOrNull { it.id == entryId }
                if (entry != null) {
                    viewModelScope.launch(ioDispatcher) {
                        container.minerRepository.saveDirectoryPool(entry, selectAsActive = false).fold(
                            onSuccess = { saved -> postToast("Saved pool '${saved.name}'") },
                            onFailure = { err -> postToast(err.message ?: "Failed to save pool") },
                        )
                    }
                }
            }
        },
    )

    // -----------------------------------------------------------------------
    // NodeActions Implementation
    // -----------------------------------------------------------------------

    val nodeActions: NodeActions = NodeActions(
        onSelectNetwork = { badge ->
            selectNetwork(badge.toNetworkType())
        },
        onSelectTab = { tab ->
            _nodeLocal.update { it.copy(selectedTab = tab) }
        },
        onSyncNow = {
            _nodeLocal.update { it.copy(isSyncingNow = true) }
            viewModelScope.launch(ioDispatcher) {
                val res = container.nodeManager.syncNow()
                if ((res.isSuccess || container.nodeManager.state.value.electrumFallbackActive) &&
                    container.walletRepository.state.value.isUnlocked
                ) {
                    container.walletRepository.syncWallet()
                }
                _nodeLocal.update { it.copy(isSyncingNow = false) }
                res.onFailure { err ->
                    if (!container.nodeManager.state.value.electrumFallbackActive) {
                        postToast(err.message ?: "Node sync failed")
                    }
                }
            }
        },
        onSwitchProfile = { profileId ->
            viewModelScope.launch(ioDispatcher) {
                container.nodeManager.setActiveProfile(profileId).fold(
                    onSuccess = { profile ->
                        _nodeLocal.update { it.copy(isSyncingNow = true, testConnectionResult = null) }
                        container.nodeManager.syncNow()
                        if (container.walletRepository.state.value.isUnlocked) {
                            container.walletRepository.syncWallet()
                        }
                        _nodeLocal.update { it.copy(isSyncingNow = false) }
                        postToast("Switched node to '${profile.name}'")
                    },
                    onFailure = { postToast(it.message ?: "Failed to switch node profile") },
                )
            }
        },
        onSaveProfile = { draft ->
            val profile = runCatching { draftToNodeProfile(draft) }.getOrElse { err ->
                postToast(err.message ?: "Invalid node profile")
                return@NodeActions
            }
            viewModelScope.launch(ioDispatcher) {
                container.nodeManager.addOrUpdateProfile(profile, activate = true)
                _nodeLocal.update { it.copy(isSyncingNow = true, testConnectionResult = null) }
                container.nodeManager.syncNow()
                if (container.walletRepository.state.value.isUnlocked) {
                    container.walletRepository.syncWallet()
                }
                _nodeLocal.update { it.copy(isSyncingNow = false) }
                postToast("Saved node '${profile.name}'")
            }
        },
        onDeleteProfile = { profileId ->
            viewModelScope.launch(ioDispatcher) {
                container.nodeManager.removeProfile(profileId)
                postToast("Removed node profile")
            }
        },
        onTestProfile = { draft ->
            if (draft.isEmbedded) {
                val netName = draft.network.displayName
                val port = draft.network.defaultRpcPort
                _nodeLocal.update {
                    it.copy(
                        isTestingConnection = false,
                        testConnectionResult = "On-Phone $netName node runs locally in-app (auto-managed 127.0.0.1:$port)",
                    )
                }
                return@NodeActions
            }
            val candidate = runCatching { draftToNodeProfile(draft) }.getOrElse { err ->
                _nodeLocal.update {
                    it.copy(isTestingConnection = false, testConnectionResult = "Error: ${err.message}")
                }
                return@NodeActions
            }
            _nodeLocal.update { it.copy(isTestingConnection = true, testConnectionResult = null) }
            viewModelScope.launch(ioDispatcher) {
                container.nodeManager.testConnection(candidate).fold(
                    onSuccess = { (info, latencyMs) ->
                        val net = info.network.ifBlank { candidate.network.rpcName }.uppercase(Locale.US)
                        _nodeLocal.update {
                            it.copy(
                                isTestingConnection = false,
                                testConnectionResult = "Connected · #$net height #${info.height} · ${latencyMs} ms",
                            )
                        }
                    },
                    onFailure = { err ->
                        _nodeLocal.update {
                            it.copy(
                                isTestingConnection = false,
                                testConnectionResult = "Failed: ${err.message ?: "Unreachable"}",
                            )
                        }
                    },
                )
            }
        },
        onAddPeer = { peerAddr ->
            val trimmed = peerAddr.trim()
            if (trimmed.isBlank()) return@NodeActions
            viewModelScope.launch(ioDispatcher) {
                container.nodeManager.addPeer(trimmed).fold(
                    onSuccess = { postToast("Connected peer ${it.peer}") },
                    onFailure = { postToast(it.message ?: "Failed to add peer") },
                )
            }
        },
        onUnbanPeer = { ip ->
            viewModelScope.launch(ioDispatcher) {
                container.nodeManager.unbanPeer(ip).fold(
                    onSuccess = { postToast("Unbanned $ip") },
                    onFailure = { postToast(it.message ?: "Failed to unban $ip") },
                )
            }
        },
        onThemeChanged = { option ->
            val mode = when (option) {
                ThemeOption.DARK -> ThemeMode.DARK
                ThemeOption.LIGHT -> ThemeMode.LIGHT
                ThemeOption.SYSTEM -> ThemeMode.SYSTEM
            }
            viewModelScope.launch(ioDispatcher) {
                container.settingsRepository.setThemeMode(mode)
            }
        },
        onScreenCaptureProtectionChanged = { enabled ->
            _screenCaptureProtection.value = enabled
            postToast(if (enabled) "Screen-capture protection enabled" else "Screen-capture protection disabled")
        },
        onRestartEmbeddedNode = {
            _nodeLocal.update { it.copy(isSyncingNow = true) }
            viewModelScope.launch(ioDispatcher) {
                val res = container.nodeManager.restartEmbeddedNode()
                if ((res.isSuccess || container.nodeManager.state.value.electrumFallbackActive) &&
                    container.walletRepository.state.value.isUnlocked
                ) {
                    container.walletRepository.syncWallet()
                }
                _nodeLocal.update { it.copy(isSyncingNow = false) }
                res.fold(
                    onSuccess = { postToast("On-phone node restarted") },
                    onFailure = { err -> postToast(err.message ?: "Failed to restart on-phone node") },
                )
            }
        },
        onElectrumFallbackChanged = { enabled ->
            viewModelScope.launch(ioDispatcher) {
                container.nodeManager.setElectrumFallbackEnabled(enabled)
                val syncRes = container.nodeManager.syncNow()
                if ((syncRes.isSuccess || container.nodeManager.state.value.electrumFallbackActive) &&
                    container.walletRepository.state.value.isUnlocked
                ) {
                    container.walletRepository.syncWallet()
                }
                postToast(
                    if (enabled) {
                        "Electrum fast-sync fallback enabled"
                    } else {
                        "Electrum fast-sync fallback disabled (local node only)"
                    },
                )
            }
        },
    )

    private fun hasWalletRpcClient(): Boolean =
        container.nodeManager.activeWalletClient.value != null ||
            container.nodeManager.activeClient.value != null

    // -----------------------------------------------------------------------
    // Internal Orchestration Helpers
    // -----------------------------------------------------------------------

    private fun selectNetwork(networkType: NetworkType) {
        viewModelScope.launch(ioDispatcher) {
            val nodeState = container.nodeManager.state.value
            val currentActive = nodeState.activeProfile
            val existing = if (currentActive?.network == networkType) {
                currentActive
            } else {
                nodeState.profiles.firstOrNull { it.network == networkType }
            }

            if (existing != null) {
                if (currentActive?.id != existing.id) {
                    container.nodeManager.setActiveProfile(existing.id)
                }
            } else {
                container.nodeManager.addOrUpdateProfile(
                    profile = NodeProfile.defaultLocalhost(networkType),
                    activate = true,
                )
            }

            applyNetworkTransition(networkType.toCoreNetwork(), clearChainData = true)
            postToast("Switched to ${networkType.toDisplayName()}")

            _nodeLocal.update { it.copy(isSyncingNow = true, testConnectionResult = null) }
            val syncRes = container.nodeManager.syncNow()
            if (syncRes.isSuccess && container.walletRepository.state.value.isUnlocked) {
                container.walletRepository.syncWallet()
            }
            _nodeLocal.update { it.copy(isSyncingNow = false) }
        }
    }

    private suspend fun applyNetworkTransition(network: Network, clearChainData: Boolean) {
        networkTransitionMutex.withLock {
            val changed = lastAppliedNetwork != network
            lastAppliedNetwork = network
            if (changed && clearChainData) {
                lastSyncedTipHeight = -1L
                vaultUtxosCache.clear()
                vaultBalancesCache.value = emptyMap()
            }
            if (network != Network.MAINNET) {
                container.minerRepository.clearPoolDirectoryCache()
            }

            withContext(ioDispatcher) {
                container.walletRepository.onNetworkChanged(
                    network = network,
                    clearChainData = changed && clearChainData,
                )
            }

            if (changed && clearChainData) {
                _coinsLocal.update { cur ->
                    cur.copy(
                        selectedUtxoKeys = emptySet(),
                        selectedTxDetail = null,
                    )
                }
            }

            if (container.walletRepository.state.value.isUnlocked) {
                refreshFallbackMiningPayout()
            } else {
                _fallbackPayout.value = null
            }

            if (_walletLocal.value.activeSheet == WalletSheetMode.SEND) {
                if (changed && clearChainData) {
                    _walletLocal.update { it.copy(sendPreview = null, sendShowConfirm = false) }
                }
                scheduleSendPreview()
            }
        }
    }

    private fun updateMinerPreferencesSerialized(transform: (MinerPreferences) -> MinerPreferences) {
        viewModelScope.launch(ioDispatcher) {
            minerPrefsMutex.withLock {
                container.minerRepository.updatePreferences(transform)
            }
        }
    }

    private fun startSoloMining(mode: MiningMode) {
        _requestNotificationPermissionEvents.tryEmit(Unit)
        viewModelScope.launch(ioDispatcher) {
            container.minerRepository.startMining(mode = mode).fold(
                onSuccess = { cfg ->
                    val label = if (cfg.mode == MiningMode.SINGLE_BLOCK) "1-block solo mining" else "Solo mining"
                    postToast("$label started (${cfg.threads} thread${if (cfg.threads == 1) "" else "s"})")
                },
                onFailure = { err ->
                    postToast(err.message ?: "Failed to start solo mining")
                },
            )
        }
    }

    private fun startPoolMining() {
        _requestNotificationPermissionEvents.tryEmit(Unit)
        viewModelScope.launch(ioDispatcher) {
            container.minerRepository.setMiningTargetMode(MiningTargetMode.POOL)
            container.minerRepository.startPoolMining().fold(
                onSuccess = { cfg ->
                    postToast("Pool mining started (${cfg.threads} thread${if (cfg.threads == 1) "" else "s"})")
                },
                onFailure = { err ->
                    postToast(err.message ?: "Failed to start pool mining")
                },
            )
        }
    }

    private fun openSendSheet(prefillRecipient: String?, enableCoinControl: Boolean) {
        val presets = container.walletRepository.state.value.feePresets
        val defaultRate = presets.normal.coerceAtLeast(ScrupleConstants.MIN_RELAY_FEE_PER_BYTE)
        _walletLocal.update { cur ->
            cur.copy(
                activeSheet = WalletSheetMode.SEND,
                sendRecipient = prefillRecipient ?: cur.sendRecipient,
                sendFeeRateGrPerByte = defaultRate,
                sendCustomFeeText = defaultRate.toString(),
                sendUseCoinControl = enableCoinControl || (cur.sendUseCoinControl && _coinsLocal.value.selectedUtxoKeys.isNotEmpty()),
                sendShowConfirm = false,
                sendPreviewError = null,
            )
        }
        scheduleSendPreview()
    }

    private fun openReceiveSheet() {
        val repo = container.walletRepository.state.value
        val nextUnusedReceive = repo.addresses.firstOrNull { !it.isChange && !it.isUsed }
            ?: repo.addresses.lastOrNull { !it.isChange }
            ?: repo.addresses.firstOrNull()
        _walletLocal.update {
            it.copy(
                activeSheet = WalletSheetMode.RECEIVE,
                receiveSelectedLegacyAddress = nextUnusedReceive?.legacyAddress,
                receiveLabelInput = nextUnusedReceive?.label.orEmpty(),
            )
        }
    }

    private fun scheduleSendPreview() {
        previewJob?.cancel()
        val local = _walletLocal.value
        val recipient = local.sendRecipient.trim()
        val network = container.walletRepository.state.value.activeNetwork
        if (recipient.isEmpty()) {
            _walletLocal.update { it.copy(sendPreview = null, sendPreviewError = null) }
            return
        }
        val parsedRecipient = runCatching { AddressCodec.parseAddressForNetwork(recipient, network) }
        if (parsedRecipient.isFailure) {
            _walletLocal.update {
                it.copy(
                    sendPreview = null,
                    sendPreviewError = parsedRecipient.exceptionOrNull()?.message ?: "Invalid recipient address",
                )
            }
            return
        }
        val amountGrains = if (local.sendMax) {
            null
        } else {
            val rawAmt = local.sendAmount.trim()
            if (rawAmt.isEmpty()) {
                _walletLocal.update { it.copy(sendPreview = null, sendPreviewError = null) }
                return
            }
            runCatching { ScrupleConstants.parseXslToGrains(rawAmt) }.getOrElse { err ->
                _walletLocal.update {
                    it.copy(sendPreview = null, sendPreviewError = err.message ?: "Invalid amount")
                }
                return
            }
        }

        val selectedOutpoints = resolveSelectedOutpoints(local.sendUseCoinControl)
        previewJob = viewModelScope.launch(defaultDispatcher) {
            container.walletRepository.previewSend(
                recipientAddress = recipient,
                amount = amountGrains,
                feeRateGrainsPerByte = local.sendFeeRateGrPerByte,
                selectedOutpoints = selectedOutpoints,
            ).fold(
                onSuccess = { preview ->
                    _walletLocal.update {
                        it.copy(
                            sendPreview = preview.toUi(),
                            sendPreviewError = null,
                        )
                    }
                },
                onFailure = { err ->
                    _walletLocal.update {
                        it.copy(
                            sendPreview = null,
                            sendPreviewError = err.message ?: "Cannot build transaction",
                        )
                    }
                },
            )
        }
    }

    private fun resolveSelectedOutpoints(useCoinControl: Boolean): Set<OutPoint>? {
        if (!useCoinControl) return null
        val keys = _coinsLocal.value.selectedUtxoKeys
        if (keys.isEmpty()) return emptySet()
        return keys.mapNotNull { runCatching { OutPoint.parse(it) }.getOrNull() }.toSet()
    }

    private fun resolveCurrentPartialTx(): PartialTx? {
        parsedPartialTx?.let { return it }
        val raw = _coinsLocal.value.multisig.partialJsonInput.trim()
        if (raw.isEmpty()) {
            _coinsLocal.update {
                it.copy(multisig = it.multisig.copy(partialError = "Paste or propose a PartialTx JSON first"))
            }
            return null
        }
        return container.walletRepository.decodePartialTxJson(raw).getOrElse { err ->
            _coinsLocal.update {
                it.copy(multisig = it.multisig.copy(partialError = err.message ?: "Invalid PartialTx JSON"))
            }
            null
        }
    }

    private fun applyParsedPartialTx(
        partial: PartialTx,
        encodedJson: String,
        clearMerge: Boolean = false,
        openCosignSheet: Boolean = false,
    ) {
        parsedPartialTx = partial
        val repoState = container.walletRepository.state.value
        val network = repoState.activeNetwork
        val activeWallet = repoState.activeWallet
        val ownedPubkeyHexes = activeWallet?.keys?.map { it.pubkeyHex.lowercase() }?.toSet().orEmpty()
        val validSignerPubkeys = container.walletRepository.validPartialTxSignerPubkeys(partial)

        val progressModels = container.walletRepository.multisigSignatureProgress(partial)
            .getOrDefault(emptyList())
        val progress = progressModels.map { prog ->
            val displayAddr = runCatching {
                val (ver, hash) = AddressCodec.parseAddress(prog.legacyAddress)
                AddressCodec.formatBech32m(network, ver, hash)
            }.getOrDefault(prog.legacyAddress)
            SignatureProgressUi(
                vaultAddress = displayAddr,
                validSignatures = prog.validSignatures,
                requiredSignatures = prog.requiredSignatures,
            )
        }

        val descHashes = partial.multisigDescriptors.map { it.addrHash() }
        val descHashHexSet = descHashes.map { HexCodec.encode(it).lowercase() }.toSet()
        val matchedSavedVault = activeWallet?.multisigVaults?.firstOrNull { v ->
            v.id.lowercase() in descHashHexSet ||
                (v.isRotating() && runCatching {
                    v.allDescriptorsUpTo(v.poolSize()).any { (_, h, _) ->
                        HexCodec.encode(h).lowercase() in descHashHexSet
                    }
                }.getOrDefault(false))
        }
        val vaultOwnHashHexes: Set<String> = buildSet {
            addAll(descHashHexSet)
            if (matchedSavedVault != null) {
                runCatching {
                    matchedSavedVault.allDescriptorsUpTo(matchedSavedVault.poolSize()).forEach { (_, h, _) ->
                        add(HexCodec.encode(h).lowercase())
                    }
                }
            }
        }
        // Include all derived rotating pubkeys belonging to this phone's cosigner slot in `matchedSavedVault`.
        val localSignablePubkeys = HashSet<String>(ownedPubkeyHexes)
        if (matchedSavedVault != null && matchedSavedVault.isRotating()) {
            val myCosigner = matchedSavedVault.cosigners.firstOrNull {
                it.pubkeyHex.lowercase() in ownedPubkeyHexes
            }
            if (myCosigner != null) {
                runCatching { myCosigner.decodePubkeyPool() }.getOrDefault(emptyList()).forEach { pk ->
                    localSignablePubkeys.add(HexCodec.encode(pk).lowercase())
                }
            }
        }

        val totalIn = partial.spentInputs.sumOf { it.utxo.output.amount }
        val totalOut = partial.outputs.sumOf { it.amount }
        val sighashHex = HexCodec.encode(Sighash.computeSighash(partial.unsignedTx(), partial.spentUtxos()))
        val summary = PartialTxSummaryUi(
            txidHex = HexCodec.encode(partial.txid()),
            sighashHex = sighashHex,
            totalInGrains = totalIn,
            totalOutGrains = totalOut,
            feeGrains = (totalIn - totalOut).coerceAtLeast(0L),
            outputs = partial.outputs.mapIndexed { idx, out ->
                val isChange = out.addrVersion == ScrupleConstants.ADDR_VERSION_MULTISIG_SQISIGN_L1 &&
                    HexCodec.encode(out.addrHash).lowercase() in vaultOwnHashHexes
                PartialTxOutputUi(
                    index = idx,
                    address = AddressCodec.formatBech32m(network, out.addrVersion, out.addrHash),
                    amountGrains = out.amount,
                    isVaultChange = isChange,
                )
            },
            progress = progress,
            readyToFinalize = progress.isNotEmpty() && progress.all { it.isMet },
        )

        val cosignerStatuses: List<CosignSignerStatusUi> = if (matchedSavedVault != null) {
            matchedSavedVault.cosigners.map { c ->
                val poolHexes = runCatching { c.decodePubkeyPool().map { HexCodec.encode(it).lowercase() } }
                    .getOrDefault(listOf(c.pubkeyHex.lowercase()))
                CosignSignerStatusUi(
                    label = c.label,
                    role = c.role,
                    isThisPhone = c.pubkeyHex.lowercase() in ownedPubkeyHexes,
                    hasSigned = poolHexes.any { it in validSignerPubkeys },
                )
            }
        } else {
            partial.multisigDescriptors.firstOrNull()?.pubkeys?.mapIndexed { idx, pk ->
                val pkLc = HexCodec.encode(pk)
                val isPhone = pkLc in localSignablePubkeys
                CosignSignerStatusUi(
                    label = if (isPhone) "My Phone" else "Cosigner #${idx + 1}",
                    role = if (isPhone) CosignerRole.PHONE else CosignerRole.OTHER,
                    isThisPhone = isPhone,
                    hasSigned = pkLc in validSignerPubkeys,
                )
            }.orEmpty()
        }

        // Count how many unsigned cosigner keys this unlocked phone holds for each required input.
        val descByLegacy = partial.multisigDescriptors.associateBy { it.legacyAddress() }
        val ownedSingleAddrs = activeWallet?.keys?.associateBy { it.addrHashHex.lowercase() }.orEmpty()
        var totalLocalUnsignedKeys = 0
        var willCompleteAll = progressModels.isNotEmpty()
        for (prog in progressModels) {
            val desc = descByLegacy[prog.legacyAddress]
            val localAddable = if (desc != null) {
                desc.pubkeys.count { pk ->
                    val pkLc = HexCodec.encode(pk).lowercase()
                    pkLc in localSignablePubkeys && pkLc !in validSignerPubkeys
                }
            } else {
                val parsedHash = runCatching { AddressCodec.parseAddress(prog.legacyAddress).second }.getOrNull()
                val rec = parsedHash?.let { ownedSingleAddrs[HexCodec.encode(it)] }
                if (rec != null && rec.pubkeyHex.lowercase() !in validSignerPubkeys) 1 else 0
            }
            totalLocalUnsignedKeys += localAddable
            if (prog.validSignatures + localAddable < prog.requiredSignatures) {
                willCompleteAll = false
            }
        }

        val qrPayload = container.walletRepository.encodePartialTxQr(partial).getOrDefault("")
        val primaryDesc = partial.multisigDescriptors.firstOrNull()
        val vaultName = matchedSavedVault?.name
            ?: primaryDesc?.let { "${it.threshold}-of-${it.pubkeys.size} Shared Vault" }
            ?: "Shared Vault"
        val securityCode = matchedSavedVault?.let { v ->
            runCatching {
                val cfg0 = v.toMultisigConfig()
                MultisigPairingCodec.computeSecurityCode(network, cfg0.threshold, cfg0.pubkeys)
            }.getOrDefault("")
        } ?: primaryDesc?.let {
            MultisigPairingCodec.computeSecurityCode(network, it.threshold, it.pubkeys)
        }.orEmpty()

        _coinsLocal.update { cur ->
            val wasSheetOpen = cur.multisig.cosignSheet.visible
            cur.copy(
                multisig = cur.multisig.copy(
                    partialJsonInput = encodedJson,
                    mergeJsonInput = if (clearMerge) "" else cur.multisig.mergeJsonInput,
                    partialSummary = summary,
                    partialError = null,
                    isBusy = false,
                    cosignSheet = CosignSpendSheetUi(
                        visible = openCosignSheet || wasSheetOpen,
                        vaultName = vaultName,
                        matchedVaultId = matchedSavedVault?.id,
                        securityCode = securityCode,
                        summary = summary,
                        cosignerStatuses = cosignerStatuses,
                        canSignWithThisPhone = totalLocalUnsignedKeys > 0,
                        willCompleteThreshold = !summary.readyToFinalize && totalLocalUnsignedKeys > 0 && willCompleteAll,
                        qrPayload = qrPayload,
                        qrFitsSingle = qrPayload.isNotEmpty() && qrPayload.length <= MultisigPairingCodec.MAX_SINGLE_QR_CHARS,
                        broadcastTxid = null,
                        isBusy = false,
                        busyLabel = "",
                        errorMessage = null,
                    ),
                ),
            )
        }
    }

    private fun handleCosignQrInput(raw: String) {
        val trimmed = raw.trim()
        container.walletRepository.decodePartialTxInput(trimmed).fold(
            onSuccess = { scannedPartial ->
                val existing = parsedPartialTx
                if (existing != null && existing.txid().contentEquals(scannedPartial.txid())) {
                    container.walletRepository.mergePartialTx(existing, scannedPartial).fold(
                        onSuccess = { (merged, added) ->
                            applyParsedPartialTx(
                                partial = merged,
                                encodedJson = container.walletRepository.encodePartialTxJson(merged),
                                openCosignSheet = true,
                            )
                            if (added > 0) {
                                postToast("Merged $added new approval(s) from QR")
                            }
                        },
                        onFailure = {
                            applyParsedPartialTx(
                                partial = scannedPartial,
                                encodedJson = container.walletRepository.encodePartialTxJson(scannedPartial),
                                openCosignSheet = true,
                            )
                        },
                    )
                } else {
                    applyParsedPartialTx(
                        partial = scannedPartial,
                        encodedJson = container.walletRepository.encodePartialTxJson(scannedPartial),
                        openCosignSheet = true,
                    )
                }
            },
            onFailure = { err ->
                _coinsLocal.update { cur ->
                    cur.copy(
                        multisig = cur.multisig.copy(
                            partialError = err.message ?: "Unrecognized or invalid spend QR code",
                            cosignSheet = cur.multisig.cosignSheet.copy(
                                visible = true,
                                isBusy = false,
                                errorMessage = err.message ?: "Unrecognized or invalid spend QR code",
                            ),
                        ),
                    )
                }
            },
        )
    }

    private fun refreshFallbackMiningPayout() {
        viewModelScope.launch(defaultDispatcher) {
            val payout = container.walletRepository.peekUnusedMiningPayoutAddress().getOrNull()
            _fallbackPayout.value = payout
        }
    }

    private fun draftToNodeProfile(draft: NodeProfileDraft): NodeProfile {
        val network = when (draft.network) {
            NodeNetworkBadge.MAINNET -> NetworkType.MAINNET
            NodeNetworkBadge.TESTNET -> NetworkType.TESTNET
            NodeNetworkBadge.DEVNET -> NetworkType.DEVNET
        }
        val existing = draft.id?.let { id ->
            container.nodeManager.state.value.profiles.firstOrNull { it.id == id }
        }
        if (draft.isEmbedded) {
            return NodeProfile(
                id = draft.id ?: UUID.randomUUID().toString(),
                name = draft.name.trim().ifBlank { "On-Phone ${network.displayName}" },
                rpcUrl = "http://127.0.0.1:${network.defaultRpcPort}",
                network = network,
                mode = NodeMode.EMBEDDED,
                authToken = "",
                pollIntervalSecs = existing?.pollIntervalSecs ?: NodeProfile.DEFAULT_POLL_INTERVAL_SECS,
            )
        }
        if (draft.isElectrum) {
            val url = draft.rpcUrl.trim().ifBlank {
                com.scruple.wallet.network.rpc.ElectrumRpcClient.DEFAULT_MAINNET_ELECTRUM_URL
            }
            RpcEndpointConfig.parseAndNormalizeUrl(url)
            return NodeProfile(
                id = draft.id ?: UUID.randomUUID().toString(),
                name = draft.name.trim().ifBlank { "Electrum ${network.displayName} (Fast)" },
                rpcUrl = url,
                network = network,
                mode = NodeMode.ELECTRUM,
                authToken = "",
                pollIntervalSecs = existing?.pollIntervalSecs ?: NodeProfile.DEFAULT_POLL_INTERVAL_SECS,
            )
        }
        val url = draft.rpcUrl.trim()
        val parsed = RpcEndpointConfig.parseAndNormalizeUrl(url)
        val isLoopback = RpcEndpointConfig.isLoopbackHost(parsed.host)
        return NodeProfile(
            id = draft.id ?: UUID.randomUUID().toString(),
            name = draft.name.trim().ifBlank { "${network.displayLabel} Node" },
            rpcUrl = url,
            network = network,
            mode = if (isLoopback) NodeMode.LOCALHOST else NodeMode.REMOTE,
            authToken = draft.cookieToken.trim(),
            authUsername = existing?.authUsername ?: RpcEndpointConfig.DEFAULT_COOKIE_USERNAME,
            authMode = existing?.authMode ?: com.scruple.wallet.network.rpc.RpcAuthMode.BASIC_COOKIE,
            pollIntervalSecs = existing?.pollIntervalSecs ?: NodeProfile.DEFAULT_POLL_INTERVAL_SECS,
        )
    }

    private fun postToast(message: String) {
        _snackbarMessages.tryEmit(message)
    }

    // -----------------------------------------------------------------------
    // State Mappers
    // -----------------------------------------------------------------------

    private fun buildWalletUiState(
        repo: WalletRepoState,
        node: NodeConnectionState,
        miner: MinerTelemetry,
        local: WalletLocalState,
        coinsLocal: CoinsLocalState,
    ): WalletUiState {
        val activeWalletData = repo.activeWallet
        val wallets = repo.wallets.map { fileInfo ->
            val isActive = fileInfo.name == repo.activeWalletName
            val recvCount = if (isActive && activeWalletData != null) {
                activeWalletData.keys.count { !it.isChange }
            } else {
                0
            }
            val chgCount = if (isActive && activeWalletData != null) {
                activeWalletData.keys.count { it.isChange }
            } else {
                0
            }
            val resolvedSubSeedIdx = if (isActive && activeWalletData != null) {
                activeWalletData.subseedIndex?.toInt()
            } else {
                fileInfo.subseedIndex
            }
            WalletSummaryUi(
                id = fileInfo.name,
                name = fileInfo.name,
                filePath = fileInfo.file.absolutePath,
                isEncrypted = fileInfo.encrypted,
                isActive = isActive,
                receiveKeyCount = recvCount,
                changeKeyCount = chgCount,
                isSubSeed = resolvedSubSeedIdx != null,
                subseedIndex = resolvedSubSeedIdx,
            )
        }
        val activeSummary = if (repo.isUnlocked) wallets.firstOrNull { it.isActive } else null
        val frozenCount = activeWalletData?.frozenOutpoints?.count { op ->
            repo.utxos.any { it.outpoint == op }
        } ?: 0

        val balanceUi = BalanceBreakdownUi(
            spendableGrains = repo.balance.spendable,
            frozenGrains = repo.balance.frozen,
            frozenCount = frozenCount,
            immatureGrains = repo.balance.immature,
            pendingOutgoingGrains = repo.balance.pendingOutgoing,
            utxoCount = repo.balance.utxoCount,
            unconfirmedChangeGrains = repo.balance.unconfirmedChange,
            unconfirmedReceivedGrains = repo.balance.unconfirmedReceived,
            unconfirmedTxCount = repo.balance.unconfirmedTxCount,
        )

        val nodeStatusUi = if (node.electrumFallbackActive) {
            NodeStatusUi.CONNECTED
        } else {
            when (node.status) {
                ConnectionStatus.CONNECTED -> NodeStatusUi.CONNECTED
                ConnectionStatus.SYNCING -> NodeStatusUi.SYNCING
                ConnectionStatus.CONNECTING -> NodeStatusUi.CONNECTING
                ConnectionStatus.DISCONNECTED -> NodeStatusUi.DISCONNECTED
                ConnectionStatus.UNAUTHORIZED, ConnectionStatus.ERROR -> NodeStatusUi.ERROR
            }
        }

        val minerBanner = ActiveMinerBannerUi(
            isActive = miner.status.isRunningOrPaused,
            isInitializing = miner.status == com.scruple.wallet.miner.MinerStatus.INITIALIZING_RANDOMX,
            hashrateHps = miner.liveHashrateHps.toLong(),
            blocksFoundSession = miner.blocksAccepted,
            statusText = if (miner.isPoolMode) {
                val p = miner.pool
                val pName = p?.poolName?.takeIf { it.isNotBlank() } ?: "Pool"
                val shares = p?.acceptedShares ?: 0L
                if (p?.connected == true) {
                    "Pool · $pName · $shares share${if (shares == 1L) "" else "s"}"
                } else {
                    "Pool · $pName · ${miner.status.name.lowercase(Locale.US).replace('_', ' ')}"
                }
            } else {
                miner.status.name.lowercase(Locale.US).replace('_', ' ')
            },
        )

        val recentActivity = mapHistoryRows(repo).take(6)

        val selectedUtxos = repo.utxos.filter { it.outpoint.toKeyString() in coinsLocal.selectedUtxoKeys && it.mature }
        val recipientValidation = if (local.sendRecipient.isBlank()) {
            RecipientValidationUi.EMPTY
        } else {
            val parsed = runCatching { AddressCodec.parseAddressWithNetwork(local.sendRecipient) }.getOrNull()
            when {
                parsed == null -> RecipientValidationUi.INVALID
                parsed.network != null && parsed.network != repo.activeNetwork -> RecipientValidationUi.WRONG_NETWORK
                parsed.version == ScrupleConstants.ADDR_VERSION_SQISIGN_L1 -> RecipientValidationUi.VALID_V1_SINGLE_SIG
                parsed.version == ScrupleConstants.ADDR_VERSION_MULTISIG_SQISIGN_L1 -> RecipientValidationUi.VALID_V2_MULTISIG
                else -> RecipientValidationUi.INVALID
            }
        }

        val sendState = SendFormUiState(
            recipientInput = local.sendRecipient,
            recipientValidation = recipientValidation,
            amountInput = local.sendAmount,
            sendMax = local.sendMax,
            feeRateGrPerByte = local.sendFeeRateGrPerByte,
            customFeeRateText = local.sendCustomFeeText,
            feePresets = FeePresetsUi(
                minGrPerByte = repo.feePresets.min,
                normalGrPerByte = repo.feePresets.normal,
                priorityGrPerByte = repo.feePresets.priority,
                mempoolTxCount = repo.feePresets.mempoolTxs,
            ),
            spendableGrains = repo.balance.spendable,
            useCoinControl = local.sendUseCoinControl,
            selectedCoinCount = selectedUtxos.size,
            selectedCoinsSumGrains = selectedUtxos.sumOf { it.utxo.output.amount },
            preview = local.sendPreview,
            previewError = local.sendPreviewError,
            showConfirmStep = local.sendShowConfirm,
            isBroadcasting = local.sendIsBroadcasting,
            networkLabel = repo.activeNetwork.name,
        )

        val selectedReceive = repo.addresses.firstOrNull {
            it.legacyAddress == local.receiveSelectedLegacyAddress
        } ?: repo.addresses.firstOrNull { !it.isChange && !it.isUsed }
            ?: repo.addresses.lastOrNull { !it.isChange }
            ?: repo.addresses.firstOrNull()

        val recentAddresses = repo.addresses
            .filter { local.receiveShowChange || !it.isChange }
            .sortedByDescending { it.index ?: -1L }
            .take(15)
            .map { info ->
                RecentAddressUi(
                    hdIndex = info.index?.toInt(),
                    isChange = info.isChange,
                    bech32mAddress = info.bech32mAddress,
                    legacyAddress = info.legacyAddress,
                    label = info.label,
                    balanceGrains = info.balanceGrains,
                    isUsed = info.isUsed,
                )
            }

        val receiveState = ReceiveUiState(
            hdIndex = selectedReceive?.index?.toInt(),
            isChange = selectedReceive?.isChange ?: false,
            bech32mAddress = selectedReceive?.bech32mAddress.orEmpty(),
            legacyAddress = selectedReceive?.legacyAddress.orEmpty(),
            preferBech32m = local.receivePreferBech32m,
            labelInput = local.receiveLabelInput,
            showChangeAddresses = local.receiveShowChange,
            recentAddresses = recentAddresses,
            networkLabel = repo.activeNetwork.name,
        )

        val lockedTarget = if (!repo.isUnlocked) {
            wallets.firstOrNull { it.name == repo.activeWalletName }
                ?: wallets.singleOrNull()
                ?: wallets.firstOrNull()
        } else {
            null
        }
        val isInitializing = !repo.isInitialized && !repo.isUnlocked && wallets.isEmpty()

        return WalletUiState(
            isWalletInitializing = isInitializing,
            activeWallet = activeSummary,
            lockedWalletTarget = lockedTarget,
            wallets = wallets,
            balance = balanceUi,
            showGrainsUnit = local.showGrainsUnit,
            networkLabel = repo.activeNetwork.name,
            nodeStatus = nodeStatusUi,
            chainHeight = node.height.takeIf { it > 0L } ?: repo.chainHeight,
            headerHeight = node.headerHeight,
            activeMiner = minerBanner,
            savedMultisigVaultCount = repo.activeWallet?.multisigVaults?.size ?: 0,
            recentActivity = recentActivity,
            isHistoryScanning = repo.isSyncing,
            activeSheet = local.activeSheet,
            sendState = sendState,
            receiveState = receiveState,
            onboardingState = local.onboarding,
            bannerMessage = local.bannerMessage ?: repo.lastError,
            bannerIsError = local.bannerIsError || (local.bannerMessage == null && repo.lastError != null),
            layerMode = local.layerMode,
        )
    }

    private fun buildEcashUiState(
        repo: EcashRepoState,
        local: EcashLocalState,
    ): EcashUiState {
        val snap = repo.snapshot
        val selectedFedId = repo.selectedFederationId ?: snap.federations.firstOrNull()?.federationId
        val fedNameById = snap.federations.associate { it.federationId to it.displayName }

        val federationsUi = snap.federations.map { fed ->
            EcashFederationItemUi(
                federationId = fed.federationId,
                displayName = fed.displayName,
                network = fed.network,
                status = fed.status,
                isMigrating = fed.isMigrating,
                custodyMode = fed.custodyMode,
                threshold = fed.threshold,
                guardiansTotal = fed.guardiansTotal,
                guardianUrls = fed.guardianUrls,
                guardianNames = fed.guardianNames,
                activeTreeId = fed.activeTreeId,
                retiredTreeCount = fed.retiredTreeCount,
                earliestRetiredSunsetUnix = fed.earliestRetiredSunsetUnix,
                retiredUnspentNoteCount = fed.retiredUnspentNoteCount,
                retiredUnspentGrains = fed.retiredUnspentGrains,
                swapFeeGrains = fed.swapFeeGrains,
                minMeltFeeReserveGrains = fed.minMeltFeeReserveGrains,
                minMintGrains = fed.minMintGrains,
                maxMintGrains = fed.maxMintGrains,
                minMeltGrains = fed.minMeltGrains,
                maxMeltGrains = fed.maxMeltGrains,
                standardConfirmations = fed.standardConfirmations,
                meltBatchIntervalSecs = fed.meltBatchIntervalSecs,
                epochId = fed.epochId,
                unspentGrains = fed.unspentGrains,
                pendingSendGrains = fed.pendingSendGrains,
                pendingMeltGrains = fed.pendingMeltGrains,
                pendingChangeGrains = fed.pendingChangeGrains,
                pendingWithdrawalGrains = fed.pendingWithdrawalGrains,
                unclaimedSentGrains = fed.unclaimedSentGrains,
                unspentNoteCount = fed.unspentNoteCount,
                softBalanceCapGrains = fed.softBalanceCapGrains,
                isSelected = fed.federationId == selectedFedId,
                supportedLockTags = fed.supportedLockTags,
                htlcPreimageDisclosure = fed.htlcPreimageDisclosure,
            )
        }

        val mintQuotesUi = snap.pendingMintQuotes.map { q ->
            EcashMintQuoteItemUi(
                fedId = q.fedId,
                fedDisplayName = fedNameById[q.fedId] ?: q.fedId.take(12),
                quoteId = q.quoteId,
                address = q.address,
                amountGrains = q.amountGrains,
                creditedGrains = q.creditedGrains,
                confirmations = q.confirmations,
                requiredConfirmations = q.requiredConfirmations,
                state = q.state,
                l1Txid = q.l1Txid,
            )
        }

        val meltsUi = snap.pendingMelts.map { m ->
            EcashMeltItemUi(
                fedId = m.fedId,
                fedDisplayName = fedNameById[m.fedId] ?: m.fedId.take(12),
                quoteId = m.quoteId,
                requestId = m.requestId,
                targetAddress = m.targetAddress,
                amountGrains = m.amountGrains,
                feeReserveGrains = m.feeReserveGrains,
                pendingChangeGrains = m.pendingChangeGrains,
                state = m.state,
                l1Txid = m.l1Txid,
            )
        }

        val pendingSendsUi = snap.pendingSends.map { ps ->
            EcashPendingSendItemUi(
                requestId = ps.requestId,
                fedId = ps.fedId,
                fedDisplayName = fedNameById[ps.fedId] ?: ps.fedId.take(12),
                amountGrains = ps.amountGrains,
                feeGrains = ps.feeGrains,
                changeGrains = ps.changeGrains,
                memo = ps.memo,
            )
        }

        val sentTokensUi = snap.sentTokens.map { st ->
            val createdLabel = if (st.createdUnix > 0L) {
                formatTimestamp(st.createdUnix)
            } else {
                "Earlier"
            }
            EcashSentTokenItemUi(
                id = st.id,
                fedId = st.fedId,
                fedDisplayName = fedNameById[st.fedId] ?: st.fedId.take(12),
                treeId = st.treeId,
                leafIndex = st.leafIndex,
                amountGrains = st.amountGrains,
                feeGrains = st.feeGrains,
                memo = st.memo,
                token = st.token,
                createdUnix = st.createdUnix,
                createdLabel = createdLabel,
                state = st.state,
                hasLockDescriptor = st.hasLockDescriptor,
                lockType = st.lockType,
                lockTag = st.lockTag,
                htlcDigestHex = st.htlcDigestHex,
                locktime = st.locktime,
            )
        }

        val notesUi = snap.notes.map { n ->
            EcashNoteItemUi(
                id = n.id,
                fedId = n.fedId,
                fedDisplayName = fedNameById[n.fedId] ?: n.fedId.take(12),
                treeId = n.treeId,
                leafIndex = n.leafIndex,
                amountGrains = n.amount,
                state = n.state,
                pendingMeltQuoteId = n.pendingMeltQuoteId,
                isRetiredTree = n.isRetiredTree,
            )
        }

        val activityUi = buildList {
            // 1. Interrupted sends & unclaimed sent payments first (pending)
            pendingSendsUi.forEach { ps ->
                val subtitle = buildList {
                    if (ps.memo.isNotBlank()) add(ps.memo)
                    add(ps.fedDisplayName)
                    add("Interrupted")
                }.joinToString(" · ")
                add(
                    EcashActivityItemUi(
                        id = "pending_send_${ps.requestId}",
                        title = "Sent eCash",
                        subtitle = subtitle,
                        netAmountGrains = -ps.amountGrains,
                        statusLabel = "Interrupted",
                        statusTone = StatusTone.NEGATIVE,
                        isPending = true,
                        mintName = ps.fedDisplayName,
                    ),
                )
            }
            sentTokensUi.filter { it.isUnclaimed }.forEach { st ->
                val subtitle = buildList {
                    if (st.memo.isNotBlank()) add(st.memo)
                    add(st.fedDisplayName)
                    add(st.createdLabel)
                }.joinToString(" · ")
                add(
                    EcashActivityItemUi(
                        id = "sent_${st.id}",
                        title = "Sent eCash",
                        subtitle = subtitle,
                        netAmountGrains = -st.amountGrains,
                        statusLabel = st.displayStatus,
                        statusTone = st.tone,
                        isPending = true,
                        mintName = st.fedDisplayName,
                        sentTokenId = st.id,
                    ),
                )
            }
            // 2. Pending withdrawals & pending deposits
            meltsUi.filter { !it.isTerminal }.forEach { m ->
                add(
                    EcashActivityItemUi(
                        id = "melt_${m.quoteId}",
                        title = "Withdraw to On-Chain",
                        subtitle = "${m.fedDisplayName} · To ${truncateMiddle(m.targetAddress, 8)}",
                        netAmountGrains = -m.amountGrains,
                        statusLabel = m.displayStatus,
                        statusTone = m.tone,
                        isPending = true,
                        mintName = m.fedDisplayName,
                    ),
                )
            }
            mintQuotesUi.filter { !it.isIssued && !it.state.equals("EXPIRED", true) }.forEach { q ->
                add(
                    EcashActivityItemUi(
                        id = "mint_${q.quoteId}",
                        title = "Deposit to eCash",
                        subtitle = "${q.fedDisplayName} · ${q.confirmations}/${q.requiredConfirmations} confs",
                        netAmountGrains = q.amountGrains,
                        statusLabel = q.displayStatus,
                        statusTone = q.tone,
                        isPending = true,
                        mintName = q.fedDisplayName,
                    ),
                )
            }
            // 3. Terminal sent tokens + non-duplicate activity.json records (newest first, zero duplicates)
            val completedFeed = buildList<Pair<Long, EcashActivityItemUi>> {
                sentTokensUi.filter { it.isTerminal }.forEach { st ->
                    val subtitle = buildList {
                        if (st.memo.isNotBlank()) add(st.memo)
                        add(st.fedDisplayName)
                        add(st.createdLabel)
                    }.joinToString(" · ")
                    add(
                        (st.createdUnix * 1_000L) to EcashActivityItemUi(
                            id = "sent_${st.id}",
                            title = "Sent eCash",
                            subtitle = subtitle,
                            netAmountGrains = -st.amountGrains,
                            statusLabel = st.displayStatus,
                            statusTone = st.tone,
                            isPending = false,
                            mintName = st.fedDisplayName,
                            sentTokenId = st.id,
                        ),
                    )
                }
                repo.nonDuplicateActivityHistory.forEach { rec ->
                    val mintName = fedNameById[rec.fedId] ?: rec.fedId.take(12)
                    val isSend = rec.kind.equals("SENT", ignoreCase = true)
                    val timeStr = if (rec.timestampEpochMs > 0L) {
                        formatTimestamp(rec.timestampEpochMs / 1_000L)
                    } else {
                        "Earlier"
                    }
                    val subtitle = buildList {
                        if (rec.memo.isNotBlank()) add(rec.memo)
                        add(mintName)
                        add(timeStr)
                    }.joinToString(" · ")
                    add(
                        rec.timestampEpochMs to EcashActivityItemUi(
                            id = rec.id,
                            title = if (isSend) "Sent eCash" else "Received eCash",
                            subtitle = subtitle,
                            netAmountGrains = if (isSend) -rec.amountGrains else rec.amountGrains,
                            statusLabel = if (isSend) "Sent" else "Received",
                            statusTone = if (isSend) StatusTone.NEGATIVE else StatusTone.POSITIVE,
                            isPending = false,
                            mintName = mintName,
                        ),
                    )
                }
            }.sortedByDescending { it.first }
            completedFeed.forEach { add(it.second) }
            // 4. Completed withdrawals & completed deposits
            meltsUi.filter { it.isTerminal }.forEach { m ->
                add(
                    EcashActivityItemUi(
                        id = "melt_${m.quoteId}",
                        title = "Withdraw to On-Chain",
                        subtitle = "${m.fedDisplayName} · To ${truncateMiddle(m.targetAddress, 8)}",
                        netAmountGrains = -m.amountGrains,
                        statusLabel = m.displayStatus,
                        statusTone = m.tone,
                        isPending = false,
                        mintName = m.fedDisplayName,
                    ),
                )
            }
            mintQuotesUi.filter { it.isIssued || it.state.equals("EXPIRED", true) }.forEach { q ->
                add(
                    EcashActivityItemUi(
                        id = "mint_${q.quoteId}",
                        title = "Deposit to eCash",
                        subtitle = q.fedDisplayName,
                        netAmountGrains = q.amountGrains,
                        statusLabel = q.displayStatus,
                        statusTone = q.tone,
                        isPending = false,
                        mintName = q.fedDisplayName,
                    ),
                )
            }
        }

        return EcashUiState(
            isAvailable = repo.isAvailable,
            isReady = repo.isReady,
            isBusy = repo.isBusy,
            busyMessage = repo.busyMessage,
            networkLabel = repo.network.name,
            usesSharedWalletSeed = repo.usesSharedWalletSeed,
            isSubSeed = snap.isSubSeed,
            subseedIndex = snap.subseedIndex,
            sqisignPubkeyHex = snap.sqisignPubkeyHex,
            preparedAvailableCount = repo.preparedReceiveStatus.availableSecretCount,
            preparedPendingReceiptCount = repo.preparedReceiveStatus.pendingReceiptCount,
            preparedPendingWalCount = repo.preparedReceiveStatus.pendingWalCount,
            preparedPendingTotalGrains = repo.preparedReceiveStatus.pendingReceiptsTotalGrains,
            totalUnspentGrains = snap.totalUnspentGrains,
            totalPendingSendGrains = snap.totalPendingSendGrains,
            totalPendingMeltGrains = snap.totalPendingMeltGrains,
            totalPendingChangeGrains = snap.totalPendingChangeGrains,
            totalPendingWithdrawalGrains = snap.totalPendingWithdrawalGrains,
            totalUnclaimedSentGrains = snap.totalUnclaimedSentGrains,
            totalUnspentNoteCount = snap.federations.sumOf { it.unspentNoteCount },
            federations = federationsUi,
            selectedFederationId = selectedFedId,
            mintQuotes = mintQuotesUi,
            melts = meltsUi,
            pendingSends = pendingSendsUi,
            sentTokens = sentTokensUi,
            notes = notesUi,
            activity = activityUi,
            activeSheet = local.activeSheet,
            joinForm = local.joinForm,
            sendForm = local.sendForm,
            receiveForm = local.receiveForm,
            mintForm = local.mintForm,
            meltForm = local.meltForm,
            fedDetail = local.fedDetail,
            sentTokenDetail = local.sentTokenDetail,
            backupMnemonic = local.backupMnemonic,
            removeFederationTargetId = local.removeFederationTargetId,
            bannerMessage = local.bannerMessage ?: repo.lastError,
            bannerIsError = local.bannerIsError || (local.bannerMessage == null && repo.lastError != null),
        )
    }

    private fun buildCoinsUiState(
        repo: WalletRepoState,
        node: NodeConnectionState,
        local: CoinsLocalState,
        vaultBalances: Map<String, VaultBalanceSnapshot>,
        ecashUi: EcashUiState,
    ): CoinsUiState {
        val wallet = repo.activeWallet
        val network = repo.activeNetwork
        val activityRows = mapHistoryRows(repo)

        val addressByHash = repo.addresses.associateBy { it.addrHashHex.lowercase() }
        val utxoCountByHash = HashMap<String, Int>()
        for (u in repo.utxos) {
            val h = HexCodec.encode(u.utxo.output.addrHash).lowercase()
            utxoCountByHash[h] = (utxoCountByHash[h] ?: 0) + 1
        }

        val utxoItems = repo.utxos
            .sortedWith(
                compareByDescending<SpendableUtxo> { it.outpoint.height }
                    .thenByDescending { it.outpoint.txIndex }
                    .thenBy { it.outpoint.outIndex },
            )
            .map { item ->
                val opKey = item.outpoint.toKeyString()
                val hashHex = HexCodec.encode(item.utxo.output.addrHash).lowercase()
                val addrDisplay = addressByHash[hashHex]?.bech32mAddress
                    ?: AddressCodec.formatBech32m(network, item.utxo.output.addrVersion, item.utxo.output.addrHash)
                val addrLegacy = addressByHash[hashHex]?.legacyAddress
                    ?: AddressCodec.formatLegacy(item.utxo.output.addrVersion, item.utxo.output.addrHash)
                val isFrozen = wallet?.frozenOutpoints?.contains(item.outpoint) == true
                val isPending = wallet?.pendingSpent?.contains(item.outpoint) == true
                val confsRemaining = if (item.utxo.isCoinbase && !item.mature) {
                    val matureAt = item.outpoint.height + repo.coinbaseMaturity
                    (matureAt - (repo.chainHeight + 1L)).coerceAtLeast(1L)
                } else {
                    0L
                }
                UtxoItemUi(
                    outpointKey = opKey,
                    height = item.outpoint.height,
                    address = addrDisplay,
                    amountGrains = item.utxo.output.amount,
                    isCoinbase = item.utxo.isCoinbase,
                    isMature = item.mature,
                    confirmationsRemaining = confsRemaining,
                    isFrozen = isFrozen,
                    isPendingSpent = isPending,
                    isSelected = opKey in local.selectedUtxoKeys,
                    label = wallet?.getLabel(opKey)
                        ?: wallet?.getLabel(addrLegacy)
                        ?: wallet?.getLabel(addrDisplay),
                )
            }

        val addressItems = repo.addresses.map { info ->
            AddressItemUi(
                hdIndex = info.index?.toInt(),
                isChange = info.isChange,
                address = info.bech32mAddress,
                pubkeyHex = info.pubkeyHex,
                label = info.label,
                balanceGrains = info.balanceGrains,
                utxoCount = utxoCountByHash[info.addrHashHex.lowercase()] ?: 0,
                isUsed = info.isUsed,
            )
        }

        val ownedPubkeys = wallet?.keys?.map { it.pubkeyHex.lowercase() }?.toHashSet() ?: emptySet()
        val persistedVaultUis = wallet?.multisigVaults.orEmpty().map { saved ->
            mapSavedVaultToUi(
                saved = saved,
                network = network,
                ownedPubkeyHexes = ownedPubkeys,
                balanceEntry = vaultBalances[saved.id],
            )
        }
        val selectedVaultUi = local.multisig.activeVault?.let { cur ->
            persistedVaultUis.firstOrNull { it.id.equals(cur.id, ignoreCase = true) }
        } ?: persistedVaultUis.firstOrNull()

        val syncedPairing = local.multisig.pairing.copy(
            networkLabel = network.name,
            walletReady = repo.isUnlocked,
            hasExistingWallets = repo.wallets.isNotEmpty(),
        )

        return CoinsUiState(
            walletOpen = repo.isUnlocked,
            activeSegment = local.activeSegment,
            activityQuery = local.activityQuery,
            activityFilter = local.activityFilter,
            activityRows = activityRows,
            ecashActivity = ecashUi.activity,
            selectedEcashSentToken = if (ecashUi.activeSheet == EcashSheetMode.SENT_TOKEN_DETAIL) {
                ecashUi.selectedSentToken
            } else {
                null
            },
            ecashSentTokenDetail = ecashUi.sentTokenDetail,
            ecashNetworkLabel = ecashUi.networkLabel,
            isHistoryScanning = repo.isSyncing,
            selectedTxDetail = local.selectedTxDetail,
            rbfFeeRateInput = local.rbfFeeRateInput,
            coinsSourceFilter = local.coinsSourceFilter,
            utxos = utxoItems,
            ecashCoins = ecashUi.notes,
            addressQuery = local.addressQuery,
            addressFilter = local.addressFilter,
            addressUnusedOnly = local.addressUnusedOnly,
            addresses = addressItems,
            qrAddressModal = local.qrAddressModal,
            multisig = local.multisig.copy(
                networkLabel = network.name,
                nodeConnected = node.isConnected,
                nodeHeight = node.height.takeIf { it > 0L } ?: repo.chainHeight,
                nodeHeaderHeight = node.headerHeight,
                hasExistingWallets = repo.wallets.isNotEmpty(),
                localCosignerKeys = addressItems,
                vaults = persistedVaultUis,
                activeVault = selectedVaultUi,
                pairing = syncedPairing,
            ),
            editingLabelTargetKey = local.editingLabelTargetKey,
            editingLabelTitle = local.editingLabelTitle,
            editingLabelDraft = local.editingLabelDraft,
            statusBanner = local.statusBanner,
            statusIsError = local.statusIsError,
        )
    }

    // -----------------------------------------------------------------------
    // Guided Multisig Pairing Helpers
    // -----------------------------------------------------------------------

    private fun resetActivePairingSession() {
        lanFinalVaultPollJob?.cancel()
        lanFinalVaultPollJob = null
        phoneLanServer?.close()
        phoneLanServer = null
        activePairingInvite = null
        activePairingSessionId = null
        activePairingPhonePubkey = null
        activePairingPhoneExtraPubkeys = null
        activePairingExpectedAccount = null
        pendingFinalVault = null
    }

    override fun onCleared() {
        phoneLanServer?.close()
        phoneLanServer = null
        super.onCleared()
    }

    private fun startPhoneLanHandoffServer(
        sessionId: ByteArray,
        responsePayload: String,
        preferredPeerUrl: String?,
    ): String? {
        phoneLanServer?.close()
        phoneLanServer = null
        val srv = com.scruple.wallet.network.pairing.PhoneLanPairingServer.start(
            sessionId = sessionId,
            responsePayload = responsePayload,
            preferredPeerUrl = preferredPeerUrl,
            onResponseFetched = {
                viewModelScope.launch {
                    _coinsLocal.update { cur ->
                        cur.copy(
                            multisig = cur.multisig.copy(
                                pairing = cur.multisig.pairing.copy(
                                    lanDelivered = true,
                                    lanWaitingForFinalVault = true,
                                    lanStatusNote = null,
                                    errorMessage = null,
                                ),
                            ),
                        )
                    }
                    postToast("Phone paired with PC over Wi-Fi!")
                }
            },
            onFinalVaultReceived = { finalQr ->
                viewModelScope.launch {
                    phoneLanServer?.close()
                    phoneLanServer = null
                    setQrScannerConfig(null)
                    _coinsLocal.update { cur ->
                        cur.copy(
                            multisig = cur.multisig.copy(
                                pairing = cur.multisig.pairing.copy(
                                    isBusy = true,
                                    lanWaitingForFinalVault = false,
                                ),
                            ),
                        )
                    }
                    val activeNet = container.walletRepository.state.value.activeNetwork
                    val decodedRes = withContext(defaultDispatcher) {
                        runCatching { MultisigPairingCodec.decode(finalQr.trim()) }
                    }
                    decodedRes.fold(
                        onSuccess = { msg ->
                            if (msg is MultisigPairingCodec.FinalVault && msg.network == activeNet) {
                                handleFinalVaultMessage(msg)
                                postToast("Final Vault received over Wi-Fi!")
                            } else {
                                handlePairingQrInput(finalQr, expectFinalOnly = true)
                            }
                        },
                        onFailure = {
                            handlePairingQrInput(finalQr, expectFinalOnly = true)
                        },
                    )
                }
            },
        )
        phoneLanServer = srv
        return srv?.handoffQr
    }

    private fun ownedPubkeyHexSet(): Set<String> =
        container.walletRepository.state.value.activeWallet
            ?.keys
            ?.map { it.pubkeyHex.lowercase() }
            ?.toHashSet()
            ?: emptySet()

    private fun resolveMultisigConfig(vaultId: String): MultisigConfig? {
        val saved = container.walletRepository.state.value.activeWallet
            ?.multisigVaults
            ?.firstOrNull { it.id.equals(vaultId, ignoreCase = true) }
        if (saved != null) {
            return runCatching { saved.toMultisigConfig() }.getOrNull()?.also {
                vaultConfigs[saved.id] = it
            }
        }
        return vaultConfigs[vaultId]
    }

    private fun refreshAllMultisigVaultBalances(targetVaultId: String? = null) {
        val savedVaults = container.walletRepository.state.value.activeWallet?.multisigVaults.orEmpty()
        val orderedVaults = if (targetVaultId != null) {
            val matching = savedVaults.filter { it.id.equals(targetVaultId, ignoreCase = true) }
            if (matching.isNotEmpty()) matching + savedVaults.filterNot { it.id.equals(targetVaultId, ignoreCase = true) }
            else savedVaults
        } else {
            savedVaults
        }
        val manualFallback = if (orderedVaults.isEmpty() && targetVaultId != null) {
            resolveMultisigConfig(targetVaultId)?.let { targetVaultId to it }
        } else {
            null
        }
        if (orderedVaults.isEmpty() && manualFallback == null) return

        _coinsLocal.update { it.copy(multisig = it.multisig.copy(isBusy = true, vaultError = null)) }
        viewModelScope.launch(ioDispatcher) {
            var lastErr: String? = null
            for (saved in orderedVaults) {
                runCatching { saved.toMultisigConfig() }.getOrNull()?.let { vaultConfigs[saved.id] = it }
                container.walletRepository.fetchSavedVaultBalance(saved).fold(
                    onSuccess = { snap ->
                        vaultUtxosCache[saved.id] = snap.utxos
                        vaultBalancesCache.update { it + (saved.id to snap) }
                    },
                    onFailure = { err ->
                        lastErr = err.message ?: "Failed to fetch vault balance"
                    },
                )
            }
            if (manualFallback != null) {
                val (vaultId, cfg) = manualFallback
                vaultConfigs[vaultId] = cfg
                container.walletRepository.fetchMultisigVaultBalance(cfg).fold(
                    onSuccess = { snap ->
                        vaultUtxosCache[vaultId] = snap.utxos
                        vaultBalancesCache.update { it + (vaultId to snap) }
                    },
                    onFailure = { err ->
                        lastErr = err.message ?: "Failed to fetch vault balance"
                    },
                )
            }
            _coinsLocal.update { cur ->
                cur.copy(
                    multisig = cur.multisig.copy(
                        isBusy = false,
                        vaultError = lastErr,
                    ),
                )
            }
        }
    }

    private fun formatHashAsMultisigOrRaw(network: Network, addrHashHex: String): String =
        runCatching {
            AddressCodec.formatBech32m(
                network,
                ScrupleConstants.ADDR_VERSION_MULTISIG_SQISIGN_L1,
                HexCodec.decodeStrict(addrHashHex.trim()),
            )
        }.getOrDefault(addrHashHex)

    private fun mapSavedVaultToUi(
        saved: SavedMultisigVault,
        network: Network,
        ownedPubkeyHexes: Set<String>,
        balanceEntry: VaultBalanceSnapshot?,
    ): MultisigVaultUi {
        val cfg0 = runCatching { saved.toMultisigConfig() }.getOrNull()
        val usedHashes = balanceEntry?.usedAddrHashes.orEmpty()
        val activeRecvIdx = if (saved.isRotating()) {
            runCatching { saved.nextUnusedReceiveIndex(usedHashes) }.getOrDefault(0)
        } else {
            0
        }
        val activeRecvAddr = runCatching { saved.bech32mAddressAt(network, activeRecvIdx) }
            .getOrElse { cfg0?.bech32mAddress(network) ?: "" }
        val activeRecvLegacy = runCatching { saved.legacyAddressAt(activeRecvIdx) }
            .getOrElse { cfg0?.legacyAddress() ?: "xsl2:${saved.id}" }
        val secCode = if (cfg0 != null) {
            MultisigPairingCodec.computeSecurityCode(network, cfg0.threshold, cfg0.pubkeys)
        } else {
            ""
        }
        val activityRows = balanceEntry?.recentActivity.orEmpty().map { entry ->
            val kind = entry.direction.toHistoryKind()
            val counterpartyHash = entry.externalOutputs.firstOrNull()?.addrHash
                ?: entry.walletOutputs.firstOrNull()?.addrHash
                ?: ""
            val counterpartyAddr = counterpartyHash.takeIf { it.length == 64 }?.let { hex ->
                runCatching {
                    val ver = if (entry.externalOutputs.isNotEmpty()) {
                        ScrupleConstants.ADDR_VERSION_SQISIGN_L1
                    } else {
                        ScrupleConstants.ADDR_VERSION_MULTISIG_SQISIGN_L1
                    }
                    AddressCodec.formatBech32m(network, ver, HexCodec.decodeStrict(hex))
                }.getOrDefault(hex)
            } ?: ""
            WalletActivityRowUi(
                txidHex = entry.txid,
                kind = kind,
                netAmountGrains = entry.amount,
                feeGrains = entry.fee,
                timestampLabel = formatTimestamp(entry.timestamp),
                confirmed = entry.blockHeight != null && entry.confirmations > 0L,
                blockHeight = entry.blockHeight,
                confirmations = entry.confirmations,
                counterparty = counterpartyAddr,
                label = null,
            )
        }
        return MultisigVaultUi(
            id = saved.id,
            name = saved.name,
            threshold = saved.threshold,
            totalCosigners = saved.cosigners.size,
            vaultAddress = activeRecvAddr,
            legacyAddress = activeRecvLegacy,
            securityCode = secCode,
            cosigners = saved.cosigners.map { c ->
                PairingCosignerUi(
                    label = c.label,
                    role = c.role,
                    pubkeyHex = c.pubkeyHex,
                    isThisPhone = c.pubkeyHex.lowercase() in ownedPubkeyHexes,
                )
            },
            matureBalanceGrains = balanceEntry?.matureGrains ?: 0L,
            immatureBalanceGrains = balanceEntry?.immatureGrains ?: 0L,
            unconfirmedIncomingGrains = balanceEntry?.unconfirmedIncomingGrains ?: 0L,
            pendingOutgoingGrains = balanceEntry?.pendingOutgoingGrains ?: 0L,
            utxoCount = balanceEntry?.utxoCount ?: 0,
            isRotating = saved.isRotating(),
            poolSize = saved.poolSize(),
            backupReserveSize = saved.backupReserveSize(),
            activeReceiveIndex = activeRecvIdx,
            usedAddressCount = usedHashes.size,
            recentActivity = activityRows,
            isPersisted = true,
        )
    }

    private fun handlePairingQrInput(raw: String, expectFinalOnly: Boolean) {
        val trimmed = raw.trim()
        val activeNetwork = container.walletRepository.state.value.activeNetwork
        val decoded = runCatching { MultisigPairingCodec.decode(trimmed) }.getOrElse { err ->
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        pairing = it.multisig.pairing.copy(
                            errorMessage = err.message ?: "Unrecognized or damaged QR code. Please scan the Scruple PC QR code.",
                        ),
                    ),
                )
            }
            return
        }

        if (decoded.network != activeNetwork) {
            _coinsLocal.update {
                it.copy(
                    multisig = it.multisig.copy(
                        pairing = it.multisig.pairing.copy(
                            errorMessage = "Wrong network: QR is for ${decoded.network.name}, " +
                                "but this phone is on ${activeNetwork.name}. Switch network first.",
                        ),
                    ),
                )
            }
            return
        }

        when (decoded) {
            is MultisigPairingCodec.Invite -> {
                if (expectFinalOnly) {
                    _coinsLocal.update {
                        it.copy(
                            multisig = it.multisig.copy(
                                pairing = it.multisig.pairing.copy(
                                    errorMessage = "That is an Invite QR. Please scan the Final Vault QR shown on your PC after all keys are added.",
                                ),
                            ),
                        )
                    }
                    return
                }
                activePairingInvite = decoded
                activePairingSessionId = decoded.sessionId.copyOf()
                activePairingPhonePubkey = null
                pendingFinalVault = null
                _coinsLocal.update {
                    it.copy(
                        multisig = it.multisig.copy(
                            pairing = it.multisig.pairing.copy(
                                visible = true,
                                step = MultisigPairingStep.REVIEW_INVITE,
                                vaultName = decoded.vaultName.ifBlank { "Shared Vault" },
                                threshold = decoded.threshold,
                                totalKeys = decoded.totalKeys,
                                presetSummary = presetSummaryFor(decoded.threshold, decoded.totalKeys),
                                initiatorLabel = decoded.initiatorLabel.ifBlank { decoded.initiatorRole.displayName },
                                initiatorRole = decoded.initiatorRole,
                                hasLanCallback = !decoded.callbackUrl.isNullOrBlank(),
                                poolSize = decoded.effectivePoolSize,
                                manualCodeInput = "",
                                errorMessage = null,
                            ),
                        ),
                    )
                }
            }
            is MultisigPairingCodec.FinalVault -> {
                handleFinalVaultMessage(decoded)
            }
            is MultisigPairingCodec.Response -> {
                _coinsLocal.update {
                    it.copy(
                        multisig = it.multisig.copy(
                            pairing = it.multisig.pairing.copy(
                                errorMessage = "That is a Phone Approval code meant for your PC, not an invite or final vault QR.",
                            ),
                        ),
                    )
                }
            }
            is MultisigPairingCodec.KeyShare -> {
                _coinsLocal.update {
                    it.copy(
                        multisig = it.multisig.copy(
                            pairing = it.multisig.pairing.copy(
                                errorMessage = "That is a standalone Key Share meant for adding a key on the PC initiator.",
                            ),
                        ),
                    )
                }
            }
            is MultisigPairingCodec.CosignRequest -> {
                _coinsLocal.update {
                    it.copy(
                        multisig = it.multisig.copy(
                            pairing = it.multisig.pairing.copy(visible = false, errorMessage = null),
                        ),
                    )
                }
                handleCosignQrInput(trimmed)
            }
        }
    }

    private fun handleFinalVaultMessage(finalVault: MultisigPairingCodec.FinalVault) {
        val activeSession = activePairingSessionId
        val expectedPhonePk = activePairingPhonePubkey
        val expectedPhoneExtra = activePairingPhoneExtraPubkeys
        val expectedAccount = activePairingExpectedAccount

        if (activeSession != null && expectedPhonePk != null) {
            if (finalVault.isStandaloneExport || !finalVault.sessionId.contentEquals(activeSession)) {
                _coinsLocal.update {
                    it.copy(
                        multisig = it.multisig.copy(
                            pairing = it.multisig.pairing.copy(
                                isBusy = false,
                                errorMessage = "Session mismatch: this Final Vault QR is from a different pairing session. Please scan the Final Vault QR on the same PC.",
                            ),
                        ),
                    )
                }
                return
            }
            if (expectedAccount != null && finalVault.account != expectedAccount) {
                _coinsLocal.update {
                    it.copy(
                        multisig = it.multisig.copy(
                            pairing = it.multisig.pairing.copy(
                                isBusy = false,
                                errorMessage = "Safety check failed: Final Vault account (${finalVault.account}) does not match invited account ($expectedAccount). Do not save this vault.",
                            ),
                        ),
                    )
                }
                return
            }
            val phoneCosigner = finalVault.cosigners.firstOrNull { it.pubkey.contentEquals(expectedPhonePk) }
            if (phoneCosigner == null) {
                _coinsLocal.update {
                    it.copy(
                        multisig = it.multisig.copy(
                            pairing = it.multisig.pairing.copy(
                                isBusy = false,
                                errorMessage = "Safety check failed: this phone's key is missing from the vault. Do not save this vault.",
                            ),
                        ),
                    )
                }
                return
            }
            if (expectedPhoneExtra != null) {
                val poolMatches = phoneCosigner.extraPubkeys.size == expectedPhoneExtra.size &&
                    phoneCosigner.extraPubkeys.indices.all { i ->
                        phoneCosigner.extraPubkeys[i].contentEquals(expectedPhoneExtra[i])
                    }
                if (!poolMatches) {
                    _coinsLocal.update {
                        it.copy(
                            multisig = it.multisig.copy(
                                pairing = it.multisig.pairing.copy(
                                    isBusy = false,
                                    errorMessage = "Safety check failed: this phone's rotating address keypool in the Final Vault does not match the keys this phone signed. Do not save this vault.",
                                ),
                            ),
                        )
                    }
                    return
                }
            }
        } else if (expectedPhonePk != null) {
            // Came from Share My Phone Key (`k`): confirm phone's key is inside the vault.
            val phoneIncluded = finalVault.cosigners.any { it.pubkey.contentEquals(expectedPhonePk) }
            if (!phoneIncluded) {
                _coinsLocal.update {
                    it.copy(
                        multisig = it.multisig.copy(
                            pairing = it.multisig.pairing.copy(
                                errorMessage = "Safety check failed: this phone's key is missing from the vault.",
                            ),
                        ),
                    )
                }
                return
            }
        }

        val ownedPubkeys = ownedPubkeyHexSet()
        val expectedPkHex = expectedPhonePk?.let { HexCodec.encode(it) }
        val cosignersUi = finalVault.cosigners.map { c ->
            val hex = HexCodec.encode(c.pubkey)
            PairingCosignerUi(
                label = c.label.ifBlank { c.role.displayName },
                role = c.role,
                pubkeyHex = hex,
                isThisPhone = (expectedPkHex != null && hex == expectedPkHex) || hex in ownedPubkeys,
            )
        }

        pendingFinalVault = finalVault
        _coinsLocal.update {
            it.copy(
                multisig = it.multisig.copy(
                    pairing = it.multisig.pairing.copy(
                        visible = true,
                        step = MultisigPairingStep.VERIFY_SECURITY_CODE,
                        vaultName = finalVault.vaultName.ifBlank { "Shared Vault" },
                        threshold = finalVault.threshold,
                        totalKeys = finalVault.totalKeys,
                        finalVaultAddress = finalVault.bech32mAddress(),
                        finalVaultLegacyAddress = AddressCodec.formatLegacy(
                            ScrupleConstants.ADDR_VERSION_MULTISIG_SQISIGN_L1,
                            finalVault.addrHash(),
                        ),
                        securityCode = finalVault.securityCode(),
                        cosigners = cosignersUi,
                        isStandaloneImport = finalVault.isStandaloneExport,
                        manualCodeInput = "",
                        isBusy = false,
                        errorMessage = null,
                    ),
                ),
            )
        }
    }

    private suspend fun deliverPairingResponseOverLan(callbackUrl: String, responsePayload: String) {
        val result = container.lanPairingSender.postPairingResponse(callbackUrl, responsePayload)
        result.fold(
            onSuccess = {
                val sessHex = activePairingSessionId?.let { HexCodec.encode(it) }
                _coinsLocal.update {
                    it.copy(
                        multisig = it.multisig.copy(
                            pairing = it.multisig.pairing.copy(
                                step = MultisigPairingStep.SEND_RESPONSE,
                                isSendingLan = false,
                                lanDelivered = true,
                                lanWaitingForFinalVault = sessHex != null,
                                lanStatusNote = null,
                                errorMessage = null,
                            ),
                        ),
                    )
                }
                postToast("Phone paired with PC over Wi-Fi!")
                if (sessHex != null) {
                    startPollingFinalVaultOverLan(callbackUrl, sessHex)
                }
            },
            onFailure = { err ->
                runCatching {
                    android.util.Log.w("LanPairing", "LAN pairing POST failed: ${err.message}", err)
                }
                val sess = activePairingSessionId
                val handoffQr = if (sess != null) {
                    startPhoneLanHandoffServer(
                        sessionId = sess,
                        responsePayload = responsePayload,
                        preferredPeerUrl = callbackUrl,
                    )
                } else {
                    null
                }
                _coinsLocal.update {
                    it.copy(
                        multisig = it.multisig.copy(
                            pairing = it.multisig.pairing.copy(
                                step = MultisigPairingStep.SEND_RESPONSE,
                                isSendingLan = false,
                                lanHandoffQr = handoffQr,
                                lanDelivered = false,
                                lanWaitingForFinalVault = false,
                                lanStatusNote = if (handoffQr != null) {
                                    "Your PC firewall blocked direct send — hold this instant Wi-Fi QR up to your PC webcam to transfer everything in <1 second (no firewall changes needed)."
                                } else {
                                    "Couldn't reach your PC over Wi-Fi. Hold this QR up to your PC's webcam or copy the code instead."
                                },
                                errorMessage = null,
                            ),
                        ),
                    )
                }
            },
        )
    }

    private fun startPollingFinalVaultOverLan(callbackUrl: String, sessionIdHex: String) {
        lanFinalVaultPollJob?.cancel()
        lanFinalVaultPollJob = viewModelScope.launch(ioDispatcher) {
            repeat(120) {
                delay(1_500L)
                val pairing = _coinsLocal.value.multisig.pairing
                if (!pairing.visible || pairing.step == MultisigPairingStep.VERIFY_SECURITY_CODE) {
                    return@launch
                }
                val fetched = container.lanPairingSender
                    .fetchFinalVault(callbackUrl, sessionIdHex)
                    .getOrNull()
                if (!fetched.isNullOrBlank()) {
                    _coinsLocal.update {
                        it.copy(
                            multisig = it.multisig.copy(
                                pairing = it.multisig.pairing.copy(lanWaitingForFinalVault = false),
                            ),
                        )
                    }
                    handlePairingQrInput(fetched, expectFinalOnly = true)
                    return@launch
                }
            }
        }
    }

    private fun refreshSignedKeyShare() {
        val label = _coinsLocal.value.multisig.pairing.phoneLabelInput
        _coinsLocal.update {
            it.copy(
                multisig = it.multisig.copy(
                    pairing = it.multisig.pairing.copy(isBusy = true, errorMessage = null),
                ),
            )
        }
        viewModelScope.launch {
            val res = withContext(defaultDispatcher) {
                container.walletRepository.createSignedKeyShare(label)
            }
            res.fold(
                onSuccess = { (payload, pk) ->
                    activePairingPhonePubkey = pk.copyOf()
                    _coinsLocal.update {
                        it.copy(
                            multisig = it.multisig.copy(
                                pairing = it.multisig.pairing.copy(
                                    keySharePayload = payload,
                                    isBusy = false,
                                    errorMessage = null,
                                ),
                            ),
                        )
                    }
                },
                onFailure = { err ->
                    _coinsLocal.update {
                        it.copy(
                            multisig = it.multisig.copy(
                                pairing = it.multisig.pairing.copy(
                                    isBusy = false,
                                    errorMessage = err.message ?: "Failed to generate Phone Key QR",
                                ),
                            ),
                        )
                    }
                },
            )
        }
    }

    private fun presetSummaryFor(threshold: Int, totalKeys: Int): String = when {
        threshold == 2 && totalKeys == 3 ->
            "Everyday + Paper Backup: Use your PC and Phone together. If you lose a device, your written Paper Backup recovers your funds."
        threshold == 2 && totalKeys == 2 ->
            "Two-Device Vault: Both your PC and this Phone must approve every payment."
        threshold == 3 && totalKeys == 5 ->
            "High-Security / Family Vault: Any 3 of 5 keys must approve every payment."
        else ->
            "Custom Shared Vault: Requires $threshold of $totalKeys keys to approve every payment."
    }

    private fun buildMinerUiState(
        telemetry: MinerTelemetry,
        appSettings: AppSettings,
        walletState: WalletRepoState,
        nodeState: NodeConnectionState,
        fallbackPayout: PayoutAddress?,
        poolBundle: PoolStatsBundle,
    ): MinerUiState {
        val prefs = appSettings.minerPreferences
        val config = prefs.toMinerConfig(telemetry.mode)
        val walletActionLabel = if (walletState.wallets.isEmpty()) {
            "Create Wallet"
        } else {
            "Unlock Wallet"
        }
        val activeTargetMode = if (telemetry.status.isRunningOrPaused) {
            if (telemetry.isPoolMode) MiningTargetMode.POOL else MiningTargetMode.SOLO
        } else {
            appSettings.miningTargetMode
        }

        val savedPoolsUi = appSettings.poolProfiles.map { entry ->
            PoolProfileItemUi(
                id = entry.id,
                name = entry.name,
                url = entry.url,
                worker = entry.worker,
                customAddress = entry.customAddress,
                isActive = entry.id == appSettings.activePoolId,
                isTls = entry.isTls,
                isUnencryptedRemote = entry.isUnencryptedRemote,
            )
        }
        val selectedPool = savedPoolsUi.firstOrNull { it.isActive } ?: savedPoolsUi.firstOrNull()
        val defaultWalletPoolAddr = if (walletState.isUnlocked) {
            container.minerRepository.defaultPoolWalletPayoutAddress()
        } else {
            null
        }

        val local = poolBundle.local
        val draftUrlTrimmed = local.draftUrl.trim()
        val urlValidation = if (draftUrlTrimmed.isEmpty()) null else PoolUrlValidator.validatePoolUrl(draftUrlTrimmed)
        val draftAddrTrimmed = local.draftCustomAddress.trim()
        val addrValidation = if (draftAddrTrimmed.isEmpty()) {
            null
        } else {
            runCatching { AddressCodec.parseAddressForNetwork(draftAddrTrimmed, walletState.activeNetwork) }
        }
        val draftUi = PoolProfileDraftUi(
            editingPoolId = local.editingPoolId,
            name = local.draftName,
            url = local.draftUrl,
            worker = local.draftWorker,
            customAddress = local.draftCustomAddress,
            isNameValid = local.draftName.trim().isNotEmpty(),
            isUrlValid = urlValidation?.isSuccess == true,
            isUrlTls = draftUrlTrimmed.startsWith("wss://", ignoreCase = true),
            isUnencryptedRemoteUrl = urlValidation?.isSuccess == true &&
                PoolUrlValidator.isUnencryptedRemotePoolUrl(draftUrlTrimmed),
            isCustomAddressValid = addrValidation == null || addrValidation.isSuccess,
            urlError = urlValidation?.exceptionOrNull()?.message,
            addressError = addrValidation?.exceptionOrNull()?.message,
        )

        val isPoolActive = telemetry.isPoolMode && telemetry.status.isRunningOrPaused
        val ws = telemetry.pool?.takeIf { isPoolActive }
        val wsRawError = telemetry.pool?.lastError
        val rest = poolBundle.overview?.takeIf { selectedPool == null || it.poolUrl == selectedPool.url }

        val mergedPoolName = ws?.poolName?.takeIf { it.isNotBlank() }
            ?: rest?.poolName?.takeIf { it.isNotBlank() }
            ?: selectedPool?.name.orEmpty()
        val mergedPoolUrl = ws?.poolUrl?.takeIf { it.isNotBlank() }
            ?: selectedPool?.url.orEmpty()
        val mergedFeeBps = ws?.feeBps?.takeIf { it > 0 } ?: rest?.feeBps ?: 0
        val mergedMinPayout = ws?.minPayoutGrains?.takeIf { it > 0L } ?: rest?.minPayoutGrains ?: 0L
        val mergedPending = when {
            ws?.hasPendingGrains == true -> ws.pendingGrains
            rest?.minerFound == true -> rest.minerPendingGrains
            else -> ws?.pendingGrains ?: 0L
        }
        val mergedPaid = when {
            ws?.hasPaidGrains == true -> ws.paidGrains
            rest?.minerFound == true -> rest.minerPaidGrains
            else -> ws?.paidGrains ?: 0L
        }
        val hasAccountStats = (ws?.hasPendingGrains == true) ||
            (ws?.hasPaidGrains == true) ||
            (rest?.minerFound == true)
        val mergedAccepted = maxOf(ws?.acceptedShares ?: 0L, rest?.minerAcceptedShares ?: 0L)
        val mergedRejected = maxOf(ws?.rejectedShares ?: 0L, rest?.minerRejectedShares ?: 0L)
        val mergedBestDiff = maxOf(ws?.bestDifficulty ?: 0L, rest?.minerBestDifficulty ?: 0L)
        val mergedShareDiff = ws?.shareDifficulty?.takeIf { it > 0L } ?: 0L
        val mergedPoolHps = ws?.poolHps?.takeIf { it > 0L } ?: rest?.poolHashrateHps ?: 0L
        val mergedPoolWorkers = ws?.poolWorkers?.takeIf { it > 0 } ?: rest?.activeWorkers ?: 0
        val mergedPoolBlocks = maxOf(ws?.blocksFound ?: 0L, (rest?.blocksFound ?: 0).toLong())

        val localWorkerName = selectedPool?.effectiveWorker ?: PoolProtocol.DEFAULT_WORKER_NAME
        val workersUi = buildList {
            val remote = rest?.minerWorkers.orEmpty().take(8)
            var sawLocal = false
            for (w in remote) {
                val isLocal = isPoolActive && w.workerName.equals(localWorkerName, ignoreCase = true)
                if (isLocal) sawLocal = true
                add(
                    PoolWorkerItemUi(
                        workerName = w.workerName,
                        reportedHps = if (isLocal && telemetry.liveHashrateRounded > 0L) {
                            telemetry.liveHashrateRounded
                        } else {
                            w.reportedHps
                        },
                        shareDifficulty = if (isLocal && mergedShareDiff > 0L) mergedShareDiff else w.shareDifficulty,
                        bestDifficulty = if (isLocal) maxOf(w.bestDifficulty, mergedBestDiff) else w.bestDifficulty,
                        isThisDevice = isLocal,
                    )
                )
            }
            if (isPoolActive && !sawLocal) {
                add(
                    0,
                    PoolWorkerItemUi(
                        workerName = localWorkerName,
                        reportedHps = telemetry.liveHashrateRounded,
                        shareDifficulty = mergedShareDiff,
                        bestDifficulty = mergedBestDiff,
                        isThisDevice = true,
                    )
                )
            }
        }

        val canLoadWalletStats = walletState.isUnlocked &&
            !isPoolActive &&
            selectedPool != null &&
            selectedPool.customAddress.isBlank() &&
            !selectedPool.isUnencryptedRemote &&
            local.walletStatsOptInUrl != selectedPool.url

        val savedUrlKeys = savedPoolsUi.map { PoolDirectoryLogic.canonicalPoolUrlKey(it.url) }.toHashSet()
        val activeUrlKey = selectedPool?.url?.let { PoolDirectoryLogic.canonicalPoolUrlKey(it) }
        val dirSnap = poolBundle.directory.snapshot
        val directoryUi = PoolDirectoryUiState(
            entries = dirSnap?.pools.orEmpty().map { entry ->
                val urlKey = PoolDirectoryLogic.canonicalPoolUrlKey(entry.wsUrl)
                PoolDirectoryEntryUi(
                    id = entry.id,
                    name = entry.name,
                    wsUrl = entry.wsUrl,
                    regionLabel = entry.regionLabel,
                    feeBps = entry.feeBps,
                    minPayoutGrains = entry.minPayoutGrains,
                    networkSharePct = entry.stats.networkSharePct,
                    hashrateHps = entry.stats.hashrateHps,
                    workers = entry.stats.workers,
                    decentralizationScore = entry.decentralization.score,
                    isRecommended = entry.isDecentralizationRecommended,
                    isOnline = entry.isOnline,
                    isTls = entry.tls,
                    isSaved = urlKey in savedUrlKeys,
                    isActive = activeUrlKey != null && urlKey == activeUrlKey,
                    cautionReason = entry.decentralization.cautionReasons.firstOrNull(),
                )
            },
            recommendedCount = dirSnap?.recommendedPools?.size ?: 0,
            onlineCount = dirSnap?.decentralization?.onlinePoolCount ?: 0,
            riskLevel = dirSnap?.decentralization?.riskLevel ?: "healthy",
            hhiNetwork = dirSnap?.decentralization?.hhiNetwork ?: 0,
            soloUnknownSharePct = dirSnap?.decentralization?.soloUnknownSharePct ?: 0.0,
            alertTitle = dirSnap?.decentralization?.alerts?.firstOrNull()?.title,
            alertMessage = dirSnap?.decentralization?.alerts?.firstOrNull()?.message,
            filterUnder25Only = local.directoryFilterUnder25Only,
            isLoading = poolBundle.directory.loading,
            hasLoaded = dirSnap != null,
            errorMessage = poolBundle.directory.error,
        )

        val poolUiState = PoolMinerUiState(
            savedPools = savedPoolsUi,
            selectedPoolId = selectedPool?.id,
            defaultWalletPayoutAddress = defaultWalletPoolAddr,
            editorOpen = local.editorOpen,
            editorDraft = draftUi,
            directory = directoryUi,
            isPoolSessionActive = isPoolActive,
            connectedWs = ws?.connected == true,
            plaintextWs = (ws?.plaintextWs == true) || (selectedPool?.isUnencryptedRemote == true),
            poolName = mergedPoolName,
            poolUrl = mergedPoolUrl,
            feeBps = mergedFeeBps,
            minPayoutGrains = mergedMinPayout,
            pendingGrains = mergedPending,
            paidGrains = mergedPaid,
            hasAccountStats = hasAccountStats,
            acceptedShares = mergedAccepted,
            rejectedShares = mergedRejected,
            poolBlocksFound = mergedPoolBlocks,
            shareDifficulty = mergedShareDiff,
            bestDifficulty = mergedBestDiff,
            poolHashrateHps = mergedPoolHps,
            poolWorkers = mergedPoolWorkers,
            poolNetworkSharePct = rest?.poolNetworkSharePct ?: 0.0,
            estimatedNextBlockGrains = rest?.estimatedNextBlockGrains ?: 0L,
            estimatedPplnsSharePct = rest?.estimatedPplnsSharePct ?: 0.0,
            workers = workersUi,
            restLoaded = rest != null,
            isRefreshingStats = poolBundle.refreshing,
            canLoadWalletStats = canLoadWalletStats,
            wsError = if (telemetry.isPoolMode) (telemetry.lastError ?: wsRawError) else null,
            restError = if (rest == null) poolBundle.error else null,
        )

        return MinerUiState.fromTelemetry(
            telemetry = telemetry,
            config = config,
            memoryAssessment = memoryAssessment,
            walletReady = walletState.isUnlocked,
            walletActionLabel = walletActionLabel,
            nodeConnected = nodeState.isConnected,
            networkLabel = walletState.activeNetwork.name,
            fallbackPayoutIndex = fallbackPayout?.hdIndex,
            fallbackPayoutAddress = fallbackPayout?.displayAddress,
            targetMode = activeTargetMode,
            poolState = poolUiState,
        )
    }

    private fun buildNodeUiState(
        node: NodeConnectionState,
        embedded: EmbeddedNodeState,
        appSettings: AppSettings,
        flagSecure: Boolean,
        local: NodeLocalState,
    ): NodeUiState {
        val profilesUi = node.profiles.map { profile ->
            NodeProfileItemUi(
                id = profile.id,
                name = profile.name,
                rpcUrl = profile.rpcUrl,
                network = profile.network.toBadge(),
                hasCookieAuth = profile.hasAuthConfigured || profile.isEmbeddedManaged,
                isHttps = profile.isHttps,
                isLoopback = profile.isLoopback,
                isActive = profile.id == node.activeProfile?.id,
                cookieToken = profile.authToken,
                isEmbedded = profile.isEmbeddedManaged,
                isElectrum = profile.isElectrum,
            )
        }
        val activeUi = profilesUi.firstOrNull { it.isActive }
        val isEmbeddedNode = node.activeProfile?.isEmbeddedManaged == true
        val isElectrumNode = node.activeProfile?.isElectrum == true
        val isEmbeddedStarting = isEmbeddedNode && embedded.status == EmbeddedNodeStatus.STARTING
        val embeddedStatusLabel = if (!isEmbeddedNode) {
            null
        } else {
            val activeNetName = node.activeProfile?.network?.displayName ?: "Scruple"
            when (embedded.status) {
                EmbeddedNodeStatus.STARTING -> "Starting on-phone $activeNetName node…"
                EmbeddedNodeStatus.RUNNING -> buildString {
                    append("On-Phone Node")
                    if (embedded.pruneBlocks >= 288) {
                        append(" · Pruned (%,d blks)".format(Locale.US, embedded.pruneBlocks))
                    }
                    if (embedded.rpcPort > 0) {
                        append(" · :${embedded.rpcPort}")
                    }
                }
                EmbeddedNodeStatus.ERROR -> embedded.errorMessage ?: "On-phone node error"
                EmbeddedNodeStatus.STOPPED -> "On-Phone Node · Stopped"
            }
        }
        val statusBadge = if (isEmbeddedStarting) {
            NodeConnectionBadge.CONNECTING
        } else {
            when (node.status) {
                ConnectionStatus.CONNECTED -> NodeConnectionBadge.CONNECTED
                ConnectionStatus.SYNCING -> NodeConnectionBadge.SYNCING
                ConnectionStatus.CONNECTING -> NodeConnectionBadge.CONNECTING
                ConnectionStatus.DISCONNECTED -> NodeConnectionBadge.DISCONNECTED
                ConnectionStatus.UNAUTHORIZED, ConnectionStatus.ERROR -> NodeConnectionBadge.ERROR
            }
        }

        val info = node.chainInfo
        val resolvedNetwork = info?.network
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { Network.fromRpcName(it) }.getOrNull() }
            ?: node.activeProfile?.network?.let { runCatching { Network.fromRpcName(it.rpcName) }.getOrNull() }
            ?: Network.MAINNET
        val params = NetworkParams.forNetwork(resolvedNetwork)
        val epoch0SeedHex = HexCodec.encode(params.genesisRandomXSeed())
        val genesisHashHex = info?.genesisHash?.ifBlank { params.genesisHashHex() } ?: params.genesisHashHex()

        val themeOption = when (appSettings.themeMode) {
            ThemeMode.DARK -> ThemeOption.DARK
            ThemeMode.LIGHT -> ThemeOption.LIGHT
            ThemeMode.SYSTEM -> ThemeOption.SYSTEM
        }

        return NodeUiState(
            profiles = profilesUi,
            activeProfile = activeUi,
            connectionStatus = statusBadge,
            latencyMs = node.latencyMs,
            isSyncingNow = local.isSyncingNow,
            errorMessage = if (isEmbeddedStarting) null else (node.errorMessage ?: node.networkMismatchWarning),
            chainHeight = info?.height ?: 0L,
            headerHeight = info?.headerHeight ?: 0L,
            tipHashHex = info?.tipHash.orEmpty(),
            genesisHashHex = genesisHashHex,
            epoch0SeedHex = epoch0SeedHex,
            nextTargetBitsHex = info?.nextTargetBits ?: "0x00000000",
            prunedBelowHeight = info?.prunedBelowHeight ?: 0L,
            txIndexEnabled = info?.txindex ?: false,
            utxoCount = info?.utxoCount ?: 0,
            mempoolCount = node.mempool?.count ?: info?.mempoolLen ?: 0,
            mempoolBytes = node.mempool?.bytes ?: info?.mempoolBytes ?: 0L,
            feeTiers = NodeFeeTiersUi(
                minGrPerByte = node.effectiveFeeTiers.minGrPerByte,
                normalGrPerByte = node.effectiveFeeTiers.normalGrPerByte,
                priorityGrPerByte = node.effectiveFeeTiers.priorityGrPerByte,
                mempoolTxCount = node.effectiveFeeTiers.mempoolTxCount,
            ),
            recentBlocks = node.recentBlocks.map { hdr ->
                NodeBlockItemUi(
                    height = hdr.height,
                    hashHex = hdr.hash,
                    txCount = hdr.txCount,
                    sizeBytes = hdr.bytes,
                    timestampEpochSecs = hdr.timestamp,
                )
            },
            mempoolTxs = node.mempool?.txs.orEmpty().map { tx ->
                NodeMempoolTxItemUi(
                    txidHex = tx.txid,
                    inputCount = tx.inputs,
                    outputCount = tx.outputs,
                    sizeBytes = tx.bytes,
                    feeGrains = tx.fee,
                    feePerByte = tx.feePerByte,
                )
            },
            activePeers = node.peers.map { p ->
                NodePeerItemUi(
                    address = p.advertisedAddr ?: p.addr,
                    isOutbound = p.isOutbound,
                    bestHeight = p.bestHeight,
                    rttMs = p.rttMs,
                    connectedSecs = p.connectedSecs,
                    misbehaviorScore = p.misbehaviorScore,
                )
            },
            knownPeers = info?.peers.orEmpty(),
            bannedIps = node.banList.map { b ->
                NodeBanItemUi(
                    ip = b.ip,
                    score = b.score,
                    remainingSecs = b.remainingSecs,
                    reason = b.reason,
                )
            },
            selectedTab = local.selectedTab,
            themeOption = themeOption,
            screenCaptureProtectionEnabled = flagSecure,
            isTestingConnection = local.isTestingConnection,
            testConnectionResult = local.testConnectionResult,
            isEmbeddedNode = isEmbeddedNode,
            isElectrumNode = isElectrumNode,
            embeddedNodeStatus = embeddedStatusLabel,
            isEmbeddedStarting = isEmbeddedStarting,
            electrumFallbackEnabled = node.electrumFallbackEnabled,
            electrumFallbackActive = node.electrumFallbackActive,
            electrumFallbackUrl = node.electrumFallbackUrl,
            electrumChainHeight = node.electrumChainHeight,
        )
    }

    private fun mapHistoryRows(repo: WalletRepoState): List<WalletActivityRowUi> {
        val wallet = repo.activeWallet
        val network = repo.activeNetwork
        val seenTxids = HashSet<String>()
        val rows = ArrayList<WalletActivityRowUi>(repo.history.size + (wallet?.txHistory?.size ?: 0))

        for (entry in repo.history) {
            seenTxids.add(entry.txid.lowercase())
            val kind = entry.direction.toHistoryKind()
            val counterpartyHash = entry.externalOutputs.firstOrNull()?.addrHash
                ?: entry.walletOutputs.firstOrNull()?.addrHash
                ?: ""
            val counterpartyAddr = counterpartyHash.takeIf { it.length == 64 }?.let { hex ->
                runCatching {
                    AddressCodec.formatBech32m(
                        network,
                        ScrupleConstants.ADDR_VERSION_SQISIGN_L1,
                        HexCodec.decodeStrict(hex),
                    )
                }.getOrDefault(hex)
            } ?: ""
            val label = wallet?.getLabel(entry.txid)
                ?: entry.walletOutputs.firstOrNull()?.let { out ->
                    wallet?.getLabel("xsl1:${out.addrHash.lowercase()}")
                }
            rows.add(
                WalletActivityRowUi(
                    txidHex = entry.txid,
                    kind = kind,
                    netAmountGrains = entry.amount,
                    feeGrains = entry.fee,
                    timestampLabel = formatTimestamp(entry.timestamp),
                    confirmed = entry.blockHeight != null && entry.confirmations > 0L,
                    blockHeight = entry.blockHeight,
                    confirmations = entry.confirmations,
                    counterparty = counterpartyAddr,
                    label = label,
                ),
            )
        }

        // Merge local pending / fallback tx_history entries not yet returned by RPC
        if (wallet != null) {
            for (localEntry in wallet.txHistory.asReversed()) {
                val txidLower = localEntry.txidHex.lowercase()
                if (txidLower in seenTxids) continue
                val statusNote = wallet.txStatuses[localEntry.txidHex] ?: wallet.txStatuses[txidLower]
                if (statusNote?.startsWith("replaced:", ignoreCase = true) == true) continue
                seenTxids.add(txidLower)
                val kind = localEntry.direction.name.toHistoryKind()
                val signedAmount = when (kind) {
                    WalletHistoryKind.MINED, WalletHistoryKind.RECEIVED -> localEntry.amount
                    WalletHistoryKind.SENT -> -(localEntry.amount + localEntry.fee)
                    WalletHistoryKind.SELF_TRANSFER -> -localEntry.fee
                }
                rows.add(
                    WalletActivityRowUi(
                        txidHex = localEntry.txidHex,
                        kind = kind,
                        netAmountGrains = signedAmount,
                        feeGrains = localEntry.fee,
                        timestampLabel = formatTimestamp(localEntry.timestamp),
                        confirmed = localEntry.confirmed,
                        blockHeight = null,
                        confirmations = if (localEntry.confirmed) 1L else 0L,
                        counterparty = localEntry.recipientAddress,
                        label = wallet.getLabel(localEntry.txidHex) ?: statusNote,
                    ),
                )
            }
        }
        val (unconfirmedRows, confirmedRows) = rows.partition { !it.confirmed }
        return unconfirmedRows + confirmedRows
    }

    private fun buildTxDetailUi(repo: WalletRepoState, txidHex: String): TxDetailUi? {
        val rpcEntry: AddressHistoryEntryDto? = repo.history.firstOrNull {
            it.txid.equals(txidHex, ignoreCase = true)
        }
        val wallet = repo.activeWallet
        if (rpcEntry != null) {
            val kind = rpcEntry.direction.toHistoryKind()
            val bytes = rpcEntry.rawHex.length / 2
            val confirmed = rpcEntry.blockHeight != null && rpcEntry.confirmations > 0L
            val currentRate = if (bytes > 0) {
                ((rpcEntry.fee + bytes - 1) / bytes).coerceAtLeast(1L)
            } else {
                1L
            }
            val canBump = !confirmed && (kind == WalletHistoryKind.SENT || kind == WalletHistoryKind.SELF_TRANSFER)
            return TxDetailUi(
                txidHex = rpcEntry.txid,
                wtxidHex = "",
                kind = kind,
                amountGrains = kotlin.math.abs(rpcEntry.amount),
                netAmountGrains = rpcEntry.amount,
                feeGrains = rpcEntry.fee,
                bytes = bytes,
                confirmed = confirmed,
                blockHeight = rpcEntry.blockHeight,
                confirmations = rpcEntry.confirmations,
                timestampLabel = formatTimestamp(rpcEntry.timestamp),
                isCoinbase = rpcEntry.coinbase,
                walletInputs = rpcEntry.walletInputs.map { inp ->
                    TxIoItemUi(
                        idLabel = inp.outpoint.key,
                        addressOrHash = inp.addrHash,
                        amountGrains = inp.amount,
                    )
                },
                walletOutputs = rpcEntry.walletOutputs.map { out ->
                    TxIoItemUi(
                        idLabel = "#${out.outIndex}",
                        addressOrHash = out.addrHash,
                        amountGrains = out.amount,
                    )
                },
                externalOutputs = rpcEntry.externalOutputs.map { out ->
                    TxIoItemUi(
                        idLabel = "#${out.outIndex}",
                        addressOrHash = out.addrHash,
                        amountGrains = out.amount,
                    )
                },
                rawHex = rpcEntry.rawHex,
                canBumpFee = canBump,
                currentFeeRateGrPerByte = currentRate,
                suggestedBumpFeeRateGrPerByte = (currentRate + 1L).coerceAtLeast(repo.feePresets.normal),
            )
        }

        val localEntry = wallet?.txHistory?.firstOrNull {
            it.txidHex.equals(txidHex, ignoreCase = true)
        } ?: return null
        val rawHex = wallet.pendingTxRaw[localEntry.txidHex] ?: ""
        val bytes = rawHex.length / 2
        val kind = localEntry.direction.name.toHistoryKind()
        val currentRate = if (bytes > 0) ((localEntry.fee + bytes - 1) / bytes).coerceAtLeast(1L) else 1L
        return TxDetailUi(
            txidHex = localEntry.txidHex,
            kind = kind,
            amountGrains = localEntry.amount,
            netAmountGrains = if (kind == WalletHistoryKind.SENT) -(localEntry.amount + localEntry.fee) else localEntry.amount,
            feeGrains = localEntry.fee,
            bytes = bytes,
            confirmed = localEntry.confirmed,
            timestampLabel = formatTimestamp(localEntry.timestamp),
            isCoinbase = kind == WalletHistoryKind.MINED,
            walletInputs = localEntry.spentOutpoints.map { op ->
                TxIoItemUi(idLabel = op.toKeyString(), addressOrHash = "", amountGrains = 0L)
            },
            externalOutputs = listOf(
                TxIoItemUi(idLabel = "#0", addressOrHash = localEntry.recipientAddress, amountGrains = localEntry.amount),
            ),
            rawHex = rawHex,
            canBumpFee = !localEntry.confirmed && kind == WalletHistoryKind.SENT,
            currentFeeRateGrPerByte = currentRate,
            suggestedBumpFeeRateGrPerByte = (currentRate + 1L).coerceAtLeast(repo.feePresets.normal),
        )
    }

    private fun evaluateByoeStatus(source: ByoeSourceUi, input: String, mixOsRng: Boolean): ByoeStatusUi {
        val status = ByoeEntropy.evaluateStatus(source.toCore(), input, mixOsRng)
        return ByoeStatusUi(
            valid = status.valid,
            bits = status.bits,
            ready = status.ready,
            message = status.message,
        )
    }

    private fun parsePubkeyLines(raw: String): List<String> = raw
        .lineSequence()
        .map { it.substringBefore('#').trim() }
        .filter { it.isNotEmpty() }
        .toList()

    private fun formatTimestamp(epochSecs: Long?): String {
        if (epochSecs == null || epochSecs <= 0L) return "Mempool"
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        return fmt.format(Date(epochSecs * 1_000L))
    }

    private data class WalletLocalState(
        val showGrainsUnit: Boolean = false,
        val layerMode: WalletLayerMode = WalletLayerMode.ECASH,
        val activeSheet: WalletSheetMode = WalletSheetMode.NONE,
        val sendRecipient: String = "",
        val sendAmount: String = "",
        val sendMax: Boolean = false,
        val sendFeeRateGrPerByte: Long = ScrupleConstants.MIN_RELAY_FEE_PER_BYTE,
        val sendCustomFeeText: String = "1",
        val sendUseCoinControl: Boolean = false,
        val sendPreview: TxPreviewUi? = null,
        val sendPreviewError: String? = null,
        val sendShowConfirm: Boolean = false,
        val sendIsBroadcasting: Boolean = false,
        val receivePreferBech32m: Boolean = true,
        val receiveSelectedLegacyAddress: String? = null,
        val receiveLabelInput: String = "",
        val receiveShowChange: Boolean = false,
        val onboarding: WalletOnboardingUiState = WalletOnboardingUiState(),
        val bannerMessage: String? = null,
        val bannerIsError: Boolean = false,
    )

    private data class CoinsLocalState(
        val activeSegment: CoinsSegment = CoinsSegment.ACTIVITY,
        val activityQuery: String = "",
        val activityFilter: ActivityFilterUi = ActivityFilterUi.ALL,
        val coinsSourceFilter: CoinsSourceFilterUi = CoinsSourceFilterUi.ALL,
        val selectedTxDetail: TxDetailUi? = null,
        val rbfFeeRateInput: String = "2",
        val selectedUtxoKeys: Set<String> = emptySet(),
        val addressQuery: String = "",
        val addressFilter: AddressFilterUi = AddressFilterUi.ALL,
        val addressUnusedOnly: Boolean = false,
        val qrAddressModal: String? = null,
        val multisig: MultisigUiState = MultisigUiState(),
        val editingLabelTargetKey: String? = null,
        val editingLabelTitle: String = "",
        val editingLabelDraft: String = "",
        val statusBanner: String? = null,
        val statusIsError: Boolean = false,
    )

    private data class NodeSyncSignal(
        val isConnected: Boolean,
        val height: Long,
        val tipHash: String = "",
        val activeProfileId: String?,
        val effectiveNetwork: String?,
        val mempoolTxSignature: String = "",
        val usingElectrumFallback: Boolean = false,
        val isLocalIbd: Boolean = false,
    )

    private data class EcashSyncTrigger(
        val isUnlocked: Boolean,
        val walletName: String?,
        val seedFingerprint: String?,
        val network: Network,
    )

    private data class EcashLocalState(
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
    )

    private data class NodeLocalState(
        val selectedTab: NodeSubTab = NodeSubTab.BLOCKS,
        val isSyncingNow: Boolean = false,
        val isTestingConnection: Boolean = false,
        val testConnectionResult: String? = null,
    )

    private data class PoolLocalState(
        val editorOpen: Boolean = false,
        val editingPoolId: String? = null,
        val draftName: String = "",
        val draftUrl: String = "",
        val draftWorker: String = PoolProtocol.DEFAULT_WORKER_NAME,
        val draftCustomAddress: String = "",
        val walletStatsOptInUrl: String? = null,
        val directoryFilterUnder25Only: Boolean = true,
    )

    private data class PoolDirectoryBundle(
        val snapshot: PoolDirectorySnapshot? = null,
        val error: String? = null,
        val loading: Boolean = false,
    )

    private data class PoolStatsBundle(
        val overview: PoolRestOverview? = null,
        val error: String? = null,
        val refreshing: Boolean = false,
        val local: PoolLocalState = PoolLocalState(),
        val directory: PoolDirectoryBundle = PoolDirectoryBundle(),
    )

    private data class MinerBaseInputs(
        val telemetry: MinerTelemetry,
        val appSettings: AppSettings,
        val walletState: WalletRepoState,
        val nodeState: NodeConnectionState,
        val fallbackPayout: PayoutAddress?,
    )

    private data class PoolPollSignal(
        val shouldPoll: Boolean,
        val profile: SavedPoolProfile?,
        val includeWallet: Boolean,
        val network: Network,
    )

    class Factory(
        private val container: AppContainer,
        private val memoryAssessment: MemoryGuard.MemoryAssessment? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(MainViewModel::class.java)) {
                "Unsupported ViewModel class: ${modelClass.name}"
            }
            return MainViewModel(
                container = container,
                memoryAssessment = memoryAssessment,
            ) as T
        }
    }

    companion object {
        private const val POOL_STATS_POLL_INTERVAL_MS = 20_000L
        private const val BACKGROUND_RESCAN_INTERVAL_MS = 45_000L
        private const val BACKGROUND_RESCAN_MAX_BACKOFF_MS = 300_000L

        private val SENSITIVE_SHEETS = setOf(
            WalletSheetMode.CREATE,
            WalletSheetMode.BACKUP,
            WalletSheetMode.VIEW_SEED_PHRASE,
            WalletSheetMode.RECOVER,
            WalletSheetMode.UNLOCK,
            WalletSheetMode.ENCRYPT,
            WalletSheetMode.RENAME,
            WalletSheetMode.SUBSEED_PROVISION,
        )

        private val SENSITIVE_ECASH_SHEETS = setOf(
            EcashSheetMode.BACKUP_MNEMONIC,
        )

        private fun ByoeSourceUi.toCore(): EntropySource = when (this) {
            ByoeSourceUi.OS_RANDOM -> EntropySource.OS_RANDOM
            ByoeSourceUi.DICE_ROLLS -> EntropySource.DICE_ROLLS
            ByoeSourceUi.COIN_FLIPS -> EntropySource.COIN_FLIPS
            ByoeSourceUi.RAW_HEX -> EntropySource.RAW_HEX
            ByoeSourceUi.FREEFORM_TEXT -> EntropySource.FREEFORM_TEXT
        }

        private fun NetworkType.toBadge(): NodeNetworkBadge = when (this) {
            NetworkType.MAINNET -> NodeNetworkBadge.MAINNET
            NetworkType.TESTNET -> NodeNetworkBadge.TESTNET
            NetworkType.DEVNET -> NodeNetworkBadge.DEVNET
        }

        private fun NodeNetworkBadge.toNetworkType(): NetworkType = when (this) {
            NodeNetworkBadge.MAINNET -> NetworkType.MAINNET
            NodeNetworkBadge.TESTNET -> NetworkType.TESTNET
            NodeNetworkBadge.DEVNET -> NetworkType.DEVNET
        }

        private fun NetworkType.toCoreNetwork(): Network = when (this) {
            NetworkType.MAINNET -> Network.MAINNET
            NetworkType.TESTNET -> Network.TESTNET
            NetworkType.DEVNET -> Network.DEVNET
        }

        private fun NetworkType.toDisplayName(): String = when (this) {
            NetworkType.MAINNET -> "Mainnet"
            NetworkType.TESTNET -> "Testnet"
            NetworkType.DEVNET -> "Devnet"
        }

        private fun String.toHistoryKind(): WalletHistoryKind = when (trim().lowercase(Locale.US)) {
            "mined" -> WalletHistoryKind.MINED
            "received" -> WalletHistoryKind.RECEIVED
            "sent" -> WalletHistoryKind.SENT
            else -> WalletHistoryKind.SELF_TRANSFER
        }

        private fun TxBuildPreview.toUi(): TxPreviewUi = TxPreviewUi(
            sendAmountGrains = sendAmount,
            exactBytes = exactBytes,
            feeGrains = fee,
            effectiveFeeRate = effectiveFeeRate,
            changeGrains = changeAmount,
            changeAbsorbedAsFeeGrains = changeAbsorbedAsFee,
            inputCount = inputCount,
            outputCount = outputCount,
        )
    }
}
