package com.dylan.remotepad.core.copilot.di

import com.dylan.remotepad.core.copilot.client.CopilotClient
import com.dylan.remotepad.core.copilot.client.OpenAiCompatClient
import com.dylan.remotepad.core.copilot.guide.GuideClient
import com.dylan.remotepad.core.copilot.guide.GuideClientRouter
import com.dylan.remotepad.core.copilot.guide.GuideHttp
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
interface CopilotModule {
    @Binds
    @Singleton
    fun bindCopilotClient(impl: OpenAiCompatClient): CopilotClient

    @Binds
    @Singleton
    fun bindGuideClient(impl: GuideClientRouter): GuideClient

    companion object {
        /**
         * 攻略搜尋三條原生協定共用的 Ktor client（docs/23/08 §3.4）：串流中 30 秒沒有任何位元組才算斷，
         * 整個請求 120 秒封頂（搜尋與搜尋之間的空檔會有十幾秒沒字）。不重試、不裝 ContentNegotiation。
         */
        @Provides
        @Singleton
        @GuideHttp
        fun provideGuideHttpClient(): HttpClient = HttpClient(OkHttp) {
            expectSuccess = false
            install(HttpTimeout) {
                connectTimeoutMillis = 10_000
                requestTimeoutMillis = 120_000
                socketTimeoutMillis = 30_000
            }
        }
    }
}
