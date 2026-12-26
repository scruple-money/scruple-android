package com.scruple.wallet.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.scruple.wallet.ui.theme.ScrupleTheme
import com.scruple.wallet.ui.wallet.WalletActions
import com.scruple.wallet.ui.wallet.WalletOnboardingContent
import com.scruple.wallet.ui.wallet.WalletOnboardingUiState
import com.scruple.wallet.ui.wallet.WalletSheetMode
import com.scruple.wallet.ui.wallet.WalletSummaryUi
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WalletRenameUiTest {
    @get:Rule val composeRule = createComposeRule()

    @Test fun savedWalletRenameActionDoesNotSelectWallet() {
        val active = WalletSummaryUi("active", "active", isActive = true)
        val inactive = WalletSummaryUi("vault", "vault", isEncrypted = true)
        var renamed: WalletSummaryUi? = null
        var selected: WalletSummaryUi? = null
        composeRule.setContent {
            ScrupleTheme {
                WalletOnboardingContent(
                    mode = WalletSheetMode.SWITCHER,
                    activeWallet = active,
                    wallets = listOf(active, inactive),
                    onboarding = WalletOnboardingUiState(),
                    actions = object : WalletActions {
                        override fun onStartRenameWallet(wallet: WalletSummaryUi) { renamed = wallet }
                        override fun onSelectWallet(wallet: WalletSummaryUi) { selected = wallet }
                    },
                    onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithContentDescription("Rename Wallet: vault").assertIsDisplayed().performClick()
        composeRule.runOnIdle {
            assertEquals(inactive, renamed)
            assertEquals(null, selected)
        }
    }

    @Test fun lockedEncryptedRenameRequestsPassphrase() {
        composeRule.setContent {
            ScrupleTheme {
                WalletOnboardingContent(
                    mode = WalletSheetMode.RENAME,
                    activeWallet = null,
                    wallets = emptyList(),
                    onboarding = WalletOnboardingUiState(
                        walletName = "vault",
                        renameTarget = WalletSummaryUi("vault", "vault", isEncrypted = true),
                        renameRequiresPassphrase = true,
                    ),
                    actions = WalletActions.NoOp,
                    onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithText("Wallet passphrase").assertIsDisplayed()
        composeRule.onNodeWithText("New wallet name").assertIsDisplayed()
    }
}
