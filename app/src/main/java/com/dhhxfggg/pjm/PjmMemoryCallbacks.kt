package com.dhhxfggg.pjm

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import com.dhhxfggg.pjm.domain.util.DiscoveryPlayerPool

/** 系统内存回调：前台只回收空闲池，不打断正在播放的实例。 */
internal class PjmMemoryCallbacks(
    private val app: Application,
) : ComponentCallbacks2 {
    override fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            DiscoveryPlayerPool.trimMemory()
            MainApplication.Companion.clearImageMemoryCache(app)
        }
    }

    @Suppress("DEPRECATION")
    override fun onLowMemory() {
        // onLowMemory 在前台也会回调，而 trimMemory() 会 stop 正在播放的实例。
        // 前台可见时调用等于「看视频看到一半被系统内存回调打断」，
        // 因此这里只回收空闲池，不动在用实例。
        DiscoveryPlayerPool.releaseIdle()
        MainApplication.Companion.clearImageMemoryCache(app)
    }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit
}
