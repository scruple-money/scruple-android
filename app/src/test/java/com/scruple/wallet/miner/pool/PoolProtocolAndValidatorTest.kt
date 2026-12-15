package com.scruple.wallet.miner.pool

import com.scruple.wallet.core.params.Network
import com.scruple.wallet.miner.pow.PowTarget
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PoolProtocolAndValidatorTest {

    @Test
    fun validatePoolUrlAndPlaintextDetectionMatchCoreRules() {
        assertEquals(
            "wss://pool.example.com:8443/ws",
            PoolUrlValidator.validatePoolUrl("  wss://pool.example.com:8443/ws  ").getOrThrow(),
        )
        assertEquals(
            "ws://127.0.0.1:8334/ws",
            PoolUrlValidator.validatePoolUrl("ws://127.0.0.1:8334/ws").getOrThrow(),
        )
        assertTrue(PoolUrlValidator.validatePoolUrl("wss://[::1]:8334/ws").isSuccess)
        assertTrue(PoolUrlValidator.validatePoolUrl("wss://pool.scruple.money/ws/pool").isSuccess)

        // Rejected invalid URLs
        assertTrue(PoolUrlValidator.validatePoolUrl("").isFailure)
        assertTrue(PoolUrlValidator.validatePoolUrl("ws://").isFailure)
        assertTrue(PoolUrlValidator.validatePoolUrl("wss://").isFailure)
        assertTrue(PoolUrlValidator.validatePoolUrl("wss://pool.example/ws with space").isFailure)
        assertTrue(PoolUrlValidator.validatePoolUrl("wss://pöol.example/ws").isFailure)
        assertTrue(PoolUrlValidator.validatePoolUrl("https://pool.example/ws").isFailure)
        assertTrue(PoolUrlValidator.validatePoolUrl("wss://user:pass@pool.example/ws").isFailure)
        assertTrue(PoolUrlValidator.validatePoolUrl("wss://pool.example/ws#frag").isFailure)
        assertTrue(PoolUrlValidator.validatePoolUrl("wss://pool.example:0/ws").isFailure)

        // Plaintext remote detection
        assertFalse(PoolUrlValidator.isUnencryptedRemotePoolUrl("wss://pool.example/ws"))
        assertFalse(PoolUrlValidator.isUnencryptedRemotePoolUrl("ws://127.0.0.1:8334/ws"))
        assertFalse(PoolUrlValidator.isUnencryptedRemotePoolUrl("ws://localhost:8334/ws"))
        assertFalse(PoolUrlValidator.isUnencryptedRemotePoolUrl("ws://[::1]:8334/ws"))
        assertTrue(PoolUrlValidator.isUnencryptedRemotePoolUrl("ws://pool.example:8334/ws"))
        assertTrue(PoolUrlValidator.isUnencryptedRemotePoolUrl("ws://192.168.1.50:8334/ws"))
    }

    @Test
    fun derivePoolHttpEndpointStripsWsSuffixCaseInsensitively() {
        val ep1 = PoolUrlValidator.derivePoolHttpEndpoint("wss://pool.example.com/ws").getOrThrow()
        assertEquals("https://pool.example.com", ep1.baseUrl)
        assertEquals("https://pool.example.com/api/v1/stats", ep1.endpointUrl("/api/v1/stats"))

        val ep2 = PoolUrlValidator.derivePoolHttpEndpoint("wss://pool.example.com:8443/sub/WS/POOL/").getOrThrow()
        assertEquals("https://pool.example.com:8443/sub", ep2.baseUrl)
        assertEquals("https://pool.example.com:8443/sub/api/v1/stats", ep2.endpointUrl("/api/v1/stats"))

        val ep3 = PoolUrlValidator.derivePoolHttpEndpoint("ws://127.0.0.1:8334/ws").getOrThrow()
        assertEquals("http://127.0.0.1:8334", ep3.baseUrl)
    }

    @Test
    fun sanitizePoolDisplayStrStripsControlAndBidiOverrides() {
        val dirty = " \u001b[31mEvil\u202EPool\nName\r\t "
        val clean = PoolUrlValidator.sanitizePoolDisplayStr(dirty, 36)
        assertEquals("[31mEvilPoolName", clean)
        assertEquals("Abcd…", PoolUrlValidator.sanitizePoolDisplayStr("Abcdefgh", 5))
        assertEquals(0.0, PoolUrlValidator.clampPoolPct(Double.NaN, 100.0), 0.0)
        assertEquals(0.0, PoolUrlValidator.clampPoolPct(-5.0, 100.0), 0.0)
        assertEquals(100.0, PoolUrlValidator.clampPoolPct(150.0, 100.0), 0.0)
    }

    @Test
    fun powShareTargetAndApproxDifficultyMatchRustSemantics() {
        val diff1 = PowTarget.difficultyToTarget(1uL)
        assertArrayEquals(ByteArray(32) { 0xff.toByte() }, diff1)

        // Effective share target is never harder (smaller) than network block target
        val easyNetBits = 0x200f_ffff // ~diff 16
        val netTarget = PowTarget.bitsToTarget(easyNetBits)
        val hugeShareDiffTarget = PowTarget.effectiveShareTarget(1_000_000L, easyNetBits)
        assertArrayEquals(netTarget, hugeShareDiffTarget)

        // Lower share difficulty is easier (larger) than network target
        val easyShareTarget = PowTarget.effectiveShareTarget(2L, easyNetBits)
        assertTrue(PowTarget.compareUnsigned256(easyShareTarget, netTarget) > 0)

        // Approx difficulty: hi64 = 0x80000000_00000000 => 2^64 / 2^63 = 2
        val halfHash = ByteArray(32).apply { this[0] = 0x80.toByte() }
        assertEquals(2L, PowTarget.hashDifficultyApprox(halfHash))
        // hi64 == 0 => Long.MAX_VALUE
        assertEquals(Long.MAX_VALUE, PowTarget.hashDifficultyApprox(ByteArray(32)))
    }

    @Test
    fun codecRoundTripHandlesOptionalFieldsAndLargeUnsignedNonces() {
        val helloJson = PoolProtocolCodec.encodeHello(
            address = "xsl1ptest",
            worker = "pixel",
            agent = "scruple-android/0.0.3",
            reportedHps = 123L,
        )
        assertTrue(helloJson.contains("\"type\":\"hello\""))
        assertTrue(helloJson.contains("\"protocol\":\"scruple-pool-v1\""))

        // Unsigned 64-bit nonce > Long.MAX_VALUE must serialize as exact unsigned integer
        val highNonce = Long.MAX_VALUE.toULong() + 42uL
        val submitJson = PoolProtocolCodec.encodeSubmit(
            reqId = 7uL,
            jobId = "job-1",
            nonce = highNonce,
            hashHex = "00".repeat(32),
            reportedHps = 250L,
        )
        assertTrue(submitJson.contains("\"nonce\":9223372036854775849"))
        assertTrue(submitJson.contains("\"req_id\":7"))

        // Welcome with omitted optional fields
        val welcome = PoolProtocolCodec.decodeServerMessage(
            """{"type":"welcome","protocol":"scruple-pool-v1","network":"mainnet","share_difficulty":8}""",
        ).getOrThrow() as PoolServerMsg.Welcome
        assertEquals("", welcome.poolName)
        assertEquals(0, welcome.feeBps)
        assertEquals(8L, welcome.shareDifficulty)
        assertEquals(Network.MAINNET, PoolProtocolCodec.parseNetworkName(welcome.network))

        // ShareAck with optional accounting fields
        val ack = PoolProtocolCodec.decodeServerMessage(
            """{"type":"share_ack","req_id":1,"accepted":true,"block_found":false,"pending_grains":5000000}""",
        ).getOrThrow() as PoolServerMsg.ShareAck
        assertTrue(ack.accepted)
        assertFalse(ack.blockFound)
        assertEquals(5_000_000L, ack.pendingGrains)
        assertNull(ack.paidGrains)
    }

    @Test
    fun validateJobEnforcesHeaderTargetAndShareTargetConsistency() {
        val targetBits = 0x200f_ffff
        val header = ByteArray(PowTarget.HEADER_SIZE)
        header[0] = 1
        header[73] = (targetBits and 0xFF).toByte()
        header[74] = ((targetBits ushr 8) and 0xFF).toByte()
        header[75] = ((targetBits ushr 16) and 0xFF).toByte()
        header[76] = ((targetBits ushr 24) and 0xFF).toByte()
        val headerHex = PowTarget.bytesToHex(header)
        val seedHex = "ab".repeat(32)
        val shareTargetHex = PowTarget.bytesToHex(PowTarget.effectiveShareTarget(4L, targetBits))

        val validMsg = PoolServerMsg.Job(
            jobId = "job-42",
            height = 100L,
            headerHex = headerHex,
            seedHash = seedHex,
            networkTargetBits = targetBits.toUInt(),
            shareTargetHex = shareTargetHex,
            shareDifficulty = 4L,
            nonceStart = 10uL,
            nonceEnd = 1000uL,
            cleanJobs = true,
        )
        val job = PoolProtocolCodec.validateJob(validMsg).getOrThrow()
        assertNotNull(job)
        assertEquals("job-42", job.jobId)
        assertEquals(100L, job.height)

        // Mismatched network_target_bits must fail
        assertTrue(
            PoolProtocolCodec.validateJob(validMsg.copy(networkTargetBits = 0x1f0f_ffffu)).isFailure,
        )
        // Mismatched share_target_hex must fail
        assertTrue(
            PoolProtocolCodec.validateJob(validMsg.copy(shareTargetHex = "ff".repeat(32))).isFailure,
        )
        // Reversed nonce range must fail
        assertTrue(
            PoolProtocolCodec.validateJob(validMsg.copy(nonceStart = 2000uL, nonceEnd = 1000uL)).isFailure,
        )
        // Empty job_id must fail
        assertTrue(
            PoolProtocolCodec.validateJob(validMsg.copy(jobId = "   ")).isFailure,
        )
    }
}
