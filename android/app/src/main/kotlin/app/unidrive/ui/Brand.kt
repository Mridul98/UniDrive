package app.unidrive.ui

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * The UniDrive mark: a U cut into three pieces (your Google accounts, none of which holds a whole
 * file) around a dot (your key). Same outlines as the launcher icon (res/drawable/ic_launcher_foreground.xml),
 * in a 100 x 100 box. Every animation in the app is this mark acting out what is really happening.
 */
private const val LEFT = "M19 56 V18 A9 9 0 0 1 37 18 V56 A13 13 0 0 0 39.21 63.25 L26.38 76.08 A31 31 0 0 1 19 56 Z"
private const val BOTTOM = "M29.92 79.62 A31 31 0 0 0 70.08 79.62 L57.25 66.79 A13 13 0 0 1 42.75 66.79 Z"
private const val RIGHT = "M81 56 V18 A9 9 0 0 0 63 18 V56 A13 13 0 0 1 60.79 63.25 L73.62 76.08 A31 31 0 0 0 81 56 Z"
private val pieces by lazy { listOf(LEFT, BOTTOM, RIGHT).map { PathParser().parsePathString(it).toPath() } }

/** Where each piece starts when it flies in, and where it goes when a file is split up (mark units). */
private val apart = listOf(Offset(-34f, -22f), Offset(0f, 34f), Offset(34f, -22f))
private val away = listOf(Offset(-46f, -6f), Offset(0f, 40f), Offset(46f, -6f))

object MarkColors {
    val onInk = listOf(Color(0xFF6B8BFF), Color(0xFF2DD4BF), Color(0xFFB79CFF))
    val onLight = listOf(Color(0xFF2F5BEA), Color(0xFF0D9488), Color(0xFF7C3AED))
}

/** True when the person has turned animations off (Settings > Accessibility > Remove animations). */
@Composable
fun reduceMotion(): Boolean {
    val cr = LocalContext.current.contentResolver
    return remember { Settings.Global.getFloat(cr, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

/** The mark, drawn at any size. [shift] and [alpha] move and fade each piece; [dot] null leaves the key out. */
@Composable
fun Mark(
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    colors: List<Color> = if (LocalUni.current.dark) MarkColors.onInk else MarkColors.onLight,
    dot: Color? = LocalUni.current.ink,
    shift: List<Offset> = listOf(Offset.Zero, Offset.Zero, Offset.Zero),
    alpha: List<Float> = listOf(1f, 1f, 1f),
    dotScale: Float = 1f,
    description: String? = null,
) {
    val m = if (description != null) modifier.semantics { contentDescription = description } else modifier
    Canvas(m.size(size)) {
        val k = this.size.minDimension / 100f
        scale(k, pivot = Offset.Zero) {
            pieces.forEachIndexed { i, p ->
                if (alpha[i] > 0f) translate(shift[i].x, shift[i].y) { drawPath(p, colors[i].copy(alpha = colors[i].alpha * alpha[i])) }
            }
            if (dot != null && dotScale > 0f) drawCircle(dot, 7f * dotScale, Offset(50f, 56f))
        }
    }
}

/** The app icon: the mark on an ink tile. */
@Composable
fun AppIcon(size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(RoundedCornerShape(size * 0.24f)).background(Color(0xFF0E1525)), Alignment.Center) {
        Mark(size = size * 0.78f, colors = MarkColors.onInk, dot = Color.White)
    }
}

private fun ease(t: Float) = FastOutSlowInEasing.transform(t.coerceIn(0f, 1f))

/**
 * Seal: the pieces arrive from each account, then the key drops in. Plays once (the splash, a pool
 * opening) and calls [onDone]; with [loop] it repeats for as long as something is loading.
 */
@Composable
fun SealMark(size: Dp, modifier: Modifier = Modifier, colors: List<Color>? = null, dot: Color? = null, loop: Boolean = false, description: String? = null, onDone: () -> Unit = {}) {
    val still = reduceMotion()
    val t = remember { Animatable(if (still) 1f else 0f) }
    LaunchedEffect(loop, still) {
        if (still) { onDone(); return@LaunchedEffect }
        do {
            t.snapTo(0f)
            t.animateTo(1f, tween(1100, easing = LinearEasing))
            if (loop) kotlinx.coroutines.delay(900)
        } while (loop)
        onDone()
    }
    val p = t.value
    // Each piece takes 45% of the time, one after another; the dot pops in at the end.
    val shares = List(3) { i -> ease((p - i * 0.15f) / 0.45f) }
    val pop = ((p - 0.7f) / 0.3f).coerceIn(0f, 1f).let { if (it < 0.6f) it / 0.6f * 1.25f else 1.25f - (it - 0.6f) / 0.4f * 0.25f }
    Mark(
        modifier, size,
        colors = colors ?: if (LocalUni.current.dark) MarkColors.onInk else MarkColors.onLight,
        dot = dot ?: LocalUni.current.ink,
        shift = List(3) { i -> apart[i] * (1f - shares[i]) },
        alpha = shares,
        dotScale = pop,
        description = description,
    )
}

/** Working: the pieces glow one after another. For waits where real progress can't be shown. */
@Composable
fun WorkingMark(size: Dp, modifier: Modifier = Modifier, colors: List<Color>? = null, dot: Color? = null, description: String? = "Working") {
    val still = reduceMotion()
    val tr = rememberInfiniteTransition(label = "working")
    val a = List(3) { i ->
        if (still) 1f else tr.animateFloat(
            0.25f, 0.25f,
            infiniteRepeatable(keyframes { durationMillis = 1500; 0.25f at 0; 1f at 500; 0.25f at 1000 }, RepeatMode.Restart, androidx.compose.animation.core.StartOffset(i * 250)),
            label = "piece$i",
        ).value
    }
    Mark(modifier, size, colors ?: if (LocalUni.current.dark) MarkColors.onInk else MarkColors.onLight, dot ?: LocalUni.current.ink, alpha = a, description = description)
}

/** Split (uploading) or gather (downloading): pieces leave for the accounts, or come back from them. */
@Composable
fun TransferMark(size: Dp, upload: Boolean, modifier: Modifier = Modifier, colors: List<Color>? = null, dot: Color? = null) {
    val still = reduceMotion()
    val tr = rememberInfiniteTransition(label = "transfer")
    val t = if (still) 0f else tr.animateFloat(0f, 1f, infiniteRepeatable(tween(2400, easing = LinearEasing)), label = "t").value
    // Uploading: whole, then pieces drift out and fade, then reappear. Downloading is the same, backwards.
    val u = if (upload) t else 1f - t
    val out = ease(((u - 0.15f) / 0.45f))
    val back = ((u - 0.7f) / 0.25f).coerceIn(0f, 1f)
    Mark(
        modifier, size,
        colors = colors ?: if (LocalUni.current.dark) MarkColors.onInk else MarkColors.onLight,
        dot = dot ?: LocalUni.current.ink,
        shift = List(3) { i -> if (back > 0f) Offset.Zero else away[i] * out },
        alpha = List(3) { if (back > 0f) back else 1f - out },
        dotScale = if (back > 0f) back else 1f - out,
        description = if (upload) "Uploading" else "Downloading",
    )
}
