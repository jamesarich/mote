@file:OptIn(ExperimentalMaterial3Api::class)

package dev.mote.client

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

private fun icon(vararg paths: String): ImageVector =
    ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
        for (path in paths) {
            addPath(
                pathData = addPathNodes(path),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
    }.build()

private const val KEYBOARD_BODY = "M4,6h16a2,2 0 0 1 2,2v8a2,2 0 0 1 -2,2H4a2,2 0 0 1 -2,-2V8a2,2 0 0 1 2,-2z"
private const val KEYBOARD_KEYS = "M6,10h0.01M10,10h0.01M14,10h0.01M18,10h0.01"

/** Outlined 24dp icons drawn for Mote, so the app carries no icon library. */
object MoteIcons {
    val Add by lazy { icon("M12,5v14M5,12h14") }
    val Edit by lazy { icon("M4,20h4L19,9l-4,-4L4,16z") }
    val Delete by lazy { icon("M5,7h14M10,7V4h4v3M7,7l1,13h8l1,-13") }
    val Warning by lazy { icon("M12,4L22,20H2z", "M12,10v4M12,17h0.01") }
    val ExpandMore by lazy { icon("M6,9l6,6l6,-6") }
    val ExpandLess by lazy { icon("M6,15l6,-6l6,6") }
    val Desktop by lazy { icon("M4,5h16a1,1 0 0 1 1,1v10a1,1 0 0 1 -1,1H4a1,1 0 0 1 -1,-1V6a1,1 0 0 1 1,-1z", "M9,21h6M12,17v4") }
    val Mouse by lazy { icon("M12,3a6,6 0 0 0 -6,6v6a6,6 0 0 0 12,0V9a6,6 0 0 0 -6,-6z", "M12,7v3") }
    val Check by lazy { icon("M5,12l5,5L20,7") }
    val Stats by lazy { icon("M5,20v-7M12,20V5M19,20v-4") }
    val Keys by lazy { icon(KEYBOARD_BODY, KEYBOARD_KEYS, "M7,14h10") }
    val Clipboard by lazy {
        icon(
            "M8,4H6a2,2 0 0 0 -2,2v14a2,2 0 0 0 2,2h12a2,2 0 0 0 2,-2V6a2,2 0 0 0 -2,-2h-2",
            "M9,2h6a1,1 0 0 1 1,1v2a1,1 0 0 1 -1,1H9a1,1 0 0 1 -1,-1V3a1,1 0 0 1 1,-1z",
        )
    }
    val OnScreenKeyboard by lazy {
        icon("M4,3h16a2,2 0 0 1 2,2v7a2,2 0 0 1 -2,2H4a2,2 0 0 1 -2,-2V5a2,2 0 0 1 2,-2z", "M6,7h0.01M10,7h0.01M14,7h0.01M18,7h0.01M7,10.5h10", "M9,18l3,3l3,-3")
    }
}

/** Material asks every icon-only control for a tooltip that names it. */
@Composable
fun Tip(label: String, anchor: TooltipAnchorPosition = TooltipAnchorPosition.Above, content: @Composable () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(anchor),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        content = content,
    )
}
