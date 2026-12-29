package com.jelly.jellyreco

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import com.jelly.jellyreco.data.Anime
import com.jelly.jellyreco.data.Http
import com.jelly.jellyreco.data.Jellyfin
import com.jelly.jellyreco.data.Session
import com.jelly.jellyreco.data.SessionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrl

class App : Application(), SingletonImageLoader.Factory {
    override fun onCreate() {
        super.onCreate()
        store = SessionStore(this)
        session.value = store.load()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        // Covers from your server need the sign-in too; nobody else gets it.
        ImageLoader.Builder(context).components {
            add(OkHttpNetworkFetcherFactory(callFactory = {
                Http.newBuilder().addInterceptor { chain ->
                    val r = chain.request()
                    val c = client()
                    chain.proceed(if (c != null && r.url.host == c.server.host && r.url.port == c.server.port) r.newBuilder().header("Authorization", c.authorization).build() else r)
                }.build()
            }))
        }.crossfade(true).build()

    companion object {
        lateinit var store: SessionStore
        val session = MutableStateFlow<Session?>(null)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        var picks: List<Anime> = emptyList()

        fun client(): Jellyfin? = session.value?.let { Jellyfin(store.device, it.server.toHttpUrl(), it) }
        fun signedIn(new: Session?) { store.save(new); session.value = new }
    }
}
