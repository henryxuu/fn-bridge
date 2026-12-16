package com.yingqiao.bridge.platform

import android.app.Application
import com.pico.spatial.ui.foundation.dsl.launch
import com.yingqiao.bridge.mainApp

class SpatialApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppGraph.init(this)
        launch(::mainApp)
    }

    override fun onTerminate() {
        if (AppGraph.isInitialized()) {
            AppGraph.playerController.stop()
            AppGraph.playbackProxy.stop()
        }
        super.onTerminate()
    }
}
