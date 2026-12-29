package com.github.gwx90.revenera.icons

import android.app.ActivityManager
import android.app.ActivityManager.TaskDescription
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.activity.ComponentActivity
import com.github.gwx90.revenera.BuildConfig
import com.github.gwx90.revenera.MainActivity
import com.github.gwx90.revenera.R
import com.github.gwx90.revenera.settings.AppSettingsPlatform
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33, 34], application = Application::class)
class AppIconControllerTest {
    class TaskHost : ComponentActivity() {
        var description: TaskDescription? = null
        override fun setTaskDescription(taskDescription: TaskDescription) {
            description = taskDescription
        }
    }

    @Suppress("DEPRECATION")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test
    fun recentsBitmapFollowsSelectionAndRecreation() {
        val controller = AppIconController(app)
        fun attach() = Robolectric.buildActivity(TaskHost::class.java).setup().also { controller.attach(it.get()) }
        val size = app.getSystemService(ActivityManager::class.java).launcherLargeIconSize
        fun taskIcon(host: TaskHost): Bitmap {
            shadowOf(Looper.getMainLooper()).idle()
            val value = requireNotNull(host.description)
            assertEquals(app.getString(R.string.app_name), value.label)
            assertEquals(255, Color.alpha(value.primaryColor))
            val icon = requireNotNull(value.icon)
            assertEquals(size, icon.width)
            assertEquals(size, icon.height)
            return icon
        }
        val first = attach()
        val write = taskIcon(first.get())
        controller.selectIcon("classic")
        val classic = taskIcon(first.get())
        assertFalse(write.sameAs(classic))
        first.pause().stop().destroy()
        val second = attach()
        assertTrue(classic.sameAs(taskIcon(second.get())))
        second.pause().stop().destroy()
    }

    private val app = RuntimeEnvironment.getApplication()
    private val pm = app.packageManager
    private fun alias(name: String) = ComponentName(app, "${app.packageName}.Launcher$name")
    private fun state(name: String) = pm.getComponentEnabledSetting(alias(name))

    @Test
    fun mergedManifestAndArtworkContainOnlyInstalledChoices() {
        val extra = BuildConfig.REVENERA_DRAGON_ICON
        val flags = PackageManager.PackageInfoFlags.of(
            (PackageManager.GET_ACTIVITIES or PackageManager.MATCH_DISABLED_COMPONENTS).toLong(),
        )
        val activities = pm.getPackageInfo(app.packageName, flags).activities.orEmpty()
        val gateway = activities.single { it.name == LauncherActivity::class.java.name }
        assertFalse(gateway.exported)
        assertTrue(gateway.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0)
        assertTrue(gateway.flags and ActivityInfo.FLAG_NO_HISTORY != 0)
        val aliases = activities.filter { it.targetActivity == gateway.name }
        val expected = listOfNotNull("Write", "Alternate", "Dragon".takeIf { extra })
        assertEquals(expected.map { alias(it).className }.toSet(), aliases.map { it.name }.toSet())
        assertTrue(aliases.all { it.exported })
        assertEquals(alias("Write").className, aliases.single { it.enabled }.name)
        for (name in listOf("ic_dragon_color", "ic_dragon_mono", "ic_alternate")) {
            val type = if (name == "ic_alternate") "mipmap" else "drawable"
            assertEquals(name, extra, app.resources.getIdentifier(name, type, app.packageName) != 0)
        }
    }

    @Test
    fun switchKeepsOnlyOneChoiceAndUnlockSurvivesRecreation() = runBlocking {
        val controller = AppIconController(app)
        val platform = AppSettingsPlatform(controller)
        assertEquals(listOf("write", "classic"), platform.icons.value.map { it.id })
        assertTrue(runCatching { controller.selectIcon("dragon") }.isFailure)
        platform.selectIcon("classic")
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, state("Write"))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, state("Alternate"))
        val reopened = AppIconController(app).icons.value
        assertEquals(listOf("write", "classic"), reopened.map { it.id })
        assertEquals("classic", reopened.single { it.selected }.id)
        val unlocked = controller.unlockDragon()
        if (BuildConfig.REVENERA_DRAGON_ICON) {
            assertEquals("白龙娘", unlocked?.name)
            assertEquals(unlocked, controller.unlockDragon())
            platform.selectIcon("dragon")
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, state("Alternate"))
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, state("Dragon"))
            assertEquals("dragon", AppIconController(app).icons.value.single { it.selected }.id)
        } else {
            assertNull(unlocked)
            assertFalse(platform.dragonIconSupported)
            assertTrue(runCatching { controller.selectIcon("dragon") }.isFailure)
        }
        platform.selectIcon("write")
        val restored = AppIconController(app).icons.value
        assertEquals(if (BuildConfig.REVENERA_DRAGON_ICON) 3 else 2, restored.size)
        assertEquals("write", restored.single { it.selected }.id)
    }

    @Test
    fun packageReplacementRestoresMissingLauncherBeforeAnyActivityStarts() {
        // Removing the selected bonus alias on upgrade leaves both base aliases disabled.
        pm.setComponentEnabledSettings(listOf("Write", "Alternate").map {
            PackageManager.ComponentEnabledSetting(
                alias(it), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP,
            )
        })
        val receiver = LauncherRepairReceiver()
        receiver.onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, state("Write"))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, state("Alternate"))
        AppIconController(app).selectIcon("classic")
        receiver.onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertEquals("classic", AppIconController(app).icons.value.single { it.selected }.id)
    }

    @Test
    fun duplicateAliasesAreRepairedAtStartupAndLauncherOpensAnIndependentTask() {
        pm.setComponentEnabledSetting(alias("Alternate"), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        val controller = AppIconController(app)
        assertEquals("write", controller.icons.value.single { it.selected }.id)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, state("Alternate"))
        val gateway = Robolectric.buildActivity(LauncherActivity::class.java).create().get()
        val launch = shadowOf(gateway).nextStartedActivity
        assertEquals(ComponentName(gateway, MainActivity::class.java), launch.component)
        assertEquals(Intent.ACTION_MAIN, launch.action)
        assertTrue(launch.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(gateway.isFinishing)
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.attach(host.get())
        controller.selectIcon("classic")
        host.pause().stop().destroy()
    }
}
