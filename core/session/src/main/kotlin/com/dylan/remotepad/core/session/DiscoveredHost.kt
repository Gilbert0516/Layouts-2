package com.dylan.remotepad.core.session

import com.dylan.remotepad.core.session.jni.NativeDiscoveredHost
import com.dylan.remotepad.core.session.jni.NativeHostState

/** 主機電源狀態。 */
enum class HostState {
    /** 已開機，可直接連線。 */
    READY,

    /** 待機中，需要先喚醒。 */
    STANDBY,

    UNKNOWN,
    ;

    internal companion object {
        fun fromNative(value: Int): HostState = when (value) {
            NativeHostState.READY -> READY
            NativeHostState.STANDBY -> STANDBY
            else -> UNKNOWN
        }
    }
}

/**
 * 一台被探索到的主機。
 */
data class DiscoveredHost(
    val state: HostState,
    /** 主機 IP。 */
    val address: String,
    /** 主機暱稱（使用者自訂）。 */
    val name: String,
    val hostId: String?,
    /** 探索回應的機型字串。 */
    val hostType: String?,
    val systemVersion: String,
    /** 第五代主機。 */
    val isPs5: Boolean,
    val runningAppTitleId: String?,
    val runningAppName: String?,
    val requestPort: Int,
) {
    /** 由 [systemVersion] 與 [isPs5] 推斷出的協定 target。 */
    val target: ConsoleTarget get() = ConsoleTarget.fromSystemVersion(systemVersion, isPs5)

    companion object {
        /** 第五代主機的探索協定版本標記。 */
        const val PS5_DISCOVERY_PROTOCOL_VERSION: String = "00030010"
    }
}

internal fun NativeDiscoveredHost.toPublic(): DiscoveredHost = DiscoveredHost(
    state = HostState.fromNative(state),
    address = hostAddr.orEmpty(),
    name = hostName.orEmpty(),
    hostId = hostId,
    hostType = hostType,
    systemVersion = systemVersion.orEmpty(),
    isPs5 = deviceDiscoveryProtocolVersion == DiscoveredHost.PS5_DISCOVERY_PROTOCOL_VERSION,
    runningAppTitleId = runningAppTitleId,
    runningAppName = runningAppName,
    requestPort = hostRequestPort,
)
