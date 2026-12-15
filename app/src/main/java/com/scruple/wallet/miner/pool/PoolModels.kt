package com.scruple.wallet.miner.pool

import com.scruple.wallet.core.params.Network
import com.scruple.wallet.miner.pow.PowTarget
import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * Protocol constants matching `scruple/src/pool.rs` (`scruple-pool-v1`).
 */
object PoolProtocol {
    const val PROTOCOL_VERSION = "scruple-pool-v1"
    const val POOLS_DIRECTORY_URL = "https://pools.scruple.money"
    const val DEFAULT_WORKER_NAME = "android"

    const val CONNECT_TIMEOUT_MS = 5_000L
    const val WELCOME_TIMEOUT_MS = 10_000L
    const val IDLE_READ_TIMEOUT_MS = 45_000L
    const val INITIAL_PING_DELAY_MS = 3_000L
    const val PING_INTERVAL_MS = 15_000L
    const val DEFAULT_RECONNECT_DELAY_MS = 2_000L
    const val MAX_BACKOFF_MS = 30_000L

    const val MAX_WS_FRAME_BYTES = 256 * 1024
    const val MAX_HTTP_BODY_BYTES = 256 * 1024
    const val MAX_JOB_ID_LEN = 128
    const val MAX_ACTIVE_JOB_IDS = 256
    const val BOUNDED_SHARE_QUEUE_CAP = 256
    const val PRIORITY_BLOCK_QUEUE_CAP = 16
    const val MAX_SHARES_PER_TICK = 8
}

/**
 * Active top-level mining target selected on the Mine screen.
 */
@Serializable
enum class MiningTargetMode {
    SOLO,
    POOL,
}

/**
 * Saved mining pool profile persisted in DataStore, mirroring `scruple-gui`'s `SavedPoolEntry`.
 */
@Serializable
data class SavedPoolProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val url: String,
    val worker: String = PoolProtocol.DEFAULT_WORKER_NAME,
    val customAddress: String = "",
) {
    val effectiveWorkerName: String
        get() = worker.trim().ifEmpty { PoolProtocol.DEFAULT_WORKER_NAME }

    val isTls: Boolean
        get() = url.trim().startsWith("wss://", ignoreCase = true)

    val isUnencryptedRemote: Boolean
        get() = PoolUrlValidator.isUnencryptedRemotePoolUrl(url)
}

/**
 * Runtime configuration for a `scruple-pool-v1` pooled mining session.
 */
data class PoolMineConfig(
    val poolId: String = "",
    val poolName: String,
    val poolUrl: String,
    val rewardAddress: String,
    val workerName: String = PoolProtocol.DEFAULT_WORKER_NAME,
    val expectedNetwork: Network? = null,
    val agent: String = "scruple-android",
    val reconnectDelayMs: Long = PoolProtocol.DEFAULT_RECONNECT_DELAY_MS,
)

/**
 * Live WebSocket session telemetry emitted while pool mining is active.
 */
data class PoolLiveTelemetry(
    val active: Boolean = false,
    val connected: Boolean = false,
    val plaintextWs: Boolean = false,
    val poolName: String = "",
    val poolUrl: String = "",
    val workerName: String = "",
    val rewardAddress: String = "",
    val network: String = "",
    val feeBps: Int = 0,
    val maturity: Long = 0L,
    val minPayoutGrains: Long = 0L,
    val shareDifficulty: Long = 0L,
    val acceptedShares: Long = 0L,
    val rejectedShares: Long = 0L,
    val blocksFound: Long = 0L,
    val pendingGrains: Long = 0L,
    val paidGrains: Long = 0L,
    val hasPendingGrains: Boolean = false,
    val hasPaidGrains: Boolean = false,
    val poolHps: Long = 0L,
    val poolWorkers: Int = 0,
    val height: Long = 0L,
    val bestDifficulty: Long = 0L,
    val lastError: String? = null,
)

/**
 * Lightweight connected worker summary from `/api/v1/miner/{addr}`.
 */
data class PoolWorkerSummary(
    val workerName: String,
    val agent: String = "",
    val reportedHps: Long = 0L,
    val shareDifficulty: Long = 0L,
    val bestDifficulty: Long = 0L,
    val connectedSecs: Long = 0L,
)

/**
 * Lightweight REST telemetry snapshot fetched from a `scruple-pool` server
 * (`/api/v1/stats` and optional `/api/v1/miner/{addr}`).
 */
data class PoolRestOverview(
    val poolUrl: String,
    val poolName: String = "",
    val network: String = "",
    val feeBps: Int = 0,
    val coinbaseMaturity: Long = 0L,
    val minPayoutGrains: Long = 0L,
    val height: Long = 0L,
    val activeWorkers: Int = 0,
    val uniqueMinersConnected: Int = 0,
    val poolHashrateHps: Long = 0L,
    val poolNetworkSharePct: Double = 0.0,
    val currentEffortPct: Double = 0.0,
    val expectedBlockEtaSecs: Long = 0L,
    val blocksFound: Int = 0,
    val totalPaidGrains: Long = 0L,
    val minerFound: Boolean = false,
    val minerPendingGrains: Long = 0L,
    val minerPaidGrains: Long = 0L,
    val minerAcceptedShares: Long = 0L,
    val minerRejectedShares: Long = 0L,
    val minerBestDifficulty: Long = 0L,
    val estimatedPplnsSharePct: Double = 0.0,
    val estimatedNextBlockGrains: Long = 0L,
    val minerWorkers: List<PoolWorkerSummary> = emptyList(),
    val fetchedAtEpochMs: Long = System.currentTimeMillis(),
)

/**
 * Validated work assignment received from a `scruple-pool-v1` `job` message.
 */
data class PoolJob(
    val jobId: String,
    val height: Long,
    val headerHex: String,
    val headerBytes: ByteArray,
    val seedHash: ByteArray,
    val targetBits: Int,
    val netTargetBe: ByteArray,
    val shareTargetBe: ByteArray,
    val shareDifficulty: Long,
    val nonceStart: ULong,
    val nonceEnd: ULong,
    val cleanJobs: Boolean,
) {
    val miningKey: String
        get() = "$headerHex:${PowTarget.bytesToHex(seedHash)}:$nonceStart:$nonceEnd"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PoolJob) return false
        return jobId == other.jobId &&
            height == other.height &&
            headerHex == other.headerHex &&
            headerBytes.contentEquals(other.headerBytes) &&
            seedHash.contentEquals(other.seedHash) &&
            targetBits == other.targetBits &&
            netTargetBe.contentEquals(other.netTargetBe) &&
            shareTargetBe.contentEquals(other.shareTargetBe) &&
            shareDifficulty == other.shareDifficulty &&
            nonceStart == other.nonceStart &&
            nonceEnd == other.nonceEnd &&
            cleanJobs == other.cleanJobs
    }

    override fun hashCode(): Int {
        var r = jobId.hashCode()
        r = 31 * r + height.hashCode()
        r = 31 * r + headerHex.hashCode()
        r = 31 * r + headerBytes.contentHashCode()
        r = 31 * r + seedHash.contentHashCode()
        r = 31 * r + targetBits
        r = 31 * r + netTargetBe.contentHashCode()
        r = 31 * r + shareTargetBe.contentHashCode()
        r = 31 * r + shareDifficulty.hashCode()
        r = 31 * r + nonceStart.hashCode()
        r = 31 * r + nonceEnd.hashCode()
        r = 31 * r + cleanJobs.hashCode()
        return r
    }
}

/**
 * Qualified share or block candidate discovered by a pool hashing worker.
 */
data class PoolShareHit(
    val jobId: String,
    val nonce: ULong,
    val hash: ByteArray,
    val isBlockCandidate: Boolean,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PoolShareHit) return false
        return jobId == other.jobId &&
            nonce == other.nonce &&
            hash.contentEquals(other.hash) &&
            isBlockCandidate == other.isBlockCandidate
    }

    override fun hashCode(): Int {
        var r = jobId.hashCode()
        r = 31 * r + nonce.hashCode()
        r = 31 * r + hash.contentHashCode()
        r = 31 * r + isBlockCandidate.hashCode()
        return r
    }
}
