package com.dylan.remotepad.core.input.di

import android.content.Context
import com.dylan.remotepad.core.input.gamepad.GamepadDeviceRegistry
import com.dylan.remotepad.core.input.gamepad.GamepadRumble
import com.dylan.remotepad.core.input.haptics.PadHaptics
import com.dylan.remotepad.core.input.haptics.VibratorPadHaptics
import com.dylan.remotepad.core.input.motion.MotionSource
import com.dylan.remotepad.core.input.motion.SensorMotionSource
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object InputModule {

    @Provides
    @Singleton
    fun providePadHaptics(@ApplicationContext context: Context): PadHaptics {
        val haptics = VibratorPadHaptics(context)
        return if (haptics.available) haptics else PadHaptics.None
    }

    @Provides
    @Singleton
    fun provideMotionSource(@ApplicationContext context: Context): MotionSource = SensorMotionSource(context)

    @Provides
    @Singleton
    fun provideGamepadDeviceRegistry(@ApplicationContext context: Context): GamepadDeviceRegistry =
        GamepadDeviceRegistry(context)

    @Provides
    @Singleton
    fun provideGamepadRumble(): GamepadRumble = GamepadRumble()
}
