package com.scruple.wallet.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.scruple.wallet.core.model.CosignerRole
import com.scruple.wallet.ui.coins.CoinsActions
import com.scruple.wallet.ui.coins.CoinsScreen
import com.scruple.wallet.ui.coins.CoinsSegment
import com.scruple.wallet.ui.coins.CoinsUiState
import com.scruple.wallet.ui.coins.MultisigPairingSheetContent
import com.scruple.wallet.ui.coins.MultisigPairingStep
import com.scruple.wallet.ui.coins.MultisigPairingUiState
import com.scruple.wallet.ui.coins.MultisigUiState
import com.scruple.wallet.ui.coins.MultisigVaultUi
import com.scruple.wallet.ui.coins.PairingCosignerUi
import com.scruple.wallet.ui.theme.ScrupleTheme
import com.scruple.wallet.ui.theme.scrupleColors
import com.scruple.wallet.ui.wallet.WalletActions
import com.scruple.wallet.ui.wallet.WalletOnboardingContent
import com.scruple.wallet.ui.wallet.WalletOnboardingUiState
import com.scruple.wallet.ui.wallet.WalletSheetMode
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class MultisigPairingScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val artifactDir =
        File("/home/barry/.gemini/antigravity-cli/brain/988cb5f1-9345-49b0-b86f-151271d4180b")

    private fun saveScreenshot(fileName: String) {
        val png = ComposeScreenshotCapture.capture(composeRule, fileName)
        assertTrue("Screenshot $fileName should exist and be non-empty", png.exists() && png.length() > 5_000)
        if (artifactDir.exists() || artifactDir.mkdirs()) {
            png.copyTo(File(artifactDir, fileName), overwrite = true)
        }
    }

    private fun sampleCosigners(): List<PairingCosignerUi> = listOf(
        PairingCosignerUi(
            label = "My Phone",
            role = CosignerRole.PHONE,
            pubkeyHex = "63d78760ed547988f66611270973d9920b19941a3d1f1b438095fd5fbe8602b8246d1655a2382e522d13e77b6008d91f60c2398a0eed9900653523ae0bc142ec78d057df4db1cd7a17421d1ffc006546cf2502",
            isThisPhone = true,
        ),
        PairingCosignerUi(
            label = "Desktop PC",
            role = CosignerRole.DESKTOP,
            pubkeyHex = "d310c3a355a02d9ed77970f97a607cd7d0a788dbc691f535d22dd389f10175de53f44b648c3de99227d1c9d14f975c4d24a23587b2eb5cf878cd56533088772bbce0aa29b8edebdc4baad495183bd02a402d05",
            isThisPhone = false,
        ),
        PairingCosignerUi(
            label = "Paper Backup",
            role = CosignerRole.OFFLINE_BACKUP,
            pubkeyHex = "b1e095225ed215e9f79cb8990a4232d13f3161ab976b7860efc91f18b351a1890507db1727c871501dbbf6dea6a198f1418514beff1408ad07e350557ddbfddfc82e3709f66b3830d436ff7e59b875a60c2807",
            isThisPhone = false,
        ),
    )

    @Test
    fun renderSharedVaultsHubScreenshot() {
        val vault = MultisigVaultUi(
            id = "a0cdfb523fa65128be2be9c63bf4323bdd61c14181879c0769ac6fc8c523bec3",
            name = "Savings Vault",
            threshold = 2,
            totalCosigners = 3,
            vaultAddress = "xsl1z5rxlk53l5egj303ta8rrhapj80wkrs2psxrecpmf43hu33frhmpsc63agn",
            securityCode = "7719-9035",
            cosigners = sampleCosigners(),
            matureBalanceGrains = 2_500_000_000L,
            utxoCount = 2,
        )
        val state = CoinsUiState(
            walletOpen = true,
            activeSegment = CoinsSegment.MULTISIG,
            multisig = MultisigUiState(
                networkLabel = "MAINNET",
                vaults = listOf(vault),
                activeVault = vault,
            ),
        )
        composeRule.setContent {
            ScrupleTheme(darkTheme = true) {
                CoinsScreen(state = state, actions = CoinsActions.NoOp)
            }
        }
        composeRule.onNodeWithText("Savings Vault").assertIsDisplayed()
        composeRule.onNodeWithText("Approve Spend").assertIsDisplayed()
        composeRule.onNodeWithText("Receive").assertIsDisplayed()
        saveScreenshot("multisig_hub_saved_vault_dark.png")
        composeRule.onNodeWithText("Vault Details").performClick()
        composeRule.onNodeWithText("7719-9035").assertIsDisplayed()
        composeRule.onNodeWithText("This Phone ✓").assertIsDisplayed()
    }

    @Test
    fun renderPairingReviewInviteScreenshot() {
        val pairingState = MultisigPairingUiState(
            visible = true,
            step = MultisigPairingStep.REVIEW_INVITE,
            networkLabel = "MAINNET",
            walletReady = true,
            vaultName = "Savings Vault",
            threshold = 2,
            totalKeys = 3,
            presetSummary = "Everyday + Paper Backup: Use your PC and Phone together. If you lose a device, your written Paper Backup recovers your funds.",
            initiatorLabel = "Desktop PC",
            initiatorRole = CosignerRole.DESKTOP,
            phoneLabelInput = "My Phone",
            hasLanCallback = true,
        )
        composeRule.setContent {
            ScrupleTheme(darkTheme = true) {
                Surface(
                    color = MaterialTheme.scrupleColors.surfaceElevated,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    MultisigPairingSheetContent(
                        state = pairingState,
                        actions = CoinsActions.NoOp,
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.onNodeWithText("Savings Vault").assertIsDisplayed()
        composeRule.onNodeWithText("Approve & Pair This Phone").assertIsDisplayed()
        saveScreenshot("multisig_pair_review_invite_dark.png")
    }

    @Test
    fun renderPairingResponseQrFallbackScreenshot() {
        val pairingState = MultisigPairingUiState(
            visible = true,
            step = MultisigPairingStep.SEND_RESPONSE,
            networkLabel = "MAINNET",
            walletReady = true,
            vaultName = "Savings Vault",
            threshold = 2,
            totalKeys = 3,
            hasLanCallback = false,
            lanDelivered = false,
            lanStatusNote = null,
            responsePayload = "xslms1:r:AQABI0VniavN7wEITXkgUGhvbmVj14dg7VR5iPZmEScJc9mSCxmUGj0fG0OAlf1fvoYCuCRtFlWiOC5SLRPne2AI2R9gwjmKDu2ZAGU1I64LwULseNBX302xzXoXQh0f_ABlRs8lAiTAs2Y9W73DaGFR_aSbdsU0zJXeb7wvD2SWlM8vked0h0EYUc7ZUYopg_Hde6L3I7_8YhFjV73ClEDd2G-XpsvyFPUHdtsWsyAmoAQTy5KQ-CYxT-X5sc55FHr3_YvFdPSZIFF2wK7pG8cHY-yvfn_jy09KjIr1sCunWb8tPxNQCvsWCtTmDy-J8gFhuSQZGnoZD29sM9iX6re49AdTboOd2J6VXxndOyxdUyXiBQUHo0VX-k1cG4Y",
        )
        composeRule.setContent {
            ScrupleTheme(darkTheme = true) {
                Surface(
                    color = MaterialTheme.scrupleColors.surfaceElevated,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    MultisigPairingSheetContent(
                        state = pairingState,
                        actions = CoinsActions.NoOp,
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.onNodeWithText("Hold this QR code up to your PC's webcam").assertIsDisplayed()
        composeRule.onNodeWithText("Next: Scan Final Vault QR").assertIsDisplayed()
        saveScreenshot("multisig_pair_response_qr_dark.png")
    }

    @Test
    fun renderPairingVerifySecurityCodeScreenshot() {
        val pairingState = MultisigPairingUiState(
            visible = true,
            step = MultisigPairingStep.VERIFY_SECURITY_CODE,
            networkLabel = "MAINNET",
            walletReady = true,
            vaultName = "Savings Vault",
            threshold = 2,
            totalKeys = 3,
            finalVaultAddress = "xsl1z5rxlk53l5egj303ta8rrhapj80wkrs2psxrecpmf43hu33frhmpsc63agn",
            finalVaultLegacyAddress = "xsl2:a0cdfb523fa65128be2be9c63bf4323bdd61c14181879c0769ac6fc8c523bec3",
            securityCode = "7719-9035",
            cosigners = sampleCosigners(),
        )
        composeRule.setContent {
            ScrupleTheme(darkTheme = true) {
                Surface(
                    color = MaterialTheme.scrupleColors.surfaceElevated,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    MultisigPairingSheetContent(
                        state = pairingState,
                        actions = CoinsActions.NoOp,
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.onNodeWithText("7719 - 9035").assertIsDisplayed()
        composeRule.onNodeWithText("Yes, Codes Match — Save Vault").assertIsDisplayed()
        saveScreenshot("multisig_pair_verify_code_dark.png")
    }

    @Test
    fun renderPairingPhoneSeedBackupGateAndWalletRecoveryPhraseSheet() {
        val sample24 = listOf(
            "abandon", "ability", "able", "about", "above", "absent",
            "absorb", "abstract", "absurd", "abuse", "access", "accident",
            "account", "accuse", "achieve", "acid", "acoustic", "acquire",
            "across", "act", "action", "actor", "actress", "actual",
        )
        var confirmed = false
        val pairingState = MultisigPairingUiState(
            visible = true,
            step = MultisigPairingStep.BACKUP_PHONE_SEED,
            networkLabel = "MAINNET",
            walletReady = true,
            createdPhoneWalletName = "phone-wallet",
            createdPhoneMnemonicWords = sample24,
        )
        composeRule.setContent {
            ScrupleTheme(darkTheme = true) {
                Surface(
                    color = MaterialTheme.scrupleColors.surfaceElevated,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    MultisigPairingSheetContent(
                        state = pairingState,
                        actions = object : CoinsActions {
                            override fun onMultisigPhoneSeedBackupConfirmed() {
                                confirmed = true
                            }
                        },
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.onNodeWithText("Back Up Phone Phrase").assertIsDisplayed()
        composeRule.onNodeWithText("Continue to Scan PC QR").assertIsNotEnabled()
        saveScreenshot("multisig_pair_phone_seed_backup_dark.png")
        composeRule.onNodeWithText("I wrote down all 24 words safely").performClick()
        composeRule.onNodeWithText("Continue to Scan PC QR").assertIsEnabled().performClick()
        assertTrue("Confirming phone seed backup must invoke callback", confirmed)
    }

    @Test
    fun renderWalletRecoveryPhraseRevealFlow() {
        val sample24 = listOf(
            "abandon", "ability", "able", "about", "above", "absent",
            "absorb", "abstract", "absurd", "abuse", "access", "accident",
            "account", "accuse", "achieve", "acid", "acoustic", "acquire",
            "across", "act", "action", "actor", "actress", "actual",
        )
        composeRule.setContent {
            ScrupleTheme(darkTheme = true) {
                Surface(
                    color = MaterialTheme.scrupleColors.surfaceElevated,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    WalletOnboardingContent(
                        mode = WalletSheetMode.VIEW_SEED_PHRASE,
                        activeWallet = null,
                        wallets = emptyList(),
                        onboarding = WalletOnboardingUiState(
                            backupWalletName = "phone-wallet",
                            backupWords = sample24,
                        ),
                        actions = WalletActions.NoOp,
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.onNodeWithText("Phrase hidden for privacy").assertIsDisplayed()
        composeRule.onNodeWithText("Reveal 24-Word Phrase").performClick()
        composeRule.onNodeWithText("abandon").assertIsDisplayed()
        composeRule.onNodeWithText("actual").assertIsDisplayed()
        saveScreenshot("wallet_backup_recovery_phrase_dark.png")
    }
}
