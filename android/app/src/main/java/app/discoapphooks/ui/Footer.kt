package app.discoapphooks.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.discoapphooks.AppViewModel
import app.discoapphooks.BuildConfig
import app.discoapphooks.ui.theme.Dc

/**
 * App footer, centred: icon, name + version, tagline, quick links and
 * credits. [full] (Vous tab) adds the licence link and the legal line.
 */
@Composable
fun AppFooter(vm: AppViewModel, full: Boolean) {
    val dc = Dc.c
    val repo = BuildConfig.GITHUB_REPO
    val author = vm.changelog.firstOrNull()?.authors?.firstOrNull()
    Column(
        Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 12.dp, start = 8.dp, end = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!full) HorizontalDivider(color = dc.divider, modifier = Modifier.padding(bottom = 10.dp))
        ThingIcon(Icons.Rounded.Webhook, if (full) 56.dp else 44.dp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("DiscoAppHooks", color = dc.header, fontWeight = FontWeight.ExtraBold, fontSize = if (full) 18.sp else 16.sp)
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.clip(CircleShape).background(dc.brand.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 2.dp),
            ) { Text(BuildConfig.VERSION_NAME, color = dc.brand, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
        }
        Text(
            "Éditeur de messages Discord · Rust & Jetpack Compose",
            color = dc.muted, fontSize = 13.sp, textAlign = TextAlign.Center,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), modifier = Modifier.fillMaxWidth()) {
            if (repo.isNotBlank()) FooterLink(Icons.Rounded.Code, "GitHub") { vm.openUrl("https://github.com/$repo") }
            FooterLink(Icons.Rounded.NewReleases, "Nouveautés") { vm.showWhatsNew() }
            if (full) FooterLink(Icons.Rounded.Gavel, "Licence") { vm.openUrl("https://www.gnu.org/licenses/agpl-3.0.html") }
        }
        if (full) {
            Text(
                "Format de données, règles markdown et limites portés depuis Discohook (AGPL-3.0) : cette application l'est aussi.",
                color = dc.muted, fontSize = 12.sp, textAlign = TextAlign.Center, lineHeight = 16.sp,
            )
        }
        Text(
            listOfNotNull(author?.let { "Fait par $it" }, "Inspiré de Discohook", "Non affilié à Discord").joinToString(" · "),
            color = dc.muted.copy(alpha = 0.8f), fontSize = 12.sp, textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun FooterLink(icon: ImageVector, label: String, onClick: () -> Unit) {
    val dc = Dc.c
    Row(
        Modifier.clip(CircleShape).background(dc.bgSecondary).border(1.dp, dc.border, CircleShape)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = dc.interactive, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, color = dc.header, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}
