package com.scruple.wallet.ecash

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Abstraction over the native SIP-0002 `scruple-cash-wallet` Rust SDK, enabling
 * deterministic unit & Compose UI tests without loading native libraries under Robolectric.
 */
interface EcashBackend {
    val isAvailable: Boolean

    fun openOrInit(
        walletDir: String,
        network: String,
        mnemonic: String?,
        passphrase: String?,
        defaultSoftCapGrains: Long = EcashConstants.DEFAULT_SOFT_BALANCE_CAP_GRAINS,
    ): EcashSnapshotDto

    fun close()

    fun getSnapshot(): EcashSnapshotDto

    fun rekeyPassphrase(walletDir: String, oldPassphrase: String?, newPassphrase: String?)

    fun joinFederation(urls: List<String>, softCapGrains: Long? = null): EcashJoinResultDto

    fun removeFederation(fedIdHex: String): EcashSnapshotDto

    fun setSoftBalanceCap(fedIdHex: String, capGrains: Long): EcashSnapshotDto

    fun syncFederation(fedIdHex: String): EcashSyncFederationResultDto

    fun mintQuote(fedIdHex: String, amountGrains: Long): EcashMintQuoteResultDto

    fun pollMintQuote(fedIdHex: String, quoteId: String): EcashMintQuoteResultDto

    fun mintClaim(fedIdHex: String, quoteId: String): EcashMintClaimResultDto

    fun send(fedIdHex: String, amountGrains: Long, memo: String): EcashSendResultDto

    fun receive(tokenStr: String): EcashReceiveResultDto

    fun melt(
        fedIdHex: String,
        address: String,
        amountGrains: Long,
        speed: EcashMeltSpeed,
        useRefundNote: Boolean,
    ): EcashMeltSubmitResultDto

    fun pollMelt(fedIdHex: String, quoteId: String): EcashMeltPollResultDto

    fun restoreFederation(
        fedIdHex: String,
        gapLimit: Int = EcashConstants.DEFAULT_RESTORE_GAP_LIMIT,
    ): EcashRestoreResultDto

    fun migrateRetiredNotes(fedIdHex: String): EcashMigrateResultDto

    fun decodeTokenPreview(tokenStr: String): EcashTokenPreviewDto

    fun recoverPending(): EcashRecoverPendingResultDto

    fun reclaimSentToken(sentId: String): EcashReclaimResultDto

    fun dismissSentToken(sentId: String): EcashSnapshotDto

    fun exportMnemonic(): String

    fun openOrInitSubSeed(
        walletDir: String,
        network: String,
        subSeedToken: String,
        passphrase: String?,
        defaultSoftCapGrains: Long = EcashConstants.DEFAULT_SOFT_BALANCE_CAP_GRAINS,
    ): EcashSnapshotDto = throw UnsupportedOperationException("openOrInitSubSeed not implemented")

    fun confirmNextSubSeedIndex(minNextIndex: Int): EcashSnapshotDto =
        throw UnsupportedOperationException("confirmNextSubSeedIndex not implemented")

    fun provisionNextSubSeed(label: String? = null): EcashProvisionSubSeedResultDto =
        throw UnsupportedOperationException("provisionNextSubSeed not implemented")

    fun deriveSubSeedToken(subseedIndex: Int): EcashProvisionSubSeedResultDto =
        throw UnsupportedOperationException("deriveSubSeedToken not implemented")

    fun setSubSeedStatus(subseedIndex: Int, status: String, label: String? = null): EcashSnapshotDto =
        throw UnsupportedOperationException("setSubSeedStatus not implemented")

    fun sendP2pk(
        fedIdHex: String,
        amountGrains: Long,
        receiverPkHex: String,
        locktimeOffsetSecs: Long,
        memo: String,
    ): EcashSendResultDto = throw UnsupportedOperationException("sendP2pk not implemented")

    fun sendHtlc(
        fedIdHex: String,
        amountGrains: Long,
        hashAlg: EcashHtlcHashAlg,
        digestHex: String,
        receiverPkHex: String,
        locktimeOffsetSecs: Long,
        memo: String,
    ): EcashSendResultDto = throw UnsupportedOperationException("sendHtlc not implemented")

    fun receiveHtlcClaim(tokenStr: String, preimageHex: String): EcashReceiveResultDto =
        throw UnsupportedOperationException("receiveHtlcClaim not implemented")

    fun receiveHtlcRefund(tokenStr: String): EcashReceiveResultDto =
        throw UnsupportedOperationException("receiveHtlcRefund not implemented")

    fun checkHtlcPreimage(tokenStr: String): EcashHtlcPreimageStatusDto =
        throw UnsupportedOperationException("checkHtlcPreimage not implemented")

    fun checkSentHtlcPreimage(sentId: String): EcashHtlcPreimageStatusDto =
        throw UnsupportedOperationException("checkSentHtlcPreimage not implemented")

    fun prepareReceiveSecrets(
        fedIdHex: String,
        targetCount: Int,
        preparedDir: String,
        network: String,
    ): EcashPreparedReceiveStatusDto =
        throw UnsupportedOperationException("prepareReceiveSecrets not implemented")

    fun getPreparedReceiveStatus(
        preparedDir: String,
        network: String,
        fedIdHex: String? = null,
    ): EcashPreparedReceiveStatusDto = EcashPreparedReceiveStatusDto(network = network)

    fun receivePrepared(
        preparedDir: String,
        network: String,
        tokenStr: String,
    ): EcashPreparedReceiveResultDto =
        throw UnsupportedOperationException("receivePrepared not implemented")

    fun recoverPreparedPending(
        preparedDir: String,
        network: String,
        fedIdHex: String? = null,
    ): EcashPreparedReceiveStatusDto = EcashPreparedReceiveStatusDto(network = network)

    fun absorbPreparedReceipts(
        preparedDir: String,
        network: String,
    ): EcashAbsorbPreparedResultDto =
        throw UnsupportedOperationException("absorbPreparedReceipts not implemented")
}

object NativeEcashBackend : EcashBackend {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    override val isAvailable: Boolean
        get() = EcashNative.isAvailable()

    override fun openOrInit(
        walletDir: String,
        network: String,
        mnemonic: String?,
        passphrase: String?,
        defaultSoftCapGrains: Long,
    ): EcashSnapshotDto {
        val raw = EcashNative.openOrInit(walletDir, network, mnemonic, passphrase, defaultSoftCapGrains)
        return json.decodeFromString(raw)
    }

    override fun close() {
        EcashNative.close()
    }

    override fun getSnapshot(): EcashSnapshotDto =
        json.decodeFromString(EcashNative.getSnapshot())

    override fun rekeyPassphrase(walletDir: String, oldPassphrase: String?, newPassphrase: String?) {
        EcashNative.rekeyPassphrase(walletDir, oldPassphrase, newPassphrase)
    }

    override fun joinFederation(urls: List<String>, softCapGrains: Long?): EcashJoinResultDto {
        val urlsJson = json.encodeToString(urls)
        val raw = EcashNative.joinFederation(urlsJson, softCapGrains ?: 0L)
        return json.decodeFromString(raw)
    }

    override fun removeFederation(fedIdHex: String): EcashSnapshotDto =
        json.decodeFromString(EcashNative.removeFederation(fedIdHex))

    override fun setSoftBalanceCap(fedIdHex: String, capGrains: Long): EcashSnapshotDto =
        json.decodeFromString(EcashNative.setSoftBalanceCap(fedIdHex, capGrains))

    override fun syncFederation(fedIdHex: String): EcashSyncFederationResultDto =
        json.decodeFromString(EcashNative.syncFederation(fedIdHex))

    override fun mintQuote(fedIdHex: String, amountGrains: Long): EcashMintQuoteResultDto =
        json.decodeFromString(EcashNative.mintQuote(fedIdHex, amountGrains))

    override fun pollMintQuote(fedIdHex: String, quoteId: String): EcashMintQuoteResultDto =
        json.decodeFromString(EcashNative.pollMintQuote(fedIdHex, quoteId))

    override fun mintClaim(fedIdHex: String, quoteId: String): EcashMintClaimResultDto =
        json.decodeFromString(EcashNative.mintClaim(fedIdHex, quoteId))

    override fun send(fedIdHex: String, amountGrains: Long, memo: String): EcashSendResultDto =
        json.decodeFromString(EcashNative.send(fedIdHex, amountGrains, memo))

    override fun receive(tokenStr: String): EcashReceiveResultDto =
        json.decodeFromString(EcashNative.receive(tokenStr))

    override fun melt(
        fedIdHex: String,
        address: String,
        amountGrains: Long,
        speed: EcashMeltSpeed,
        useRefundNote: Boolean,
    ): EcashMeltSubmitResultDto =
        json.decodeFromString(
            EcashNative.melt(fedIdHex, address, amountGrains, speed.wireValue, useRefundNote),
        )

    override fun pollMelt(fedIdHex: String, quoteId: String): EcashMeltPollResultDto =
        json.decodeFromString(EcashNative.pollMelt(fedIdHex, quoteId))

    override fun restoreFederation(fedIdHex: String, gapLimit: Int): EcashRestoreResultDto =
        json.decodeFromString(EcashNative.restoreFederation(fedIdHex, gapLimit))

    override fun migrateRetiredNotes(fedIdHex: String): EcashMigrateResultDto =
        json.decodeFromString(EcashNative.migrateRetiredNotes(fedIdHex))

    override fun decodeTokenPreview(tokenStr: String): EcashTokenPreviewDto =
        json.decodeFromString(EcashNative.decodeTokenPreview(tokenStr))

    override fun recoverPending(): EcashRecoverPendingResultDto =
        json.decodeFromString(EcashNative.recoverPending())

    override fun reclaimSentToken(sentId: String): EcashReclaimResultDto =
        json.decodeFromString(EcashNative.reclaimSentToken(sentId))

    override fun dismissSentToken(sentId: String): EcashSnapshotDto =
        json.decodeFromString(EcashNative.dismissSentToken(sentId))

    override fun exportMnemonic(): String = EcashNative.exportMnemonic()

    override fun openOrInitSubSeed(
        walletDir: String,
        network: String,
        subSeedToken: String,
        passphrase: String?,
        defaultSoftCapGrains: Long,
    ): EcashSnapshotDto = json.decodeFromString(
        EcashNative.openOrInitSubSeed(walletDir, network, subSeedToken, passphrase, defaultSoftCapGrains),
    )

    override fun confirmNextSubSeedIndex(minNextIndex: Int): EcashSnapshotDto =
        json.decodeFromString(EcashNative.confirmNextSubSeedIndex(minNextIndex))

    override fun provisionNextSubSeed(label: String?): EcashProvisionSubSeedResultDto =
        json.decodeFromString(EcashNative.provisionNextSubSeed(label))

    override fun deriveSubSeedToken(subseedIndex: Int): EcashProvisionSubSeedResultDto =
        json.decodeFromString(EcashNative.deriveSubSeedToken(subseedIndex))

    override fun setSubSeedStatus(subseedIndex: Int, status: String, label: String?): EcashSnapshotDto =
        json.decodeFromString(EcashNative.setSubSeedStatus(subseedIndex, status, label))

    override fun sendP2pk(
        fedIdHex: String,
        amountGrains: Long,
        receiverPkHex: String,
        locktimeOffsetSecs: Long,
        memo: String,
    ): EcashSendResultDto = json.decodeFromString(
        EcashNative.sendP2pk(fedIdHex, amountGrains, receiverPkHex, locktimeOffsetSecs, memo),
    )

    override fun sendHtlc(
        fedIdHex: String,
        amountGrains: Long,
        hashAlg: EcashHtlcHashAlg,
        digestHex: String,
        receiverPkHex: String,
        locktimeOffsetSecs: Long,
        memo: String,
    ): EcashSendResultDto = json.decodeFromString(
        EcashNative.sendHtlc(
            fedIdHex,
            amountGrains,
            hashAlg.wireValue,
            digestHex,
            receiverPkHex,
            locktimeOffsetSecs,
            memo,
        ),
    )

    override fun receiveHtlcClaim(tokenStr: String, preimageHex: String): EcashReceiveResultDto =
        json.decodeFromString(EcashNative.receiveHtlcClaim(tokenStr, preimageHex))

    override fun receiveHtlcRefund(tokenStr: String): EcashReceiveResultDto =
        json.decodeFromString(EcashNative.receiveHtlcRefund(tokenStr))

    override fun checkHtlcPreimage(tokenStr: String): EcashHtlcPreimageStatusDto =
        json.decodeFromString(EcashNative.checkHtlcPreimage(tokenStr))

    override fun checkSentHtlcPreimage(sentId: String): EcashHtlcPreimageStatusDto =
        json.decodeFromString(EcashNative.checkSentHtlcPreimage(sentId))

    override fun prepareReceiveSecrets(
        fedIdHex: String,
        targetCount: Int,
        preparedDir: String,
        network: String,
    ): EcashPreparedReceiveStatusDto = json.decodeFromString(
        EcashNative.prepareReceiveSecrets(fedIdHex, targetCount, preparedDir, network),
    )

    override fun getPreparedReceiveStatus(
        preparedDir: String,
        network: String,
        fedIdHex: String?,
    ): EcashPreparedReceiveStatusDto = json.decodeFromString(
        EcashNative.getPreparedReceiveStatus(preparedDir, network, fedIdHex),
    )

    override fun receivePrepared(
        preparedDir: String,
        network: String,
        tokenStr: String,
    ): EcashPreparedReceiveResultDto = json.decodeFromString(
        EcashNative.receivePrepared(preparedDir, network, tokenStr),
    )

    override fun recoverPreparedPending(
        preparedDir: String,
        network: String,
        fedIdHex: String?,
    ): EcashPreparedReceiveStatusDto = json.decodeFromString(
        EcashNative.recoverPreparedPending(preparedDir, network, fedIdHex),
    )

    override fun absorbPreparedReceipts(
        preparedDir: String,
        network: String,
    ): EcashAbsorbPreparedResultDto = json.decodeFromString(
        EcashNative.absorbPreparedReceipts(preparedDir, network),
    )
}
