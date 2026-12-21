package com.dylan.remotepad.feature.hosts.data

import com.dylan.remotepad.core.data.repo.StoredHost
import com.dylan.remotepad.core.session.DiscoveredHost
import com.dylan.remotepad.core.session.RegisteredHost

/**
 * 配對結果 + 探索資訊 → core-data 的 [StoredHost]。
 * core-data 不 import core-session（04 §2.1），轉換放在這裡。
 */
fun RegisteredHost.toStoredHost(
    /**
     * 上次連得到的位址。免 PIN 註冊（16 §4.2）是走打洞完成的，手上可能一個區網 IP 都沒有，
     * 所以允許 null——`StoredHost.lastAddress` 本來就是可空的，之前只是沒有呼叫端需要。
     */
    address: String?,
    discovered: DiscoveredHost?,
    accountId: String? = null,
    now: Long = System.currentTimeMillis(),
): StoredHost = StoredHost(
    hostId = discovered?.hostId?.takeIf { it.isNotBlank() } ?: serverMac.toHex(),
    nickname = nickname.ifBlank { discovered?.name.orEmpty() },
    target = target.nativeValue,
    isPs5 = target.isPs5,
    serverMac = serverMac,
    lastAddress = address,
    systemVersion = discovered?.systemVersion.orEmpty(),
    registKey = rpRegistKey,
    rpKey = rpKey,
    rpKeyType = rpKeyType,
    consolePin = consolePin,
    accountId = accountId,
    pairedAt = now,
    lastConnectedAt = null,
    lastRunningAppName = discovered?.runningAppName,
)

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
