package com.felix021.puff

import android.app.Application
import com.felix021.puff.util.AppLog

class PuffApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        installCrashLogger()
        container = AppContainer(this)
        AppLog.i("App", "启动 version=${BuildConfig.VERSION_NAME} build=${BuildConfig.BUILD_TIME}")
        AppLog.cleanup(container.settings.current.logRetentionDays)
    }

    private fun installCrashLogger() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { AppLog.crash(error) }
            if (previous != null) previous.uncaughtException(thread, error)
            else android.os.Process.killProcess(android.os.Process.myPid())
        }
    }
}
