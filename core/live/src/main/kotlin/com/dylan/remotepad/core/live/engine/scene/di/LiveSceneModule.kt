package com.dylan.remotepad.core.live.engine.scene.di

import com.dylan.remotepad.core.live.engine.LayoutCatalog
import com.dylan.remotepad.core.live.engine.LiveCamera
import com.dylan.remotepad.core.live.engine.SceneComposer
import com.dylan.remotepad.core.live.engine.camera.CameraXLiveCamera
import com.dylan.remotepad.core.live.engine.scene.DefaultLayoutCatalog
import com.dylan.remotepad.core.live.engine.scene.DefaultSceneComposer
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** 場景組版與鏡頭（docs/28 L4）。 */
@Module
@InstallIn(SingletonComponent::class)
interface LiveSceneModule {

    @Binds
    @Singleton
    fun bindSceneComposer(impl: DefaultSceneComposer): SceneComposer

    @Binds
    @Singleton
    fun bindLayoutCatalog(impl: DefaultLayoutCatalog): LayoutCatalog

    @Binds
    @Singleton
    fun bindLiveCamera(impl: CameraXLiveCamera): LiveCamera
}
