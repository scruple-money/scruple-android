package com.scruple.wallet.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.scruple.wallet.miner.MinerStatus
import com.scruple.wallet.miner.MiningMode
import com.scruple.wallet.miner.pool.MiningTargetMode
import com.scruple.wallet.ui.miner.MinerActions
import com.scruple.wallet.ui.miner.MinerScreen
import com.scruple.wallet.ui.miner.MinerUiState
import com.scruple.wallet.ui.miner.PoolMinerUiState
import com.scruple.wallet.ui.miner.PoolProfileDraftUi
import com.scruple.wallet.ui.miner.PoolProfileItemUi
import com.scruple.wallet.ui.miner.PoolWorkerItemUi
import com.scruple.wallet.ui.theme.ScrupleTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class PoolMiningUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun emptyPoolTabShowsPoolsDirectoryLinkAndTriggersCallback() {
        var openedDirectory = false
        var openedAddPool = false

        composeRule.setContent {
            ScrupleTheme {
                MinerScreen(
                    state = MinerUiState(
                        targetMode = MiningTargetMode.POOL,
                        walletReady = true,
                        networkLabel = "MAINNET",
                        pool = PoolMinerUiState(savedPools = emptyList()),
                    ),
                    actions = MinerActions(
                        onOpenPoolsDirectory = { openedDirectory = true },
                        onOpenAddPool = { openedAddPool = true },
                    ),
                )
            }
        }

        composeRule.onNodeWithText("NO POOL SAVED").assertIsDisplayed()
        composeRule.onNodeWithText("Browse Pools").assertIsDisplayed().performClick()
        assertTrue(openedDirectory)

        composeRule.onNodeWithText("Add Pool").assertIsDisplayed().performClick()
        assertTrue(openedAddPool)
    }

    @Test
    fun activePoolMiningRendersLightweightStatsWorkersAndStopAction() {
        var stopped = false
        var selectedMode: MiningTargetMode? = null

        val saved = PoolProfileItemUi(
            id = "p1",
            name = "Community Pool",
            url = "wss://pool.example.com/ws",
            worker = "pixel",
            customAddress = "",
            isActive = true,
            isTls = true,
            isUnencryptedRemote = false,
        )

        composeRule.setContent {
            ScrupleTheme {
                MinerScreen(
                    state = MinerUiState(
                        targetMode = MiningTargetMode.POOL,
                        status = MinerStatus.MINING,
                        mode = MiningMode.POOL,
                        liveHashrateHps = 142.5,
                        peakHashrateHps = 160.0,
                        activeThreads = 2,
                        maxThreads = 8,
                        currentHeight = 9876L,
                        walletReady = true,
                        networkLabel = "MAINNET",
                        pool = PoolMinerUiState(
                            savedPools = listOf(saved),
                            selectedPoolId = "p1",
                            defaultWalletPayoutAddress = "xsl1p000000000000000000000000000000000000000000000000000000000",
                            isPoolSessionActive = true,
                            connectedWs = true,
                            poolName = "Community Pool",
                            poolUrl = saved.url,
                            feeBps = 100,
                            minPayoutGrains = 10_000_000L,
                            pendingGrains = 3_500_000L,
                            paidGrains = 12_000_000L,
                            hasAccountStats = true,
                            acceptedShares = 24L,
                            rejectedShares = 0L,
                            shareDifficulty = 16L,
                            bestDifficulty = 2048L,
                            poolHashrateHps = 25_400L,
                            poolWorkers = 18,
                            poolNetworkSharePct = 12.4,
                            workers = listOf(
                                PoolWorkerItemUi(
                                    workerName = "pixel",
                                    reportedHps = 142L,
                                    shareDifficulty = 16L,
                                    bestDifficulty = 2048L,
                                    isThisDevice = true,
                                ),
                            ),
                            restLoaded = true,
                        ),
                    ),
                    actions = MinerActions(
                        onStop = { stopped = true },
                        onSelectTargetMode = { selectedMode = it },
                    ),
                )
            }
        }

        composeRule.onNodeWithText("POOL · LIVE").assertIsDisplayed()
        composeRule.onNodeWithText("142.5 H/s").assertIsDisplayed()
        composeRule.onNodeWithText("Stop Pool Mining").assertIsDisplayed().performClick()
        assertTrue(stopped)
        // Mode switcher is locked while actively mining
        composeRule.onNodeWithText("Solo").performClick()
        assertEquals(null, selectedMode)
    }

    @Test
    fun poolProfileEditorShowsSaveAndPlaintextWarning() {
        var savedClicked = false

        composeRule.setContent {
            ScrupleTheme {
                MinerScreen(
                    state = MinerUiState(
                        targetMode = MiningTargetMode.POOL,
                        walletReady = true,
                        pool = PoolMinerUiState(
                            editorOpen = true,
                            editorDraft = PoolProfileDraftUi(
                                name = "My Pool",
                                url = "ws://remote.example.com/ws",
                                worker = "android",
                                customAddress = "",
                                isNameValid = true,
                                isUrlValid = true,
                                isUrlTls = false,
                                isUnencryptedRemoteUrl = true,
                                isCustomAddressValid = true,
                            ),
                        ),
                    ),
                    actions = MinerActions(
                        onSavePoolProfile = { savedClicked = true },
                    ),
                )
            }
        }

        composeRule.onNodeWithText("ADD POOL PROFILE").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Warning: remote ws:// is unencrypted; prefer wss:// outside localhost.")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("Save Pool").performScrollTo().assertIsDisplayed().performClick()
        assertTrue(savedClicked)
    }
}
