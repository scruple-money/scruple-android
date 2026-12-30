package com.scruple.wallet.data.repository

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.scruple.wallet.BuildConfig
import com.scruple.wallet.core.codec.HexCodec
import com.scruple.wallet.core.crypto.AddressCodec
import com.scruple.wallet.core.params.Network
import com.scruple.wallet.core.params.ScrupleConstants
import com.scruple.wallet.data.settings.MinerPreferences
import com.scruple.wallet.data.settings.SettingsRepository
import com.scruple.wallet.miner.BlockSubmissionResult
import com.scruple.wallet.miner.BlockTemplate
import com.scruple.wallet.miner.ChainTip
import com.scruple.wallet.miner.MinerConfig
import com.scruple.wallet.miner.MinerController
import com.scruple.wallet.miner.MinerTelemetry
import com.scruple.wallet.miner.MinerWorkSource
import com.scruple.wallet.miner.MiningMode
import com.scruple.wallet.miner.PayoutAddress
import com.scruple.wallet.miner.pool.MiningTargetMode
import com.scruple.wallet.miner.pool.OkHttpPoolDirectoryClient
import com.scruple.wallet.miner.pool.OkHttpPoolRestClient
import com.scruple.wallet.miner.pool.PoolDirectoryApi
import com.scruple.wallet.miner.pool.PoolDirectoryEntry
import com.scruple.wallet.miner.pool.PoolDirectoryLogic
import com.scruple.wallet.miner.pool.PoolDirectorySnapshot
import com.scruple.wallet.miner.pool.PoolMineConfig
import com.scruple.wallet.miner.pool.PoolProtocol
import com.scruple.wallet.miner.pool.PoolRestApi
import com.scruple.wallet.miner.pool.PoolRestOverview
import com.scruple.wallet.miner.pool.PoolUrlValidator
import com.scruple.wallet.miner.pool.SavedPoolProfile
import com.scruple.wallet.miner.service.MinerForegroundService
import com.scruple.wallet.network.dto.MineResultDto
import com.scruple.wallet.network.node.NodeManager
import com.scruple.wallet.network.rpc.ScrupleRpcApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Bridges [MinerController] and [MinerForegroundService] with live node RPC ([NodeManager]),
 * non-burn rotating wallet payout addresses ([WalletRepository]), and persisted hardware guard
 * preferences ([SettingsRepository]).
 *
 * Implements [MinerWorkSource] directly:
 * - [getCurrentTip] polls `info` for 200ms stale-template detection.
 * - [peekNextPayoutAddress] resolves the lowest unused even receive address WITHOUT burning it
 *   if mining stops or is cancelled.
 * - [fetchBlockTemplate] calls `get_block_template` with the Bech32m payout address.
 * - [submitBlock] submits the solved block via `submit_block`.
 * - [onBlockAccepted] strictly commits/labels (`"Mined block #<height>"` on both address and
 *   `<height>:0:0` coinbase outpoint), persists the wallet, and rotates to the next unused even address.
 */
class MinerRepository(
    private val nodeManager: NodeManager,
    private val walletRepository: WalletRepository,
    private val settingsRepository: SettingsRepository,
    private val minerController: MinerController,
    private val appContext: Context? = null,
    private val useForegroundService: Boolean = (appContext != null),
    private val poolRestApi: PoolRestApi = OkHttpPoolRestClient(),
    private val poolDirectoryApi: PoolDirectoryApi = OkHttpPoolDirectoryClient(),
) : MinerWorkSource {

    private val _poolRestOverview = MutableStateFlow<PoolRestOverview?>(null)
    val poolRestOverview: StateFlow<PoolRestOverview?> = _poolRestOverview.asStateFlow()

    private val _poolRestError = MutableStateFlow<String?>(null)
    val poolRestError: StateFlow<String?> = _poolRestError.asStateFlow()

    private val _poolRestRefreshing = MutableStateFlow(false)
    val poolRestRefreshing: StateFlow<Boolean> = _poolRestRefreshing.asStateFlow()

    private val _poolDirectory = MutableStateFlow<PoolDirectorySnapshot?>(null)
    val poolDirectory: StateFlow<PoolDirectorySnapshot?> = _poolDirectory.asStateFlow()

    private val _poolDirectoryError = MutableStateFlow<String?>(null)
    val poolDirectoryError: StateFlow<String?> = _poolDirectoryError.asStateFlow()

    private val _poolDirectoryLoading = MutableStateFlow(false)
    val poolDirectoryLoading: StateFlow<Boolean> = _poolDirectoryLoading.asStateFlow()

    /** Live solo/pool miner telemetry stream from the single shared [MinerController]. */
    val telemetry: StateFlow<MinerTelemetry>
        get() = minerController.telemetry

    /** Active [MinerController] configuration snapshot. */
    val config: StateFlow<MinerConfig>
        get() = minerController.config

    /** Persisted hardware/mining guard preferences stream. */
    val preferences: Flow<MinerPreferences>
        get() = settingsRepository.minerPreferencesFlow

    /** Persisted saved mining pool profiles stream. */
    val poolProfiles: Flow<List<SavedPoolProfile>>
        get() = settingsRepository.poolProfilesFlow

    /** Persisted active mining pool profile ID stream. */
    val activePoolId: Flow<String?>
        get() = settingsRepository.activePoolIdFlow

    /** Persisted Solo vs Pool target mode stream. */
    val miningTargetMode: Flow<MiningTargetMode>
        get() = settingsRepository.miningTargetModeFlow

    /** Whether a solo or pool mining session is currently active or paused. */
    val isActive: Boolean
        get() = telemetry.value.status.isRunningOrPaused

    // -----------------------------------------------------------------------
    // MinerWorkSource Implementation
    // -----------------------------------------------------------------------

    override suspend fun getCurrentTip(): ChainTip {
        val rpc = requireActiveRpcClient()
        val info = rpc.getInfo().getOrThrow()
        return ChainTip(
            height = info.height,
            tipHashHex = info.tipHash,
        )
    }

    override suspend fun peekNextPayoutAddress(): PayoutAddress {
        ensureWalletReadyForMining()
        return walletRepository.peekUnusedMiningPayoutAddress().getOrThrow()
    }

    override suspend fun fetchBlockTemplate(payoutAddress: PayoutAddress): BlockTemplate {
        val rpc = requireActiveRpcClient()
        val dto = rpc.getBlockTemplate(payoutAddress.displayAddress).getOrThrow()
        return BlockTemplate(
            height = dto.height,
            prevHashHex = dto.prevHash,
            targetBits = dto.targetBitsU32.toInt(),
            seedHash = HexCodec.decodeStrict(dto.seedHash),
            headerBytes = HexCodec.decodeStrict(dto.headerHex),
            blockBytes = HexCodec.decodeStrict(dto.blockHex),
        )
    }

    override suspend fun submitBlock(solvedBlockBytes: ByteArray, height: Long): BlockSubmissionResult {
        val rpc = nodeManager.activeClient.value
            ?: return BlockSubmissionResult.Rejected("No active Scruple node configured")
        val blockHex = HexCodec.encode(solvedBlockBytes)
        return rpc.submitBlock(blockHex).fold(
            onSuccess = { dto ->
                BlockSubmissionResult.Accepted(
                    height = dto.height,
                    blockHashHex = dto.hash,
                )
            },
            onFailure = { err ->
                if (err is CancellationException) throw err
                BlockSubmissionResult.Rejected(
                    reason = err.message ?: err::class.simpleName ?: "Block submission rejected",
                )
            },
        )
    }

    override suspend fun onBlockAccepted(
        payoutAddress: PayoutAddress,
        acceptedHeight: Long,
    ): PayoutAddress =
        walletRepository.commitMinedBlockPayout(payoutAddress, acceptedHeight).getOrThrow()

    override suspend fun onMiningCancelled(payoutAddress: PayoutAddress) {
        // Intentionally a no-op: preserves the non-burn invariant so cancelled/stopped mining
        // never burns or skips unused HD receive addresses.
    }

    // -----------------------------------------------------------------------
    // Preferences & Session Lifecycle Orchestration
    // -----------------------------------------------------------------------

    /** Build a [MinerConfig] from persisted [MinerPreferences] for the requested [mode]. */
    suspend fun currentMinerConfig(mode: MiningMode = MiningMode.CONTINUOUS): MinerConfig {
        val prefs = settingsRepository.getSettings().minerPreferences
        return prefs.toMinerConfig(mode)
    }

    suspend fun updatePreferences(preferences: MinerPreferences) {
        settingsRepository.updateMinerPreferences(preferences)
    }

    suspend fun updatePreferences(transform: (MinerPreferences) -> MinerPreferences) {
        settingsRepository.updateMinerPreferences(transform)
    }

    /**
     * Start solo RandomX mining in [mode] (`CONTINUOUS` or `SINGLE_BLOCK`).
     * Validates that an active node RPC client and an unlocked wallet are available first.
     */
    suspend fun startMining(
        mode: MiningMode = MiningMode.CONTINUOUS,
        configOverride: MinerConfig? = null,
    ): Result<MinerConfig> = try {
        requireActiveRpcClient()
        ensureWalletReadyForMining()

        val prefs = settingsRepository.getSettings().minerPreferences
        val resolvedConfig = configOverride ?: prefs.toMinerConfig(mode)

        if (useForegroundService && appContext != null && prefs.backgroundNotification) {
            MinerForegroundService.registerControllerProvider { minerController }
            MinerForegroundService.registerWorkSourceProvider { this }
            val intent = MinerForegroundService.createStartIntent(appContext, resolvedConfig)
            ContextCompat.startForegroundService(appContext, intent)
        } else {
            minerController.start(workSource = this, config = resolvedConfig)
        }
        Result.success(resolvedConfig)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }

    // -----------------------------------------------------------------------
    // Pool Mining Profiles, Session Lifecycle & Lightweight REST Stats
    // -----------------------------------------------------------------------

    /**
     * Resolve the stable primary receive address (first non-change key, Bech32m for active network)
     * used as the default pool payout address when a pool profile leaves `customAddress` blank.
     * Matches `default_pool_wallet_payout_address()` in `scruple-gui`.
     */
    fun defaultPoolWalletPayoutAddress(): String? {
        val walletState = walletRepository.state.value
        val wallet = walletState.activeWallet ?: return null
        val key = wallet.keys.firstOrNull { !it.isChange } ?: wallet.keys.firstOrNull() ?: return null
        return runCatching {
            AddressCodec.formatBech32m(
                walletState.activeNetwork,
                ScrupleConstants.ADDR_VERSION_SQISIGN_L1,
                key.addrHashBytes(),
            )
        }.getOrElse { key.address }
    }

    suspend fun setMiningTargetMode(mode: MiningTargetMode) {
        settingsRepository.setMiningTargetMode(mode)
    }

    suspend fun savePoolProfile(
        profile: SavedPoolProfile,
        selectAsActive: Boolean = true,
    ): Result<SavedPoolProfile> = try {
        val cleanName = PoolUrlValidator.sanitizePoolDisplayStr(profile.name, 48)
        require(cleanName.isNotEmpty()) { "Pool display name is required" }
        val normalizedUrl = PoolUrlValidator.validatePoolUrl(profile.url).getOrThrow()
        val cleanAddr = profile.customAddress.trim()
        if (cleanAddr.isNotEmpty()) {
            val activeNet = walletRepository.state.value.activeNetwork
            AddressCodec.parseAddressForNetwork(cleanAddr, activeNet)
        }
        val cleanProfile = profile.copy(
            name = cleanName,
            url = normalizedUrl,
            worker = PoolUrlValidator.sanitizePoolDisplayStr(profile.worker, 32),
            customAddress = cleanAddr,
        )

        val settings = settingsRepository.getSettings()
        val existingIdx = settings.poolProfiles.indexOfFirst { it.id == cleanProfile.id }
        val updated = if (existingIdx >= 0) {
            settings.poolProfiles.toMutableList().apply { set(existingIdx, cleanProfile) }
        } else {
            settings.poolProfiles + cleanProfile
        }
        val nextActiveId = if (selectAsActive) cleanProfile.id else (settings.activePoolId ?: cleanProfile.id)
        settingsRepository.savePoolProfiles(updated, nextActiveId)
        Result.success(cleanProfile)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }

    suspend fun removePoolProfile(poolId: String): Result<Unit> = try {
        val settings = settingsRepository.getSettings()
        val remaining = settings.poolProfiles.filterNot { it.id == poolId }
        val nextActiveId = if (settings.activePoolId == poolId) {
            remaining.firstOrNull()?.id
        } else {
            settings.activePoolId
        }
        settingsRepository.savePoolProfiles(remaining, nextActiveId)
        if (_poolRestOverview.value != null && settings.poolProfiles.firstOrNull { it.id == poolId }?.url == _poolRestOverview.value?.poolUrl) {
            _poolRestOverview.value = null
            _poolRestError.value = null
        }
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }

    suspend fun selectActivePool(poolId: String): Result<SavedPoolProfile> = try {
        val settings = settingsRepository.getSettings()
        val target = settings.poolProfiles.firstOrNull { it.id == poolId }
            ?: throw IllegalArgumentException("Pool profile not found")
        settingsRepository.setActivePoolId(target.id)
        if (_poolRestOverview.value?.poolUrl != target.url) {
            _poolRestOverview.value = null
            _poolRestError.value = null
        }
        Result.success(target)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }

    /**
     * Start pooled RandomX mining against [profile] (or the currently active saved pool).
     * Unlike solo mining, pooled mining does NOT require an active RPC node connection; it only
     * requires a valid saved pool and either a custom payout address or an unlocked wallet.
     */
    suspend fun startPoolMining(
        profile: SavedPoolProfile? = null,
        configOverride: MinerConfig? = null,
    ): Result<MinerConfig> = try {
        val settings = settingsRepository.getSettings()
        val targetProfile = profile
            ?: settings.poolProfiles.firstOrNull { it.id == settings.activePoolId }
            ?: settings.poolProfiles.firstOrNull()
            ?: throw IllegalStateException("Add or select a mining pool first")

        val normalizedUrl = PoolUrlValidator.validatePoolUrl(targetProfile.url).getOrThrow()
        val activeNetwork = walletRepository.state.value.activeNetwork

        val customAddr = targetProfile.customAddress.trim()
        val rewardAddress = if (customAddr.isNotEmpty()) {
            AddressCodec.parseAddressForNetwork(customAddr, activeNetwork)
            customAddr
        } else {
            ensureWalletReadyForMining()
            defaultPoolWalletPayoutAddress()
                ?: throw IllegalStateException("Wallet has no receive address available for pool payout")
        }

        val prefs = settings.minerPreferences
        val resolvedConfig = (configOverride ?: prefs.toMinerConfig(MiningMode.POOL))
            .copy(mode = MiningMode.POOL)
        val poolConfig = PoolMineConfig(
            poolId = targetProfile.id,
            poolName = targetProfile.name,
            poolUrl = normalizedUrl,
            rewardAddress = rewardAddress,
            workerName = targetProfile.effectiveWorkerName,
            expectedNetwork = activeNetwork,
            agent = "scruple-android/${BuildConfig.VERSION_NAME}",
        )

        if (useForegroundService && appContext != null && prefs.backgroundNotification) {
            MinerForegroundService.registerControllerProvider { minerController }
            val intent = MinerForegroundService.createStartPoolIntent(
                context = appContext,
                poolConfig = poolConfig,
                config = resolvedConfig,
            )
            ContextCompat.startForegroundService(appContext, intent)
        } else {
            minerController.startPool(poolConfig = poolConfig, config = resolvedConfig)
        }
        Result.success(resolvedConfig)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }

    /**
     * Fetch lightweight pool stats (`/api/v1/stats` and optionally `/api/v1/miner/{addr}`).
     * Privacy guard: wallet address is only queried over REST when [includeWalletAddress] is true
     * and the pool endpoint is not an unencrypted remote `ws://` URL (or when a custom payout
     * address was explicitly saved on the profile).
     */
    suspend fun refreshPoolStats(
        profile: SavedPoolProfile,
        includeWalletAddress: Boolean = false,
        expectedNetwork: Network = walletRepository.state.value.activeNetwork,
    ): Result<PoolRestOverview> {
        _poolRestRefreshing.value = true
        return try {
            val customAddr = profile.customAddress.trim()
            val lookupAddress = when {
                customAddr.isNotEmpty() -> customAddr
                includeWalletAddress && !profile.isUnencryptedRemote -> defaultPoolWalletPayoutAddress()
                else -> null
            }
            val result = poolRestApi.fetchOverview(
                poolUrl = profile.url,
                payoutAddress = lookupAddress,
                expectedNetwork = expectedNetwork,
            )
            result.fold(
                onSuccess = { overview ->
                    _poolRestOverview.value = overview
                    _poolRestError.value = null
                },
                onFailure = { err ->
                    _poolRestError.value = PoolUrlValidator.sanitizePoolDisplayStr(
                        err.message ?: err::class.simpleName ?: "Pool stats unavailable",
                        160,
                    )
                },
            )
            result
        } finally {
            _poolRestRefreshing.value = false
        }
    }

    fun clearPoolStatsCache() {
        _poolRestOverview.value = null
        _poolRestError.value = null
    }

    fun clearPoolDirectoryCache() {
        _poolDirectory.value = null
        _poolDirectoryError.value = null
    }

    /**
     * Fetch live pool telemetry and decentralization recommendations from
     * `https://pools.scruple.money/api/v1/pools` (Mainnet).
     */
    suspend fun refreshPoolDirectory(
        expectedNetwork: Network = walletRepository.state.value.activeNetwork,
    ): Result<PoolDirectorySnapshot> {
        _poolDirectoryLoading.value = true
        return try {
            val result = poolDirectoryApi.fetchDirectory(expectedNetwork)
            result.fold(
                onSuccess = { snapshot ->
                    _poolDirectory.value = snapshot
                    _poolDirectoryError.value = null
                },
                onFailure = { err ->
                    _poolDirectoryError.value = PoolUrlValidator.sanitizePoolDisplayStr(
                        err.message ?: err::class.simpleName ?: "Pool directory unavailable",
                        160,
                    )
                },
            )
            result
        } finally {
            _poolDirectoryLoading.value = false
        }
    }

    /**
     * First-launch Mainnet prepopulation matching `scruple` PR #70:
     * - Only runs on Mainnet when no pools have ever been saved or prepopulated yet.
     * - Saves only healthy, online, synced TLS (`wss://`) pools strictly below the 25% share cap
     *   (never importing remote `custom_address`).
     * - Places an inverse-share-weighted pick at index `0` as the active default pool to spread
     *   new miners across smaller pools for network decentralization.
     * - Respects existing or intentionally cleared pool lists on subsequent launches.
     */
    suspend fun prepopulateMainnetPoolsIfNeeded(): Result<Int> {
        val activeNet = walletRepository.state.value.activeNetwork
        if (activeNet != Network.MAINNET) return Result.success(0)
        val settings = settingsRepository.getSettings()
        if (settings.poolDirectoryPrepopulated || settings.poolProfiles.isNotEmpty()) {
            return Result.success(0)
        }
        val snapshot = refreshPoolDirectory(Network.MAINNET).getOrElse {
            return Result.failure(it)
        }
        val recommended = snapshot.recommendedPools
        if (recommended.isEmpty()) {
            return Result.success(0)
        }
        val picked = PoolDirectoryLogic.pickWeightedDecentralizedPool(recommended)
            ?: recommended.first()
        val orderedEntries = listOf(picked) + recommended.filterNot {
            PoolDirectoryLogic.canonicalPoolUrlKey(it.wsUrl) == PoolDirectoryLogic.canonicalPoolUrlKey(picked.wsUrl)
        }
        val profiles = orderedEntries.map { PoolDirectoryLogic.toSavedPoolProfile(it) }
        val activeId = profiles.firstOrNull()?.id
        settingsRepository.savePoolProfiles(profiles, activeId)
        return Result.success(profiles.size)
    }

    /**
     * Save (if not already present by canonical URL) and optionally select a directory pool.
     */
    suspend fun saveDirectoryPool(
        entry: PoolDirectoryEntry,
        selectAsActive: Boolean,
    ): Result<SavedPoolProfile> = try {
        val settings = settingsRepository.getSettings()
        val targetKey = PoolDirectoryLogic.canonicalPoolUrlKey(entry.wsUrl)
        val existing = settings.poolProfiles.firstOrNull {
            PoolDirectoryLogic.canonicalPoolUrlKey(it.url) == targetKey
        }
        if (existing != null) {
            if (selectAsActive) {
                settingsRepository.setActivePoolId(existing.id)
                if (_poolRestOverview.value?.poolUrl != existing.url) {
                    _poolRestOverview.value = null
                    _poolRestError.value = null
                }
            }
            Result.success(existing)
        } else {
            val profile = PoolDirectoryLogic.toSavedPoolProfile(entry)
            savePoolProfile(profile, selectAsActive = selectAsActive)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }

    /**
     * Roll an inverse-share-weighted recommended pool from the directory (excluding the currently
     * selected pool when another healthy pool exists), save it if needed, and make it active.
     */
    suspend fun pickAndSelectDecentralizedPool(): Result<SavedPoolProfile> = try {
        val snap = _poolDirectory.value
            ?: refreshPoolDirectory(walletRepository.state.value.activeNetwork).getOrThrow()
        val settings = settingsRepository.getSettings()
        val currentUrl = settings.poolProfiles
            .firstOrNull { it.id == settings.activePoolId }
            ?.url
        val picked = PoolDirectoryLogic.pickWeightedDecentralizedPool(
            pools = snap.pools,
            excludeUrl = currentUrl,
        ) ?: throw IllegalStateException("No healthy recommended (<25% share) TLS pools available right now")
        saveDirectoryPool(picked, selectAsActive = true)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }

    /** Merge all currently recommended (<25% share, online, synced, TLS) directory pools into Saved Pools. */
    suspend fun syncRecommendedDirectoryPools(): Result<Int> = try {
        val snap = _poolDirectory.value
            ?: refreshPoolDirectory(walletRepository.state.value.activeNetwork).getOrThrow()
        val recommended = snap.recommendedPools
        if (recommended.isEmpty()) {
            Result.success(0)
        } else {
            val settings = settingsRepository.getSettings()
            val existingKeys = settings.poolProfiles
                .map { PoolDirectoryLogic.canonicalPoolUrlKey(it.url) }
                .toHashSet()
            val toAdd = recommended
                .filter { PoolDirectoryLogic.canonicalPoolUrlKey(it.wsUrl) !in existingKeys }
                .map { PoolDirectoryLogic.toSavedPoolProfile(it) }
            if (toAdd.isNotEmpty()) {
                val merged = settings.poolProfiles + toAdd
                val activeId = settings.activePoolId ?: merged.firstOrNull()?.id
                settingsRepository.savePoolProfiles(merged, activeId)
            }
            Result.success(toAdd.size)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }

    fun pauseMining(reason: String = "Mining paused by user.") {
        minerController.pause(reason)
    }

    fun resumeMining() {
        minerController.resume()
    }

    fun stopMining() {
        minerController.stop()
        if (useForegroundService && appContext != null) {
            appContext.stopService(Intent(appContext, MinerForegroundService::class.java))
        }
    }

    /** Stop mining and suspend until worker threads and native RandomX memory are freed. */
    suspend fun stopAndJoin() {
        minerController.stopAndJoin()
        if (useForegroundService && appContext != null) {
            appContext.stopService(Intent(appContext, MinerForegroundService::class.java))
        }
    }

    /** Suspend until the active in-process mining session finishes naturally (e.g., `SINGLE_BLOCK`). */
    suspend fun awaitSessionCompletion() {
        minerController.awaitSessionCompletion()
    }

    /** Forward battery state updates to the in-process [MinerController]. */
    fun updateBatteryState(isCharging: Boolean, batteryTempC: Float? = null) {
        minerController.updateBatteryState(isCharging, batteryTempC)
    }

    /** Forward thermal state updates to the in-process [MinerController]. */
    fun updateThermalState(thermalStatus: Int, batteryTempC: Float? = null) {
        minerController.updateThermalState(thermalStatus, batteryTempC)
    }

    /**
     * Trigger synchronous node-side mining (`mine` RPC, useful for devnet/remote desktop nodes)
     * paying to the next unused even receive address and committing labels on accepted blocks.
     */
    suspend fun mineBlocksOnNode(
        blocks: Int = 1,
        threads: Int = 1,
        fullMem: Boolean = false,
    ): Result<MineResultDto> = try {
        val rpc = requireActiveRpcClient()
        val payout = peekNextPayoutAddress()
        val result = rpc.mine(
            address = payout.displayAddress,
            blocks = blocks.coerceAtLeast(1),
            threads = threads.coerceAtLeast(1),
            fullMem = fullMem,
        ).getOrThrow()
        for (mined in result.mined) {
            walletRepository.commitMinedBlockPayout(payout, mined.height)
        }
        Result.success(result)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }

    fun release() {
        minerController.stop()
        if (useForegroundService) {
            appContext?.stopService(Intent(appContext, MinerForegroundService::class.java))
            MinerForegroundService.registerWorkSourceProvider(null)
            MinerForegroundService.registerControllerProvider(null)
        }
    }

    private suspend fun ensureWalletReadyForMining() {
        var walletState = walletRepository.state.value
        if (!walletState.isUnlocked) {
            walletState = walletRepository.ensureInitialized()
        }
        if (!walletState.isUnlocked) {
            if (walletState.wallets.isEmpty()) {
                throw IllegalStateException("Create a wallet first to start mining")
            } else {
                throw IllegalStateException("Wallet is locked — unlock your wallet to mine")
            }
        }
    }

    private fun requireActiveRpcClient(): ScrupleRpcApi =
        nodeManager.activeClient.value ?: throw IllegalStateException("No active Scruple node configured")

    companion object {
        fun MinerPreferences.toMinerConfig(mode: MiningMode = MiningMode.CONTINUOUS): MinerConfig =
            MinerConfig(
                mode = mode,
                threads = threads.coerceIn(1, MinerConfig.maxThreads()),
                fullMemory = fullMemory,
                requireCharging = chargingOnly,
                pauseOnThermalThrottle = pauseOnThermal,
                maxBatteryTempC = thermalLimitCelsius,
            )
    }
}
