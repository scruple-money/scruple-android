package com.scruple.wallet.ui.miner

import androidx.compose.runtime.Immutable
import com.scruple.wallet.miner.MinerConfig
import com.scruple.wallet.miner.MinerLogEntry
import com.scruple.wallet.miner.MinerStatus
import com.scruple.wallet.miner.MinerTelemetry
import com.scruple.wallet.miner.MiningMode
import com.scruple.wallet.miner.pool.MiningTargetMode
import com.scruple.wallet.miner.pool.PoolProtocol
import com.scruple.wallet.miner.pow.MemoryGuard

/**
 * Saved mining pool profile item displayed in the Pool selector.
 */
@Immutable
data class PoolProfileItemUi(
    val id: String,
    val name: String,
    val url: String,
    val worker: String,
    val customAddress: String,
    val isActive: Boolean,
    val isTls: Boolean,
    val isUnencryptedRemote: Boolean,
) {
    val effectiveWorker: String
        get() = worker.trim().ifEmpty { PoolProtocol.DEFAULT_WORKER_NAME }
}

/**
 * Draft form state for adding or editing a saved mining pool profile.
 */
@Immutable
data class PoolProfileDraftUi(
    val editingPoolId: String? = null,
    val name: String = "",
    val url: String = "",
    val worker: String = PoolProtocol.DEFAULT_WORKER_NAME,
    val customAddress: String = "",
    val isNameValid: Boolean = false,
    val isUrlValid: Boolean = false,
    val isUrlTls: Boolean = false,
    val isUnencryptedRemoteUrl: Boolean = false,
    val isCustomAddressValid: Boolean = true,
    val urlError: String? = null,
    val addressError: String? = null,
) {
    val isEditing: Boolean get() = editingPoolId != null
    val canSave: Boolean get() = isNameValid && isUrlValid && isCustomAddressValid
}

/**
 * Lightweight connected worker row shown in the Pool view.
 */
@Immutable
data class PoolWorkerItemUi(
    val workerName: String,
    val reportedHps: Long = 0L,
    val shareDifficulty: Long = 0L,
    val bestDifficulty: Long = 0L,
    val isThisDevice: Boolean = false,
)

/**
 * Live directory pool entry fetched from `https://pools.scruple.money/api/v1/pools`.
 */
@Immutable
data class PoolDirectoryEntryUi(
    val id: String,
    val name: String,
    val wsUrl: String,
    val regionLabel: String = "",
    val feeBps: Int = 0,
    val minPayoutGrains: Long = 0L,
    val networkSharePct: Double = 0.0,
    val hashrateHps: Long = 0L,
    val workers: Int = 0,
    val decentralizationScore: Int = 0,
    val isRecommended: Boolean = false,
    val isOnline: Boolean = false,
    val isTls: Boolean = true,
    val isSaved: Boolean = false,
    val isActive: Boolean = false,
    val cautionReason: String? = null,
)

@Immutable
data class PoolDirectoryUiState(
    val entries: List<PoolDirectoryEntryUi> = emptyList(),
    val recommendedCount: Int = 0,
    val onlineCount: Int = 0,
    val riskLevel: String = "healthy",
    val hhiNetwork: Int = 0,
    val soloUnknownSharePct: Double = 0.0,
    val alertTitle: String? = null,
    val alertMessage: String? = null,
    val filterUnder25Only: Boolean = true,
    val isLoading: Boolean = false,
    val hasLoaded: Boolean = false,
    val errorMessage: String? = null,
)

/**
 * Lightweight pooled mining state combining live `scruple-pool-v1` WS telemetry with optional
 * `/api/v1/stats` & `/api/v1/miner/{addr}` REST summaries.
 */
@Immutable
data class PoolMinerUiState(
    val savedPools: List<PoolProfileItemUi> = emptyList(),
    val selectedPoolId: String? = null,
    val defaultWalletPayoutAddress: String? = null,
    val editorOpen: Boolean = false,
    val editorDraft: PoolProfileDraftUi = PoolProfileDraftUi(),
    val directory: PoolDirectoryUiState = PoolDirectoryUiState(),
    val isPoolSessionActive: Boolean = false,
    val connectedWs: Boolean = false,
    val plaintextWs: Boolean = false,
    val poolName: String = "",
    val poolUrl: String = "",
    val feeBps: Int = 0,
    val minPayoutGrains: Long = 0L,
    val pendingGrains: Long = 0L,
    val paidGrains: Long = 0L,
    val hasAccountStats: Boolean = false,
    val acceptedShares: Long = 0L,
    val rejectedShares: Long = 0L,
    val poolBlocksFound: Long = 0L,
    val shareDifficulty: Long = 0L,
    val bestDifficulty: Long = 0L,
    val poolHashrateHps: Long = 0L,
    val poolWorkers: Int = 0,
    val poolNetworkSharePct: Double = 0.0,
    val estimatedNextBlockGrains: Long = 0L,
    val estimatedPplnsSharePct: Double = 0.0,
    val workers: List<PoolWorkerItemUi> = emptyList(),
    val restLoaded: Boolean = false,
    val isRefreshingStats: Boolean = false,
    val canLoadWalletStats: Boolean = false,
    val wsError: String? = null,
    val restError: String? = null,
    val poolsDirectoryUrl: String = PoolProtocol.POOLS_DIRECTORY_URL,
) {
    val selectedPool: PoolProfileItemUi?
        get() = savedPools.firstOrNull { it.id == selectedPoolId } ?: savedPools.firstOrNull()

    val effectivePayoutAddress: String?
        get() {
            val custom = selectedPool?.customAddress?.trim().orEmpty()
            return if (custom.isNotEmpty()) custom else defaultWalletPayoutAddress
        }
}

/**
 * Immutable UI state for the Mine tab, aligned directly with [MinerTelemetry] and [MinerConfig].
 */
@Immutable
data class MinerUiState(
    val targetMode: MiningTargetMode = MiningTargetMode.SOLO,
    val status: MinerStatus = MinerStatus.IDLE,
    val mode: MiningMode = MiningMode.CONTINUOUS,
    val liveHashrateHps: Double = 0.0,
    val peakHashrateHps: Double = 0.0,
    val totalHashes: Long = 0L,
    val blocksFound: Long = 0L,
    val blocksAccepted: Long = 0L,
    val blocksRejected: Long = 0L,
    val currentHeight: Long = 0L,
    val currentTargetBitsHex: String = "0x00000000",
    val currentDifficultyWork: String = "0",
    val activePayoutIndex: Int? = null,
    val activePayoutAddress: String? = null,
    val threads: Int = MinerConfig.defaultThreads(),
    val maxThreads: Int = MinerConfig.maxThreads(),
    val fullMemoryRequested: Boolean = false,
    val fullMemoryActive: Boolean = false,
    val fullMemorySupported: Boolean = true,
    val memoryWarningReason: String? = null,
    val deviceTotalRamGb: Double? = null,
    val jitActive: Boolean = true,
    val activeThreads: Int = 0,
    val uptimeMillis: Long = 0L,
    val requireCharging: Boolean = true,
    val pauseOnThermalThrottle: Boolean = true,
    val isCharging: Boolean = false,
    val batteryTempC: Float? = null,
    val thermalStatus: Int = 0,
    val lastError: String? = null,
    val walletReady: Boolean = false,
    val walletActionLabel: String = "Unlock Wallet",
    val nodeConnected: Boolean = false,
    val networkLabel: String = "MAINNET",
    val logs: List<MinerLogEntry> = emptyList(),
    val pool: PoolMinerUiState = PoolMinerUiState(),
) {
    val isRunningOrPaused: Boolean get() = status.isRunningOrPaused
    val isPaused: Boolean get() = status.isPaused
    val isMainnet: Boolean get() = networkLabel.equals("MAINNET", ignoreCase = true)
    val isSoloSessionActive: Boolean get() = isRunningOrPaused && mode != MiningMode.POOL
    val isPoolSessionActive: Boolean get() = isRunningOrPaused && mode == MiningMode.POOL
    val canStartMining: Boolean get() = !isRunningOrPaused && walletReady && nodeConnected
    val canStartPoolMining: Boolean
        get() {
            if (isRunningOrPaused) return false
            val selected = pool.selectedPool ?: return false
            return walletReady || selected.customAddress.isNotBlank()
        }

    companion object {
        fun fromTelemetry(
            telemetry: MinerTelemetry,
            config: MinerConfig,
            memoryAssessment: MemoryGuard.MemoryAssessment? = null,
            walletReady: Boolean = true,
            walletActionLabel: String = "Unlock Wallet",
            nodeConnected: Boolean = true,
            networkLabel: String = "MAINNET",
            fallbackPayoutIndex: Int? = null,
            fallbackPayoutAddress: String? = null,
            targetMode: MiningTargetMode = MiningTargetMode.SOLO,
            poolState: PoolMinerUiState = PoolMinerUiState(),
        ): MinerUiState {
            val totalRamGb = memoryAssessment?.totalRamBytes
                ?.takeIf { it > 0L }
                ?.let { it.toDouble() / (1024.0 * 1024.0 * 1024.0) }
            return MinerUiState(
                targetMode = targetMode,
                status = telemetry.status,
                mode = telemetry.mode,
                liveHashrateHps = telemetry.liveHashrateHps,
                peakHashrateHps = telemetry.peakHashrateHps,
                totalHashes = telemetry.totalHashes,
                blocksFound = telemetry.blocksFound,
                blocksAccepted = telemetry.blocksAccepted,
                blocksRejected = telemetry.blocksRejected,
                currentHeight = telemetry.currentHeight,
                currentTargetBitsHex = telemetry.currentTargetBitsHex,
                currentDifficultyWork = telemetry.currentDifficultyWork,
                activePayoutIndex = telemetry.activePayoutAddress?.hdIndex ?: fallbackPayoutIndex,
                activePayoutAddress = telemetry.activePayoutAddress?.displayAddress ?: fallbackPayoutAddress,
                threads = config.threads.coerceIn(1, MinerConfig.maxThreads()),
                maxThreads = MinerConfig.maxThreads(),
                fullMemoryRequested = config.fullMemory,
                fullMemoryActive = telemetry.fullMemoryActive,
                fullMemorySupported = memoryAssessment?.fullMemorySupported ?: true,
                memoryWarningReason = memoryAssessment?.warningReason,
                deviceTotalRamGb = totalRamGb,
                jitActive = telemetry.jitActive,
                activeThreads = telemetry.activeThreads,
                uptimeMillis = telemetry.uptimeMillis,
                requireCharging = config.requireCharging,
                pauseOnThermalThrottle = config.pauseOnThermalThrottle,
                isCharging = telemetry.isCharging,
                batteryTempC = telemetry.batteryTempC,
                thermalStatus = telemetry.thermalStatus,
                lastError = telemetry.lastError,
                walletReady = walletReady,
                walletActionLabel = walletActionLabel,
                nodeConnected = nodeConnected,
                networkLabel = networkLabel,
                logs = telemetry.logs,
                pool = poolState,
            )
        }
    }
}

/**
 * Callback interface decoupling [MinerScreen] from ViewModels/Repositories.
 */
@Immutable
data class MinerActions(
    val onSelectTargetMode: (MiningTargetMode) -> Unit = {},
    val onStartContinuous: () -> Unit = {},
    val onStartSingleBlock: () -> Unit = {},
    val onStartPoolMining: () -> Unit = {},
    val onStop: () -> Unit = {},
    val onPause: () -> Unit = {},
    val onResume: () -> Unit = {},
    val onThreadsChanged: (Int) -> Unit = {},
    val onFullMemoryChanged: (Boolean) -> Unit = {},
    val onRequireChargingChanged: (Boolean) -> Unit = {},
    val onPauseOnThermalChanged: (Boolean) -> Unit = {},
    val onCopyPayoutAddress: (String) -> Unit = {},
    val onOpenWallet: () -> Unit = {},
    val onSelectPool: (String) -> Unit = {},
    val onOpenAddPool: () -> Unit = {},
    val onOpenEditPool: (String) -> Unit = {},
    val onCancelPoolEditor: () -> Unit = {},
    val onPoolDraftChanged: (name: String, url: String, worker: String, customAddress: String) -> Unit = { _, _, _, _ -> },
    val onSavePoolProfile: () -> Unit = {},
    val onRemovePoolProfile: (String) -> Unit = {},
    val onRefreshPoolStats: () -> Unit = {},
    val onLoadWalletPoolStats: () -> Unit = {},
    val onOpenPoolsDirectory: () -> Unit = {},
    val onRefreshPoolDirectory: () -> Unit = {},
    val onPickDecentralizedPool: () -> Unit = {},
    val onSyncRecommendedPools: () -> Unit = {},
    val onToggleDirectoryUnder25Filter: (Boolean) -> Unit = {},
    val onUseDirectoryPool: (String) -> Unit = {},
    val onSaveDirectoryPool: (String) -> Unit = {},
)
