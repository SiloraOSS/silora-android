package org.siloserver.silo.tv.ui.screens.livetv

import okhttp3.OkHttpClient
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.tv.BuildConfig

internal fun liveTvHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .addInterceptor { chain ->
        val request = chain.request().newBuilder()
            .header("User-Agent", "Silora TV/${BuildConfig.VERSION_NAME}")
            .build()
        chain.proceed(request)
    }
    .build()

internal fun ProviderLogin.provider() = XtreamProvider(address, username, password, liveTvHttpClient())
