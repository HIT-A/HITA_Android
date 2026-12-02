package cn.limpu.hita.di

import android.content.Context
import cn.limpu.hita.data.source.web.atrust.SharedPreferencesShenzhenATrustPreferences
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustPreferences
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustSdk
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustSdkProvider
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustTunnelManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object ShenzhenATrustModule {

    @Provides
    @Singleton
    fun provideShenzhenATrustSdk(
        @ApplicationContext context: Context,
    ): ShenzhenATrustSdk = ShenzhenATrustSdkProvider.create(context)

    @Provides
    @Singleton
    fun provideShenzhenATrustPreferences(
        @ApplicationContext context: Context,
    ): ShenzhenATrustPreferences = SharedPreferencesShenzhenATrustPreferences(context)

    @Provides
    @Singleton
    fun provideShenzhenATrustTunnelManager(
        @ApplicationContext context: Context,
        sdk: ShenzhenATrustSdk,
        preferences: ShenzhenATrustPreferences,
    ): ShenzhenATrustTunnelManager = ShenzhenATrustTunnelManager(context, sdk, preferences)
}
