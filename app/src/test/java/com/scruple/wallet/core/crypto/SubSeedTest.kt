package com.scruple.wallet.core.crypto

import com.scruple.wallet.core.codec.BinaryEncoder
import com.scruple.wallet.core.codec.HexCodec
import com.scruple.wallet.core.tx.WalletManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies SIP-0003 (`scruple-subseed-v1` / `xslsubA...`) bit-for-bit against the normative
 * §3.6 golden vectors shared with `scruple/src/crypto.rs` and `scruple-mint/crates/scruple-cash-core`,
 * plus strict decoding edge cases, zero secret leakage, and L1 wallet persistence isolation.
 */
class SubSeedTest {

    @Test
    fun sip0003_goldenVectorsMatchSpecBitForBit() {
        // Vector A: master_seed_64 = [0x11; 64]
        val masterA = ByteArray(64) { 0x11.toByte() }

        // Index 0 MUST throw and NEVER return masterSeed
        assertTrue(runCatching { SubSeed.deriveSubSeed(masterA, 0L) }.isFailure)

        // Slot 1
        val sub1 = SubSeed.deriveSubSeed(masterA, 1L)
        assertEquals(
            "569fdd821a79028dde4d9f3820a8178af950aee201e7984528c5dcb8d6558b9c" +
                "5ab391ddfdbc440388a5b62a2c1788547d750193682f763877b4ca99ad5eea58",
            HexCodec.encode(sub1),
        )
        val tok1 = SubSeed.encodeSubSeedToken(1L, sub1)
        assertEquals(SubSeed.TOKEN_ENCODED_LEN, tok1.length)
        assertEquals(
            "xslsubAAQEAAABWn92CGnkCjd5NnzggqBeK-VCu4gHnmEUoxdy41lWLnFqzkd39vEQDiKW2KiwXiFR9dQGTaC92OHe0ypmtXupYToe9lA",
            tok1,
        )
        val dec1 = SubSeed.decodeSubSeedToken(tok1)
        assertEquals(SubSeed.TOKEN_VERSION_V1, dec1.version)
        assertEquals(1L, dec1.subseedIndex)
        assertTrue(sub1.contentEquals(dec1.subSeed))
        assertEquals(tok1, dec1.encode())

        // Downstream L1 `scruple-hd-v1` child seed at index 0
        val l1Child0 = ScrupleHd.deriveChildSeed(sub1, 0L)
        assertEquals(
            "49e7a30ec8b397aec61f3fe1cab286ef4e95871d1c8edf98c5d49e0d04bbb44c",
            HexCodec.encode(l1Child0),
        )
        assertFalse(l1Child0.contentEquals(ScrupleHd.deriveChildSeed(masterA, 0L)))

        // Downstream SIP-0002 `scruple-ecash-secret-v1` and `scruple-ecash-send-secret-v1`
        val fedId = ByteArray(32) { 0xAA.toByte() }
        val zeroU32 = BinaryEncoder(4).apply { writeU32Le(0L) }.toByteArray()
        val ecashSecret = Blake3.domainHash("scruple-ecash-secret-v1", sub1, fedId, zeroU32, zeroU32)
        assertEquals(
            "4558e160691a3d7d4d816896e3d456ad603efb015535efd235a95c56efecddf5",
            HexCodec.encode(ecashSecret),
        )
        val ecashSendSecret = Blake3.domainHash("scruple-ecash-send-secret-v1", sub1, fedId, zeroU32, zeroU32)
        assertEquals(
            "c201372935b57b9214df78bfdc7ea64d2b53bd9562fbf0751fe25490948c21f4",
            HexCodec.encode(ecashSendSecret),
        )

        // Slot 2
        val sub2 = SubSeed.deriveSubSeed(masterA, 2L)
        assertEquals(
            "c5fd1e8b9d1ded3453b387d697c7a40734b5298425248869a8534a8e651ea283" +
                "01150ee7f9060abe5d0f0b2722c1269b2a18696f8be3e104ba6a680ee4bf3429",
            HexCodec.encode(sub2),
        )
        val tok2 = SubSeed.encodeSubSeedToken(2L, sub2)
        assertEquals(SubSeed.TOKEN_ENCODED_LEN, tok2.length)
        assertEquals(
            "xslsubAAQIAAADF_R6LnR3tNFOzh9aXx6QHNLUphCUkiGmoU0qOZR6igwEVDuf5Bgq-XQ8LJyLBJpsqGGlvi-PhBLpqaA7kvzQpDPVsOg",
            tok2,
        )
        val dec2 = SubSeed.decodeSubSeedToken(tok2)
        assertEquals(2L, dec2.subseedIndex)
        assertTrue(sub2.contentEquals(dec2.subSeed))

        // Vector B: Standard BIP-39 24-word zero-entropy mnemonic (passphrase "")
        val phraseB = "abandon abandon abandon abandon abandon abandon abandon abandon " +
            "abandon abandon abandon abandon abandon abandon abandon abandon " +
            "abandon abandon abandon abandon abandon abandon abandon art"
        val masterB = Bip39.toSeed(phraseB, "")
        assertEquals(
            "408b285c123836004f4b8842c89324c1f01382450c0d439af345ba7fc49acf70" +
                "5489c6fc77dbd4e3dc1dd8cc6bc9f043db8ada1e243c4a0eafb290d399480840",
            HexCodec.encode(masterB),
        )
        val subB1 = SubSeed.deriveSubSeed(masterB, 1L)
        assertEquals(
            "dda57fcdb087a72bf088590fc72d11b20a0b6874d13e545bdf098f386061cd5c" +
                "b59c45f057f666cc4306608094d939c459c88ea4a5f7a285b83b296b9485ad10",
            HexCodec.encode(subB1),
        )
        val tokB1 = SubSeed.encodeSubSeedToken(1L, subB1)
        assertEquals(
            "xslsubAAQEAAADdpX_NsIenK_CIWQ_HLRGyCgtodNE-VFvfCY84YGHNXLWcRfBX9mbMQwZggJTZOcRZyI6kpfeihbg7KWuUha0QA87XVQ",
            tokB1,
        )
        val decB1 = SubSeed.decodeSubSeedToken(tokB1)
        assertEquals(1L, decB1.subseedIndex)
        assertTrue(subB1.contentEquals(decB1.subSeed))
    }

    @Test
    fun sip0003_strictCodecRejectsMalformedTokensAndNeverLeaksSecrets() {
        val master = ByteArray(64) { 0x11.toByte() }
        val sub1 = SubSeed.deriveSubSeed(master, 1L)
        val valid = SubSeed.encodeSubSeedToken(1L, sub1)
        val secretSlice = valid.substring(20, 36)

        val decoded = SubSeed.decodeSubSeedToken(valid)
        assertFalse(decoded.toString().contains(HexCodec.encode(sub1).take(16)))
        assertTrue(decoded.toString().contains("subseedIndex=1"))

        val invalidInputs = listOf(
            " $valid",
            "$valid\n",
            valid.dropLast(1),
            "${valid}A",
            "scashA" + valid.removePrefix("xslsubA"),
            valid.dropLast(1) + if (valid.last() == 'A') 'B' else 'A', // flipped checksum/trailing bits
            valid.replace('-', '+'), // non-base64url
            valid.dropLast(2) + "==", // padded
        )
        for (bad in invalidInputs) {
            val res = runCatching { SubSeed.decodeSubSeedToken(bad) }
            assertTrue("Expected decode failure for malformed input", res.isFailure)
            val msg = res.exceptionOrNull()?.message.orEmpty()
            assertFalse("Error message leaked secret body: $msg", msg.contains(secretSlice))
            assertFalse("Error message leaked full token: $msg", msg.contains(valid))
        }

        // All-zero seed rejected on encode
        assertTrue(runCatching { SubSeed.encodeSubSeedToken(1L, ByteArray(64)) }.isFailure)
    }

    @Test
    fun l1SubSeedWallet_roundTripsEnvelopeAndEnforcesFlatHierarchy() {
        val phrase = "abandon abandon abandon abandon abandon abandon abandon abandon " +
            "abandon abandon abandon abandon abandon abandon abandon abandon " +
            "abandon abandon abandon abandon abandon abandon abandon art"
        val fakeBackend = DeterministicFakeSqisignBackend()
        val primary = WalletManager.fromMnemonic(phrase, gapLimit = 2, backend = fakeBackend)
        assertFalse(primary.isSubSeed)
        assertNull(primary.subseedIndex)

        val token1 = primary.deriveSubSeedToken(1L)
        assertEquals(
            "xslsubAAQEAAADdpX_NsIenK_CIWQ_HLRGyCgtodNE-VFvfCY84YGHNXLWcRfBX9mbMQwZggJTZOcRZyI6kpfeihbg7KWuUha0QA87XVQ",
            token1,
        )

        val subWallet = WalletManager.fromSubSeed(token1, gapLimit = 2, backend = fakeBackend)
        assertTrue(subWallet.isSubSeed)
        assertEquals(1L, subWallet.subseedIndex)
        assertNull(subWallet.mnemonicEntropyHex)
        assertNull(subWallet.recoveryMnemonicWords())
        assertEquals(token1, subWallet.exportOwnSubSeedToken())
        assertNotEquals(primary.keys.first().address, subWallet.keys.first().address)

        // SIP-0003 §3.2 flat hierarchy: sub-seed wallet MUST refuse nested sub-seed derivation
        assertTrue(runCatching { subWallet.deriveSubSeedToken(1L) }.isFailure)

        // Desktop-compatible encrypted envelope round-trip preserves `subseed_index`
        val encoded = WalletEnvelopeCrypto.encodeEncrypted(subWallet, "test-pass")
        val reopened = WalletEnvelopeCrypto.decodeWallet(encoded, "test-pass")
        assertTrue(reopened.isSubSeed)
        assertEquals(1L, reopened.subseedIndex)
        assertNull(reopened.mnemonicEntropyHex)
        assertEquals(token1, reopened.exportOwnSubSeedToken())
    }

    private class DeterministicFakeSqisignBackend : SqisignBackend {
        override fun isAvailable(): Boolean = true
        override fun keypairFromSeed32(seed32: ByteArray): Pair<ByteArray, ByteArray> {
            val pk = Blake3.domainXof("fake-sqisign-pk", 83, seed32)
            val sk = Blake3.domainXof("fake-sqisign-sk", 270, seed32)
            return pk to sk
        }
        override fun sign(secretKey: ByteArray, message: ByteArray): ByteArray = ByteArray(176)
        override fun verify(pubkey: ByteArray, message: ByteArray, signature: ByteArray): Boolean = true
    }
}
