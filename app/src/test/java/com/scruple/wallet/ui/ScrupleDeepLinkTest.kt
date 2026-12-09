package com.scruple.wallet.ui

import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.scruple.wallet.MainActivity
import com.scruple.wallet.core.crypto.AddressCodec
import com.scruple.wallet.core.params.Network
import com.scruple.wallet.core.params.ScrupleConstants
import com.scruple.wallet.ui.components.ScrupleDeepLink
import com.scruple.wallet.ui.components.ScrupleDeepLinkParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScrupleDeepLinkTest {

    private val mainnetV1 = AddressCodec.formatBech32m(
        Network.MAINNET,
        ScrupleConstants.ADDR_VERSION_SQISIGN_L1,
        ByteArray(32) { 0x11 },
    )
    private val testnetV1 = AddressCodec.formatBech32m(
        Network.TESTNET,
        ScrupleConstants.ADDR_VERSION_SQISIGN_L1,
        ByteArray(32) { 0x22 },
    )
    private val devnetV2 = AddressCodec.formatBech32m(
        Network.DEVNET,
        ScrupleConstants.ADDR_VERSION_MULTISIG_SQISIGN_L1,
        ByteArray(32) { 0x33 },
    )
    private val legacyV1 = "xsl1:${"ab".repeat(32)}"
    private val legacyV2 = "xsl2:${"cd".repeat(32)}"

    @Test
    fun parsesOpenWalletAndReceiveActions() {
        assertEquals(ScrupleDeepLink.OpenWallet, ScrupleDeepLinkParser.parse("scruple:"))
        assertEquals(ScrupleDeepLink.OpenWallet, ScrupleDeepLinkParser.parse("scruple://"))
        assertEquals(ScrupleDeepLink.OpenWallet, ScrupleDeepLinkParser.parse("scruple://open"))
        assertEquals(ScrupleDeepLink.OpenWallet, ScrupleDeepLinkParser.parse("SCRUPLE://WALLET/"))
        assertEquals(ScrupleDeepLink.OpenWallet, ScrupleDeepLinkParser.parse("scruples:"))
        assertEquals(ScrupleDeepLink.OpenWallet, ScrupleDeepLinkParser.parse("scruples://open"))
        assertEquals(ScrupleDeepLink.OpenWallet, ScrupleDeepLinkParser.parse("xsl:"))
        assertEquals(ScrupleDeepLink.OpenWallet, ScrupleDeepLinkParser.parse("xsl://open"))
        assertEquals(ScrupleDeepLink.Receive, ScrupleDeepLinkParser.parse("scruple://receive"))
        assertEquals(ScrupleDeepLink.Receive, ScrupleDeepLinkParser.parse("scruple:receive"))
        assertEquals(ScrupleDeepLink.Receive, ScrupleDeepLinkParser.parse("scruples://receive"))
        assertEquals(ScrupleDeepLink.Receive, ScrupleDeepLinkParser.parse("XSL://receive"))
        assertEquals(ScrupleDeepLink.Send(), ScrupleDeepLinkParser.parse("scruple://send"))
        assertEquals(ScrupleDeepLink.Send(), ScrupleDeepLinkParser.parse("scruples://send"))
        assertEquals(ScrupleDeepLink.Send(), ScrupleDeepLinkParser.parse("xsl://send"))
    }

    @Test
    fun parsesBip21AndHierarchicalPaymentUrisAcrossAllAddressFormats() {
        assertEquals(
            ScrupleDeepLink.Send(
                address = mainnetV1,
                amount = "1.25",
                label = "Morning Coffee",
                message = "Order 42",
            ),
            ScrupleDeepLinkParser.parse(
                "scruple:$mainnetV1?amount=1.25&label=Morning+Coffee&message=Order%2042#receipt",
            ),
        )
        assertEquals(
            ScrupleDeepLink.Send(address = testnetV1, amount = "2.5"),
            ScrupleDeepLinkParser.parse("SCRUPLE://$testnetV1?amount=2.5"),
        )
        assertEquals(
            ScrupleDeepLink.Send(address = devnetV2, amount = "0.005"),
            ScrupleDeepLinkParser.parse("scruple://pay/$devnetV2?amount=0.005"),
        )
        assertEquals(
            ScrupleDeepLink.Send(address = mainnetV1, amount = "0.5"),
            ScrupleDeepLinkParser.parse("scruple://pay?address=$mainnetV1&amount=.5"),
        )
        assertEquals(
            ScrupleDeepLink.Send(address = testnetV1, amount = "10"),
            ScrupleDeepLinkParser.parse("scruple://send?to=$testnetV1&amount=10"),
        )
        assertEquals(
            ScrupleDeepLink.Send(address = legacyV1, amount = "0.75"),
            ScrupleDeepLinkParser.parse("scruple:$legacyV1?amount=0.75"),
        )
        assertEquals(
            ScrupleDeepLink.Send(address = legacyV2, amount = null),
            ScrupleDeepLinkParser.parse("scruple://$legacyV2"),
        )
        assertEquals(
            ScrupleDeepLink.Send(address = legacyV1, amount = "1"),
            ScrupleDeepLinkParser.parse("scruple:xsl1%3A${"ab".repeat(32)}?amount=1"),
        )
        assertEquals(
            ScrupleDeepLink.Send(address = mainnetV1, amount = "3.5", label = "Tip"),
            ScrupleDeepLinkParser.parse("xsl:$mainnetV1?amount=3.5&label=Tip"),
        )
        assertEquals(
            ScrupleDeepLink.Send(address = legacyV1, amount = "0.25"),
            ScrupleDeepLinkParser.parse("XSL://$legacyV1?amount=0.25"),
        )
        assertEquals(
            ScrupleDeepLink.Send(address = mainnetV1, amount = "4.2"),
            ScrupleDeepLinkParser.parse("scruples:$mainnetV1?amount=4.2"),
        )
        assertEquals(
            ScrupleDeepLink.Send(address = testnetV1, amount = "1.5"),
            ScrupleDeepLinkParser.parse("SCRUPLES://$testnetV1?amount=1.5"),
        )
    }

    @Test
    fun ignoresNonScrupleSchemes() {
        assertNull(ScrupleDeepLinkParser.parse(null))
        assertNull(ScrupleDeepLinkParser.parse(""))
        assertNull(ScrupleDeepLinkParser.parse("   "))
        assertNull(ScrupleDeepLinkParser.parse("https://scruple.org"))
        assertNull(ScrupleDeepLinkParser.parse("bitcoin:bc1qexample"))
        // Legacy raw addresses must NOT be mistaken for a URI scheme
        assertNull(ScrupleDeepLinkParser.parse(legacyV1))
        assertNull(ScrupleDeepLinkParser.parse(legacyV2))
    }

    @Test
    fun rejectsMalformedOrConflictingScrupleUris() {
        assertTrue(ScrupleDeepLinkParser.parse("scruple:not-a-valid-address") is ScrupleDeepLink.Invalid)
        assertTrue(ScrupleDeepLinkParser.parse("scruple://pay") is ScrupleDeepLink.Invalid)
        assertTrue(ScrupleDeepLinkParser.parse("scruple:$mainnetV1?amount=-1") is ScrupleDeepLink.Invalid)
        assertTrue(ScrupleDeepLinkParser.parse("scruple:$mainnetV1?amount=0") is ScrupleDeepLink.Invalid)
        assertTrue(ScrupleDeepLinkParser.parse("scruple:$mainnetV1?amount=abc") is ScrupleDeepLink.Invalid)
        assertTrue(ScrupleDeepLinkParser.parse("scruple:$mainnetV1?amount=1e5") is ScrupleDeepLink.Invalid)
        assertTrue(ScrupleDeepLinkParser.parse("scruple:$mainnetV1?amount=1.123456789") is ScrupleDeepLink.Invalid)
        assertTrue(
            ScrupleDeepLinkParser.parse("scruple:$mainnetV1?amount=1&amount=99") is ScrupleDeepLink.Invalid,
        )
        assertTrue(
            ScrupleDeepLinkParser.parse("scruple:$mainnetV1?address=$testnetV1") is ScrupleDeepLink.Invalid,
        )
        assertTrue(
            ScrupleDeepLinkParser.parse("scruple:${"a".repeat(2100)}") is ScrupleDeepLink.Invalid,
        )
    }

    @Test
    fun manifestResolvesExternalScrupleViewIntentsToMainActivity() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val pm = context.packageManager

        val uris = listOf(
            "scruple:$mainnetV1?amount=1.5",
            "scruple://$mainnetV1?amount=1.5",
            "scruple://open",
            "scruple://receive",
            "scruple:",
            "scruples:$mainnetV1?amount=1.5",
            "scruples://$mainnetV1?amount=1.5",
            "scruples://open",
            "scruples:",
            "xsl:$mainnetV1?amount=1.5",
            "xsl://$mainnetV1?amount=1.5",
            "xsl://open",
            "xsl:",
        )

        for (raw in uris) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(raw)).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
            }
            val resolved = pm.resolveActivity(intent, 0)
            assertNotNull("Manifest should resolve $raw", resolved)
            assertEquals(
                "Manifest should route $raw to MainActivity",
                MainActivity::class.java.name,
                resolved!!.activityInfo.name,
            )
            assertEquals(
                "MainActivity should use singleTask launchMode for clean deep link routing",
                ActivityInfo.LAUNCH_SINGLE_TASK,
                resolved.activityInfo.launchMode,
            )
        }
    }
}
