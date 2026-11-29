@file:OptIn(ExperimentalLayoutApi::class)

package app.discoapphooks.ui

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import app.discoapphooks.R
import app.discoapphooks.ui.theme.Dc
import kotlinx.coroutines.delay

/** One launcher icon: an `activity-alias` of MainActivity in the manifest. */
data class AppIcon(val key: String, val label: String, val group: String, val res: Int) {
    /** Class name of the alias (`.IconSombreBlurple`…), relative to the namespace. */
    val alias: String get() = "app.discoapphooks.Icon" + key.split('_').joinToString("") { it.replaceFirstChar(Char::uppercase) }
}

val APP_ICONS = listOf(
    AppIcon("default", "Défaut", "Couleurs", R.mipmap.ic_app_default),
    AppIcon("fuchsia", "Fuchsia", "Couleurs", R.mipmap.ic_app_fuchsia),
    AppIcon("vert", "Vert", "Couleurs", R.mipmap.ic_app_vert),
    AppIcon("sombre_blurple", "Blurple sombre", "Couleurs", R.mipmap.ic_app_sombre_blurple),
    AppIcon("sombre_fuchsia", "Fuchsia sombre", "Couleurs", R.mipmap.ic_app_sombre_fuchsia),
    AppIcon("sombre_vert", "Vert sombre", "Couleurs", R.mipmap.ic_app_sombre_vert),
    AppIcon("clair_blurple", "Blurple clair", "Couleurs", R.mipmap.ic_app_clair_blurple),
    AppIcon("clair_fuchsia", "Fuchsia clair", "Couleurs", R.mipmap.ic_app_clair_fuchsia),
    AppIcon("clair_vert", "Vert clair", "Couleurs", R.mipmap.ic_app_clair_vert),
    AppIcon("glass", "Liquid Glass", "Styles", R.mipmap.ic_app_glass),
    AppIcon("glass_uni", "Liquid Glass uni", "Styles", R.mipmap.ic_app_glass_uni),
    AppIcon("contour", "Contour", "Styles", R.mipmap.ic_app_contour),
    AppIcon("iso", "3D", "Styles", R.mipmap.ic_app_iso),
    AppIcon("papier", "Papier", "Styles", R.mipmap.ic_app_papier),
    AppIcon("duo", "Duotone", "Styles", R.mipmap.ic_app_duo),
    AppIcon("neo", "Néomorphisme", "Styles", R.mipmap.ic_app_neo),
    AppIcon("neon", "Néon", "Styles", R.mipmap.ic_app_neon),
    AppIcon("mono", "Monochrome", "Styles", R.mipmap.ic_app_mono),
)

/**
 * Switches the launcher icon: enables the chosen alias, disables the others
 * (Android has no other way to change an app's icon), then restarts the app
 * through the new entry.
 */
object AppIconSwitcher {
    private fun component(ctx: Context, icon: AppIcon) = ComponentName(ctx.packageName, icon.alias)

    fun current(ctx: Context): AppIcon {
        val pm = ctx.packageManager
        return APP_ICONS.firstOrNull { icon ->
            when (pm.getComponentEnabledSetting(component(ctx, icon))) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                // never touched: the manifest default (only "default" is enabled there)
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> icon.key == "default"
                else -> false
            }
        } ?: APP_ICONS.first()
    }

    fun apply(ctx: Context, icon: AppIcon) {
        val pm = ctx.packageManager
        // the new entry first, so the app always keeps one launcher icon
        pm.setComponentEnabledSetting(component(ctx, icon), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        for (other in APP_ICONS) if (other != icon) {
            pm.setComponentEnabledSetting(component(ctx, other), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        }
    }

    /**
     * Relaunches the app on its main screen. Started directly (not through
     * the launcher entry that was just switched, whose task Android may have
     * closed), from a fresh task, then this process ends.
     */
    fun restart(activity: Activity) {
        val intent = Intent(activity, app.discoapphooks.MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        activity.startActivity(intent)
        activity.finishAffinity()
        Runtime.getRuntime().exit(0)
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** The icon as the launcher draws it (adaptive icons keep the device's mask). */
@Composable
private fun rememberIconBitmap(res: Int, sizePx: Int = 192): ImageBitmap? {
    val ctx = LocalContext.current
    return remember(res) {
        runCatching { ContextCompat.getDrawable(ctx, res)?.toBitmap(sizePx, sizePx)?.asImageBitmap() }.getOrNull()
    }
}

/** Paramètres › Apparence: the "Icône d'App" entry, with the current icon. */
@Composable
fun AppIconRow(onOpen: () -> Unit) {
    val dc = Dc.c
    val ctx = LocalContext.current
    val current = remember { AppIconSwitcher.current(ctx) }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        rememberIconBitmap(current.res)?.let { Image(it, null, Modifier.size(40.dp)) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("Icône d'App", color = dc.header, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(
                current.label,
                color = dc.muted, fontSize = 13.sp, maxLines = 1,
            )
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = dc.interactive)
    }
}

/**
 * Paramètres › Icône d'App: every icon by family, "Défaut" first. Choosing
 * one starts a 3-second countdown (cancellable), then the icon is applied
 * and the app restarts.
 */
@Composable
fun AppIconScreen() {
    val dc = Dc.c
    val ctx = LocalContext.current
    val current = remember { AppIconSwitcher.current(ctx) }
    var pending by remember { mutableStateOf<AppIcon?>(null) }
    var seconds by remember { mutableIntStateOf(3) }

    LaunchedEffect(pending) {
        val icon = pending ?: return@LaunchedEffect
        seconds = 3
        while (seconds > 0) { delay(1000); seconds-- }
        AppIconSwitcher.apply(ctx, icon)
        // let the launcher take the new entry before relaunching
        delay(400)
        ctx.findActivity()?.let { AppIconSwitcher.restart(it) }
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(top = 4.dp, bottom = LocalBottomInset.current + 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Hint("L'icône change sur l'écran d'accueil et l'app redémarre 3 secondes après ton choix. « Défaut » remet l'icône d'origine.")
            for ((group, icons) in APP_ICONS.groupBy { it.group }) {
                SettingsGroup(group) {
                    FlowRow(
                        Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        for (icon in icons) {
                            IconTile(icon, selected = (pending ?: current) == icon) {
                                if (icon != current && pending == null) pending = icon
                            }
                        }
                    }
                }
            }
        }

        // countdown before the restart
        pending?.let { icon ->
            Row(
                Modifier.align(Alignment.BottomCenter)
                    .padding(bottom = LocalBottomInset.current + 12.dp, start = 16.dp, end = 16.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(dc.solid(dc.bgFloating))
                    .border(1.dp, dc.border, RoundedCornerShape(18.dp))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                rememberIconBitmap(icon.res)?.let { Image(it, null, Modifier.size(44.dp)) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (icon.key == "default") "Icône par défaut" else "Icône « ${icon.label} »",
                        color = dc.header, fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                    )
                    Text("L'app redémarre dans $seconds s…", color = dc.muted, fontSize = 13.sp)
                }
                TextButton({ pending = null }) { Text("Annuler", color = dc.link, fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}

@Composable
private fun IconTile(icon: AppIcon, selected: Boolean, onClick: () -> Unit) {
    val dc = Dc.c
    Column(
        // 4 per row on a phone, wide enough for "Néomorphisme" on one line
        Modifier.width(82.dp).clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(64.dp).clip(RoundedCornerShape(18.dp))
                    .border(2.5.dp, if (selected) dc.brand else Color.Transparent, RoundedCornerShape(18.dp)),
            )
            rememberIconBitmap(icon.res)?.let { Image(it, icon.label, Modifier.size(54.dp)) }
            if (selected) {
                Box(
                    Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-4).dp).size(20.dp).clip(CircleShape).background(dc.brand),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(14.dp)) }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            icon.label, color = if (selected) dc.header else dc.text, fontSize = 12.sp, maxLines = 2,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, textAlign = TextAlign.Center,
        )
    }
}
