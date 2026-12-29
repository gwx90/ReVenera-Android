package com.github.gwx90.revenera.icons

import android.app.ActivityManager
import android.app.ActivityManager.TaskDescription
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
import android.content.pm.PackageManager.ComponentEnabledSetting
import android.content.pm.PackageManager.DONT_KILL_APP
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.annotation.MainThread
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.createBitmap
import androidx.lifecycle.lifecycleScope
import com.github.gwx90.revenera.R
import com.github.gwx90.revenera.feature.settings.IconOption
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal data class LauncherIcon(
    val id: String,
    val label: String,
    val alias: String,
    val icon: Int,
    val splashTheme: Int = 0,
) {
    fun component(context: Context) = ComponentName(context, "${context.packageName}.$alias")
}

private val write = LauncherIcon("write", "合写", "LauncherWrite", R.mipmap.ic_write)
private val launchers = listOfNotNull(
    write, LauncherIcon("classic", "经典 V", "LauncherAlternate", R.mipmap.ic_launcher, R.style.SplashClassic),
    extraIcon,
)

private fun Context.activate(available: List<LauncherIcon>, selected: LauncherIcon): List<IconOption> {
    packageManager.setComponentEnabledSettings(available.map {
        val state = if (it == selected) COMPONENT_ENABLED_STATE_ENABLED else COMPONENT_ENABLED_STATE_DISABLED
        ComponentEnabledSetting(it.component(this), state, DONT_KILL_APP)
    })
    return available.map { IconOption(it.id, it.label, it == selected) }
}

// A disabled-by-default bonus alias has three durable states: default (locked), disabled (unlocked),
// enabled (selected). Keep that state in PackageManager, with no second preference to reconcile.
internal fun reconcileIcons(context: Context): List<IconOption> {
    val states = launchers.associateWith { context.packageManager.getComponentEnabledSetting(it.component(context)) }
    val available = launchers.filterNot { it == extraIcon && states[it] == COMPONENT_ENABLED_STATE_DEFAULT }
    val selected = available.singleOrNull {
        states[it] == COMPONENT_ENABLED_STATE_ENABLED || it == write && states[it] == COMPONENT_ENABLED_STATE_DEFAULT
    } ?: return context.activate(available, write)
    return available.map { IconOption(it.id, it.label, it == selected) }
}

// A resource id can leave Recents using the manifest icon. Give it the complete masked artwork.
@Suppress("DEPRECATION")
private fun ComponentActivity.taskDescriptionFor(resource: Int): TaskDescription {
    val size = getSystemService(ActivityManager::class.java).launcherLargeIconSize
    val bitmap = createBitmap(size, size)
    requireNotNull(ResourcesCompat.getDrawable(resources, resource, theme)).apply {
        setBounds(0, 0, size, size)
        draw(Canvas(bitmap))
    }
    val label = getString(R.string.app_name)
    val colors = obtainStyledAttributes(intArrayOf(android.R.attr.colorPrimary))
    val primary = colors.getColor(0, Color.BLACK) or Color.BLACK
    colors.recycle()
    return if (Build.VERSION.SDK_INT >= 37) {
        TaskDescription.Builder().setLabel(label).setPrimaryColor(primary)
            .setIcon(Icon.createWithBitmap(bitmap)).build()
    } else TaskDescription(label, bitmap, primary)
}

@Singleton
class AppIconController @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val options = MutableStateFlow(reconcileIcons(context))
    val icons = options.asStateFlow()
    val dragonIconSupported get() = extraIcon != null

    @MainThread
    fun unlockDragon(): IconOption? {
        val icon = extraIcon ?: return null
        options.value.find { it.id == icon.id }?.let { return it }
        context.packageManager.setComponentEnabledSettings(
            listOf(ComponentEnabledSetting(icon.component(context), COMPONENT_ENABLED_STATE_DISABLED, DONT_KILL_APP)),
        )
        val option = IconOption(icon.id, icon.label, false)
        options.value += option
        return option
    }

    @MainThread
    fun selectIcon(id: String) {
        val current = options.value.single { it.id == id }
        if (current.selected) return
        val available = launchers.filter { icon -> options.value.any { it.id == icon.id } }
        options.value = context.activate(available, available.single { it.id == id })
    }

    fun attach(activity: ComponentActivity) {
        activity.lifecycleScope.launch {
            icons.map { list -> list.single { it.selected }.id }.distinctUntilChanged().collect { id ->
                val selected = launchers.single { it.id == id }
                activity.setTaskDescription(activity.taskDescriptionFor(selected.icon))
                activity.splashScreen.setSplashScreenTheme(selected.splashTheme)
            }
        }
    }
}
