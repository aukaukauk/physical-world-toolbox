package dev.toolbox

import android.app.Application
import android.content.res.Configuration
import dev.toolbox.core.AppContainer
import dev.toolbox.core.AppLanguage
import dev.toolbox.core.source.ForegroundTracker

/** 进程入口：建好依赖容器。 */
class ToolboxApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        AppLanguage.english = resources.getBoolean(R.bool.language_english)
        val foregroundTracker = ForegroundTracker()
        registerActivityLifecycleCallbacks(foregroundTracker)
        container = AppContainer(this, foregroundTracker)
    }

    /** 没有页面开着时（后台录制）换了语言，通知和记录名称也跟着换。 */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLanguage.english = resources.getBoolean(R.bool.language_english)
    }
}
