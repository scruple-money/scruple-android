package com.scruple.wallet.core.crypto

import com.scruple.wallet.core.codec.BinaryEncoder
import java.security.MessageDigest
import java.util.Arrays

/**
 * SIP-0003 §3.2 / §3.4 deterministic one-way sub-seed derivation (`scruple-subseed-v1`)
 * and strict checksummed portable sub-seed envelope (`xslsubA...`).
 *
 * Matches `scruple/src/crypto.rs` and `scruple-mint/crates/scruple-cash-core/src/subseed.rs`
 * bit-for-bit across all SIP-0003 §3.6 golden vectors.
 */
object SubSeed {
    const val SUBSEED_LEN: Int = 64
    const val TOKEN_PREFIX: String = "xslsubA"
    const val TOKEN_VERSION_V1: Int = 0x01
    const val PAYLOAD_LEN: Int = 1 + 4 + SUBSEED_LEN // 69 bytes
    const val CHECKSUM_LEN: Int = 4
    const val FRAMED_LEN: Int = PAYLOAD_LEN + CHECKSUM_LEN // 73 bytes
    const val TOKEN_ENCODED_LEN: Int = 7 + 98 // 105 characters
    const val DOMAIN_SUBSEED: String = "scruple-subseed-v1"
    const val DOMAIN_SUBSEED_TOKEN: String = "scruple-subseed-token-v1"
    const val U32_MAX: Long = 0xFFFF_FFFFL

    private const val B64URL_ALPHABET: String =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    /**
     * Decoded SIP-0003 `xslsubA...` sub-seed envelope.
     *
     * Redacts [subSeed] in [toString] and provides [zeroize] for prompt wiping after use.
     */
    class SubSeedV1(
        val version: Int,
        val subseedIndex: Long,
        val subSeed: ByteArray,
    ) {
        init {
            require(subSeed.size == SUBSEED_LEN) { "Invalid sub-seed length" }
        }

        fun encode(): String = encodeSubSeedToken(subseedIndex, subSeed)

        fun zeroize() {
            Arrays.fill(subSeed, 0)
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is SubSeedV1) return false
            return version == other.version &&
                subseedIndex == other.subseedIndex &&
                MessageDigest.isEqual(subSeed, other.subSeed)
        }

        override fun hashCode(): Int {
            var r = version
            r = 31 * r + subseedIndex.hashCode()
            r = 31 * r + subSeed.contentHashCode()
            return r
        }

        override fun toString(): String =
            "SubSeedV1(version=$version, subseedIndex=$subseedIndex, subSeed=<redacted>)"
    }

    /**
     * Derive a 64-byte SIP-0003 child sub-seed per §3.2:
     * `BLAKE3_XOF("scruple-subseed-v1" || master_seed_64 || u32_le(subseed_index))[0..64]`.
     *
     * Hard-rejects `subseedIndex == 0` so an unset slot index can never hand out the master seed.
     */
    fun deriveSubSeed(masterSeed64: ByteArray, subseedIndex: Long): ByteArray {
        require(masterSeed64.size == SUBSEED_LEN) {
            "Master seed must be $SUBSEED_LEN bytes"
        }
        validateIndex(subseedIndex)
        val idxLe = BinaryEncoder(4).apply { writeU32Le(subseedIndex) }.toByteArray()
        return Blake3.domainXof(DOMAIN_SUBSEED, SUBSEED_LEN, masterSeed64, idxLe)
    }

    /**
     * Encode `(subseedIndex, subSeed64)` into a canonical 105-character `xslsubA...` envelope.
     */
    fun encodeSubSeedToken(subseedIndex: Long, subSeed64: ByteArray): String {
        validateIndex(subseedIndex)
        validateNonZeroSeed(subSeed64)
        val framed = ByteArray(FRAMED_LEN)
        try {
            framed[0] = TOKEN_VERSION_V1.toByte()
            framed[1] = (subseedIndex and 0xFFL).toByte()
            framed[2] = ((subseedIndex ushr 8) and 0xFFL).toByte()
            framed[3] = ((subseedIndex ushr 16) and 0xFFL).toByte()
            framed[4] = ((subseedIndex ushr 24) and 0xFFL).toByte()
            System.arraycopy(subSeed64, 0, framed, 5, SUBSEED_LEN)
            val checksum = computeTokenChecksum(framed, PAYLOAD_LEN)
            System.arraycopy(checksum, 0, framed, PAYLOAD_LEN, CHECKSUM_LEN)
            return TOKEN_PREFIX + base64UrlEncodeNoPad(framed)
        } finally {
            Arrays.fill(framed, 0)
        }
    }

    /**
     * Strictly decode and authenticate a 105-character SIP-0003 `xslsubA...` envelope.
     *
     * Security invariants per SIP-0003 §3.4:
     * - Exact 105-character length, exact `"xslsubA"` prefix, no whitespace, no `=` padding.
     * - Strict canonical RFC 4648 base64url (rejects non-zero trailing unused bits).
     * - Constant-time 4-byte `"scruple-subseed-token-v1"` BLAKE3 checksum verified BEFORE
     *   inspecting payload fields.
     * - `version == 0x01`, `subseedIndex >= 1`, and non-all-zero 64-byte seed.
     * - Static error messages that NEVER echo secret input.
     */
    fun decodeSubSeedToken(token: String): SubSeedV1 {
        if (token.length != TOKEN_ENCODED_LEN) {
            throw IllegalArgumentException("Invalid SIP-0003 sub-seed token length")
        }
        if (!token.startsWith(TOKEN_PREFIX)) {
            throw IllegalArgumentException("Invalid SIP-0003 sub-seed token prefix")
        }
        val body = token.substring(TOKEN_PREFIX.length)
        val framed = base64UrlDecodeStrictNoPad(body)
        try {
            if (framed.size != FRAMED_LEN) {
                throw IllegalArgumentException("Invalid SIP-0003 sub-seed payload size")
            }
            val expectedChecksum = computeTokenChecksum(framed, PAYLOAD_LEN)
            val providedChecksum = framed.copyOfRange(PAYLOAD_LEN, FRAMED_LEN)
            if (!MessageDigest.isEqual(expectedChecksum, providedChecksum)) {
                throw IllegalArgumentException("Invalid SIP-0003 sub-seed checksum")
            }
            val version = framed[0].toInt() and 0xFF
            if (version != TOKEN_VERSION_V1) {
                throw IllegalArgumentException("Unsupported SIP-0003 sub-seed version")
            }
            val subseedIndex = (framed[1].toLong() and 0xFFL) or
                ((framed[2].toLong() and 0xFFL) shl 8) or
                ((framed[3].toLong() and 0xFFL) shl 16) or
                ((framed[4].toLong() and 0xFFL) shl 24)
            if (subseedIndex == 0L) {
                throw IllegalArgumentException("Invalid SIP-0003 sub-seed index 0")
            }
            val subSeed = framed.copyOfRange(5, PAYLOAD_LEN)
            if (subSeed.all { it == 0.toByte() }) {
                Arrays.fill(subSeed, 0)
                throw IllegalArgumentException("Invalid SIP-0003 sub-seed: all-zero seed")
            }
            return SubSeedV1(
                version = version,
                subseedIndex = subseedIndex,
                subSeed = subSeed,
            )
        } finally {
            Arrays.fill(framed, 0)
        }
    }

    fun looksLikeSubSeedToken(raw: String): Boolean =
        raw.trim().startsWith(TOKEN_PREFIX)

    private fun validateIndex(subseedIndex: Long) {
        if (subseedIndex == 0L) {
            throw IllegalArgumentException("SIP-0003 sub-seed index must be >= 1 (0 is reserved)")
        }
        if (subseedIndex !in 1L..U32_MAX) {
            throw IllegalArgumentException("SIP-0003 sub-seed index out of u32 range")
        }
    }

    private fun validateNonZeroSeed(subSeed64: ByteArray) {
        if (subSeed64.size != SUBSEED_LEN) {
            throw IllegalArgumentException("SIP-0003 sub-seed must be $SUBSEED_LEN bytes")
        }
        if (subSeed64.all { it == 0.toByte() }) {
            throw IllegalArgumentException("SIP-0003 sub-seed must not be all-zero")
        }
    }

    private fun computeTokenChecksum(framed: ByteArray, payloadLen: Int): ByteArray {
        val payload = framed.copyOfRange(0, payloadLen)
        return try {
            Blake3.domainHash(DOMAIN_SUBSEED_TOKEN, payload).copyOfRange(0, CHECKSUM_LEN)
        } finally {
            Arrays.fill(payload, 0)
        }
    }

    private fun base64UrlEncodeNoPad(data: ByteArray): String {
        val out = StringBuilder(((data.size * 4) + 2) / 3)
        var i = 0
        while (i + 3 <= data.size) {
            val v = ((data[i].toInt() and 0xFF) shl 16) or
                ((data[i + 1].toInt() and 0xFF) shl 8) or
                (data[i + 2].toInt() and 0xFF)
            out.append(B64URL_ALPHABET[(v ushr 18) and 0x3F])
            out.append(B64URL_ALPHABET[(v ushr 12) and 0x3F])
            out.append(B64URL_ALPHABET[(v ushr 6) and 0x3F])
            out.append(B64URL_ALPHABET[v and 0x3F])
            i += 3
        }
        val rem = data.size - i
        if (rem == 1) {
            val v = (data[i].toInt() and 0xFF) shl 16
            out.append(B64URL_ALPHABET[(v ushr 18) and 0x3F])
            out.append(B64URL_ALPHABET[(v ushr 12) and 0x3F])
        } else if (rem == 2) {
            val v = ((data[i].toInt() and 0xFF) shl 16) or ((data[i + 1].toInt() and 0xFF) shl 8)
            out.append(B64URL_ALPHABET[(v ushr 18) and 0x3F])
            out.append(B64URL_ALPHABET[(v ushr 12) and 0x3F])
            out.append(B64URL_ALPHABET[(v ushr 6) and 0x3F])
        }
        return out.toString()
    }

    private fun base64UrlDecodeStrictNoPad(s: String): ByteArray {
        val rem = s.length % 4
        if (rem == 1) {
            throw IllegalArgumentException("Invalid base64url encoding in SIP-0003 sub-seed token")
        }
        val outLen = (s.length / 4) * 3 + when (rem) {
            0 -> 0
            2 -> 1
            else -> 2
        }
        val out = ByteArray(outLen)
        var outPos = 0
        var i = 0
        while (i + 4 <= s.length) {
            val c0 = decodeB64UrlChar(s[i])
            val c1 = decodeB64UrlChar(s[i + 1])
            val c2 = decodeB64UrlChar(s[i + 2])
            val c3 = decodeB64UrlChar(s[i + 3])
            val v = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
            out[outPos++] = ((v ushr 16) and 0xFF).toByte()
            out[outPos++] = ((v ushr 8) and 0xFF).toByte()
            out[outPos++] = (v and 0xFF).toByte()
            i += 4
        }
        if (rem == 2) {
            val c0 = decodeB64UrlChar(s[i])
            val c1 = decodeB64UrlChar(s[i + 1])
            if ((c1 and 0x0F) != 0) {
                Arrays.fill(out, 0)
                throw IllegalArgumentException("Non-canonical trailing bits in SIP-0003 sub-seed token")
            }
            out[outPos] = ((c0 shl 2) or (c1 ushr 4)).toByte()
        } else if (rem == 3) {
            val c0 = decodeB64UrlChar(s[i])
            val c1 = decodeB64UrlChar(s[i + 1])
            val c2 = decodeB64UrlChar(s[i + 2])
            if ((c2 and 0x03) != 0) {
                Arrays.fill(out, 0)
                throw IllegalArgumentException("Non-canonical trailing bits in SIP-0003 sub-seed token")
            }
            val v = (c0 shl 12) or (c1 shl 6) or c2
            out[outPos++] = ((v ushr 10) and 0xFF).toByte()
            out[outPos] = ((v ushr 2) and 0xFF).toByte()
        }
        return out
    }

    private fun decodeB64UrlChar(ch: Char): Int = when (ch) {
        in 'A'..'Z' -> ch - 'A'
        in 'a'..'z' -> (ch - 'a') + 26
        in '0'..'9' -> (ch - '0') + 52
        '-' -> 62
        '_' -> 63
        else -> throw IllegalArgumentException("Invalid base64url character in SIP-0003 sub-seed token")
    }
}
