package com.dylan.remotepad.core.copilot.guide

import javax.inject.Qualifier

/** 攻略搜尋專用的 Ktor HttpClient（逾時與問畫面的 openai-kotlin client 不同）。 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class GuideHttp
