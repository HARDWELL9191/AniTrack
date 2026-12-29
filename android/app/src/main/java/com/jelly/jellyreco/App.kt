package com.jelly.jellyreco

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import com.jelly.jellyreco.anilist.AnimeSeries
import com.jelly.jellyreco.data.Anime
import com.jelly.jellyreco.data.Http

class App : Application(), SingletonImageLoader.Factory {
    override fun onCreate() {
        super.onCreate()
        // Which AniList entries are seasons of one show; read before anything asks.
        AnimeSeries.shared.open(filesDir, assets.open("data/anime_series.txt").use { it.reader().readText() })
        model = AppModel(this)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        // Covers from your server need the sign-in too; nobody else gets it.
        ImageLoader.Builder(context).components {
            add(OkHttpNetworkFetcherFactory(callFactory = {
                Http.newBuilder().addInterceptor { chain ->
                    val r = chain.request(); val c = model.client
                    chain.proceed(if (c != null && r.url.host == c.server.host && r.url.port == c.server.port) r.newBuilder().header("Authorization", c.authorization).build() else r)
                }.build()
            }))
        }.crossfade(200).build()

    companion object {
        lateinit var model: AppModel; private set
        var picks: List<Anime> = emptyList()
    }
}
