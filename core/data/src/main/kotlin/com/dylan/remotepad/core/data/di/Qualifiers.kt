package com.dylan.remotepad.core.data.di

import javax.inject.Qualifier

/** IO 用的 dispatcher；注入而非直接寫死，方便單測替換。 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IoDispatcher
