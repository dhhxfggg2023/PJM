package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.cacheableApplicationContext
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AudioSettingsContextLeakTest {
    @Test
    fun nullApplicationContextIsNeverCachedAsLastContext() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val wrapper =
            object : ContextWrapper(app) {
                override fun getApplicationContext(): Context? = null
            }
        assertNull("applicationContext 为 null 时不能回退缓存传入的 Activity/ContextWrapper", cacheableApplicationContext(wrapper))
    }

    @Test
    fun realApplicationContextIsReturnedForCaching() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        assertSame(app, cacheableApplicationContext(app))
    }
}
