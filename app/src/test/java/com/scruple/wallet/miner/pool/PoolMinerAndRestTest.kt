package com.scruple.wallet.miner.pool

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.scruple.wallet.core.crypto.AddressCodec
import com.scruple.wallet.core.params.Network
import com.scruple.wallet.core.params.ScrupleConstants
import com.scruple.wallet.data.settings.SettingsRepository
import com.scruple.wallet.miner.MinerConfig
import com.scruple.wallet.miner.MinerController
import com.scruple.wallet.miner.MinerStatus
import com.scruple.wallet.miner.pow.PowTarget
import com.scruple.wallet.miner.pow.RandomXHasher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class PoolMinerAndRestTest {

    private fun testMainnetAddress(): String {
        val hash = ByteArray(32) { (it + 1).toByte() }
        return AddressCodec.formatBech32m(Network.MAINNET, ScrupleConstants.ADDR_VERSION_SQISIGN_L1, hash)
    }

    private fun makeHeaderHex(targetBits: Int = 0x200f_ffff): String {
        val hdr = ByteArray(PowTarget.HEADER_SIZE)
        hdr[0] = 1
        hdr[73] = (targetBits and 0xFF).toByte()
        hdr[74] = ((targetBits ushr 8) and 0xFF).toByte()
        hdr[75] = ((targetBits ushr 16) and 0xFF).toByte()
        hdr[76] = ((targetBits ushr 24) and 0xFF).toByte()
        return PowTarget.bytesToHex(hdr)
    }

    private class ScriptedPoolHasher(
        private val hashForNonce: (Long) -> ByteArray,
    ) : RandomXHasher {
        val closed = AtomicBoolean(false)

        @Volatile
        private var seed: ByteArray? = null

        override val isFullMemory: Boolean = false
        override val isJitActive: Boolean = true
        override val currentSeedHash: ByteArray? get() = seed?.copyOf()

        override fun initForSeed(seedHash: ByteArray, fullMemory: Boolean) {
            seed = seedHash.copyOf()
        }

        override fun hash(input: ByteArray): ByteArray {
            val nonce = PowTarget.readNonceLe(input)
            return hashForNonce(nonce)
        }

        override fun releaseThreadResources() {}

        override fun close() {
            closed.set(true)
        }
    }

    private class FakeWsTransport : PoolWebSocketFactory {
        val sentFrames = CopyOnWriteArrayList<String>()
        val closed = AtomicBoolean(false)
        val listenerRef = AtomicReference<PoolWebSocketListener?>(null)
        var onSendHook: ((String, PoolWebSocketListener) -> Unit)? = null

        override fun connect(url: String, listener: PoolWebSocketListener): PoolWebSocketSession {
            listenerRef.set(listener)
            listener.onOpen()
            return object : PoolWebSocketSession {
                override fun sendText(text: String): Boolean {
                    sentFrames.add(text)
                    onSendHook?.invoke(text, listener)
                    return true
                }

                override fun close(code: Int, reason: String) {
                    closed.set(true)
                }
            }
        }
    }

    private suspend fun waitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(15L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    @Test
    fun restClientFetchesStatsAndMinerAccountAndRejectsWrongNetwork() = runBlocking {
        val addr = testMainnetAddress()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/v1/stats" -> MockResponse()
                        .setResponseCode(200)
                        .setBody(
                            """{
                                "pool_name": "Community\u202E Pool",
                                "network": "mainnet",
                                "fee_bps": 100,
                                "coinbase_maturity": 60,
                                "min_payout_grains": 10000000,
                                "height": 4200,
                                "active_workers": 12,
                                "unique_miners_connected": 5,
                                "pool_hashrate_hps": 18500,
                                "pool_network_share_pct": 14.5,
                                "blocks_found": 7,
                                "total_paid_grains": 500000000
                            }""",
                        )

                    path.startsWith("/api/v1/miner/") -> MockResponse()
                        .setResponseCode(200)
                        .setBody(
                            """{
                                "found": true,
                                "account": {
                                    "pending_grains": 4500000,
                                    "paid_grains": 25000000,
                                    "accepted_shares": 91,
                                    "rejected_shares": 1,
                                    "best_difficulty": 8192
                                },
                                "active_workers": [
                                    {
                                        "worker_name": "pixel-9",
                                        "agent": "scruple-android/0.0.3",
                                        "reported_hps": 240,
                                        "share_difficulty": 32,
                                        "best_difficulty": 8192,
                                        "connected_secs": 300
                                    }
                                ],
                                "estimated_pplns_share_pct": 1.3,
                                "estimated_next_block_grains": 650000
                            }""",
                        )

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val wsUrl = "ws://127.0.0.1:${server.port}/ws"
            val client = OkHttpPoolRestClient()

            val ok = client.fetchOverview(wsUrl, addr, Network.MAINNET).getOrThrow()
            assertEquals("Community Pool", ok.poolName)
            assertEquals(100, ok.feeBps)
            assertEquals(18500L, ok.poolHashrateHps)
            assertEquals(12, ok.activeWorkers)
            assertTrue(ok.minerFound)
            assertEquals(4_500_000L, ok.minerPendingGrains)
            assertEquals(25_000_000L, ok.minerPaidGrains)
            assertEquals(91L, ok.minerAcceptedShares)
            assertEquals(1, ok.minerWorkers.size)
            assertEquals("pixel-9", ok.minerWorkers[0].workerName)

            // Wrong network must be rejected cleanly
            val mismatch = client.fetchOverview(wsUrl, addr, Network.TESTNET)
            assertTrue(mismatch.isFailure)
            assertTrue(mismatch.exceptionOrNull()?.message.orEmpty().contains("mismatch", ignoreCase = true))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun poolMinerConnectsSubmitsShareAndBlockUpdatesTelemetryAndCleansUp() = runBlocking {
        val hasherRef = AtomicReference<ScriptedPoolHasher>()
        val wsTransport = FakeWsTransport()
        val headerHex = makeHeaderHex(0x200f_ffff)
        val seedHex = "11".repeat(32)

        // Nonce 5 => ordinary share (0x20.. <= diff 2 target 0x7f.., > net target 0x0fffff..)
        // Nonce 9 => full block candidate (0x00.. <= net target, fast-tracked via priority queue)
        val serverAccepted = java.util.concurrent.atomic.AtomicLong(0L)
        val serverPending = java.util.concurrent.atomic.AtomicLong(0L)
        wsTransport.onSendHook = { frame, listener ->
            when {
                frame.contains("\"type\":\"hello\"") -> {
                    listener.onTextMessage(
                        """{"type":"welcome","protocol":"scruple-pool-v1","pool_name":"Test Pool","network":"mainnet","fee_bps":100,"maturity":60,"min_payout_grains":10000000,"worker_id":"w1","share_difficulty":2}""",
                    )
                    listener.onTextMessage(
                        """{"type":"job","job_id":"j1","height":555,"header_hex":"$headerHex","seed_hash":"$seedHex","network_target_bits":537919487,"share_difficulty":2,"nonce_start":0,"nonce_end":50,"clean_jobs":true}""",
                    )
                }

                frame.contains("\"type\":\"submit\"") && frame.contains("\"nonce\":5") -> {
                    val acc = serverAccepted.incrementAndGet()
                    val pend = serverPending.addAndGet(1_250_000L)
                    listener.onTextMessage(
                        """{"type":"share_ack","req_id":1,"accepted":true,"block_found":false,"pending_grains":$pend,"accepted_shares":$acc,"rejected_shares":0}""",
                    )
                }

                frame.contains("\"type\":\"submit\"") && frame.contains("\"nonce\":9") -> {
                    val acc = serverAccepted.incrementAndGet()
                    val pend = serverPending.addAndGet(3_750_000L)
                    listener.onTextMessage(
                        """{"type":"share_ack","req_id":2,"accepted":true,"block_found":true,"pending_grains":$pend,"accepted_shares":$acc,"rejected_shares":0}""",
                    )
                }
            }
        }

        val controller = MinerController(
            hasherFactory = {
                ScriptedPoolHasher { nonce ->
                    when (nonce) {
                        5L -> ByteArray(32).apply { this[0] = 0x20 }
                        9L -> ByteArray(32)
                        else -> ByteArray(32) { 0xff.toByte() }
                    }
                }.also { hasherRef.set(it) }
            },
            poolWebSocketFactory = wsTransport,
        )

        controller.startPool(
            poolConfig = PoolMineConfig(
                poolId = "p1",
                poolName = "Test Pool",
                poolUrl = "wss://pool.example.com/ws",
                rewardAddress = testMainnetAddress(),
                workerName = "pixel",
                expectedNetwork = Network.MAINNET,
            ),
            config = MinerConfig(
                threads = 1,
                fullMemory = false,
                requireCharging = false,
                pauseOnThermalThrottle = false,
            ),
        )

        waitUntil {
            val pool = controller.telemetry.value.pool
            pool != null && pool.connected && pool.acceptedShares >= 2L && pool.blocksFound >= 1L
        }

        val snap = controller.telemetry.value
        assertEquals(555L, snap.currentHeight)
        assertNotNull(snap.pool)
        assertEquals("Test Pool", snap.pool?.poolName)
        assertEquals(5_000_000L, snap.pool?.pendingGrains)
        assertEquals(2L, snap.pool?.acceptedShares)
        assertEquals(1L, snap.pool?.blocksFound)
        assertTrue(wsTransport.sentFrames.any { it.contains("\"type\":\"hello\"") })
        assertTrue(wsTransport.sentFrames.any { it.contains("\"nonce\":5") })
        assertTrue(wsTransport.sentFrames.any { it.contains("\"nonce\":9") })

        controller.stopAndJoin()
        assertEquals(MinerStatus.IDLE, controller.telemetry.value.status)
        assertFalse(controller.telemetry.value.pool?.connected == true)
        assertTrue(wsTransport.closed.get())
        assertTrue(hasherRef.get().closed.get())
    }

    @Test
    fun poolMinerStopsWithFatalErrorOnNetworkMismatchInWelcome() = runBlocking {
        val wsTransport = FakeWsTransport()
        wsTransport.onSendHook = { frame, listener ->
            if (frame.contains("\"type\":\"hello\"")) {
                listener.onTextMessage(
                    """{"type":"welcome","protocol":"scruple-pool-v1","pool_name":"Testnet Pool","network":"testnet","share_difficulty":4}""",
                )
            }
        }
        val controller = MinerController(
            hasherFactory = { ScriptedPoolHasher { ByteArray(32) { 0xff.toByte() } } },
            poolWebSocketFactory = wsTransport,
        )

        controller.startPool(
            poolConfig = PoolMineConfig(
                poolName = "Testnet Pool",
                poolUrl = "wss://testnet.pool.example/ws",
                rewardAddress = testMainnetAddress(),
                expectedNetwork = Network.MAINNET,
            ),
            config = MinerConfig(threads = 1, requireCharging = false, pauseOnThermalThrottle = false),
        )

        waitUntil { controller.telemetry.value.status == MinerStatus.ERROR }
        assertTrue(controller.telemetry.value.lastError.orEmpty().contains("mismatch", ignoreCase = true))
        controller.stopAndJoin()
    }

    @Test
    fun settingsRepositoryPersistsValidPoolsAndDropsInvalidUrls() = runBlocking {
        val tempDir = Files.createTempDirectory("scruple-pool-settings-test").toFile()
        try {
            val dsFile = File(tempDir, "settings.preferences_pb")
            val store = PreferenceDataStoreFactory.create(produceFile = { dsFile })
            val repo = SettingsRepository(store)

            val valid = SavedPoolProfile(
                id = "pool-1",
                name = "Community Pool",
                url = "  wss://pool.example.com/ws  ",
                worker = "phone-1",
                customAddress = "",
            )
            val invalid = SavedPoolProfile(
                id = "pool-bad",
                name = "Bad Pool",
                url = "http://not-a-ws.example.com/ws",
                worker = "phone-1",
                customAddress = "",
            )
            repo.savePoolProfiles(listOf(valid, invalid), activePoolId = "pool-1")
            repo.setMiningTargetMode(MiningTargetMode.POOL)

            val loaded = repo.getSettings()
            assertEquals(MiningTargetMode.POOL, loaded.miningTargetMode)
            assertEquals(1, loaded.poolProfiles.size)
            assertEquals("wss://pool.example.com/ws", loaded.poolProfiles[0].url)
            assertEquals("pool-1", loaded.activePoolId)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
