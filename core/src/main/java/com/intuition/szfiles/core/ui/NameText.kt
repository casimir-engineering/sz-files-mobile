package com.intuition.szfiles.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints

/**
 * A file name on up to [maxLines] lines that keeps its extension when it doesn't fit: `IMG_2024…0915.jpg`
 * (DESIGN.md § 5). Measured and drawn in one pass (no subcomposition), so it is cheap in grids.
 */
@Composable
fun FileNameText(
    name: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = 2,
    textAlign: TextAlign = TextAlign.Center,
) {
    val measurer = rememberTextMeasurer(cacheSize = 8)
    val s = style.copy(color = color, textAlign = textAlign)
    val holder = remember { arrayOfNulls<TextLayoutResult>(1) }
    Box(
        modifier
            .semantics { text = AnnotatedString(name) }
            .layout { m, c ->
                val w = if (c.hasBoundedWidth) c.maxWidth else Int.MAX_VALUE
                val tc = Constraints(maxWidth = w)
                fun fit(t: String) = measurer.measure(t, s, maxLines = maxLines, constraints = tc)
                var r = fit(name)
                if (r.hasVisualOverflow) {
                    val dot = name.lastIndexOf('.')
                    val ext = if (dot > 0 && name.length - dot <= 8) name.substring(dot) else ""
                    val stem = name.removeSuffix(ext)
                    // Keep the start and the last few characters of the stem; find the longest that fits.
                    val tail = minOf(4, stem.length / 3)
                    var lo = 1; var hi = stem.length - tail
                    var best = fit(stem.take(1) + "…" + stem.takeLast(tail) + ext)
                    while (lo <= hi) {
                        val mid = (lo + hi) / 2
                        val t = fit(stem.take(mid) + "…" + stem.takeLast(tail) + ext)
                        if (t.hasVisualOverflow) hi = mid - 1 else { best = t; lo = mid + 1 }
                    }
                    r = best
                }
                holder[0] = r
                val width = if (c.hasBoundedWidth) c.maxWidth else r.size.width
                val p = m.measure(Constraints.fixed(width, r.size.height))
                layout(width, r.size.height) { p.place(0, 0) }
            }
            .drawBehind {
                val r = holder[0] ?: return@drawBehind
                drawText(r)
            },
    )
}
