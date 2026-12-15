package com.scruple.wallet.miner

import com.scruple.wallet.core.crypto.AddressCodec
import com.scruple.wallet.miner.pool.OkHttpPoolWebSocketFactory
import com.scruple.wallet.miner.pool.PoolJob
import com.scruple.wallet.miner.pool.PoolLiveTelemetry
import com.scruple.wallet.miner.pool.PoolMineConfig
import com.scruple.wallet.miner.pool.PoolProtocol
import com.scruple.wallet.miner.pool.PoolProtocolCodec
import com.scruple.wallet.miner.pool.PoolServerMsg
import com.scruple.wallet.miner.pool.PoolShareHit
import com.scruple.wallet.miner.pool.PoolUrlValidator
import com.scruple.wallet.miner.pool.PoolWebSocketFactory
import com.scruple.wallet.miner.pool.PoolWebSocketListener
import com.scruple.wallet.miner.pool.PoolWebSocketSession
import com.scruple.wallet.miner.pow.PowTarget
import com.scruple.wallet.miner.pow.RandomXHasher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Multi-threaded RandomX solo miner controller mirroring `scruple-gui` (`gui/src/miner.rs`).
 *
 * Features:
 * - Continuous and single-block (`Mine 1 Block`) solo mining modes
 * - 1-second moving-window hashrate sampler + peak hashrate & total hash counters
 * - 200ms chain tip-change watcher + periodic template freshness refresh
 * - Per-block rotating unused even receive address: displays candidate payout address without
 *   burning it on stop/cancel, and commits/labels/rotates STRICTLY after a block is accepted
 * - Automatic RandomX seed/epoch re-initialization when `template.seedHash` changes
 * - Thermal throttle (`THERMAL_STATUS_SEVERE`+ / battery temp) and charging-only auto-pause/resume
 * - Deterministic native resource cleanup (`RandomXHasher.close()`) with zero VM/cache/dataset leaks.
 */
class MinerController(
    private val hasherFactory: () -> RandomXHasher,
    private val poolWebSocketFactory: PoolWebSocketFactory = OkHttpPoolWebSocketFactory(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxLogEntries: Int = DEFAULT_MAX_LOG_ENTRIES,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lifecycleLock = Any()

    private val _telemetry = MutableStateFlow(MinerTelemetry())
    val telemetry: StateFlow<MinerTelemetry> = _telemetry.asStateFlow()

    private val _config = MutableStateFlow(MinerConfig())
    val config: StateFlow<MinerConfig> = _config.asStateFlow()

    private val sessionCounter = AtomicLong(0L)
    private var activeSessionJob: Job? = null
    private var activeStopFlag: AtomicBoolean? = null
    private val activeRoundCancel = AtomicReference<AtomicBoolean?>(null)

    private val userPaused = AtomicBoolean(false)
    private val thermalPaused = AtomicBoolean(false)
    private val batteryPaused = AtomicBoolean(false)
    private val stateSignal = MutableStateFlow(0L)

    @Volatile
    private var latestCharging: Boolean = false

    @Volatile
    private var latestBatteryTempC: Float? = null

    @Volatile
    private var latestThermalStatus: Int = 0

    val isActive: Boolean
        get() = _telemetry.value.status.isRunningOrPaused

    /**
     * Start a new solo mining session. If a previous session is running, it is stopped first.
     */
    fun start(workSource: MinerWorkSource, config: MinerConfig = MinerConfig()) {
        val normalizedThreads = config.threads.coerceIn(1, MinerConfig.maxThreads())
        val normalizedConfig = config.copy(threads = normalizedThreads)

        synchronized(lifecycleLock) {
            stopLocked()

            _config.value = normalizedConfig
            userPaused.set(false)
            recomputeEnvironmentPausesLocked(normalizedConfig, emitLogs = false)

            val sessionId = sessionCounter.incrementAndGet()
            val stopFlag = AtomicBoolean(false)
            activeStopFlag = stopFlag

            val startMs = clockMs()
            _telemetry.update { prev ->
                MinerTelemetry(
                    status = MinerStatus.INITIALIZING_RANDOMX,
                    mode = normalizedConfig.mode,
                    liveHashrateHps = 0.0,
                    peakHashrateHps = 0.0,
                    totalHashes = 0L,
                    blocksFound = 0L,
                    blocksAccepted = 0L,
                    blocksRejected = 0L,
                    currentHeight = 0L,
                    currentTargetBits = 0,
                    currentTargetBitsHex = "0x00000000",
                    currentDifficultyWork = "0",
                    activePayoutAddress = null,
                    fullMemoryActive = false,
                    jitActive = false,
                    activeThreads = 0,
                    uptimeMillis = 0L,
                    isCharging = latestCharging,
                    batteryTempC = latestBatteryTempC,
                    thermalStatus = latestThermalStatus,
                    lastError = null,
                    logs = appendLogToList(
                        prev.logs,
                        MinerLogEntry(
                            timestampEpochMs = startMs,
                            level = MinerLogLevel.INFO,
                            message = "Starting ${normalizedConfig.mode.name.lowercase().replace('_', ' ')} miner " +
                                "(${normalizedConfig.threads} thread(s), " +
                                "${if (normalizedConfig.fullMemory) "Full 2 GB" else "Light 256 MB"}).",
                        ),
                    ),
                )
            }

            activeSessionJob = scope.launch {
                runMiningSession(
                    sessionId = sessionId,
                    workSource = workSource,
                    config = normalizedConfig,
                    stopFlag = stopFlag,
                    sessionStartMs = startMs,
                )
            }
        }
    }

    /**
     * Start a new `scruple-pool-v1` pooled RandomX mining session. If a previous solo or pool
     * session is running, it is stopped first.
     */
    fun startPool(poolConfig: PoolMineConfig, config: MinerConfig = MinerConfig()) {
        val normalizedThreads = config.threads.coerceIn(1, MinerConfig.maxThreads())
        val normalizedConfig = config.copy(
            mode = MiningMode.POOL,
            threads = normalizedThreads,
        )

        synchronized(lifecycleLock) {
            stopLocked()

            _config.value = normalizedConfig
            userPaused.set(false)
            recomputeEnvironmentPausesLocked(normalizedConfig, emitLogs = false)

            val sessionId = sessionCounter.incrementAndGet()
            val stopFlag = AtomicBoolean(false)
            activeStopFlag = stopFlag

            val startMs = clockMs()
            val workerName = poolConfig.workerName.trim().ifEmpty { PoolProtocol.DEFAULT_WORKER_NAME }
            val displayPoolName = PoolUrlValidator.sanitizePoolDisplayStr(
                poolConfig.poolName.ifBlank { poolConfig.poolUrl },
                36,
            )
            val isPlaintextWs = PoolUrlValidator.isUnencryptedRemotePoolUrl(poolConfig.poolUrl)
            val payout = PayoutAddress(
                hdIndex = null,
                address = poolConfig.rewardAddress.trim(),
                displayAddress = poolConfig.rewardAddress.trim(),
            )

            _telemetry.update { prev ->
                MinerTelemetry(
                    status = MinerStatus.INITIALIZING_RANDOMX,
                    mode = MiningMode.POOL,
                    liveHashrateHps = 0.0,
                    peakHashrateHps = 0.0,
                    totalHashes = 0L,
                    blocksFound = 0L,
                    blocksAccepted = 0L,
                    blocksRejected = 0L,
                    currentHeight = 0L,
                    currentTargetBits = 0,
                    currentTargetBitsHex = "0x00000000",
                    currentDifficultyWork = "0",
                    activePayoutAddress = payout,
                    fullMemoryActive = false,
                    jitActive = false,
                    activeThreads = 0,
                    uptimeMillis = 0L,
                    isCharging = latestCharging,
                    batteryTempC = latestBatteryTempC,
                    thermalStatus = latestThermalStatus,
                    lastError = null,
                    logs = appendLogToList(
                        prev.logs,
                        MinerLogEntry(
                            timestampEpochMs = startMs,
                            level = MinerLogLevel.INFO,
                            message = "Starting pool miner -> $displayPoolName (@$workerName, " +
                                "${normalizedConfig.threads} thread(s), " +
                                "${if (normalizedConfig.fullMemory) "Full 2 GB" else "Light 256 MB"}).",
                        ),
                    ),
                    pool = PoolLiveTelemetry(
                        active = true,
                        connected = false,
                        plaintextWs = isPlaintextWs,
                        poolName = displayPoolName,
                        poolUrl = poolConfig.poolUrl.trim(),
                        workerName = workerName,
                        rewardAddress = poolConfig.rewardAddress.trim(),
                    ),
                )
            }

            activeSessionJob = scope.launch {
                runPoolMiningSession(
                    sessionId = sessionId,
                    poolConfig = poolConfig,
                    config = normalizedConfig,
                    stopFlag = stopFlag,
                    sessionStartMs = startMs,
                )
            }
        }
    }

    /**
     * Request an immediate stop of the active mining session without blocking the caller.
     */
    fun stop() {
        synchronized(lifecycleLock) {
            stopLocked()
        }
    }

    /**
     * Stop the active mining session and suspend until all worker threads have exited and
     * native RandomX resources have been released.
     */
    suspend fun stopAndJoin() {
        val jobToJoin: Job?
        synchronized(lifecycleLock) {
            jobToJoin = activeSessionJob
            stopLocked()
        }
        jobToJoin?.cancelAndJoin()
    }

    /**
     * Wait for the currently running session to complete naturally (e.g., `SINGLE_BLOCK` mode).
     */
    suspend fun awaitSessionCompletion() {
        val job = synchronized(lifecycleLock) { activeSessionJob }
        job?.join()
    }

    /**
     * Manually pause mining (e.g., from notification Pause action) without tearing down
     * RandomX memory or burning the active payout address.
     */
    fun pause(reason: String = "Mining paused by user.") {
        val changed = userPaused.compareAndSet(false, true)
        if (!changed) return
        activeRoundCancel.get()?.set(true)
        if (_telemetry.value.status.isRunningOrPaused) {
            updatePausedTelemetry(reason, MinerLogLevel.INFO)
        }
        notifyStateChange()
    }

    /**
     * Resume mining from a manual pause (will remain paused if thermal or battery guards hold).
     */
    fun resume() {
        val changed = userPaused.compareAndSet(true, false)
        if (!changed) return
        if (_telemetry.value.status.isRunningOrPaused) {
            appendLog(MinerLogLevel.INFO, "Mining resume requested.")
        }
        notifyStateChange()
    }

    /**
     * Update Android `PowerManager` thermal status (API 29+ `THERMAL_STATUS_*`) and optional
     * battery temperature in Celsius. Automatically pauses on `THERMAL_STATUS_SEVERE` (4)+
     * or `batteryTempC > config.maxBatteryTempC`, and resumes once temperature/status clears.
     */
    fun updateThermalState(thermalStatus: Int, batteryTempC: Float? = null) {
        synchronized(lifecycleLock) {
            latestThermalStatus = thermalStatus
            if (batteryTempC != null) {
                latestBatteryTempC = batteryTempC
            }
            _telemetry.update {
                it.copy(
                    thermalStatus = latestThermalStatus,
                    batteryTempC = latestBatteryTempC,
                )
            }
            recomputeEnvironmentPausesLocked(_config.value, emitLogs = true)
        }
    }

    /**
     * Update Android `BatteryManager` charging state and optional battery temperature in Celsius.
     * Automatically pauses when `config.requireCharging == true` and device is unplugged, and
     * resumes when charging resumes.
     */
    fun updateBatteryState(isCharging: Boolean, batteryTempC: Float? = null) {
        synchronized(lifecycleLock) {
            latestCharging = isCharging
            if (batteryTempC != null) {
                latestBatteryTempC = batteryTempC
            }
            _telemetry.update {
                it.copy(
                    isCharging = latestCharging,
                    batteryTempC = latestBatteryTempC,
                )
            }
            recomputeEnvironmentPausesLocked(_config.value, emitLogs = true)
        }
    }

    private fun stopLocked() {
        activeStopFlag?.set(true)
        activeRoundCancel.get()?.set(true)
        userPaused.set(false)
        notifyStateChange()
        activeSessionJob?.cancel()
    }

    private fun recomputeEnvironmentPausesLocked(config: MinerConfig, emitLogs: Boolean) {
        val shouldThermalPause = config.pauseOnThermalThrottle && (
            latestThermalStatus >= MinerConfig.THERMAL_STATUS_SEVERE ||
                (latestBatteryTempC != null && latestBatteryTempC!! > config.maxBatteryTempC)
            )
        val shouldBatteryPause = config.requireCharging && !latestCharging

        val prevThermal = thermalPaused.getAndSet(shouldThermalPause)
        val prevBattery = batteryPaused.getAndSet(shouldBatteryPause)

        if (shouldThermalPause || shouldBatteryPause) {
            activeRoundCancel.get()?.set(true)
        }

        val running = _telemetry.value.status.isRunningOrPaused
        if (emitLogs && running) {
            if (!prevThermal && shouldThermalPause) {
                val tempNote = latestBatteryTempC?.let { " (%.1f°C)".format(it) } ?: ""
                updatePausedTelemetry(
                    "Auto-paused due to thermal throttling (status=$latestThermalStatus$tempNote).",
                    MinerLogLevel.WARNING,
                )
            } else if (prevThermal && !shouldThermalPause) {
                appendLog(MinerLogLevel.INFO, "Thermal pressure cleared; ready to resume mining.")
            }

            if (!prevBattery && shouldBatteryPause) {
                updatePausedTelemetry(
                    "Auto-paused because charger was disconnected (charging guard enabled).",
                    MinerLogLevel.WARNING,
                )
            } else if (prevBattery && !shouldBatteryPause) {
                appendLog(MinerLogLevel.INFO, "Charger connected; ready to resume mining.")
            }
        }

        if (prevThermal != shouldThermalPause || prevBattery != shouldBatteryPause) {
            notifyStateChange()
        }
    }

    private fun currentPauseStatus(): MinerStatus? = when {
        thermalPaused.get() -> MinerStatus.PAUSED_THERMAL
        batteryPaused.get() -> MinerStatus.PAUSED_BATTERY
        userPaused.get() -> MinerStatus.PAUSED
        else -> null
    }

    private fun isAnyPauseActive(): Boolean = currentPauseStatus() != null

    private fun updatePausedTelemetry(message: String, level: MinerLogLevel) {
        val pauseStatus = currentPauseStatus() ?: return
        _telemetry.update { cur ->
            if (!cur.status.isRunningOrPaused) return@update cur
            cur.copy(
                status = pauseStatus,
                liveHashrateHps = 0.0,
                activeThreads = 0,
                logs = appendLogToList(
                    cur.logs,
                    MinerLogEntry(clockMs(), level, message),
                ),
            )
        }
    }

    private fun notifyStateChange() {
        stateSignal.update { it + 1L }
    }

    private suspend fun runMiningSession(
        sessionId: Long,
        workSource: MinerWorkSource,
        config: MinerConfig,
        stopFlag: AtomicBoolean,
        sessionStartMs: Long,
    ) {
        val hasher = hasherFactory()
        val sessionHashes = AtomicLong(0L)
        var currentPayout: PayoutAddress? = null
        var completedSingleBlock = false
        var terminalError: String? = null
        var samplerJob: Job? = null

        try {
            // 1. Resolve initial candidate payout address WITHOUT burning it on cancel.
            val initialPayout = workSource.peekNextPayoutAddress()
            currentPayout = initialPayout
            _telemetry.update { cur ->
                cur.copy(
                    activePayoutAddress = initialPayout,
                    logs = appendLogToList(
                        cur.logs,
                        MinerLogEntry(
                            clockMs(),
                            MinerLogLevel.INFO,
                            "Payout address ready: ${formatPayoutTag(initialPayout)}",
                        ),
                    ),
                )
            }

            // 2. Launch 1-second moving-window hashrate sampler.
            samplerJob = launchHashrateSampler(
                config = config,
                stopFlag = stopFlag,
                sessionHashes = sessionHashes,
                sessionStartMs = sessionStartMs,
            )

            // 3. Main block-mining loop.
            while (!stopFlag.get() && scope.isActive) {
                // Respect thermal / battery / user pause before fetching work or hashing.
                val pauseStatus = currentPauseStatus()
                if (pauseStatus != null) {
                    _telemetry.update { cur ->
                        cur.copy(
                            status = pauseStatus,
                            liveHashrateHps = 0.0,
                            activeThreads = 0,
                            uptimeMillis = (clockMs() - sessionStartMs).coerceAtLeast(0L),
                        )
                    }
                    stateSignal.first { stopFlag.get() || !isAnyPauseActive() }
                    if (stopFlag.get()) break
                    continue
                }

                val payout = currentPayout!!
                val template = try {
                    workSource.fetchBlockTemplate(payout)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (stopFlag.get()) break
                    appendLog(
                        MinerLogLevel.WARNING,
                        "Failed to fetch block template: ${e.message ?: e::class.simpleName}; retrying...",
                    )
                    delay(TEMPLATE_ERROR_BACKOFF_MS)
                    continue
                }

                if (stopFlag.get()) break

                val targetBe = PowTarget.bitsToTarget(template.targetBits)
                val targetHex = PowTarget.formatTargetBitsHex(template.targetBits)
                val difficultyWork = PowTarget.workFromBits(template.targetBits).toString()
                _telemetry.update { cur ->
                    cur.copy(
                        currentHeight = template.height,
                        currentTargetBits = template.targetBits,
                        currentTargetBitsHex = targetHex,
                        currentDifficultyWork = difficultyWork,
                    )
                }

                // Re-initialize RandomX automatically whenever the epoch seed or mode changes.
                val existingSeed = hasher.currentSeedHash
                val needsInit = existingSeed == null ||
                    !existingSeed.contentEquals(template.seedHash)
                if (needsInit) {
                    _telemetry.update { cur ->
                        cur.copy(
                            status = MinerStatus.INITIALIZING_RANDOMX,
                            liveHashrateHps = 0.0,
                            activeThreads = 0,
                            logs = appendLogToList(
                                cur.logs,
                                MinerLogEntry(
                                    clockMs(),
                                    MinerLogLevel.INFO,
                                    "Initializing RandomX (${if (config.fullMemory) "Full 2 GB" else "Light 256 MB"}) " +
                                        "for epoch seed ${PowTarget.bytesToHex(template.seedHash).take(12)}...",
                                ),
                            ),
                        )
                    }

                    hasher.initForSeed(template.seedHash, config.fullMemory)

                    val modeDesc = if (hasher.isFullMemory) "Full 2 GB" else "Light 256 MB"
                    val jitDesc = if (hasher.isJitActive) "JIT active" else "Interpreted (W^X fallback)"
                    _telemetry.update { cur ->
                        cur.copy(
                            fullMemoryActive = hasher.isFullMemory,
                            jitActive = hasher.isJitActive,
                            logs = appendLogToList(
                                cur.logs,
                                MinerLogEntry(
                                    clockMs(),
                                    MinerLogLevel.INFO,
                                    "RandomX ready: $modeDesc · $jitDesc.",
                                ),
                            ),
                        )
                    }
                }

                if (stopFlag.get() || isAnyPauseActive()) continue

                // Run multi-threaded PoW search with 200ms tip-change watcher.
                _telemetry.update { cur ->
                    cur.copy(
                        status = MinerStatus.MINING,
                        activeThreads = config.threads,
                        fullMemoryActive = hasher.isFullMemory,
                        jitActive = hasher.isJitActive,
                    )
                }

                val roundResult = mineTemplateRound(
                    template = template,
                    targetBe = targetBe,
                    hasher = hasher,
                    workSource = workSource,
                    config = config,
                    stopFlag = stopFlag,
                    sessionHashes = sessionHashes,
                )

                // Always sync totalHashes immediately after each round.
                _telemetry.update { cur ->
                    cur.copy(
                        totalHashes = sessionHashes.get(),
                        uptimeMillis = (clockMs() - sessionStartMs).coerceAtLeast(0L),
                    )
                }

                if (roundResult.error != null) {
                    throw roundResult.error
                }

                val solvedHeader = roundResult.solvedHeader
                if (solvedHeader != null && !stopFlag.get()) {
                    _telemetry.update { it.copy(blocksFound = it.blocksFound + 1L) }

                    val solvedBlock = PowTarget.patchBlockHeader(template.blockBytes, solvedHeader)
                    val submission = try {
                        workSource.submitBlock(solvedBlock, template.height)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        BlockSubmissionResult.Rejected(e.message ?: "Block submission failed")
                    }

                    when (submission) {
                        is BlockSubmissionResult.Accepted -> {
                            val nextPayout = workSource.onBlockAccepted(payout, submission.height)
                            currentPayout = nextPayout

                            _telemetry.update { cur ->
                                cur.copy(
                                    blocksAccepted = cur.blocksAccepted + 1L,
                                    activePayoutAddress = nextPayout,
                                    logs = appendLogToList(
                                        cur.logs,
                                        MinerLogEntry(
                                            clockMs(),
                                            MinerLogLevel.SUCCESS,
                                            "Mined block #${submission.height} accepted! " +
                                                "Rotated next payout -> ${formatPayoutTag(nextPayout)}",
                                        ),
                                    ),
                                )
                            }

                            if (config.mode == MiningMode.SINGLE_BLOCK) {
                                completedSingleBlock = true
                                break
                            }
                        }

                        is BlockSubmissionResult.Rejected -> {
                            _telemetry.update { cur ->
                                cur.copy(
                                    blocksRejected = cur.blocksRejected + 1L,
                                    logs = appendLogToList(
                                        cur.logs,
                                        MinerLogEntry(
                                            clockMs(),
                                            MinerLogLevel.WARNING,
                                            "Block #${template.height} rejected: ${submission.reason} (payout address preserved).",
                                        ),
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        } catch (_: CancellationException) {
            // Normal cancellation via stop() / stopAndJoin()
        } catch (t: Throwable) {
            terminalError = t.message ?: t::class.simpleName ?: "Unknown miner error"
        } finally {
            stopFlag.set(true)
            activeRoundCancel.getAndSet(null)?.set(true)
            samplerJob?.cancel()

            // Always release native RandomX resources cleanly (VMs, dataset, cache).
            runCatching { hasher.close() }

            // Notify workSource if stopped/cancelled with an unused candidate payout address.
            val unusedPayout = currentPayout
            if (unusedPayout != null && !completedSingleBlock) {
                runCatching { workSource.onMiningCancelled(unusedPayout) }
            }

            // Only update shared telemetry if we are still the latest session.
            if (sessionCounter.get() == sessionId) {
                val now = clockMs()
                val err = terminalError
                _telemetry.update { cur ->
                    val finalStatus = if (err != null) MinerStatus.ERROR else MinerStatus.IDLE
                    val finalLog = when {
                        err != null -> MinerLogEntry(now, MinerLogLevel.ERROR, "Miner error: $err")
                        completedSingleBlock -> MinerLogEntry(now, MinerLogLevel.INFO, "Single-block mining complete.")
                        else -> MinerLogEntry(now, MinerLogLevel.INFO, "Miner stopped.")
                    }
                    cur.copy(
                        status = finalStatus,
                        liveHashrateHps = 0.0,
                        totalHashes = sessionHashes.get(),
                        activeThreads = 0,
                        activePayoutAddress = null,
                        uptimeMillis = (now - sessionStartMs).coerceAtLeast(0L),
                        lastError = err,
                        logs = appendLogToList(cur.logs, finalLog),
                    )
                }
            }
        }
    }

    private data class RoundOutcome(
        val solvedHeader: ByteArray? = null,
        val error: Throwable? = null,
    )

    private suspend fun mineTemplateRound(
        template: BlockTemplate,
        targetBe: ByteArray,
        hasher: RandomXHasher,
        workSource: MinerWorkSource,
        config: MinerConfig,
        stopFlag: AtomicBoolean,
        sessionHashes: AtomicLong,
    ): RoundOutcome {
        val roundCancel = AtomicBoolean(false)
        activeRoundCancel.set(roundCancel)

        val found = AtomicBoolean(false)
        val winnerHeader = AtomicReference<ByteArray?>(null)
        val firstError = AtomicReference<Throwable?>(null)
        val roundStartMs = clockMs()

        // 200ms tip-change & template-freshness watcher coroutine.
        val watcherJob = scope.launch {
            while (!roundCancel.get() && !stopFlag.get() && isActive) {
                delay(config.tipPollIntervalMs)
                if (roundCancel.get() || stopFlag.get()) break
                if (isAnyPauseActive()) {
                    roundCancel.set(true)
                    break
                }
                if (clockMs() - roundStartMs >= config.templateRefreshIntervalMs) {
                    appendLog(
                        MinerLogLevel.INFO,
                        "Refreshing template for height #${template.height} (freshness interval).",
                    )
                    roundCancel.set(true)
                    break
                }
                val tip = runCatching { workSource.getCurrentTip() }.getOrNull()
                if (tip != null && !tip.tipHashHex.equals(template.prevHashHex, ignoreCase = true)) {
                    appendLog(
                        MinerLogLevel.INFO,
                        "Chain tip changed to #${tip.height} (${tip.tipHashHex.take(12)}...); restarting template.",
                    )
                    roundCancel.set(true)
                    break
                }
            }
        }

        val workerCount = config.threads.coerceAtLeast(1)
        val baseNonce = PowTarget.readNonceLe(template.headerBytes)
        val step = workerCount.toLong()
        val workers = ArrayList<Thread>(workerCount)

        try {
            for (workerIdx in 0 until workerCount) {
                val workerThread = Thread(
                    {
                        val localHeader = template.headerBytes.copyOf()
                        var nonce = baseNonce + workerIdx.toLong()
                        try {
                            while (!roundCancel.get() && !found.get() && !stopFlag.get()) {
                                PowTarget.writeNonceLe(localHeader, nonce)
                                val hash = hasher.hash(localHeader)
                                sessionHashes.incrementAndGet()
                                if (PowTarget.hashMeetsTarget(hash, targetBe)) {
                                    if (found.compareAndSet(false, true)) {
                                        winnerHeader.set(localHeader.copyOf())
                                        roundCancel.set(true)
                                    }
                                    break
                                }
                                nonce += step
                            }
                        } catch (t: Throwable) {
                            firstError.compareAndSet(null, t)
                            roundCancel.set(true)
                        } finally {
                            // Eagerly release this thread's native RandomX VM before thread exit.
                            runCatching { hasher.releaseThreadResources() }
                        }
                    },
                    "scruple-miner-w$workerIdx",
                ).apply {
                    isDaemon = true
                    priority = Thread.NORM_PRIORITY - 1
                }
                workers.add(workerThread)
                workerThread.start()
            }

            // Wait cleanly for all workers to terminate before releasing/rotating resources.
            joinWorkersUninterruptibly(workers)
        } finally {
            roundCancel.set(true)
            joinWorkersUninterruptibly(workers)
            activeRoundCancel.compareAndSet(roundCancel, null)
            watcherJob.cancel()
        }

        return RoundOutcome(
            solvedHeader = winnerHeader.get(),
            error = firstError.get(),
        )
    }

    private fun joinWorkersUninterruptibly(workers: List<Thread>) {
        var interrupted = false
        for (worker in workers) {
            while (worker.isAlive) {
                try {
                    worker.join()
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt()
        }
    }

    private data class HashSample(val timestampMs: Long, val hashes: Long)

    private fun launchHashrateSampler(
        config: MinerConfig,
        stopFlag: AtomicBoolean,
        sessionHashes: AtomicLong,
        sessionStartMs: Long,
        poolBestDifficulty: AtomicLong? = null,
    ): Job = scope.launch {
        val windowMs = config.hashrateSampleWindowMs
        val tickMs = (windowMs / 4L).coerceIn(25L, 250L)
        val samples = ArrayDeque<HashSample>()
        var lastNonMiningHashes = 0L

        while (!stopFlag.get() && isActive) {
            delay(tickMs)
            if (stopFlag.get()) break

            val now = clockMs()
            val hashes = sessionHashes.get()
            val curStatus = _telemetry.value.status

            if (curStatus != MinerStatus.MINING) {
                samples.clear()
                lastNonMiningHashes = hashes
                _telemetry.update { cur ->
                    cur.copy(
                        liveHashrateHps = 0.0,
                        totalHashes = hashes,
                        uptimeMillis = (now - sessionStartMs).coerceAtLeast(0L),
                    )
                }
                continue
            }

            if (samples.isEmpty()) {
                samples.addLast(HashSample(now - tickMs, lastNonMiningHashes))
            }
            samples.addLast(HashSample(now, hashes))

            while (samples.size > 2 && now - samples[1].timestampMs >= windowMs) {
                samples.removeFirst()
            }

            val anchor = samples.first()
            val elapsedMs = (now - anchor.timestampMs).coerceAtLeast(1L)
            val deltaHashes = (hashes - anchor.hashes).coerceAtLeast(0L)
            val hps = (deltaHashes.toDouble() * 1_000.0) / elapsedMs.toDouble()

            _telemetry.update { cur ->
                if (cur.status != MinerStatus.MINING) return@update cur
                cur.copy(
                    liveHashrateHps = hps,
                    peakHashrateHps = maxOf(cur.peakHashrateHps, hps),
                    totalHashes = hashes,
                    uptimeMillis = (now - sessionStartMs).coerceAtLeast(0L),
                    pool = if (poolBestDifficulty != null) {
                        cur.pool?.copy(
                            bestDifficulty = maxOf(cur.pool.bestDifficulty, poolBestDifficulty.get()),
                        )
                    } else {
                        cur.pool
                    },
                )
            }
        }
    }

    private fun appendLog(level: MinerLogLevel, message: String) {
        val entry = MinerLogEntry(clockMs(), level, message)
        _telemetry.update { cur ->
            cur.copy(logs = appendLogToList(cur.logs, entry))
        }
    }

    private fun appendLogToList(
        existing: List<MinerLogEntry>,
        entry: MinerLogEntry,
    ): List<MinerLogEntry> {
        val cap = maxLogEntries.coerceAtLeast(1)
        return if (existing.size >= cap) {
            existing.drop(existing.size - cap + 1) + entry
        } else {
            existing + entry
        }
    }

    private fun formatPayoutTag(payout: PayoutAddress): String {
        val idxTag = payout.hdIndex?.let { "[#$it]" } ?: "[legacy]"
        return "$idxTag ${payout.displayAddress}"
    }

    // -----------------------------------------------------------------------
    // Pool Mining Session (`scruple-pool-v1`)
    // -----------------------------------------------------------------------

    private sealed class WsEvent {
        data object Opened : WsEvent()
        data class Text(val body: String) : WsEvent()
        data class Closed(val code: Int, val reason: String) : WsEvent()
        data class Failure(val error: String) : WsEvent()
    }

    private class BoundedJobIds(private val capacity: Int = PoolProtocol.MAX_ACTIVE_JOB_IDS) {
        private val order = ArrayDeque<String>()
        private val set = HashSet<String>()

        fun insert(id: String) {
            if (set.contains(id)) return
            while (order.size >= capacity) {
                val old = order.removeFirstOrNull() ?: break
                set.remove(old)
            }
            set.add(id)
            order.addLast(id)
        }

        fun contains(id: String): Boolean = set.contains(id)

        fun clear() {
            order.clear()
            set.clear()
        }
    }

    private suspend fun runPoolMiningSession(
        sessionId: Long,
        poolConfig: PoolMineConfig,
        config: MinerConfig,
        stopFlag: AtomicBoolean,
        sessionStartMs: Long,
    ) {
        val hasher = hasherFactory()
        val sessionHashes = AtomicLong(0L)
        val bestDifficulty = AtomicLong(0L)
        val liveShareDiff = AtomicLong(0L)
        val latestJob = AtomicReference<PoolJob?>(null)
        val jobSignal = MutableStateFlow(0L)

        val shareQueue = ArrayBlockingQueue<PoolShareHit>(PoolProtocol.BOUNDED_SHARE_QUEUE_CAP)
        val priorityBlocksLock = Any()
        val priorityBlocks = ArrayDeque<PoolShareHit>(PoolProtocol.PRIORITY_BLOCK_QUEUE_CAP)

        var samplerJob: Job? = null
        var workerJob: Job? = null
        var activeWs: PoolWebSocketSession? = null
        var terminalError: String? = null

        try {
            val normalizedUrl = PoolUrlValidator.validatePoolUrl(poolConfig.poolUrl).getOrThrow()
            val cleanAddr = poolConfig.rewardAddress.trim()
            val expectedNet = if (poolConfig.expectedNetwork != null) {
                AddressCodec.parseAddressForNetwork(cleanAddr, poolConfig.expectedNetwork)
                poolConfig.expectedNetwork
            } else {
                AddressCodec.parseAddressWithNetwork(cleanAddr).network
            }
            val workerName = poolConfig.workerName.trim().ifEmpty { PoolProtocol.DEFAULT_WORKER_NAME }
            val plaintextWs = PoolUrlValidator.isUnencryptedRemotePoolUrl(normalizedUrl)
            if (plaintextWs) {
                appendLog(
                    MinerLogLevel.WARNING,
                    "Connecting to remote pool over unencrypted ws://; prefer wss:// outside localhost.",
                )
            }

            samplerJob = launchHashrateSampler(
                config = config,
                stopFlag = stopFlag,
                sessionHashes = sessionHashes,
                sessionStartMs = sessionStartMs,
                poolBestDifficulty = bestDifficulty,
            )

            // Persistent RandomX worker coroutine reusing the 256 MB cache / 2 GB dataset across jobs.
            workerJob = scope.launch {
                runPoolWorkerLoop(
                    hasher = hasher,
                    config = config,
                    stopFlag = stopFlag,
                    sessionHashes = sessionHashes,
                    bestDifficulty = bestDifficulty,
                    liveShareDiff = liveShareDiff,
                    latestJob = latestJob,
                    jobSignal = jobSignal,
                    shareQueue = shareQueue,
                    priorityBlocksLock = priorityBlocksLock,
                    priorityBlocks = priorityBlocks,
                    sessionStartMs = sessionStartMs,
                )
            }

            var reqId = 1uL
            val baseBackoffMs = poolConfig.reconnectDelayMs.coerceAtLeast(50L)
            var backoffMs = baseBackoffMs
            var fatalErr: String? = null

            while (!stopFlag.get() && scope.isActive) {
                updatePoolTelemetry { it.copy(connected = false) }
                liveShareDiff.set(0L)
                drainPoolQueues(shareQueue, priorityBlocksLock, priorityBlocks)

                val events = Channel<WsEvent>(Channel.UNLIMITED)
                val ws = try {
                    poolWebSocketFactory.connect(
                        url = normalizedUrl,
                        listener = object : PoolWebSocketListener {
                            override fun onOpen() {
                                events.trySend(WsEvent.Opened)
                            }

                            override fun onTextMessage(text: String) {
                                events.trySend(WsEvent.Text(text))
                            }

                            override fun onClosed(code: Int, reason: String) {
                                events.trySend(WsEvent.Closed(code, reason))
                            }

                            override fun onFailure(error: String) {
                                events.trySend(WsEvent.Failure(error))
                            }
                        },
                    )
                } catch (t: Throwable) {
                    if (stopFlag.get()) break
                    val msg = PoolUrlValidator.sanitizePoolDisplayStr(
                        t.message ?: t::class.simpleName ?: "WebSocket connect failed",
                        160,
                    )
                    updatePoolTelemetry { it.copy(lastError = msg) }
                    appendLog(MinerLogLevel.WARNING, "Pool connect failed: $msg; retrying...")
                    backoffMs = sleepBackoffWithJitter(stopFlag, backoffMs)
                    continue
                }
                activeWs = ws

                val connectedAtMs = clockMs()
                var lastRxMs = connectedAtMs
                var opened = false
                var welcomed = false
                var sentInitialPing = false
                var lastPingMs = connectedAtMs
                val activeJobIds = BoundedJobIds()
                var currentMiningKey: String? = null
                var currentTargetBits = 0
                var sessionOpen = true

                while (sessionOpen && !stopFlag.get() && scope.isActive) {
                    // 1. Drain incoming WS events first (awaiting up to 25ms when idle).
                    var firstEvent = withTimeoutOrNull(POOL_TICK_MS) { events.receive() }
                    var processed = 0
                    while (processed < 32) {
                        val ev = firstEvent ?: break
                        processed++
                        when (ev) {
                            is WsEvent.Opened -> {
                                opened = true
                                lastRxMs = clockMs()
                                val hello = PoolProtocolCodec.encodeHello(
                                    address = cleanAddr,
                                    worker = workerName,
                                    agent = poolConfig.agent,
                                    reportedHps = _telemetry.value.liveHashrateRounded,
                                )
                                if (!ws.sendText(hello)) {
                                    updatePoolTelemetry { it.copy(lastError = "WS Hello send failed") }
                                    sessionOpen = false
                                }
                            }

                            is WsEvent.Text -> {
                                lastRxMs = clockMs()
                                val parsed = PoolProtocolCodec.decodeServerMessage(ev.body)
                                parsed.fold(
                                    onSuccess = { msg ->
                                        when (msg) {
                                            is PoolServerMsg.Welcome -> {
                                                if (msg.protocol != PoolProtocol.PROTOCOL_VERSION) {
                                                    val err = "Unsupported pool protocol '${PoolUrlValidator.sanitizePoolDisplayStr(msg.protocol, 32)}' " +
                                                        "(expected '${PoolProtocol.PROTOCOL_VERSION}')"
                                                    updatePoolTelemetry { it.copy(lastError = err) }
                                                    fatalErr = err
                                                    sessionOpen = false
                                                } else {
                                                    val remoteNet = PoolProtocolCodec.parseNetworkName(msg.network)
                                                    when {
                                                        remoteNet == null -> {
                                                            val err = "Unknown pool network '${PoolUrlValidator.sanitizePoolDisplayStr(msg.network, 24)}' in Welcome"
                                                            updatePoolTelemetry { it.copy(lastError = err) }
                                                            fatalErr = err
                                                            sessionOpen = false
                                                        }
                                                        expectedNet != null && expectedNet != remoteNet -> {
                                                            val err = "Pool network mismatch: pool is on ${remoteNet.rpcName}, app expects ${expectedNet.rpcName}"
                                                            updatePoolTelemetry { it.copy(lastError = err) }
                                                            fatalErr = err
                                                            sessionOpen = false
                                                        }
                                                        else -> {
                                                            welcomed = true
                                                            backoffMs = baseBackoffMs
                                                            val initDiff = msg.shareDifficulty.coerceAtLeast(1L)
                                                            liveShareDiff.set(initDiff)
                                                            val cleanPoolName = PoolUrlValidator.sanitizePoolDisplayStr(
                                                                msg.poolName.ifBlank { poolConfig.poolName },
                                                                36,
                                                            )
                                                            updatePoolTelemetry { cur ->
                                                                cur.copy(
                                                                    connected = true,
                                                                    poolName = cleanPoolName.ifEmpty { cur.poolName },
                                                                    network = PoolUrlValidator.sanitizePoolDisplayStr(msg.network, 16),
                                                                    feeBps = msg.feeBps,
                                                                    maturity = msg.maturity,
                                                                    minPayoutGrains = msg.minPayoutGrains,
                                                                    shareDifficulty = initDiff,
                                                                    lastError = null,
                                                                )
                                                            }
                                                            appendLog(
                                                                MinerLogLevel.SUCCESS,
                                                                "Connected to ${cleanPoolName.ifEmpty { normalizedUrl }} " +
                                                                    "(${msg.network}, fee ${"%.2f".format(msg.feeBps / 100.0)}%, diff $initDiff).",
                                                            )
                                                        }
                                                    }
                                                }
                                            }

                                            is PoolServerMsg.Job -> {
                                                if (welcomed) {
                                                    PoolProtocolCodec.validateJob(msg).fold(
                                                        onSuccess = { job ->
                                                            val diff = job.shareDifficulty.coerceAtLeast(1L)
                                                            liveShareDiff.set(diff)
                                                            currentTargetBits = job.targetBits
                                                            val targetHex = PowTarget.formatTargetBitsHex(job.targetBits)
                                                            val diffWork = PowTarget.workFromBits(job.targetBits).toString()
                                                            _telemetry.update { cur ->
                                                                cur.copy(
                                                                    currentHeight = job.height,
                                                                    currentTargetBits = job.targetBits,
                                                                    currentTargetBitsHex = targetHex,
                                                                    currentDifficultyWork = diffWork,
                                                                    pool = cur.pool?.copy(
                                                                        height = job.height,
                                                                        shareDifficulty = diff,
                                                                        lastError = null,
                                                                    ),
                                                                )
                                                            }
                                                            if (job.cleanJobs) {
                                                                activeJobIds.clear()
                                                                currentMiningKey = null
                                                            }
                                                            activeJobIds.insert(job.jobId)
                                                            if (currentMiningKey != job.miningKey) {
                                                                currentMiningKey = job.miningKey
                                                                latestJob.set(job)
                                                                activeRoundCancel.get()?.set(true)
                                                                jobSignal.update { it + 1L }
                                                            }
                                                        },
                                                        onFailure = { err ->
                                                            val reason = PoolUrlValidator.sanitizePoolDisplayStr(
                                                                err.message ?: "invalid pool job",
                                                                160,
                                                            )
                                                            updatePoolTelemetry { it.copy(lastError = reason) }
                                                            appendLog(MinerLogLevel.WARNING, "Ignored invalid pool job: $reason")
                                                        },
                                                    )
                                                }
                                            }

                                            is PoolServerMsg.SetDifficulty -> {
                                                if (welcomed && msg.shareDifficulty > 0L) {
                                                    liveShareDiff.set(msg.shareDifficulty)
                                                    updatePoolTelemetry { it.copy(shareDifficulty = msg.shareDifficulty) }
                                                }
                                            }

                                            is PoolServerMsg.ShareAck -> {
                                                if (welcomed) {
                                                    val nextDiff = msg.shareDifficulty?.takeIf { it > 0L }
                                                    if (nextDiff != null) {
                                                        liveShareDiff.set(nextDiff)
                                                    }
                                                    if (msg.blockFound) {
                                                        appendLog(
                                                            MinerLogLevel.SUCCESS,
                                                            "Pool found a block! Shares credited toward next payout.",
                                                        )
                                                    } else if (!msg.accepted) {
                                                        val reason = PoolUrlValidator.sanitizePoolDisplayStr(
                                                            msg.reason ?: "unknown",
                                                            160,
                                                        )
                                                        appendLog(MinerLogLevel.WARNING, "Share rejected: $reason")
                                                    }
                                                    _telemetry.update { cur ->
                                                        val prevPool = cur.pool ?: return@update cur
                                                        val newAccepted = msg.acceptedShares
                                                            ?: if (msg.accepted) prevPool.acceptedShares + 1L else prevPool.acceptedShares
                                                        val newRejected = msg.rejectedShares
                                                            ?: if (!msg.accepted) prevPool.rejectedShares + 1L else prevPool.rejectedShares
                                                        val newBlocks = if (msg.blockFound) prevPool.blocksFound + 1L else prevPool.blocksFound
                                                        cur.copy(
                                                            blocksFound = newBlocks,
                                                            blocksAccepted = newBlocks,
                                                            pool = prevPool.copy(
                                                                shareDifficulty = nextDiff ?: prevPool.shareDifficulty,
                                                                pendingGrains = msg.pendingGrains ?: prevPool.pendingGrains,
                                                                hasPendingGrains = prevPool.hasPendingGrains || msg.pendingGrains != null,
                                                                paidGrains = msg.paidGrains ?: prevPool.paidGrains,
                                                                hasPaidGrains = prevPool.hasPaidGrains || msg.paidGrains != null,
                                                                acceptedShares = newAccepted,
                                                                rejectedShares = newRejected,
                                                                blocksFound = newBlocks,
                                                                lastError = if (!msg.accepted) {
                                                                    msg.reason?.let { PoolUrlValidator.sanitizePoolDisplayStr(it, 160) }
                                                                } else {
                                                                    prevPool.lastError
                                                                },
                                                            ),
                                                        )
                                                    }
                                                }
                                            }

                                            is PoolServerMsg.Pong -> {
                                                if (welcomed) {
                                                    updatePoolTelemetry { cur ->
                                                        cur.copy(
                                                            poolHps = msg.poolHps ?: cur.poolHps,
                                                            poolWorkers = msg.workers ?: cur.poolWorkers,
                                                            pendingGrains = msg.pendingGrains ?: cur.pendingGrains,
                                                            hasPendingGrains = cur.hasPendingGrains || msg.pendingGrains != null,
                                                        )
                                                    }
                                                }
                                            }

                                            is PoolServerMsg.Error -> {
                                                val errText = PoolUrlValidator.sanitizePoolDisplayStr(
                                                    "${msg.code}: ${msg.message}",
                                                    160,
                                                )
                                                updatePoolTelemetry { it.copy(lastError = errText) }
                                                appendLog(MinerLogLevel.WARNING, "Pool server error ($errText)")
                                            }
                                        }
                                    },
                                    onFailure = { err ->
                                        appendLog(
                                            MinerLogLevel.WARNING,
                                            "Malformed pool frame: ${PoolUrlValidator.sanitizePoolDisplayStr(err.message ?: "", 120)}",
                                        )
                                    },
                                )
                            }

                            is WsEvent.Closed -> {
                                val reason = PoolUrlValidator.sanitizePoolDisplayStr(
                                    ev.reason.ifBlank { "pool closed connection (${ev.code})" },
                                    160,
                                )
                                updatePoolTelemetry { it.copy(lastError = reason) }
                                sessionOpen = false
                            }

                            is WsEvent.Failure -> {
                                val reason = PoolUrlValidator.sanitizePoolDisplayStr(ev.error, 160)
                                updatePoolTelemetry { it.copy(lastError = reason) }
                                appendLog(MinerLogLevel.WARNING, "Pool WebSocket error: $reason")
                                sessionOpen = false
                            }
                        }
                        if (!sessionOpen) break
                        firstEvent = events.tryReceive().getOrNull()
                    }
                    if (!sessionOpen || stopFlag.get()) break

                    val nowMs = clockMs()
                    if (!welcomed && nowMs - connectedAtMs >= PoolProtocol.WELCOME_TIMEOUT_MS) {
                        val msg = if (opened) "Welcome handshake timed out" else "WebSocket connect timed out"
                        updatePoolTelemetry { it.copy(lastError = msg) }
                        appendLog(MinerLogLevel.WARNING, "$msg; reconnecting...")
                        break
                    }
                    if (nowMs - lastRxMs >= PoolProtocol.IDLE_READ_TIMEOUT_MS) {
                        updatePoolTelemetry { it.copy(lastError = "Pool connection timed out (idle)") }
                        appendLog(MinerLogLevel.WARNING, "Pool connection idle timeout; reconnecting...")
                        break
                    }

                    // 2. Fast-track any full block candidates ahead of ordinary shares.
                    while (true) {
                        val candidate = synchronized(priorityBlocksLock) {
                            priorityBlocks.removeFirstOrNull()
                        } ?: break
                        if (!activeJobIds.contains(candidate.jobId)) continue
                        val submit = PoolProtocolCodec.encodeSubmit(
                            reqId = reqId,
                            jobId = candidate.jobId,
                            nonce = candidate.nonce,
                            hashHex = PowTarget.bytesToHex(candidate.hash),
                            reportedHps = _telemetry.value.liveHashrateRounded,
                        )
                        reqId += 1uL
                        appendLog(
                            MinerLogLevel.SUCCESS,
                            "Submitting BLOCK candidate (nonce=${candidate.nonce}, diff≈${PowTarget.hashDifficultyApprox(candidate.hash)})!",
                        )
                        if (!ws.sendText(submit)) {
                            updatePoolTelemetry { it.copy(lastError = "WS block submit failed") }
                            sessionOpen = false
                            break
                        }
                    }
                    if (!sessionOpen) break

                    // 3. Drain up to 8 qualified non-stale shares per tick.
                    var sentThisTick = 0
                    while (sentThisTick < PoolProtocol.MAX_SHARES_PER_TICK) {
                        val hit = shareQueue.poll() ?: break
                        if (!activeJobIds.contains(hit.jobId)) continue
                        val curDiff = liveShareDiff.get()
                        if (curDiff >= 16L && currentTargetBits != 0) {
                            val minGraceTarget = runCatching {
                                PowTarget.effectiveShareTarget((curDiff / 4L).coerceAtLeast(1L), currentTargetBits)
                            }.getOrNull()
                            if (minGraceTarget != null && !PowTarget.hashMeetsTarget(hit.hash, minGraceTarget)) {
                                continue
                            }
                        }
                        val submit = PoolProtocolCodec.encodeSubmit(
                            reqId = reqId,
                            jobId = hit.jobId,
                            nonce = hit.nonce,
                            hashHex = PowTarget.bytesToHex(hit.hash),
                            reportedHps = _telemetry.value.liveHashrateRounded,
                        )
                        reqId += 1uL
                        sentThisTick++
                        if (!ws.sendText(submit)) {
                            updatePoolTelemetry { it.copy(lastError = "WS share submit failed") }
                            sessionOpen = false
                            break
                        }
                    }
                    if (!sessionOpen) break

                    // 4. Send early Ping after 3s, then every 15s.
                    val pingDue = welcomed && (
                        (!sentInitialPing && nowMs - connectedAtMs >= PoolProtocol.INITIAL_PING_DELAY_MS) ||
                            (nowMs - lastPingMs >= PoolProtocol.PING_INTERVAL_MS)
                        )
                    if (pingDue) {
                        sentInitialPing = true
                        lastPingMs = nowMs
                        val ping = PoolProtocolCodec.encodePing(
                            tsUnixSecs = nowMs / 1000L,
                            reportedHps = _telemetry.value.liveHashrateRounded,
                        )
                        if (!ws.sendText(ping)) {
                            updatePoolTelemetry { it.copy(lastError = "WS ping failed") }
                            break
                        }
                    }
                }

                // Pause hashing while disconnected and discard stale shares.
                latestJob.set(null)
                activeRoundCancel.get()?.set(true)
                liveShareDiff.set(0L)
                drainPoolQueues(shareQueue, priorityBlocksLock, priorityBlocks)
                runCatching { ws.close(1000, "reconnect") }
                activeWs = null
                events.close()
                updatePoolTelemetry { it.copy(connected = false) }

                if (fatalErr != null) {
                    terminalError = fatalErr
                    break
                }
                if (stopFlag.get()) break
                backoffMs = sleepBackoffWithJitter(stopFlag, backoffMs)
            }
        } catch (_: CancellationException) {
            // Normal cancellation via stop() / stopAndJoin()
        } catch (t: Throwable) {
            terminalError = t.message ?: t::class.simpleName ?: "Unknown pool miner error"
        } finally {
            stopFlag.set(true)
            latestJob.set(null)
            activeRoundCancel.getAndSet(null)?.set(true)
            jobSignal.update { it + 1L }
            runCatching { activeWs?.close(1000, "stopped") }
            withContext(NonCancellable) {
                workerJob?.cancelAndJoin()
                samplerJob?.cancelAndJoin()
            }
            runCatching { hasher.close() }

            if (sessionCounter.get() == sessionId) {
                val now = clockMs()
                val err = terminalError
                _telemetry.update { cur ->
                    val finalStatus = if (err != null) MinerStatus.ERROR else MinerStatus.IDLE
                    val finalLog = if (err != null) {
                        MinerLogEntry(now, MinerLogLevel.ERROR, "Pool miner error: $err")
                    } else {
                        MinerLogEntry(now, MinerLogLevel.INFO, "Pool miner stopped.")
                    }
                    cur.copy(
                        status = finalStatus,
                        liveHashrateHps = 0.0,
                        totalHashes = sessionHashes.get(),
                        activeThreads = 0,
                        uptimeMillis = (now - sessionStartMs).coerceAtLeast(0L),
                        lastError = err,
                        logs = appendLogToList(cur.logs, finalLog),
                        pool = cur.pool?.copy(
                            active = false,
                            connected = false,
                            bestDifficulty = maxOf(cur.pool.bestDifficulty, bestDifficulty.get()),
                            lastError = err ?: cur.pool.lastError,
                        ),
                    )
                }
            }
        }
    }

    private suspend fun runPoolWorkerLoop(
        hasher: RandomXHasher,
        config: MinerConfig,
        stopFlag: AtomicBoolean,
        sessionHashes: AtomicLong,
        bestDifficulty: AtomicLong,
        liveShareDiff: AtomicLong,
        latestJob: AtomicReference<PoolJob?>,
        jobSignal: MutableStateFlow<Long>,
        shareQueue: ArrayBlockingQueue<PoolShareHit>,
        priorityBlocksLock: Any,
        priorityBlocks: ArrayDeque<PoolShareHit>,
        sessionStartMs: Long,
    ) {
        while (!stopFlag.get() && scope.isActive) {
            val pauseStatus = currentPauseStatus()
            if (pauseStatus != null) {
                _telemetry.update { cur ->
                    cur.copy(
                        status = pauseStatus,
                        liveHashrateHps = 0.0,
                        activeThreads = 0,
                        uptimeMillis = (clockMs() - sessionStartMs).coerceAtLeast(0L),
                    )
                }
                stateSignal.first { stopFlag.get() || !isAnyPauseActive() }
                if (stopFlag.get()) break
                continue
            }

            val job = latestJob.get()
            if (job == null) {
                _telemetry.update { cur ->
                    if (!cur.status.isRunningOrPaused || cur.status.isPaused) {
                        cur
                    } else {
                        cur.copy(
                            status = MinerStatus.INITIALIZING_RANDOMX,
                            liveHashrateHps = 0.0,
                            activeThreads = 0,
                        )
                    }
                }
                val curSig = jobSignal.value
                withTimeoutOrNull(200L) {
                    jobSignal.first { it != curSig || stopFlag.get() || latestJob.get() != null }
                }
                continue
            }

            val existingSeed = hasher.currentSeedHash
            val needsInit = existingSeed == null || !existingSeed.contentEquals(job.seedHash)
            if (needsInit) {
                _telemetry.update { cur ->
                    cur.copy(
                        status = MinerStatus.INITIALIZING_RANDOMX,
                        liveHashrateHps = 0.0,
                        activeThreads = 0,
                        logs = appendLogToList(
                            cur.logs,
                            MinerLogEntry(
                                clockMs(),
                                MinerLogLevel.INFO,
                                "Initializing RandomX (${if (config.fullMemory) "Full 2 GB" else "Light 256 MB"}) " +
                                    "for epoch seed ${PowTarget.bytesToHex(job.seedHash).take(12)}...",
                            ),
                        ),
                    )
                }
                try {
                    hasher.initForSeed(job.seedHash, config.fullMemory)
                } catch (t: Throwable) {
                    if (stopFlag.get()) break
                    val msg = t.message ?: t::class.simpleName ?: "RandomX init failed"
                    updatePoolTelemetry { it.copy(lastError = "RandomX init failed: $msg") }
                    appendLog(MinerLogLevel.ERROR, "RandomX init failed: $msg")
                    delay(1_000L)
                    continue
                }
                val modeDesc = if (hasher.isFullMemory) "Full 2 GB" else "Light 256 MB"
                val jitDesc = if (hasher.isJitActive) "JIT active" else "Interpreted (W^X fallback)"
                _telemetry.update { cur ->
                    cur.copy(
                        fullMemoryActive = hasher.isFullMemory,
                        jitActive = hasher.isJitActive,
                        logs = appendLogToList(
                            cur.logs,
                            MinerLogEntry(clockMs(), MinerLogLevel.INFO, "RandomX ready: $modeDesc · $jitDesc."),
                        ),
                    )
                }
            }

            if (stopFlag.get() || isAnyPauseActive() || latestJob.get() !== job) continue

            _telemetry.update { cur ->
                cur.copy(
                    status = MinerStatus.MINING,
                    activeThreads = config.threads,
                    fullMemoryActive = hasher.isFullMemory,
                    jitActive = hasher.isJitActive,
                )
            }

            val exhausted = minePoolJobRound(
                job = job,
                hasher = hasher,
                config = config,
                stopFlag = stopFlag,
                sessionHashes = sessionHashes,
                bestDifficulty = bestDifficulty,
                liveShareDiff = liveShareDiff,
                shareQueue = shareQueue,
                priorityBlocksLock = priorityBlocksLock,
                priorityBlocks = priorityBlocks,
            )

            _telemetry.update { cur ->
                cur.copy(
                    totalHashes = sessionHashes.get(),
                    uptimeMillis = (clockMs() - sessionStartMs).coerceAtLeast(0L),
                    pool = cur.pool?.copy(
                        bestDifficulty = maxOf(cur.pool.bestDifficulty, bestDifficulty.get()),
                    ),
                )
            }

            if (exhausted && !stopFlag.get() && !isAnyPauseActive()) {
                latestJob.compareAndSet(job, null)
                appendLog(
                    MinerLogLevel.WARNING,
                    "Exhausted assigned nonce range on job ${PoolUrlValidator.sanitizePoolDisplayStr(job.jobId, 24)}; awaiting next job.",
                )
            }
        }
    }

    /**
     * Run multi-threaded RandomX pool hashing across `[job.nonceStart, job.nonceEnd]` with dynamic
     * VarDiff polling. Returns `true` if the nonce range finished without cancellation.
     */
    private fun minePoolJobRound(
        job: PoolJob,
        hasher: RandomXHasher,
        config: MinerConfig,
        stopFlag: AtomicBoolean,
        sessionHashes: AtomicLong,
        bestDifficulty: AtomicLong,
        liveShareDiff: AtomicLong,
        shareQueue: ArrayBlockingQueue<PoolShareHit>,
        priorityBlocksLock: Any,
        priorityBlocks: ArrayDeque<PoolShareHit>,
    ): Boolean {
        val roundCancel = AtomicBoolean(false)
        activeRoundCancel.set(roundCancel)

        val workerCount = config.threads.coerceAtLeast(1)
        val step = workerCount.toULong()
        val workers = ArrayList<Thread>(workerCount)
        val firstError = AtomicReference<Throwable?>(null)
        var wasCancelled = false

        try {
            for (workerIdx in 0 until workerCount) {
                val offset = workerIdx.toULong()
                // Overflow-safe check: workerStart = job.nonceStart + offset <= job.nonceEnd
                if (job.nonceEnd - job.nonceStart < offset) continue
                val workerStart = job.nonceStart + offset

                val workerThread = Thread(
                    {
                        val localHeader = job.headerBytes.copyOf()
                        var nonce = workerStart
                        var cachedDiff = job.shareDifficulty.coerceAtLeast(1L)
                        var activeShareTarget = job.shareTargetBe
                        var localBest = bestDifficulty.get()
                        try {
                            while (!roundCancel.get() && !stopFlag.get()) {
                                val dynamicDiff = liveShareDiff.get()
                                if (dynamicDiff > 0L && dynamicDiff != cachedDiff) {
                                    cachedDiff = dynamicDiff
                                    runCatching {
                                        PowTarget.effectiveShareTarget(dynamicDiff, job.targetBits)
                                    }.onSuccess { activeShareTarget = it }
                                }

                                PowTarget.writeNonceLe(localHeader, nonce.toLong())
                                val hash = hasher.hash(localHeader)
                                sessionHashes.incrementAndGet()

                                val approxDiff = PowTarget.hashDifficultyApprox(hash)
                                if (approxDiff > localBest) {
                                    localBest = approxDiff
                                    updateAtomicMax(bestDifficulty, approxDiff)
                                }

                                if (PowTarget.hashMeetsTarget(hash, activeShareTarget)) {
                                    val isBlock = PowTarget.hashMeetsTarget(hash, job.netTargetBe)
                                    val hit = PoolShareHit(
                                        jobId = job.jobId,
                                        nonce = nonce,
                                        hash = hash.copyOf(),
                                        isBlockCandidate = isBlock,
                                    )
                                    if (isBlock) {
                                        synchronized(priorityBlocksLock) {
                                            if (priorityBlocks.size >= PoolProtocol.PRIORITY_BLOCK_QUEUE_CAP) {
                                                priorityBlocks.removeFirstOrNull()
                                            }
                                            priorityBlocks.addLast(hit)
                                        }
                                    } else {
                                        shareQueue.offer(hit)
                                    }
                                }

                                val remaining = job.nonceEnd - nonce
                                if (remaining < step) break
                                nonce += step
                            }
                        } catch (t: Throwable) {
                            firstError.compareAndSet(null, t)
                            roundCancel.set(true)
                        } finally {
                            runCatching { hasher.releaseThreadResources() }
                        }
                    },
                    "scruple-pool-w$workerIdx",
                ).apply {
                    isDaemon = true
                    priority = Thread.NORM_PRIORITY - 1
                }
                workers.add(workerThread)
                workerThread.start()
            }

            joinWorkersUninterruptibly(workers)
        } finally {
            wasCancelled = roundCancel.get() || stopFlag.get()
            roundCancel.set(true)
            joinWorkersUninterruptibly(workers)
            activeRoundCancel.compareAndSet(roundCancel, null)
            firstError.get()?.let { err ->
                val msg = PoolUrlValidator.sanitizePoolDisplayStr(
                    err.message ?: err::class.simpleName ?: "RandomX error",
                    160,
                )
                updatePoolTelemetry { it.copy(lastError = "RandomX hash error: $msg") }
                appendLog(MinerLogLevel.WARNING, "RandomX hash error: $msg")
            }
        }
        return !wasCancelled && firstError.get() == null
    }

    private fun updatePoolTelemetry(transform: (PoolLiveTelemetry) -> PoolLiveTelemetry) {
        _telemetry.update { cur ->
            val prev = cur.pool ?: return@update cur
            cur.copy(pool = transform(prev))
        }
    }

    private fun drainPoolQueues(
        shareQueue: ArrayBlockingQueue<PoolShareHit>,
        priorityBlocksLock: Any,
        priorityBlocks: ArrayDeque<PoolShareHit>,
    ) {
        synchronized(priorityBlocksLock) {
            priorityBlocks.clear()
        }
        shareQueue.clear()
    }

    private suspend fun sleepBackoffWithJitter(stopFlag: AtomicBoolean, currentMs: Long): Long {
        val pct = ThreadLocalRandom.current().nextInt(80, 121).toLong()
        val waitMs = ((currentMs * pct) / 100L).coerceAtLeast(50L)
        var elapsed = 0L
        while (!stopFlag.get() && elapsed < waitMs) {
            val step = (waitMs - elapsed).coerceAtMost(50L)
            delay(step)
            elapsed += step
        }
        return (currentMs * 2L).coerceAtMost(PoolProtocol.MAX_BACKOFF_MS)
    }

    private fun updateAtomicMax(target: AtomicLong, candidate: Long) {
        while (true) {
            val prev = target.get()
            if (candidate <= prev) return
            if (target.compareAndSet(prev, candidate)) return
        }
    }

    companion object {
        const val DEFAULT_MAX_LOG_ENTRIES = 100
        private const val TEMPLATE_ERROR_BACKOFF_MS = 1_000L
        private const val POOL_TICK_MS = 25L
    }
}
