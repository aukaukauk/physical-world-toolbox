package dev.toolbox

import android.app.Application
import dev.toolbox.core.AppContainer
import dev.toolbox.core.source.ForegroundTracker

/** 进程入口：建好依赖容器。 */
class ToolboxApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        val foregroundTracker = ForegroundTracker()
        registerActivityLifecycleCallbacks(foregroundTracker)
        container = AppContainer(this, foregroundTracker)
    }
}
