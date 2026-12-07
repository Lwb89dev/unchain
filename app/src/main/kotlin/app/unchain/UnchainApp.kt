package app.unchain

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.work.Configuration
import app.unchain.core.common.AppLog
import app.unchain.core.model.AppServices
import app.unchain.feature.player.PlayerDependencies
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.serviceLoaderEnabled
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.Call
import okhttp3.OkHttpClient

class UnchainApp : Application(), PlayerDependencies, SingletonImageLoader.Factory, Configuration.Provider {

    lateinit var container: AppContainer
        private set

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Locales.wrap(base))

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            // Lines are already redacted by AppLog.
            AppLog.sink = { level, tag, message ->
                Log.println(if (level >= AppLog.Level.WARN) Log.WARN else Log.DEBUG, "Unchain/$tag", message)
            }
        }
        container = AppContainer(this)
        container.start()
    }

    override val services: AppServices get() = container

    /** WorkManager numbers its jobs from zero by default and would end up reusing our own job id. */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setJobSchedulerJobIdRange(FIRST_WORK_JOB_ID, LAST_WORK_JOB_ID).build()

    override fun mediaHttpClient(): OkHttpClient = container.clients.guarded()

    /** Pictures go through the same client as everything else, so the proxy applies to them too. */
    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .serviceLoaderEnabled(false)
        .components {
            add(OkHttpNetworkFetcherFactory(callFactory = { Call.Factory { container.clients.guarded().newCall(it) } }))
        }
        .build()

    private companion object {
        const val FIRST_WORK_JOB_ID = 10_000
        const val LAST_WORK_JOB_ID = 20_000
    }
}
