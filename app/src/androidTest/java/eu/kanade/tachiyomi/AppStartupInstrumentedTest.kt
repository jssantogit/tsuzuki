package eu.kanade.tachiyomi

import android.app.Application
import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@RunWith(AndroidJUnit4::class)
class AppStartupInstrumentedTest {

    @Test
    fun applicationStartupInitializesLegacyInteropBeforeOptionalGraphServices() {
        // The real application must start before this instrumentation test executes.
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as App
        assertSame(app, Injekt.get<Application>())
        assertSame(app, Injekt.get<Context>())
        assertNotNull(Injekt.get<PreferenceStore>())
        val manager = app.graph.providerRepositoryManager
        assertSame(manager, app.graph.providerRepositoryManager)
        assertTrue(manager.repositories().none { it.enrollment.indexUrl.contains("/fix/smoke18-") })
    }
}
