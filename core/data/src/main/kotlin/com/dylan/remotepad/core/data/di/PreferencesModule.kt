package com.dylan.remotepad.core.data.di

import com.dylan.remotepad.core.data.prefs.ConsoleRefusalPreferences
import com.dylan.remotepad.core.data.prefs.CopilotPreferences
import com.dylan.remotepad.core.data.prefs.CopilotPreferencesImpl
import com.dylan.remotepad.core.data.prefs.ConsoleRefusalPreferencesImpl
import com.dylan.remotepad.core.data.prefs.DevicePreferences
import com.dylan.remotepad.core.data.prefs.DevicePreferencesImpl
import com.dylan.remotepad.core.data.prefs.InputPreferences
import com.dylan.remotepad.core.data.prefs.InputPreferencesImpl
import com.dylan.remotepad.core.data.prefs.InstallTimesSource
import com.dylan.remotepad.core.data.prefs.NetworkPreferences
import com.dylan.remotepad.core.data.prefs.NetworkPreferencesImpl
import com.dylan.remotepad.core.data.prefs.OnboardingPreferences
import com.dylan.remotepad.core.data.prefs.OnboardingPreferencesImpl
import com.dylan.remotepad.core.data.prefs.PackageInstallTimesSource
import com.dylan.remotepad.core.data.prefs.PrivacyPreferences
import com.dylan.remotepad.core.data.prefs.PrivacyPreferencesImpl
import com.dylan.remotepad.core.data.prefs.ProCachePreferences
import com.dylan.remotepad.core.data.prefs.ProCachePreferencesImpl
import com.dylan.remotepad.core.data.prefs.ReviewPreferences
import com.dylan.remotepad.core.data.prefs.ReviewPreferencesImpl
import com.dylan.remotepad.core.data.prefs.StreamPreferences
import com.dylan.remotepad.core.data.prefs.StreamPreferencesImpl
import com.dylan.remotepad.core.data.prefs.SupportPreferences
import com.dylan.remotepad.core.data.prefs.SupportPreferencesImpl
import com.dylan.remotepad.core.data.prefs.UiPreferences
import com.dylan.remotepad.core.data.prefs.UiPreferencesImpl
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** 型別化偏好介面與實作的綁定；使用端只看得到介面，方便單測替換。 */
@Module
@InstallIn(SingletonComponent::class)
interface PreferencesModule {

    @Binds
    @Singleton
    fun bindUiPreferences(impl: UiPreferencesImpl): UiPreferences

    /** 預設主題判定用的安裝時間（[UiPreferencesImpl]）；單測直接傳假的來源，不走這裡。 */
    @Binds
    fun bindInstallTimesSource(impl: PackageInstallTimesSource): InstallTimesSource

    @Binds
    @Singleton
    fun bindStreamPreferences(impl: StreamPreferencesImpl): StreamPreferences

    @Binds
    @Singleton
    fun bindInputPreferences(impl: InputPreferencesImpl): InputPreferences

    @Binds
    @Singleton
    fun bindNetworkPreferences(impl: NetworkPreferencesImpl): NetworkPreferences

    @Binds
    @Singleton
    fun bindPrivacyPreferences(impl: PrivacyPreferencesImpl): PrivacyPreferences

    @Binds
    @Singleton
    fun bindProCachePreferences(impl: ProCachePreferencesImpl): ProCachePreferences

    @Binds
    @Singleton
    fun bindOnboardingPreferences(impl: OnboardingPreferencesImpl): OnboardingPreferences

    @Binds
    @Singleton
    fun bindSupportPreferences(impl: SupportPreferencesImpl): SupportPreferences

    @Binds
    @Singleton
    fun bindConsoleRefusalPreferences(impl: ConsoleRefusalPreferencesImpl): ConsoleRefusalPreferences

    @Binds
    @Singleton
    fun bindReviewPreferences(impl: ReviewPreferencesImpl): ReviewPreferences

    @Binds
    @Singleton
    fun bindDevicePreferences(impl: DevicePreferencesImpl): DevicePreferences

    @Binds
    @Singleton
    fun bindCopilotPreferences(impl: CopilotPreferencesImpl): CopilotPreferences
}
