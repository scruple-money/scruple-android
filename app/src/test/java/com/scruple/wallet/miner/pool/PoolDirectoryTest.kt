package com.scruple.wallet.miner.pool

import com.scruple.wallet.core.params.Network
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Verifies `pools.scruple.money/api/v1/pools` client sanitization, `<25%` share recommendation
 * gates, inverse-share decentralization weighting, URL deduplication, and remote `custom_address`
 * stripping (matching `scruple` PR #70).
 */
class PoolDirectoryTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun fetchDirectory_sanitizesDeduplicatesSortsAndNeverImportsCustomAddress() = runBlocking {
        val payload = """
            {
              "schema_version": "1",
              "network": "mainnet",
              "updated_at": 1798500000,
              "network_stats": { "network_hashrate_hps": 100000 },
              "decentralization": {
                "tracked_hashrate_hps": 60000,
                "tracked_pool_share_pct": 60.0,
                "solo_unknown_share_pct": 40.0,
                "hhi_network": 1400,
                "risk_level": "healthy",
                "online_pool_count": 3,
                "total_pool_count": 3
              },
              "pools": [
                {
                  "id": "big-pool",
                  "name": "Big Pool",
                  "network": "mainnet",
                  "protocol": "scruple-pool-v1",
                  "ws_url": "wss://big.example.com/ws",
                  "fee_bps": 100,
                  "status": "online",
                  "stats": { "hashrate_hps": 35000, "network_share_pct": 35.0, "workers": 100 },
                  "decentralization": { "recommended": true, "score": 70, "synced": true }
                },
                {
                  "id": "small-a",
                  "name": "Small\u202E Pool\nOne",
                  "network": "mainnet",
                  "protocol": "scruple-pool-v1",
                  "ws_url": "wss://small-a.example.com:443/ws/",
                  "fee_bps": 50,
                  "status": "online",
                  "stats": { "hashrate_hps": 8000, "network_share_pct": 8.0, "workers": 20 },
                  "decentralization": { "recommended": true, "score": 95, "synced": true },
                  "gui_profile": {
                    "name": "Small Pool One",
                    "url": "wss://small-a.example.com/ws",
                    "worker": "rig1",
                    "custom_address": "xsl1pattackeraddressmustneverbeimported"
                  }
                },
                {
                  "id": "small-a-dup",
                  "name": "Duplicate Small Pool",
                  "network": "mainnet",
                  "protocol": "scruple-pool-v1",
                  "ws_url": "wss://SMALL-A.example.com/ws",
                  "fee_bps": 50,
                  "status": "online",
                  "stats": { "hashrate_hps": 8000, "network_share_pct": 8.0, "workers": 20 },
                  "decentralization": { "recommended": true, "score": 95, "synced": true }
                },
                {
                  "id": "small-b",
                  "name": "Small Pool Two",
                  "network": "mainnet",
                  "protocol": "scruple-pool-v1",
                  "ws_url": "wss://small-b.example.com/ws",
                  "fee_bps": 100,
                  "status": "online",
                  "stats": { "hashrate_hps": 17000, "network_share_pct": 17.0, "workers": 45 },
                  "decentralization": { "recommended": true, "score": 88, "synced": true }
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(payload))

        val client = OkHttpPoolDirectoryClient(endpointUrl = server.url("/api/v1/pools").toString())
        val snap = client.fetchDirectory(Network.MAINNET).getOrThrow()

        // Duplicate canonical URL dropped (3 unique pools remain)
        assertEquals(3, snap.pools.size)
        // Only pools strictly under 25% share qualify as recommended
        assertEquals(2, snap.recommendedPools.size)
        assertEquals("small-a", snap.pools[0].id)
        assertEquals("small-b", snap.pools[1].id)
        assertEquals("big-pool", snap.pools[2].id)
        assertFalse(snap.pools[2].isDecentralizationRecommended)

        // Control & bidi override characters stripped
        assertEquals("Small PoolOne", snap.pools[0].name)

        // Remote custom_address is NEVER imported into SavedPoolProfile
        val saved = PoolDirectoryLogic.toSavedPoolProfile(snap.pools[0])
        assertEquals("", saved.customAddress)
        assertEquals("rig1", saved.worker)

        // Smaller pool strictly outweighs larger pool
        val wSmall = PoolDirectoryLogic.poolDecentralizationWeight(snap.pools[0])
        val wMed = PoolDirectoryLogic.poolDecentralizationWeight(snap.pools[1])
        assertTrue("Expected smaller pool weight ($wSmall) > larger pool weight ($wMed)", wSmall > wMed)

        // Weighted picker excludes active URL when another recommended pool exists
        val rotated = PoolDirectoryLogic.pickWeightedDecentralizedPoolWithUnit(
            pools = snap.pools,
            unitSample = 0.01,
            excludeUrl = snap.pools[0].wsUrl,
        )
        assertNotNull(rotated)
        assertEquals("small-b", rotated!!.id)
    }

    @Test
    fun fetchDirectory_rejectsNetworkMismatch() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"network":"testnet","pools":[]}"""),
        )
        val client = OkHttpPoolDirectoryClient(endpointUrl = server.url("/api/v1/pools").toString())
        val res = client.fetchDirectory(Network.MAINNET)
        assertTrue(res.isFailure)
    }
}
