package com.aether.controlcenter

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.aether.controlcenter.data.db.AetherDatabase
import com.aether.controlcenter.ui.vm.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LaunchSmokeTest {
    @Test
    fun mainActivityLaunchesAndStaysAlive() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        Thread.sleep(4000)
        val a = controller.get()
        assertFalse("Activity should not be finishing after launch", a.isFinishing)
        assertFalse("Activity should not be destroyed after launch", a.isDestroyed)
        controller.pause().resume()
        Thread.sleep(1000)
        assertFalse(a.isDestroyed)
        // Tear the Activity down inside the test and flush the composition's pending snapshot
        // writes: otherwise they stay in the global snapshot and the next Compose UI test in
        // this JVM hangs in waitForIdle() (AppNotIdleException). See ComposeTestSupport.kt.
        controller.pause().stop().destroy()
        flushPendingSnapshotApplyNotifications()
        println("MAIN ACTIVITY LAUNCH OK")
    }

    @Test
    fun allViewModelsCreateViaSimpleFactoryAndDbQueriesWork() {
        val app = ApplicationProvider.getApplicationContext<AetherApplication>()
        val graph = app.graph
        val db = graph.db
        // Force Room open + run all DAO flow queries once
        runBlocking {
            db.modelDao().observeAll().first()
        }
        db.modelDao().observeAll()
        ViewModelProvider.NewInstanceFactory() // sanity

        fun <T : androidx.lifecycle.ViewModel> createVm(cls: Class<T>, block: () -> T): T {
            val vm = SimpleFactory(block).create(cls)
            assertNotNull(vm)
            return vm
        }
        createVm(SettingsAdminViewModel::class.java) { SettingsAdminViewModel(graph, app) }
        createVm(DashboardViewModel::class.java) { DashboardViewModel(graph, app) }
        createVm(StudioViewModel::class.java) { StudioViewModel(graph, app) }
        createVm(BotViewModel::class.java) { BotViewModel(graph, app) }
        createVm(MonitorViewModel::class.java) { MonitorViewModel(graph) }
        createVm(KnowledgeViewModel::class.java) { KnowledgeViewModel(graph) }
        createVm(NetworkViewModel::class.java) { NetworkViewModel(graph, app) }
        createVm(PersonaViewModel::class.java) { PersonaViewModel(graph) }
        createVm(QueueViewModel::class.java) { QueueViewModel(graph) }
        createVm(ModelLibraryViewModel::class.java) { ModelLibraryViewModel(graph) }
        println("ALL VIEWMODELS CREATED OK")
    }
}
