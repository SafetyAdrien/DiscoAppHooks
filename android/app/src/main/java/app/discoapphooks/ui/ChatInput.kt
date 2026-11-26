package app.discoapphooks.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.discoapphooks.AppViewModel
import app.discoapphooks.ui.theme.Dc

/**
 * Discord's chat input bar, drawn from the reference SVG (984 × 177 units,
 * one unit = 1/3 dp, i.e. the SVG's xxhdpi pixels): rounded pill, "+" on
 * the left, placeholder, emoji and voice message on the right. The gift
 * icon of the reference is intentionally left out.
 */
private object Svg {
    const val W = 984f
    const val H = 177f
    const val RADIUS = 50f
    const val STROKE = 2f

    // "+" : two strokes, round caps
    const val PLUS_CX = 83.5436f
    const val PLUS_CY = 88.4996f
    const val PLUS_HALF = 23.2154f
    const val PLUS_STROKE = 5.15897f

    const val TEXT_X = 148f

    const val EMOJI =
        "M774.882 62.7051C789.128 62.7053 800.677 74.254 800.677 88.5C800.677 102.746 789.128 114.295 774.882 114.295C760.636 114.295 749.087 102.746 749.087 88.5C749.087 74.2539 760.636 62.7051 774.882 62.7051ZM763.241 91.1074C763.242 93.8438 764.468 96.4684 766.651 98.4033C768.834 100.338 771.795 101.425 774.882 101.425C777.969 101.425 780.93 100.338 783.113 98.4033C785.295 96.4684 786.522 93.8438 786.522 91.1074H781.966C781.966 92.7728 781.219 94.3702 779.891 95.5479C778.562 96.7253 776.761 97.3866 774.882 97.3867C773.003 97.3867 771.201 96.7254 769.872 95.5479C768.544 94.3702 767.797 92.7728 767.797 91.1074H763.241ZM761.247 80.7617C758.805 80.7617 756.825 82.7414 756.825 85.1836C756.825 87.6257 758.805 89.6055 761.247 89.6055C763.689 89.6054 765.669 87.6257 765.669 85.1836C765.669 82.7414 763.689 80.7618 761.247 80.7617ZM788.148 80.7617C785.706 80.7619 783.726 82.7415 783.726 85.1836C783.726 87.6257 785.706 89.6053 788.148 89.6055C790.59 89.6055 792.57 87.6257 792.57 85.1836C792.57 82.7414 790.59 80.7617 788.148 80.7617Z"
    val VOICE = listOf(
        "M878.062 82.0512C878.062 80.6266 876.907 79.4717 875.482 79.4717C874.057 79.4717 872.903 80.6266 872.903 82.0512V94.9486C872.903 96.3732 874.057 97.5281 875.482 97.5281C876.907 97.5281 878.062 96.3732 878.062 94.9486V82.0512Z",
        "M885.8 107.846V69.1537C885.8 67.7291 886.961 66.5742 888.386 66.5742C889.81 66.5742 890.971 67.7291 890.971 69.1537V107.846C890.971 109.271 889.81 110.425 888.386 110.425C886.961 110.425 885.8 109.271 885.8 107.846Z",
        "M898.71 77.0258V99.9735C898.71 101.398 899.864 102.553 901.289 102.553C902.714 102.553 903.869 101.398 903.869 99.9735V77.0258C903.869 75.6012 902.714 74.4463 901.289 74.4463C899.864 74.4463 898.71 75.6012 898.71 77.0258Z",
        "M911.607 105.761V71.2396C911.607 69.815 912.762 68.6602 914.186 68.6602C915.611 68.6602 916.766 69.815 916.766 71.2396V105.761C916.766 107.185 915.611 108.34 914.186 108.34C912.762 108.34 911.607 107.185 911.607 105.761Z",
        "M924.504 94.9492V82.0479C924.504 80.6251 925.658 79.4717 927.081 79.4717C928.503 79.4717 929.656 80.6244 929.657 82.0468L929.662 94.9481C929.663 96.3728 928.508 97.5281 927.083 97.5281C925.659 97.5281 924.504 96.3735 924.504 94.9492Z",
    )

    // Touch targets (units): x ranges
    val PLUS_HIT = 0f..135f
    val EMOJI_HIT = 735f..815f
    val VOICE_HIT = 850f..955f

    // Cap height of the reference text (72.46 → 104.5 units)
    const val CAP_HEIGHT = 32.04f
}

private fun parse(d: String): Path = PathParser().parsePathString(d).toPath()

private val emojiPath by lazy { parse(Svg.EMOJI).apply { fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd } }
private val voicePaths by lazy { Svg.VOICE.map(::parse) }

@Composable
fun ChatInputBar(vm: AppViewModel, field: ActiveField, actions: RichActions?, modifier: Modifier = Modifier) {
    val dc = Dc.c
    val density = LocalDensity.current
    val unit: Dp = (1f / 3f).dp
    val height = unit * Svg.H
    // Roboto's cap height is ~0.711 em: same visual size as the reference text.
    val fontSize = with(density) { (unit * (Svg.CAP_HEIGHT / 0.711f)).toSp() }

    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!text.isNullOrBlank()) {
            val current = field.text()
            val prefix = if (current.isNotEmpty() && !current.endsWith(" ") && !current.endsWith("\n")) " " else ""
            field.insert(prefix + text)
            field.focus()
        }
    }

    val channelName = vm.guild?.channels?.firstOrNull { c -> c.id == vm.targets.firstOrNull { it.enabled }?.channelId }?.name
    val current = field.text()

    BoxWithConstraints(modifier.fillMaxWidth().height(height)) {
        val widthUnits = with(density) { maxWidth.toPx() } / with(density) { unit.toPx() }
        // Right-anchored elements keep their distance to the right edge.
        val rightShift = widthUnits - Svg.W

        Canvas(Modifier.matchParentSize()) {
            val u = unit.toPx()
            scale(u, u, pivot = Offset.Zero) {
                // pill
                drawRoundRect(
                    color = dc.chatBg,
                    topLeft = Offset(1f, 1f),
                    size = Size(widthUnits - 2f, Svg.H - 2f),
                    cornerRadius = CornerRadius(Svg.RADIUS),
                )
                drawRoundRect(
                    color = dc.chatBorder,
                    topLeft = Offset(1f, 1f),
                    size = Size(widthUnits - 2f, Svg.H - 2f),
                    cornerRadius = CornerRadius(Svg.RADIUS),
                    style = Stroke(width = Svg.STROKE),
                )
                drawPlus(this, dc.chatIcon)
                translate(left = rightShift) {
                    drawPath(emojiPath, dc.chatIcon)
                    voicePaths.forEach { drawPath(it, dc.chatIcon) }
                }
            }
        }

        // Text area: from the reference text start to the emoji hit zone
        val textStart = unit * Svg.TEXT_X
        val textEnd = unit * (Svg.EMOJI_HIT.start + rightShift)
        Box(
            Modifier
                .padding(start = textStart)
                .width((textEnd - textStart).coerceAtLeast(0.dp))
                .fillMaxHeight()
                .clickable(remember { MutableInteractionSource() }, indication = null) { field.focus() },
            contentAlignment = Alignment.CenterStart,
        ) {
            val empty = current.isBlank()
            Text(
                if (empty) "Message #${channelName ?: (field.label?.lowercase() ?: "salon")}" else current.replace('\n', ' '),
                color = if (empty) dc.chatPlaceholder else dc.text,
                fontSize = fontSize,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        HitZone(unit, Svg.PLUS_HIT.start, Svg.PLUS_HIT.endInclusive, "Importer un fichier") {
            if (field.rich != null) actions?.openImport(field)
        }
        HitZone(unit, Svg.EMOJI_HIT.start + rightShift, Svg.EMOJI_HIT.endInclusive + rightShift, "Emoji") {
            actions?.openEmojis(field)
        }
        HitZone(unit, Svg.VOICE_HIT.start + rightShift, Svg.VOICE_HIT.endInclusive + rightShift, "Dictée vocale") {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Dicte ton message")
            try {
                speech.launch(intent)
            } catch (e: ActivityNotFoundException) {
                vm.toast("Dictée vocale indisponible sur cet appareil")
            }
        }
    }
}

private fun drawPlus(scope: DrawScope, color: androidx.compose.ui.graphics.Color) = with(scope) {
    val stroke = Svg.PLUS_STROKE
    drawLine(
        color, Offset(Svg.PLUS_CX, Svg.PLUS_CY - Svg.PLUS_HALF), Offset(Svg.PLUS_CX, Svg.PLUS_CY + Svg.PLUS_HALF),
        strokeWidth = stroke, cap = StrokeCap.Round,
    )
    drawLine(
        color, Offset(Svg.PLUS_CX - Svg.PLUS_HALF, Svg.PLUS_CY), Offset(Svg.PLUS_CX + Svg.PLUS_HALF, Svg.PLUS_CY),
        strokeWidth = stroke, cap = StrokeCap.Round,
    )
}

@Composable
private fun BoxWithConstraintsScope.HitZone(unit: Dp, fromUnits: Float, toUnits: Float, description: String, onClick: () -> Unit) {
    Box(
        Modifier
            .padding(start = unit * fromUnits.coerceAtLeast(0f))
            .width(unit * (toUnits - fromUnits))
            .fillMaxHeight()
            .padding(vertical = unit * 22f)
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick, onClickLabel = description),
    )
}
