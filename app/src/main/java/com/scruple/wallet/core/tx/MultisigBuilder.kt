package com.scruple.wallet.core.tx

import com.scruple.wallet.core.codec.BinaryEncoder
import com.scruple.wallet.core.codec.HexCodec
import com.scruple.wallet.core.codec.ProtocolCodec
import com.scruple.wallet.core.codec.compareUnsignedBytes
import com.scruple.wallet.core.crypto.AddressCodec
import com.scruple.wallet.core.crypto.Bip39
import com.scruple.wallet.core.crypto.NativeSqisignBackend
import com.scruple.wallet.core.crypto.ScrupleHd
import com.scruple.wallet.core.crypto.SqisignBackend
import com.scruple.wallet.core.model.CosignerRole
import com.scruple.wallet.core.model.IndexedSig
import com.scruple.wallet.core.model.KeyRecord
import com.scruple.wallet.core.model.MultisigConfig
import com.scruple.wallet.core.model.OutPoint
import com.scruple.wallet.core.model.PartialInput
import com.scruple.wallet.core.model.PartialSig
import com.scruple.wallet.core.model.PartialTx
import com.scruple.wallet.core.model.SavedMultisigVault
import com.scruple.wallet.core.model.Transaction
import com.scruple.wallet.core.model.TxAuth
import com.scruple.wallet.core.model.TxBuildPreview
import com.scruple.wallet.core.model.TxOutput
import com.scruple.wallet.core.model.Utxo
import com.scruple.wallet.core.model.VaultCosigner
import com.scruple.wallet.core.model.WalletData
import com.scruple.wallet.core.params.ScrupleConstants
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import java.util.Arrays
import java.util.TreeMap
import java.util.TreeSet

data class MultisigSignatureProgress(
    val legacyAddress: String,
    val validSignatures: Int,
    val requiredSignatures: Int,
)

/**
 * Native M-of-N (`N <= 15`) `xsl2:` multisig vault derivation and offline JSON cosigning
 * (`PartialTx` propose / validate / sign / merge / progress / finalize) matching `scruple/src/wallet.rs`.
 */
object MultisigBuilder {

    /** Strict JSON codec rejecting unknown fields (matches `#[serde(deny_unknown_fields)]`). */
    @OptIn(ExperimentalSerializationApi::class)
    val strictPartialTxJson = Json {
        encodeDefaults = true
        ignoreUnknownKeys = false
        explicitNulls = false
        prettyPrint = true
        prettyPrintIndent = "  "
    }

    fun encodePartialTxJson(partial: PartialTx): String =
        strictPartialTxJson.encodeToString(PartialTx.serializer(), partial)

    fun decodePartialTxJson(json: String): PartialTx {
        val partial = strictPartialTxJson.decodeFromString(PartialTx.serializer(), json)
        validate(partial)
        return partial
    }

    fun validate(partial: PartialTx) {
        require(partial.spentInputs.isNotEmpty() && partial.spentInputs.size <= ScrupleConstants.MAX_TX_IO) {
            "input count ${partial.spentInputs.size} out of range 1..=${ScrupleConstants.MAX_TX_IO}"
        }
        require(partial.outputs.isNotEmpty() && partial.outputs.size <= ScrupleConstants.MAX_TX_IO) {
            "output count ${partial.outputs.size} out of range 1..=${ScrupleConstants.MAX_TX_IO}"
        }
        for (i in 1 until partial.spentInputs.size) {
            require(partial.spentInputs[i - 1].outpoint < partial.spentInputs[i].outpoint) {
                "PartialTx spent_inputs must be strictly sorted ascending by outpoint"
            }
        }
        for (i in 1 until partial.outputs.size) {
            require(partial.outputs[i - 1] <= partial.outputs[i]) {
                "PartialTx outputs must be canonically sorted"
            }
        }

        var totalOut = 0L
        for (out in partial.outputs) {
            require(ScrupleConstants.isSupportedAddrVersion(out.addrVersion)) {
                "unsupported output address version ${out.addrVersion}"
            }
            require(out.amount >= ScrupleConstants.DUST_FLOOR) {
                "output amount ${out.amount} is below dust floor ${ScrupleConstants.DUST_FLOOR}"
            }
            totalOut = CoinSelector.checkedAdd(totalOut, out.amount, "output sum overflow")
        }

        var totalIn = 0L
        val requiredAddrs = TreeSet<AddrKey>()
        for (inp in partial.spentInputs) {
            require(ScrupleConstants.isSupportedAddrVersion(inp.utxo.output.addrVersion)) {
                "unsupported spent UTXO address version ${inp.utxo.output.addrVersion}"
            }
            totalIn = CoinSelector.checkedAdd(totalIn, inp.utxo.output.amount, "input sum overflow")
            requiredAddrs.add(AddrKey(inp.utxo.output.addrVersion, inp.utxo.output.addrHash))
        }
        require(totalIn >= totalOut) { "insufficient input value ($totalIn < $totalOut)" }

        val descMap = TreeMap<ByteArray, MultisigConfig> { a, b -> compareUnsignedBytes(a, b) }
        for (desc in partial.multisigDescriptors) {
            desc.validate()
            val h = desc.addrHash()
            val prev = descMap[h]
            if (prev != null && prev != desc) {
                throw IllegalArgumentException("conflicting multisig descriptors for same address hash")
            }
            descMap[h] = desc
        }

        var authBytes = 0
        for (key in requiredAddrs) {
            if (key.version == ScrupleConstants.ADDR_VERSION_SQISIGN_L1) {
                authBytes += ScrupleConstants.MIN_TX_AUTH_BYTES
            } else {
                val desc = descMap[key.hash] ?: throw IllegalArgumentException(
                    "missing multisig descriptor for ${AddressCodec.formatLegacy(key.version, key.hash)}"
                )
                authBytes += desc.authEncodedLen()
            }
        }

        val enc = BinaryEncoder(256)
        ProtocolCodec.encodeTransactionBody(partial.unsignedTx(), enc)
        enc.writeVarint(requiredAddrs.size)
        val exactSize = enc.size() + authBytes
        require(exactSize <= ScrupleConstants.MAX_TX_SIZE) {
            "transaction size $exactSize bytes exceeds MAX_TX_SIZE (${ScrupleConstants.MAX_TX_SIZE})"
        }
    }

    fun sighash(partial: PartialTx): ByteArray {
        validate(partial)
        return partial.unsignedTx().sighash(partial.spentUtxos())
    }

    fun newCustom(
        selectedUtxos: List<Pair<OutPoint, Utxo>>,
        outputs: List<TxOutput>,
        multisigDescriptors: List<MultisigConfig>,
    ): PartialTx {
        val seen = HashSet<OutPoint>()
        val spentInputs = ArrayList<PartialInput>()
        for ((op, u) in selectedUtxos) {
            if (seen.add(op)) {
                spentInputs.add(PartialInput(op, u))
            }
        }
        spentInputs.sortBy { it.outpoint }
        val sortedOutputs = outputs.sorted()

        val descMap = TreeMap<ByteArray, MultisigConfig> { a, b -> compareUnsignedBytes(a, b) }
        for (d in multisigDescriptors) {
            d.validate()
            val h = d.addrHash()
            val prev = descMap[h]
            if (prev != null && prev != d) {
                throw IllegalArgumentException("conflicting multisig descriptors for same address hash")
            }
            descMap[h] = d
        }

        val partial = PartialTx(
            spentInputs = spentInputs,
            outputs = sortedOutputs,
            multisigDescriptors = descMap.values.toList(),
            signatures = emptyList(),
        )
        validate(partial)
        return partial
    }

    /** Propose a canonical spend from a single `xsl2:` multisig vault with explicit fee. */
    fun propose(
        descriptor: MultisigConfig,
        spendable: List<Pair<OutPoint, Utxo>>,
        recipientVersion: Int,
        recipientHash: ByteArray,
        amount: Long,
        fee: Long,
    ): PartialTx {
        descriptor.validate()
        val msHash = descriptor.addrHash()
        require(ScrupleConstants.isSupportedAddrVersion(recipientVersion)) {
            "unsupported recipient address version $recipientVersion"
        }
        require(amount >= ScrupleConstants.DUST_FLOOR) {
            "send amount $amount is below dust floor ${ScrupleConstants.DUST_FLOOR}"
        }
        val targetTotal = CoinSelector.checkedAdd(amount, fee, "amount + fee overflow")

        val seenOps = HashSet<OutPoint>()
        val owned = ArrayList<Pair<OutPoint, Utxo>>()
        for ((op, u) in spendable) {
            if (!seenOps.add(op)) continue
            if (u.output.addrVersion == ScrupleConstants.ADDR_VERSION_MULTISIG_SQISIGN_L1 &&
                u.output.addrHash.contentEquals(msHash) &&
                u.output.amount > 0L
            ) {
                owned.add(op to u)
            }
        }
        owned.sortWith(compareByDescending<Pair<OutPoint, Utxo>> { it.second.output.amount }.thenBy { it.first })

        val selected = ArrayList<Pair<OutPoint, Utxo>>()
        var totalIn = 0L
        for (item in owned) {
            totalIn = CoinSelector.checkedAdd(totalIn, item.second.output.amount, "input sum overflow")
            selected.add(item)
            if (totalIn >= targetTotal) break
        }
        require(totalIn >= targetTotal) {
            "insufficient mature multisig funds: have $totalIn, need $targetTotal"
        }
        require(selected.size <= ScrupleConstants.MAX_TX_IO) {
            "transaction requires ${selected.size} inputs, exceeding MAX_TX_IO (${ScrupleConstants.MAX_TX_IO})"
        }

        val change = totalIn - targetTotal
        val outputs = ArrayList<TxOutput>(2)
        outputs.add(TxOutput(recipientVersion, recipientHash.copyOf(), amount))
        if (change >= ScrupleConstants.DUST_FLOOR) {
            outputs.add(TxOutput.v2(msHash, change))
        }
        return newCustom(selected, outputs, listOf(descriptor))
    }

    /** Propose a canonical spend from a single `xsl2:` vault with exact fixed-point byte-rate fee & Send Max support. */
    fun proposeWithFeeRate(
        descriptor: MultisigConfig,
        spendable: List<Pair<OutPoint, Utxo>>,
        recipientVersion: Int,
        recipientHash: ByteArray,
        amount: Long?,
        feeRateGrainsPerByte: Long,
        feeOverride: Long? = null,
        explicitCoinControl: Boolean = false,
    ): Pair<PartialTx, TxBuildPreview> {
        descriptor.validate()
        val msHash = descriptor.addrHash()
        require(ScrupleConstants.isSupportedAddrVersion(recipientVersion)) {
            "unsupported recipient address version $recipientVersion"
        }
        if (amount != null) {
            require(amount >= ScrupleConstants.DUST_FLOOR) {
                "send amount $amount is below dust floor ${ScrupleConstants.DUST_FLOOR}"
            }
        }

        val seenOps = HashSet<OutPoint>()
        val owned = ArrayList<Pair<OutPoint, Utxo>>()
        for ((op, u) in spendable) {
            if (!seenOps.add(op)) continue
            if (u.output.addrVersion == ScrupleConstants.ADDR_VERSION_MULTISIG_SQISIGN_L1 &&
                u.output.addrHash.contentEquals(msHash) &&
                u.output.amount > 0L
            ) {
                owned.add(op to u)
            }
        }
        require(owned.isNotEmpty()) { "no mature multisig UTXOs available" }

        val effRate = feeRateGrainsPerByte.coerceAtLeast(ScrupleConstants.MIN_RELAY_FEE_PER_BYTE)
        val overrideFee = feeOverride ?: 0L
        val authLen = descriptor.authEncodedLen()

        fun exactMsBytes(sortedInputs: List<OutPoint>, outputs: List<TxOutput>): Int {
            val enc = BinaryEncoder(256)
            enc.writeU8(0)
            enc.writeVarint(sortedInputs.size)
            for (inp in sortedInputs) ProtocolCodec.encodeOutPoint(inp, enc)
            enc.writeVarint(outputs.size)
            for (out in outputs) ProtocolCodec.encodeOutput(out, enc)
            enc.writeVarint(1)
            return enc.size() + authLen
        }

        fun planFor(sel: List<Pair<OutPoint, Utxo>>): Pair<List<TxOutput>, TxBuildPreview> {
            require(sel.size <= ScrupleConstants.MAX_TX_IO) {
                "transaction requires ${sel.size} inputs, exceeding MAX_TX_IO (${ScrupleConstants.MAX_TX_IO})"
            }
            val sortedInputs = sel.map { it.first }.sorted()
            var totalIn = 0L
            for ((_, u) in sel) totalIn = CoinSelector.checkedAdd(totalIn, u.output.amount, "input sum overflow")

            if (amount == null) {
                var sendEst = totalIn
                var best: Triple<Int, Long, Long>? = null
                repeat(4) {
                    val b = exactMsBytes(sortedInputs, listOf(TxOutput(recipientVersion, recipientHash, sendEst)))
                    require(b <= ScrupleConstants.MAX_TX_SIZE) {
                        "transaction size $b bytes exceeds MAX_TX_SIZE (${ScrupleConstants.MAX_TX_SIZE})"
                    }
                    val fee = maxOf(CoinSelector.checkedMul(b.toLong(), effRate, "fee overflow"), overrideFee)
                    require(totalIn > fee) { "insufficient multisig funds for send-max fee: have $totalIn, fee $fee" }
                    val candSend = totalIn - fee
                    val actualB = exactMsBytes(sortedInputs, listOf(TxOutput(recipientVersion, recipientHash, candSend)))
                    if (actualB <= b) {
                        best = Triple(actualB, fee, candSend)
                        if (actualB == b) return@repeat
                        sendEst = candSend
                    } else {
                        return@repeat
                    }
                }
                val (exactBytes, fee, sendAmount) = best!!
                require(sendAmount >= ScrupleConstants.DUST_FLOOR) {
                    "send-max amount $sendAmount after fee $fee is below dust floor ${ScrupleConstants.DUST_FLOOR}"
                }
                return listOf(TxOutput(recipientVersion, recipientHash.copyOf(), sendAmount)) to TxBuildPreview(
                    exactBytes = exactBytes,
                    fee = fee,
                    effectiveFeeRate = fee.toDouble() / exactBytes.toDouble(),
                    sendAmount = sendAmount,
                    changeAmount = 0L,
                    changeAbsorbedAsFee = 0L,
                    inputCount = sortedInputs.size,
                    outputCount = 1,
                )
            } else {
                val outRecip = TxOutput(recipientVersion, recipientHash.copyOf(), amount)
                var bestTwo: Triple<Int, Long, Long>? = null
                if (totalIn > amount) {
                    var chgEst = totalIn - amount
                    for (iter in 0 until 4) {
                        val b2 = exactMsBytes(sortedInputs, listOf(outRecip, TxOutput.v2(msHash, chgEst)))
                        if (b2 > ScrupleConstants.MAX_TX_SIZE) break
                        val fee = maxOf(CoinSelector.checkedMul(b2.toLong(), effRate, "fee overflow"), overrideFee)
                        val target = CoinSelector.checkedAdd(amount, fee, "amount + fee overflow")
                        if (totalIn < target) break
                        val rem = totalIn - target
                        if (rem < ScrupleConstants.DUST_FLOOR) break
                        val actualB = exactMsBytes(sortedInputs, listOf(outRecip, TxOutput.v2(msHash, rem)))
                        if (actualB <= b2) {
                            bestTwo = Triple(actualB, fee, rem)
                            if (actualB == b2) break
                            chgEst = rem
                        } else {
                            break
                        }
                    }
                }
                if (bestTwo != null) {
                    val (exactBytes, fee, chg) = bestTwo
                    return listOf(outRecip, TxOutput.v2(msHash, chg)) to TxBuildPreview(
                        exactBytes = exactBytes,
                        fee = fee,
                        effectiveFeeRate = fee.toDouble() / exactBytes.toDouble(),
                        sendAmount = amount,
                        changeAmount = chg,
                        changeAbsorbedAsFee = 0L,
                        inputCount = sortedInputs.size,
                        outputCount = 2,
                    )
                }
                val b1 = exactMsBytes(sortedInputs, listOf(outRecip))
                require(b1 <= ScrupleConstants.MAX_TX_SIZE) {
                    "transaction size $b1 bytes exceeds MAX_TX_SIZE (${ScrupleConstants.MAX_TX_SIZE})"
                }
                val reqFee = maxOf(CoinSelector.checkedMul(b1.toLong(), effRate, "fee overflow"), overrideFee)
                val target = CoinSelector.checkedAdd(amount, reqFee, "amount + fee overflow")
                require(totalIn >= target) { "insufficient mature multisig funds: have $totalIn, need $target" }
                val totalFee = totalIn - amount
                return listOf(outRecip) to TxBuildPreview(
                    exactBytes = b1,
                    fee = totalFee,
                    effectiveFeeRate = totalFee.toDouble() / b1.toDouble(),
                    sendAmount = amount,
                    changeAmount = 0L,
                    changeAbsorbedAsFee = totalFee - reqFee,
                    inputCount = sortedInputs.size,
                    outputCount = 1,
                )
            }
        }

        owned.sortWith(compareByDescending<Pair<OutPoint, Utxo>> { it.second.output.amount }.thenBy { it.first })

        val (selected, outputs, preview) = if (explicitCoinControl || amount == null) {
            val (outs, prev) = planFor(owned)
            Triple(owned, outs, prev)
        } else {
            val picked = ArrayList<Pair<OutPoint, Utxo>>()
            var totalIn = 0L
            var lastErr: Exception? = null
            var solved: Pair<List<TxOutput>, TxBuildPreview>? = null
            for (item in owned) {
                totalIn = CoinSelector.checkedAdd(totalIn, item.second.output.amount, "input sum overflow")
                picked.add(item)
                require(picked.size <= ScrupleConstants.MAX_TX_IO) {
                    "transaction requires ${picked.size} inputs, exceeding MAX_TX_IO (${ScrupleConstants.MAX_TX_IO})"
                }
                if (totalIn >= amount) {
                    try {
                        solved = planFor(picked)
                        break
                    } catch (e: IllegalArgumentException) {
                        if (e.message?.contains("insufficient") == true) lastErr = e else throw e
                    }
                }
            }
            val (outs, prev) = solved ?: throw (lastErr ?: IllegalArgumentException(
                "insufficient mature multisig funds: have $totalIn, need at least $amount plus fee"
            ))
            Triple(picked, outs, prev)
        }

        val partial = newCustom(selected, outputs, listOf(descriptor))
        return partial to preview
    }

    /**
     * Propose a canonical spend across one or more rotating `xsl2:` addresses of a multisig vault,
     * routing change `>= DUST_FLOOR` to a fresh unused odd [changeAddrHash] and attaching only
     * the [MultisigConfig] descriptors actually referenced by the selected inputs.
     */
    fun proposeMultiWithFeeRate(
        descriptorsByHashHex: Map<String, MultisigConfig>,
        changeAddrHash: ByteArray,
        spendable: List<Pair<OutPoint, Utxo>>,
        recipientVersion: Int,
        recipientHash: ByteArray,
        amount: Long?,
        feeRateGrainsPerByte: Long,
        feeOverride: Long? = null,
        explicitCoinControl: Boolean = false,
    ): Pair<PartialTx, TxBuildPreview> {
        require(descriptorsByHashHex.isNotEmpty()) { "no multisig descriptors supplied for vault spend" }
        require(changeAddrHash.size == ScrupleConstants.HASH_LEN) { "changeAddrHash must be 32 bytes" }
        require(ScrupleConstants.isSupportedAddrVersion(recipientVersion)) {
            "unsupported recipient address version $recipientVersion"
        }
        if (amount != null) {
            require(amount >= ScrupleConstants.DUST_FLOOR) {
                "send amount $amount is below dust floor ${ScrupleConstants.DUST_FLOOR}"
            }
        }

        val normalizedDescs = HashMap<String, MultisigConfig>(descriptorsByHashHex.size)
        for ((hexKey, desc) in descriptorsByHashHex) {
            desc.validate()
            val expectedHex = HexCodec.encode(desc.addrHash()).lowercase()
            require(hexKey.trim().lowercase() == expectedHex) {
                "descriptor map key does not match descriptor addr_hash"
            }
            normalizedDescs[expectedHex] = desc
        }

        val seenOps = HashSet<OutPoint>()
        val owned = ArrayList<Pair<OutPoint, Utxo>>()
        for ((op, u) in spendable) {
            if (!seenOps.add(op)) continue
            if (u.output.addrVersion == ScrupleConstants.ADDR_VERSION_MULTISIG_SQISIGN_L1 &&
                u.output.amount > 0L &&
                HexCodec.encode(u.output.addrHash).lowercase() in normalizedDescs
            ) {
                owned.add(op to u)
            }
        }
        require(owned.isNotEmpty()) { "no mature multisig UTXOs available" }

        val effRate = feeRateGrainsPerByte.coerceAtLeast(ScrupleConstants.MIN_RELAY_FEE_PER_BYTE)
        val overrideFee = feeOverride ?: 0L

        fun exactMsBytes(sel: List<Pair<OutPoint, Utxo>>, sortedInputs: List<OutPoint>, outputs: List<TxOutput>): Int {
            val uniqueAddrs = LinkedHashSet<String>()
            for ((_, u) in sel) uniqueAddrs.add(HexCodec.encode(u.output.addrHash).lowercase())
            val authLen = uniqueAddrs.sumOf { normalizedDescs[it]!!.authEncodedLen() }
            val enc = BinaryEncoder(256)
            enc.writeU8(0)
            enc.writeVarint(sortedInputs.size)
            for (inp in sortedInputs) ProtocolCodec.encodeOutPoint(inp, enc)
            enc.writeVarint(outputs.size)
            for (out in outputs) ProtocolCodec.encodeOutput(out, enc)
            enc.writeVarint(uniqueAddrs.size)
            return enc.size() + authLen
        }

        fun planFor(sel: List<Pair<OutPoint, Utxo>>): Pair<List<TxOutput>, TxBuildPreview> {
            require(sel.size <= ScrupleConstants.MAX_TX_IO) {
                "transaction requires ${sel.size} inputs, exceeding MAX_TX_IO (${ScrupleConstants.MAX_TX_IO})"
            }
            val sortedInputs = sel.map { it.first }.sorted()
            var totalIn = 0L
            for ((_, u) in sel) totalIn = CoinSelector.checkedAdd(totalIn, u.output.amount, "input sum overflow")

            if (amount == null) {
                var sendEst = totalIn
                var best: Triple<Int, Long, Long>? = null
                repeat(4) {
                    val b = exactMsBytes(sel, sortedInputs, listOf(TxOutput(recipientVersion, recipientHash, sendEst)))
                    require(b <= ScrupleConstants.MAX_TX_SIZE) {
                        "transaction size $b bytes exceeds MAX_TX_SIZE (${ScrupleConstants.MAX_TX_SIZE})"
                    }
                    val fee = maxOf(CoinSelector.checkedMul(b.toLong(), effRate, "fee overflow"), overrideFee)
                    require(totalIn > fee) { "insufficient multisig funds for send-max fee: have $totalIn, fee $fee" }
                    val candSend = totalIn - fee
                    val actualB = exactMsBytes(sel, sortedInputs, listOf(TxOutput(recipientVersion, recipientHash, candSend)))
                    if (actualB <= b) {
                        best = Triple(actualB, fee, candSend)
                        if (actualB == b) return@repeat
                        sendEst = candSend
                    } else {
                        return@repeat
                    }
                }
                val (exactBytes, fee, sendAmount) = best!!
                require(sendAmount >= ScrupleConstants.DUST_FLOOR) {
                    "send-max amount $sendAmount after fee $fee is below dust floor ${ScrupleConstants.DUST_FLOOR}"
                }
                return listOf(TxOutput(recipientVersion, recipientHash.copyOf(), sendAmount)) to TxBuildPreview(
                    exactBytes = exactBytes,
                    fee = fee,
                    effectiveFeeRate = fee.toDouble() / exactBytes.toDouble(),
                    sendAmount = sendAmount,
                    changeAmount = 0L,
                    changeAbsorbedAsFee = 0L,
                    inputCount = sortedInputs.size,
                    outputCount = 1,
                )
            } else {
                val outRecip = TxOutput(recipientVersion, recipientHash.copyOf(), amount)
                var bestTwo: Triple<Int, Long, Long>? = null
                if (totalIn > amount) {
                    var chgEst = totalIn - amount
                    for (iter in 0 until 4) {
                        val b2 = exactMsBytes(sel, sortedInputs, listOf(outRecip, TxOutput.v2(changeAddrHash, chgEst)))
                        if (b2 > ScrupleConstants.MAX_TX_SIZE) break
                        val fee = maxOf(CoinSelector.checkedMul(b2.toLong(), effRate, "fee overflow"), overrideFee)
                        val target = CoinSelector.checkedAdd(amount, fee, "amount + fee overflow")
                        if (totalIn < target) break
                        val rem = totalIn - target
                        if (rem < ScrupleConstants.DUST_FLOOR) break
                        val actualB = exactMsBytes(sel, sortedInputs, listOf(outRecip, TxOutput.v2(changeAddrHash, rem)))
                        if (actualB <= b2) {
                            bestTwo = Triple(actualB, fee, rem)
                            if (actualB == b2) break
                            chgEst = rem
                        } else {
                            break
                        }
                    }
                }
                if (bestTwo != null) {
                    val (exactBytes, fee, chg) = bestTwo
                    return listOf(outRecip, TxOutput.v2(changeAddrHash.copyOf(), chg)) to TxBuildPreview(
                        exactBytes = exactBytes,
                        fee = fee,
                        effectiveFeeRate = fee.toDouble() / exactBytes.toDouble(),
                        sendAmount = amount,
                        changeAmount = chg,
                        changeAbsorbedAsFee = 0L,
                        inputCount = sortedInputs.size,
                        outputCount = 2,
                    )
                }
                val b1 = exactMsBytes(sel, sortedInputs, listOf(outRecip))
                require(b1 <= ScrupleConstants.MAX_TX_SIZE) {
                    "transaction size $b1 bytes exceeds MAX_TX_SIZE (${ScrupleConstants.MAX_TX_SIZE})"
                }
                val reqFee = maxOf(CoinSelector.checkedMul(b1.toLong(), effRate, "fee overflow"), overrideFee)
                val target = CoinSelector.checkedAdd(amount, reqFee, "amount + fee overflow")
                require(totalIn >= target) { "insufficient mature multisig funds: have $totalIn, need $target" }
                val totalFee = totalIn - amount
                return listOf(outRecip) to TxBuildPreview(
                    exactBytes = b1,
                    fee = totalFee,
                    effectiveFeeRate = totalFee.toDouble() / b1.toDouble(),
                    sendAmount = amount,
                    changeAmount = 0L,
                    changeAbsorbedAsFee = totalFee - reqFee,
                    inputCount = sortedInputs.size,
                    outputCount = 1,
                )
            }
        }

        owned.sortWith(compareByDescending<Pair<OutPoint, Utxo>> { it.second.output.amount }.thenBy { it.first })
        val (selected, outputs, preview) = if (explicitCoinControl || amount == null) {
            val (outs, prev) = planFor(owned)
            Triple(owned, outs, prev)
        } else {
            val picked = ArrayList<Pair<OutPoint, Utxo>>()
            var totalIn = 0L
            var lastErr: Exception? = null
            var solved: Pair<List<TxOutput>, TxBuildPreview>? = null
            for (item in owned) {
                totalIn = CoinSelector.checkedAdd(totalIn, item.second.output.amount, "input sum overflow")
                picked.add(item)
                require(picked.size <= ScrupleConstants.MAX_TX_IO) {
                    "transaction requires ${picked.size} inputs, exceeding MAX_TX_IO (${ScrupleConstants.MAX_TX_IO})"
                }
                if (totalIn >= amount) {
                    try {
                        solved = planFor(picked)
                        break
                    } catch (e: IllegalArgumentException) {
                        if (e.message?.contains("insufficient") == true) lastErr = e else throw e
                    }
                }
            }
            val (outs, prev) = solved ?: throw (lastErr ?: IllegalArgumentException(
                "insufficient mature multisig funds: have $totalIn, need at least $amount plus fee"
            ))
            Triple(picked, outs, prev)
        }

        val usedDescs = LinkedHashMap<String, MultisigConfig>()
        for ((_, u) in selected) {
            val hHex = HexCodec.encode(u.output.addrHash).lowercase()
            normalizedDescs[hHex]?.let { usedDescs[hHex] = it }
        }
        val partial = newCustom(selected, outputs, usedDescs.values.toList())
        return partial to preview
    }

    /**
     * Offline-sign [partial] with every matching key in [wallet] (both `xsl1:` and `xsl2:` cosigners).
     * Replaces stale/invalid entries for the same `(addrHash, pubkey)`; returns `(updatedPartial, addedCount)`.
     */
    fun signWithWallet(
        partial: PartialTx,
        wallet: WalletData,
        backend: SqisignBackend = NativeSqisignBackend,
    ): Pair<PartialTx, Int> {
        val sh = sighash(partial)
        val pkMap = HashMap<String, KeyRecord>()
        val addrMap = HashMap<String, KeyRecord>()
        for (k in wallet.keys) {
            pkMap[k.pubkeyHex.lowercase()] = k
            addrMap[k.addrHashHex.lowercase()] = k
        }
        val descMap = HashMap<String, MultisigConfig>()
        for (d in partial.multisigDescriptors) {
            d.validate()
            descMap[HexCodec.encode(d.addrHash())] = d
        }
        // Build on-the-fly lookup `(pubkeyHex -> (account, index))` across saved rotating multisig
        // vaults belonging to this HD wallet so we never need to persist 500+ secret keys on disk.
        val masterSeed = wallet.masterSeedHex?.let { runCatching { HexCodec.decodeStrict(it.trim()) }.getOrNull() }
            ?.takeIf { it.size == 64 }
        val vaultHdLookup = HashMap<String, Pair<Long, Long>>()
        if (masterSeed != null) {
            for (vault in wallet.multisigVaults) {
                if (!vault.isRotating()) continue
                val myPk0Hex = if (vault.account == 0L) {
                    pkMap.keys.firstOrNull { localPkHex ->
                        vault.cosigners.any { it.pubkeyHex.equals(localPkHex, ignoreCase = true) }
                    } ?: HexCodec.encode(ScrupleHd.deriveMultisigPubkey(masterSeed, 0L, 0L, backend))
                } else {
                    HexCodec.encode(ScrupleHd.deriveMultisigPubkey(masterSeed, vault.account, 0L, backend))
                }
                for (c in vault.cosigners) {
                    if (c.pubkeyHex.equals(myPk0Hex, ignoreCase = true)) {
                        val pool = runCatching { c.decodePubkeyPool() }.getOrDefault(emptyList())
                        for (idx in pool.indices) {
                            val hex = HexCodec.encode(pool[idx]).lowercase()
                            if (hex !in pkMap) {
                                vaultHdLookup[hex] = vault.account to idx.toLong()
                            }
                        }
                    }
                }
            }
        }
        val required = TreeSet<AddrKey>()
        for (inp in partial.spentInputs) {
            required.add(AddrKey(inp.utxo.output.addrVersion, inp.utxo.output.addrHash))
        }

        val sigs = partial.signatures.toMutableList()
        var added = 0
        try {
            for (key in required) {
                val addrHex = HexCodec.encode(key.hash)
                if (key.version == ScrupleConstants.ADDR_VERSION_SQISIGN_L1) {
                    val rec = addrMap[addrHex] ?: continue
                    val pk = rec.pubkeyBytes()
                    if (!hasValidPartialSig(sigs, key.hash, pk, sh, backend)) {
                        val pkHex = HexCodec.encode(pk)
                        sigs.removeAll {
                            it.addrHashHex.trim().equals(addrHex, ignoreCase = true) &&
                                it.pubkeyHex.trim().equals(pkHex, ignoreCase = true)
                        }
                        val sk = rec.secretKeyBytes()
                        val sig = try {
                            backend.sign(sk, sh)
                        } finally {
                            Arrays.fill(sk, 0)
                        }
                        sigs.add(PartialSig(addrHex, pkHex, HexCodec.encode(sig)))
                        added++
                    }
                } else if (key.version == ScrupleConstants.ADDR_VERSION_MULTISIG_SQISIGN_L1) {
                    val desc = descMap[addrHex] ?: continue
                    for (pk in desc.pubkeys) {
                        val pkHex = HexCodec.encode(pk).lowercase()
                        val rec = pkMap[pkHex]
                        if (rec != null) {
                            if (!hasValidPartialSig(sigs, key.hash, pk, sh, backend)) {
                                sigs.removeAll {
                                    it.addrHashHex.trim().equals(addrHex, ignoreCase = true) &&
                                        it.pubkeyHex.trim().equals(pkHex, ignoreCase = true)
                                }
                                val sk = rec.secretKeyBytes()
                                val sig = try {
                                    backend.sign(sk, sh)
                                } finally {
                                    Arrays.fill(sk, 0)
                                }
                                sigs.add(PartialSig(addrHex, pkHex, HexCodec.encode(sig)))
                                added++
                            }
                        } else if (masterSeed != null) {
                            val hdPath = vaultHdLookup[pkHex] ?: continue
                            if (!hasValidPartialSig(sigs, key.hash, pk, sh, backend)) {
                                val (derivedPk, sk) = ScrupleHd.deriveMultisigKeypair(
                                    masterSeed,
                                    hdPath.first,
                                    hdPath.second,
                                    backend,
                                )
                                try {
                                    if (derivedPk.contentEquals(pk)) {
                                        sigs.removeAll {
                                            it.addrHashHex.trim().equals(addrHex, ignoreCase = true) &&
                                                it.pubkeyHex.trim().equals(pkHex, ignoreCase = true)
                                        }
                                        val sig = backend.sign(sk, sh)
                                        sigs.add(PartialSig(addrHex, pkHex, HexCodec.encode(sig)))
                                        added++
                                    }
                                } finally {
                                    Arrays.fill(sk, 0)
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            masterSeed?.let { Arrays.fill(it, 0) }
        }
        return partial.copy(signatures = sigs) to added
    }

    /**
     * Emergency volatile-RAM cosigning using a 24-word Paper Backup phrase. Re-derives only the
     * exact needed `sk_k` key(s) for [partial], signs, and immediately zeroizes seed & secret keys.
     */
    fun signWithEphemeralMnemonic(
        partial: PartialTx,
        phrase: String,
        vault: SavedMultisigVault,
        backend: SqisignBackend = NativeSqisignBackend,
    ): Pair<PartialTx, Int> {
        val normalizedVault = vault.validatedNormalized()
        val sh = sighash(partial)
        val normalizedPhrase = Bip39.validateAndNormalize(phrase)
        val seed = Bip39.toSeed(normalizedPhrase, "")
        try {
            val pk0 = ScrupleHd.deriveMultisigPubkey(seed, normalizedVault.account, 0L, backend)
            val pk0Hex = HexCodec.encode(pk0).lowercase()
            val cosigner = normalizedVault.cosigners.firstOrNull {
                it.pubkeyHex.equals(pk0Hex, ignoreCase = true)
            } ?: throw IllegalArgumentException(
                "That recovery phrase does not match any cosigner key in this vault."
            )
            val pool = cosigner.decodePubkeyPool()
            val pkToIndex = HashMap<String, Int>(pool.size)
            for (i in pool.indices) pkToIndex[HexCodec.encode(pool[i]).lowercase()] = i

            val descMap = HashMap<String, MultisigConfig>()
            for (d in partial.multisigDescriptors) {
                d.validate()
                descMap[HexCodec.encode(d.addrHash()).lowercase()] = d
            }
            val required = LinkedHashSet<String>()
            for (inp in partial.spentInputs) {
                if (inp.utxo.output.addrVersion == ScrupleConstants.ADDR_VERSION_MULTISIG_SQISIGN_L1) {
                    required.add(HexCodec.encode(inp.utxo.output.addrHash).lowercase())
                }
            }

            val sigs = partial.signatures.toMutableList()
            var added = 0
            for (addrHex in required) {
                val desc = descMap[addrHex] ?: continue
                val addrBytes = HexCodec.decodeStrict(addrHex)
                for (pk in desc.pubkeys) {
                    val pkHex = HexCodec.encode(pk).lowercase()
                    val idx = pkToIndex[pkHex] ?: continue
                    if (!hasValidPartialSig(sigs, addrBytes, pk, sh, backend)) {
                        val (derivedPk, sk) = ScrupleHd.deriveMultisigKeypair(
                            seed,
                            normalizedVault.account,
                            idx.toLong(),
                            backend,
                        )
                        try {
                            require(derivedPk.contentEquals(pk)) {
                                "derived key at index $idx did not match vault pool pubkey"
                            }
                            sigs.removeAll {
                                it.addrHashHex.trim().equals(addrHex, ignoreCase = true) &&
                                    it.pubkeyHex.trim().equals(pkHex, ignoreCase = true)
                            }
                            val sig = backend.sign(sk, sh)
                            sigs.add(PartialSig(addrHex, pkHex, HexCodec.encode(sig)))
                            added++
                        } finally {
                            Arrays.fill(sk, 0)
                        }
                    }
                }
            }
            return partial.copy(signatures = sigs) to added
        } finally {
            Arrays.fill(seed, 0)
        }
    }

    /**
     * Recover a complete rotating (or legacy single-address) [SavedMultisigVault] purely from all
     * `N` BIP-39 cosigner seed phrases (zero backup config file needed). Immediately zeroizes all
     * master seeds before returning `(vault, highestUsedIndex, usedAddressCount)`.
     */
    suspend fun recoverVaultFromMnemonics(
        name: String,
        threshold: Int,
        account: Long,
        cosignerPhrases: List<Triple<String, CosignerRole, String>>,
        minPoolSize: Int = VaultCosigner.DEFAULT_VAULT_POOL_SIZE,
        gapLimit: Int = VaultCosigner.DEFAULT_VAULT_GAP_LIMIT,
        backend: SqisignBackend = NativeSqisignBackend,
        findUsedHashHexes: suspend (List<String>) -> Set<String>,
    ): Triple<SavedMultisigVault, Int?, Int> {
        require(cosignerPhrases.isNotEmpty() && cosignerPhrases.size <= ScrupleConstants.MAX_MULTISIG_KEYS) {
            "cosigner count ${cosignerPhrases.size} out of range 1..=${ScrupleConstants.MAX_MULTISIG_KEYS}"
        }
        require(threshold in 1..cosignerPhrases.size) {
            "threshold $threshold out of range 1..=${cosignerPhrases.size}"
        }

        val seeds = ArrayList<Triple<String, CosignerRole, ByteArray>>(cosignerPhrases.size)
        try {
            for ((idx, entry) in cosignerPhrases.withIndex()) {
                val norm = try {
                    Bip39.validateAndNormalize(entry.third)
                } catch (e: Exception) {
                    throw IllegalArgumentException("Cosigner #${idx + 1} seed phrase is invalid: ${e.message}", e)
                }
                seeds.add(Triple(entry.first, entry.second, Bip39.toSeed(norm, "")))
            }

            val initialBatch = minPoolSize.coerceIn(1, VaultCosigner.MAX_VAULT_POOL_SIZE)
            val stepBatch = VaultCosigner.DEFAULT_VAULT_POOL_SIZE.coerceAtMost(VaultCosigner.MAX_VAULT_POOL_SIZE)
            val gapSpan = (gapLimit * 2).coerceAtLeast(2)

            val pools = List(seeds.size) { ArrayList<ByteArray>() }
            val allUsed = HashSet<String>()
            var highestUsed: Int? = null
            var derivedSoFar = 0

            while (true) {
                val batchLen = if (derivedSoFar == 0) {
                    initialBatch
                } else {
                    stepBatch.coerceAtMost(VaultCosigner.MAX_VAULT_POOL_SIZE - derivedSoFar)
                }
                if (batchLen <= 0) break

                for (i in seeds.indices) {
                    val chunk = ScrupleHd.deriveMultisigPubkeyPool(
                        masterSeed64 = seeds[i].third,
                        account = account,
                        startIndex = derivedSoFar.toLong(),
                        count = batchLen,
                        backend = backend,
                    )
                    pools[i].addAll(chunk)
                }

                if (derivedSoFar == 0) {
                    val pk0s = pools.map { HexCodec.encode(it[0]).lowercase() }
                    require(pk0s.distinct().size == pk0s.size) {
                        "Duplicate cosigner seed phrases detected — each cosigner must have a distinct 24-word phrase"
                    }
                }

                val batchHashes = ArrayList<String>(batchLen)
                for (offset in 0 until batchLen) {
                    val idx = derivedSoFar + offset
                    val cfg = MultisigConfig.create(threshold, pools.map { it[idx] })
                    batchHashes.add(HexCodec.encode(cfg.addrHash()).lowercase())
                }
                val found = findUsedHashHexes(batchHashes)
                for (offset in batchHashes.indices) {
                    val h = batchHashes[offset]
                    if (h in found) {
                        allUsed.add(h)
                        val idx = derivedSoFar + offset
                        highestUsed = maxOf(highestUsed ?: idx, idx)
                    }
                }
                derivedSoFar += batchLen
                val needMore = highestUsed != null && (highestUsed + gapSpan >= derivedSoFar)
                if (!needMore || derivedSoFar >= VaultCosigner.MAX_VAULT_POOL_SIZE) break
            }

            val cosigners = seeds.indices.map { i ->
                val pool = pools[i]
                VaultCosigner(
                    label = seeds[i].first,
                    role = seeds[i].second,
                    pubkeyHex = HexCodec.encode(pool[0]),
                    pubkeyPoolB64 = if (pool.size > 1) VaultCosigner.packPubkeyPoolB64(pool) else null,
                )
            }
            val baseVault = SavedMultisigVault.create(
                name = name,
                threshold = threshold,
                cosigners = cosigners,
                account = account,
            )
            val nextRecv = baseVault.nextUnusedReceiveIndex(allUsed).toLong()
            val nextChg = baseVault.nextUnusedChangeIndex(allUsed).toLong()
            val finalVault = baseVault.copy(
                nextReceiveIndex = nextRecv,
                nextChangeIndex = nextChg,
            )
            return Triple(finalVault, highestUsed, allUsed.size)
        } finally {
            for ((_, _, seed) in seeds) Arrays.fill(seed, 0)
        }
    }

    /** Merge valid signatures from [other] into [target] for the identical unsigned tx. */
    fun mergeSignatures(
        target: PartialTx,
        other: PartialTx,
        backend: SqisignBackend = NativeSqisignBackend,
    ): Pair<PartialTx, Int> {
        val sh = sighash(target)
        val otherSh = sighash(other)
        require(sh.contentEquals(otherSh) && target.txid().contentEquals(other.txid())) {
            "cannot merge signatures from a different PartialTx"
        }
        val sigs = target.signatures.toMutableList()
        var added = 0
        for (ps in other.signatures) {
            val (ah, pk, sig) = decodePartialSig(ps) ?: continue
            if (!backend.verify(pk, sh, sig)) continue
            if (hasValidPartialSig(sigs, ah, pk, sh, backend)) continue
            val addrHex = HexCodec.encode(ah)
            val pkHex = HexCodec.encode(pk)
            sigs.removeAll {
                it.addrHashHex.trim().equals(addrHex, ignoreCase = true) &&
                    it.pubkeyHex.trim().equals(pkHex, ignoreCase = true)
            }
            sigs.add(ps)
            added++
        }
        return target.copy(signatures = sigs) to added
    }

    fun signatureProgress(
        partial: PartialTx,
        backend: SqisignBackend = NativeSqisignBackend,
    ): List<MultisigSignatureProgress> {
        val sh = sighash(partial)
        val descMap = HashMap<String, MultisigConfig>()
        for (d in partial.multisigDescriptors) {
            d.validate()
            descMap[HexCodec.encode(d.addrHash())] = d
        }
        val required = TreeSet<AddrKey>()
        for (inp in partial.spentInputs) {
            required.add(AddrKey(inp.utxo.output.addrVersion, inp.utxo.output.addrHash))
        }
        val parsedSigs = partial.signatures.mapNotNull(::decodePartialSig)
        return required.map { key ->
            val addrStr = AddressCodec.formatLegacy(key.version, key.hash)
            if (key.version == ScrupleConstants.ADDR_VERSION_MULTISIG_SQISIGN_L1) {
                val desc = descMap[HexCodec.encode(key.hash)]
                val validIdxs = HashSet<Int>()
                val needed = if (desc != null) {
                    for ((ah, pk, sig) in parsedSigs) {
                        if (!ah.contentEquals(key.hash)) continue
                        val pos = desc.pubkeys.indexOfFirst { it.contentEquals(pk) }
                        if (pos >= 0 && pos !in validIdxs && backend.verify(pk, sh, sig)) {
                            validIdxs.add(pos)
                        }
                    }
                    desc.threshold
                } else {
                    0
                }
                MultisigSignatureProgress(addrStr, validIdxs.size, needed)
            } else {
                val hasValid = parsedSigs.any { (ah, pk, sig) ->
                    ah.contentEquals(key.hash) &&
                        AddressCodec.addressHashFromPubkey(pk).contentEquals(key.hash) &&
                        backend.verify(pk, sh, sig)
                }
                MultisigSignatureProgress(addrStr, if (hasValid) 1 else 0, 1)
            }
        }
    }

    /**
     * Verify collected signatures and assemble the canonical broadcast-ready [Transaction].
     * Skips malformed/stale entries whenever threshold distinct valid signatures exist.
     */
    fun finalize(
        partial: PartialTx,
        backend: SqisignBackend = NativeSqisignBackend,
    ): Transaction {
        val sh = sighash(partial)
        val required = TreeSet<AddrKey>()
        for (inp in partial.spentInputs) {
            required.add(AddrKey(inp.utxo.output.addrVersion, inp.utxo.output.addrHash))
        }
        val descMap = HashMap<String, MultisigConfig>()
        for (d in partial.multisigDescriptors) {
            d.validate()
            descMap[HexCodec.encode(d.addrHash())] = d
        }
        val parsedSigs = partial.signatures.mapNotNull(::decodePartialSig)
        val auth = ArrayList<TxAuth>(required.size)

        for (key in required) {
            if (key.version == ScrupleConstants.ADDR_VERSION_SQISIGN_L1) {
                val match = parsedSigs.firstOrNull { (ah, pk, sig) ->
                    ah.contentEquals(key.hash) &&
                        AddressCodec.addressHashFromPubkey(pk).contentEquals(key.hash) &&
                        backend.verify(pk, sh, sig)
                } ?: throw IllegalStateException(
                    "missing valid signature for ${AddressCodec.formatLegacy(key.version, key.hash)}"
                )
                auth.add(TxAuth.SingleSig(match.second, match.third))
            } else {
                val desc = descMap[HexCodec.encode(key.hash)] ?: throw IllegalStateException(
                    "missing multisig descriptor for ${AddressCodec.formatLegacy(key.version, key.hash)}"
                )
                val validByIdx = TreeMap<Int, ByteArray>()
                for ((ah, pk, sig) in parsedSigs) {
                    if (!ah.contentEquals(key.hash)) continue
                    val pos = desc.pubkeys.indexOfFirst { it.contentEquals(pk) }
                    if (pos >= 0 && !validByIdx.containsKey(pos) && backend.verify(pk, sh, sig)) {
                        validByIdx[pos] = sig
                    }
                }
                if (validByIdx.size < desc.threshold) {
                    throw IllegalStateException(
                        "insufficient valid multisig signatures for ${AddressCodec.formatLegacy(key.version, key.hash)}: " +
                            "have ${validByIdx.size}, need ${desc.threshold}"
                    )
                }
                val chosenSigs = validByIdx.entries.take(desc.threshold).map { IndexedSig(it.key, it.value) }
                auth.add(TxAuth.Multisig(desc.threshold, desc.pubkeys, chosenSigs))
            }
        }

        val tx = partial.unsignedTx().copy(auth = auth)
        val txBytes = tx.toBytes().size
        require(txBytes <= ScrupleConstants.MAX_TX_SIZE) {
            "finalized transaction size $txBytes bytes exceeds MAX_TX_SIZE (${ScrupleConstants.MAX_TX_SIZE})"
        }
        return tx
    }

    private fun decodePartialSig(ps: PartialSig): Triple<ByteArray, ByteArray, ByteArray>? {
        val ah = runCatching { HexCodec.decodeStrict(ps.addrHashHex.trim()) }.getOrNull() ?: return null
        val pk = runCatching { HexCodec.decodeStrict(ps.pubkeyHex.trim()) }.getOrNull() ?: return null
        val sig = runCatching { HexCodec.decodeStrict(ps.sigHex.trim()) }.getOrNull() ?: return null
        if (ah.size != ScrupleConstants.HASH_LEN || pk.size != ScrupleConstants.PK_LEN || sig.size != ScrupleConstants.SIG_LEN) {
            return null
        }
        return Triple(ah, pk, sig)
    }

    private fun hasValidPartialSig(
        signatures: List<PartialSig>,
        expectedAddrHash: ByteArray,
        expectedPk: ByteArray,
        sighash: ByteArray,
        backend: SqisignBackend,
    ): Boolean {
        for (ps in signatures) {
            val (ah, pk, sig) = decodePartialSig(ps) ?: continue
            if (ah.contentEquals(expectedAddrHash) && pk.contentEquals(expectedPk) && backend.verify(pk, sighash, sig)) {
                return true
            }
        }
        return false
    }
}
