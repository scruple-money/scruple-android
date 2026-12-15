package com.scruple.wallet.miner.pool

import com.scruple.wallet.core.params.Network
import com.scruple.wallet.miner.pow.PowTarget
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Pool-to-client `scruple-pool-v1` JSON-over-WebSocket messages.
 */
sealed class PoolServerMsg {
    data class Welcome(
        val protocol: String,
        val poolName: String,
        val network: String,
        val feeBps: Int,
        val maturity: Long,
        val minPayoutGrains: Long,
        val workerId: String,
        val shareDifficulty: Long,
    ) : PoolServerMsg()

    data class Job(
        val jobId: String,
        val height: Long,
        val headerHex: String,
        val seedHash: String,
        val networkTargetBits: UInt?,
        val shareTargetHex: String,
        val shareDifficulty: Long,
        val nonceStart: ULong,
        val nonceEnd: ULong,
        val cleanJobs: Boolean,
    ) : PoolServerMsg()

    data class SetDifficulty(
        val shareDifficulty: Long,
    ) : PoolServerMsg()

    data class ShareAck(
        val reqId: ULong,
        val accepted: Boolean,
        val blockFound: Boolean,
        val shareDifficulty: Long?,
        val pendingGrains: Long?,
        val paidGrains: Long?,
        val acceptedShares: Long?,
        val rejectedShares: Long?,
        val reason: String?,
    ) : PoolServerMsg()

    data class Pong(
        val ts: Long,
        val poolHps: Long?,
        val workers: Int?,
        val pendingGrains: Long?,
    ) : PoolServerMsg()

    data class Error(
        val code: String,
        val message: String,
    ) : PoolServerMsg()
}

/**
 * JSON encoder/decoder and job validator for the open `scruple-pool-v1` protocol.
 */
object PoolProtocolCodec {

    private val json = Json {
        ignoreUnknownKeys = true
    }

    fun encodeHello(
        address: String,
        worker: String,
        agent: String,
        reportedHps: Long,
    ): String = buildJsonObject {
        put("type", "hello")
        put("protocol", PoolProtocol.PROTOCOL_VERSION)
        put("address", address)
        put("worker", worker)
        put("agent", agent)
        put("reported_hps", reportedHps.coerceAtLeast(0L))
    }.toString()

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    fun encodeSubmit(
        reqId: ULong,
        jobId: String,
        nonce: ULong,
        hashHex: String,
        reportedHps: Long,
    ): String = buildJsonObject {
        put("type", "submit")
        put("req_id", JsonUnquotedLiteral(reqId.toString()))
        put("job_id", jobId)
        put("nonce", JsonUnquotedLiteral(nonce.toString()))
        put("hash_hex", hashHex)
        put("reported_hps", reportedHps.coerceAtLeast(0L))
    }.toString()

    fun encodePing(
        tsUnixSecs: Long,
        reportedHps: Long,
    ): String = buildJsonObject {
        put("type", "ping")
        put("ts", tsUnixSecs.coerceAtLeast(0L))
        put("reported_hps", reportedHps.coerceAtLeast(0L))
    }.toString()

    fun decodeServerMessage(rawJson: String): Result<PoolServerMsg> {
        val obj = try {
            json.parseToJsonElement(rawJson).jsonObject
        } catch (e: Exception) {
            return Result.failure(IllegalArgumentException("Malformed pool JSON: ${e.message}"))
        }
        val type = obj.stringOrNull("type")?.lowercase()
            ?: return Result.failure(IllegalArgumentException("Missing 'type' field in pool message"))

        return when (type) {
            "welcome" -> {
                val protocol = obj.stringOrNull("protocol")
                    ?: return Result.failure(IllegalArgumentException("Welcome missing 'protocol'"))
                val network = obj.stringOrNull("network")
                    ?: return Result.failure(IllegalArgumentException("Welcome missing 'network'"))
                val shareDiff = obj.uLongOrNull("share_difficulty")
                    ?: return Result.failure(IllegalArgumentException("Welcome missing 'share_difficulty'"))
                Result.success(
                    PoolServerMsg.Welcome(
                        protocol = protocol,
                        poolName = obj.stringOrNull("pool_name").orEmpty(),
                        network = network,
                        feeBps = (obj.longOrNull("fee_bps") ?: 0L).coerceIn(0L, 65535L).toInt(),
                        maturity = (obj.longOrNull("maturity") ?: 0L).coerceAtLeast(0L),
                        minPayoutGrains = (obj.longOrNull("min_payout_grains") ?: 0L).coerceAtLeast(0L),
                        workerId = obj.stringOrNull("worker_id").orEmpty(),
                        shareDifficulty = shareDiff.toClampedPositiveLong(),
                    )
                )
            }

            "job" -> {
                val jobId = obj.stringOrNull("job_id")
                    ?: return Result.failure(IllegalArgumentException("Job missing 'job_id'"))
                val height = obj.longOrNull("height")
                    ?: return Result.failure(IllegalArgumentException("Job missing 'height'"))
                val headerHex = obj.stringOrNull("header_hex")
                    ?: return Result.failure(IllegalArgumentException("Job missing 'header_hex'"))
                val seedHash = obj.stringOrNull("seed_hash")
                    ?: return Result.failure(IllegalArgumentException("Job missing 'seed_hash'"))
                val shareDiff = obj.uLongOrNull("share_difficulty")
                    ?: return Result.failure(IllegalArgumentException("Job missing 'share_difficulty'"))
                val nonceStart = obj.uLongOrNull("nonce_start")
                    ?: return Result.failure(IllegalArgumentException("Job missing 'nonce_start'"))
                val nonceEnd = obj.uLongOrNull("nonce_end")
                    ?: return Result.failure(IllegalArgumentException("Job missing 'nonce_end'"))
                val netTargetBits = obj.uLongOrNull("network_target_bits")?.let {
                    if (it > UInt.MAX_VALUE.toULong()) {
                        return Result.failure(IllegalArgumentException("network_target_bits out of u32 range"))
                    }
                    it.toUInt()
                }
                Result.success(
                    PoolServerMsg.Job(
                        jobId = jobId,
                        height = height.coerceAtLeast(0L),
                        headerHex = headerHex,
                        seedHash = seedHash,
                        networkTargetBits = netTargetBits,
                        shareTargetHex = obj.stringOrNull("share_target_hex").orEmpty(),
                        shareDifficulty = shareDiff.toClampedLong(),
                        nonceStart = nonceStart,
                        nonceEnd = nonceEnd,
                        cleanJobs = obj.booleanOrNull("clean_jobs") ?: false,
                    )
                )
            }

            "set_difficulty" -> {
                val diff = obj.uLongOrNull("share_difficulty")
                    ?: return Result.failure(IllegalArgumentException("set_difficulty missing 'share_difficulty'"))
                Result.success(PoolServerMsg.SetDifficulty(diff.toClampedLong()))
            }

            "share_ack" -> {
                val reqId = obj.uLongOrNull("req_id")
                    ?: return Result.failure(IllegalArgumentException("share_ack missing 'req_id'"))
                val accepted = obj.booleanOrNull("accepted")
                    ?: return Result.failure(IllegalArgumentException("share_ack missing 'accepted'"))
                Result.success(
                    PoolServerMsg.ShareAck(
                        reqId = reqId,
                        accepted = accepted,
                        blockFound = obj.booleanOrNull("block_found") ?: false,
                        shareDifficulty = obj.uLongOrNull("share_difficulty")?.toClampedLong(),
                        pendingGrains = obj.longOrNull("pending_grains")?.coerceAtLeast(0L),
                        paidGrains = obj.longOrNull("paid_grains")?.coerceAtLeast(0L),
                        acceptedShares = obj.longOrNull("accepted_shares")?.coerceAtLeast(0L),
                        rejectedShares = obj.longOrNull("rejected_shares")?.coerceAtLeast(0L),
                        reason = obj.stringOrNull("reason"),
                    )
                )
            }

            "pong" -> {
                val ts = obj.longOrNull("ts") ?: 0L
                Result.success(
                    PoolServerMsg.Pong(
                        ts = ts.coerceAtLeast(0L),
                        poolHps = obj.longOrNull("pool_hps")?.coerceAtLeast(0L),
                        workers = obj.intOrNull("workers")?.coerceAtLeast(0),
                        pendingGrains = obj.longOrNull("pending_grains")?.coerceAtLeast(0L),
                    )
                )
            }

            "error" -> {
                val code = obj.stringOrNull("code").orEmpty()
                val message = obj.stringOrNull("message").orEmpty()
                Result.success(PoolServerMsg.Error(code = code, message = message))
            }

            else -> Result.failure(IllegalArgumentException("Unknown pool message type '$type'"))
        }
    }

    /**
     * Validate a [PoolServerMsg.Job] into an executable [PoolJob], matching `parse_job` in `scruple/src/pool.rs`.
     */
    fun validateJob(msg: PoolServerMsg.Job): Result<PoolJob> {
        if (msg.jobId.trim().isEmpty()) {
            return Result.failure(IllegalArgumentException("job_id cannot be empty"))
        }
        if (msg.jobId.length > PoolProtocol.MAX_JOB_ID_LEN) {
            return Result.failure(
                IllegalArgumentException("job_id too long (${msg.jobId.length} > ${PoolProtocol.MAX_JOB_ID_LEN})")
            )
        }
        if (msg.nonceStart > msg.nonceEnd) {
            return Result.failure(
                IllegalArgumentException("invalid nonce range ${msg.nonceStart}..=${msg.nonceEnd}")
            )
        }
        if (msg.shareDifficulty <= 0L) {
            return Result.failure(IllegalArgumentException("share_difficulty must be >= 1"))
        }

        val headerBytes = try {
            PowTarget.hexToBytes(msg.headerHex)
        } catch (e: Exception) {
            return Result.failure(IllegalArgumentException("invalid header_hex: ${e.message}"))
        }
        if (headerBytes.size != PowTarget.HEADER_SIZE) {
            return Result.failure(
                IllegalArgumentException("header_hex must be exactly ${PowTarget.HEADER_SIZE} bytes")
            )
        }

        val headerTargetBits = PowTarget.readTargetBitsLe(headerBytes)
        if (msg.networkTargetBits != null && msg.networkTargetBits.toInt() != headerTargetBits) {
            return Result.failure(
                IllegalArgumentException(
                    "job network_target_bits ${PowTarget.formatTargetBitsHex(msg.networkTargetBits)} " +
                        "mismatches header target_bits ${PowTarget.formatTargetBitsHex(headerTargetBits)}"
                )
            )
        }

        val netTarget = try {
            PowTarget.bitsToTarget(headerTargetBits)
        } catch (e: Exception) {
            return Result.failure(IllegalArgumentException("invalid header target_bits: ${e.message}"))
        }

        val seedHash = try {
            PowTarget.hexToBytes(msg.seedHash)
        } catch (e: Exception) {
            return Result.failure(IllegalArgumentException("invalid seed_hash: ${e.message}"))
        }
        if (seedHash.size != PowTarget.HASH_SIZE) {
            return Result.failure(
                IllegalArgumentException("seed_hash must be exactly ${PowTarget.HASH_SIZE} bytes")
            )
        }

        val normativeTarget = try {
            PowTarget.effectiveShareTarget(msg.shareDifficulty, headerTargetBits)
        } catch (e: Exception) {
            return Result.failure(IllegalArgumentException("invalid share target: ${e.message}"))
        }

        val declaredHex = msg.shareTargetHex.trim()
        if (declaredHex.isNotEmpty()) {
            val rawDeclared = try {
                PowTarget.hexToBytes(declaredHex)
            } catch (e: Exception) {
                return Result.failure(IllegalArgumentException("invalid share_target_hex: ${e.message}"))
            }
            if (rawDeclared.size != PowTarget.HASH_SIZE) {
                return Result.failure(IllegalArgumentException("share_target_hex must be exactly 32 bytes"))
            }
            // share_difficulty is normative; declared share_target_hex must match after clamping to netTarget.
            val clampedDeclared = if (PowTarget.compareUnsigned256(rawDeclared, netTarget) >= 0) {
                rawDeclared
            } else {
                netTarget
            }
            if (!clampedDeclared.contentEquals(normativeTarget)) {
                return Result.failure(
                    IllegalArgumentException(
                        "job share_target_hex mismatches effective_share_target(share_difficulty=${msg.shareDifficulty})"
                    )
                )
            }
        }

        return Result.success(
            PoolJob(
                jobId = msg.jobId,
                height = msg.height,
                headerHex = msg.headerHex,
                headerBytes = headerBytes,
                seedHash = seedHash,
                targetBits = headerTargetBits,
                netTargetBe = netTarget,
                shareTargetBe = normativeTarget,
                shareDifficulty = msg.shareDifficulty,
                nonceStart = msg.nonceStart,
                nonceEnd = msg.nonceEnd,
                cleanJobs = msg.cleanJobs,
            )
        )
    }

    fun parseNetworkName(raw: String): Network? = when (raw.trim().lowercase()) {
        "mainnet" -> Network.MAINNET
        "testnet" -> Network.TESTNET
        "devnet" -> Network.DEVNET
        else -> null
    }

    private fun JsonObject.primitiveOrNull(key: String): JsonPrimitive? =
        this[key] as? JsonPrimitive

    private fun JsonObject.stringOrNull(key: String): String? =
        primitiveOrNull(key)?.takeIf { it.isString }?.contentOrNull

    private fun JsonObject.booleanOrNull(key: String): Boolean? =
        primitiveOrNull(key)?.booleanOrNull

    private fun JsonObject.intOrNull(key: String): Int? =
        primitiveOrNull(key)?.intOrNull

    private fun JsonObject.longOrNull(key: String): Long? =
        primitiveOrNull(key)?.longOrNull

    private fun JsonObject.uLongOrNull(key: String): ULong? {
        val prim = primitiveOrNull(key) ?: return null
        if (prim.isString) return null
        return prim.content.toULongOrNull()
    }

    private fun ULong.toClampedLong(): Long =
        if (this > Long.MAX_VALUE.toULong()) Long.MAX_VALUE else this.toLong()

    private fun ULong.toClampedPositiveLong(): Long =
        toClampedLong().coerceAtLeast(1L)
}
