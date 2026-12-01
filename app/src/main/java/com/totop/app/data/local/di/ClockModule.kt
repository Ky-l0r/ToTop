package com.totop.app.data.local.di

import com.totop.app.domain.usecase.port.DomainClock
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * 领域时钟的唯一实例。
 *
 * domain 层的端口是纯接口（便于单测注入固定时钟），Hilt 无法自动提供。
 * 这个绑定原先挂在复习页的模块里，复习功能下线、模块整块删除后按原注释保留语义：
 * 只在装配层给出系统时钟，不触碰 domain 与 data 的既有定义。
 */
@Module
@InstallIn(SingletonComponent::class)
object ClockModule {
    @Provides
    @Singleton
    fun provideDomainClock(): DomainClock = DomainClock.SYSTEM
}
