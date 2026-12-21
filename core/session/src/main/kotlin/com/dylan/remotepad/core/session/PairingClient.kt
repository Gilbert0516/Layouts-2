package com.dylan.remotepad.core.session

import com.dylan.remotepad.core.session.jni.ChiakiNative
import com.dylan.remotepad.core.session.jni.CreateResult
import com.dylan.remotepad.core.session.jni.NativeRegistCallback
import com.dylan.remotepad.core.session.jni.NativeRegisteredHost
import com.dylan.remotepad.core.session.jni.NativeRegistStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** 配對時提供的 PSN 身分。 */
sealed interface PsnCredential {
    /** Account ID 的 8 bytes 原始值（PS4 7.0 以上與第五代主機必須走這條）。 */
    data class AccountId(val bytes: ByteArray) : PsnCredential {
        init {
            require(bytes.size == com.dylan.remotepad.core.session.AccountId.BYTE_LENGTH) {
                "account id must be ${com.dylan.remotepad.core.session.AccountId.BYTE_LENGTH} bytes"
            }
        }

        override fun equals(other: Any?): Boolean =
            this === other || (other is AccountId && bytes.contentEquals(other.bytes))

        override fun hashCode(): Int = bytes.contentHashCode()
    }

    /** Online ID 字串（僅舊版 PS4 韌體支援）。 */
    data class OnlineId(val value: String) : PsnCredential
}

/** 配對完成後拿到的主機憑證。這些欄位等同長期密碼，M1 起必須以 Keystore 加密後才落地（02 §8）。 */
data class RegisteredHost(
    val target: ConsoleTarget,
    /** 6 bytes。 */
    val serverMac: ByteArray,
    val nickname: String,
    /** 16 bytes，含尾端 0 填充。 */
    val rpRegistKey: ByteArray,
    val rpKeyType: Int,
    /** 16 bytes。 */
    val rpKey: ByteArray,
    val consolePin: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RegisteredHost) return false
        return target == other.target &&
            serverMac.contentEquals(other.serverMac) &&
            nickname == other.nickname &&
            rpRegistKey.contentEquals(other.rpRegistKey) &&
            rpKeyType == other.rpKeyType &&
            rpKey.contentEquals(other.rpKey) &&
            consolePin == other.consolePin
    }

    override fun hashCode(): Int {
        var result = target.hashCode()
        result = 31 * result + serverMac.contentHashCode()
        result = 31 * result + nickname.hashCode()
        result = 31 * result + rpRegistKey.contentHashCode()
        result = 31 * result + rpKeyType
        result = 31 * result + rpKey.contentHashCode()
        result = 31 * result + consolePin
        return result
    }
}

/**
 * PIN 配對。
 *
 * 一次 [pair] 對應一個原生 regist 物件；協程被取消時送出 stop，離開前一定 free。
 */
class PairingClient {

    /**
     * @param target 主機世代與韌體區間，通常取自 [DiscoveredHost.target]。
     * @param host 主機 IP。
     * @param pin 主機畫面上的 8 位數 PIN。
     * @param consolePin 主機設有開機密碼時的 4 位數主機密碼；沒有就 0（02 §3.2）。
     */
    suspend fun pair(
        target: ConsoleTarget,
        host: String,
        credential: PsnCredential,
        pin: Int,
        consolePin: Int = 0,
    ): RegisteredHost = withContext(Dispatchers.IO) {
        var ptr = 0L
        try {
            suspendCancellableCoroutine { continuation ->
                val callback = object : NativeRegistCallback {
                    override fun onRegistFinished(status: Int, host: NativeRegisteredHost?) {
                        if (!continuation.isActive) return
                        when {
                            status == NativeRegistStatus.SUCCESS && host != null ->
                                continuation.resume(host.toPublic())

                            status == NativeRegistStatus.CANCELED ->
                                continuation.resumeWithException(PairingException("canceled"))

                            else ->
                                continuation.resumeWithException(PairingException("regist failed"))
                        }
                    }
                }
                val result = CreateResult()
                ChiakiNative.registStart(
                    result,
                    target.nativeValue,
                    host,
                    /* broadcast = */ false,
                    (credential as? PsnCredential.OnlineId)?.value,
                    (credential as? PsnCredential.AccountId)?.bytes,
                    pin,
                    consolePin,
                    callback,
                )
                ptr = result.ptr
                if (ptr == 0L) {
                    continuation.resumeWithException(ChiakiException.of(result.errorCode))
                    return@suspendCancellableCoroutine
                }
                val running = ptr
                continuation.invokeOnCancellation { ChiakiNative.registStop(running) }
            }
        } finally {
            if (ptr != 0L) ChiakiNative.registFree(ptr)
        }
    }
}

internal fun NativeRegisteredHost.toPublic(): RegisteredHost = RegisteredHost(
    target = ConsoleTarget.fromNative(target),
    serverMac = serverMac,
    nickname = serverNickname,
    rpRegistKey = rpRegistKey,
    rpKeyType = rpKeyType,
    rpKey = rpKey,
    consolePin = consolePin,
)
