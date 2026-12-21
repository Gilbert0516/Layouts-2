package com.dylan.remotepad.core.live.output.rtmp

import android.util.Log
import com.dylan.remotepad.core.live.output.RtmpPublisher
import com.dylan.remotepad.core.live.output.RtmpPublisherFactory
import javax.inject.Inject
import javax.net.ssl.HttpsURLConnection

/**
 * 每次推流（含重連）建一個新的 [RtmpPublisherImpl]（契約：一個實例只連一次）。
 *
 * Android 上主機名驗證用系統預設的 verifier（OkHostnameVerifier），跟 HTTPS 一致。
 */
class RtmpPublisherFactoryImpl @Inject constructor() : RtmpPublisherFactory {

    override fun create(): RtmpPublisher = RtmpPublisherImpl(
        transport = RtmpSocketTransport(hostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier()),
        log = { Log.i(TAG, it) },
    )

    private companion object {
        const val TAG = "RelaypadRtmp"
    }
}
