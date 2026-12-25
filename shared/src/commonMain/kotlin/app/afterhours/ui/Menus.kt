package app.afterhours.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import app.afterhours.core.tr

/**
 * The menu from the film: a rounded dark panel with a hairline rim and a deep soft shadow, items with rounded highlights,
 * and destructive ones in red. It grows in from where it opens: beside the pointer for a right-click ([at], in the
 * anchor's own coordinates), or under its button, and above it when there isn't room below. When there's room on neither side,
 * it goes over the button, and a long one scrolls.
 */
@Composable
fun GlassMenu(expanded: Boolean, onDismiss: () -> Unit, at: IntOffset? = null, width: Dp = 232.dp, content: @Composable ColumnScope.() -> Unit) {
    if (!expanded) return
    val touch = LocalTouch.current
    val density = LocalDensity.current
    val air = if (touch) 48.dp else 10.dp            // on Android the menu is a window of its own, which has to be big enough for its shadow
    val spare = with(density) { (air - 10.dp).roundToPx() }
    val top = WindowInsets.safeDrawing.getTop(density)                   // between the system's bars, and above the keyboard
    val bottom = LocalWindowInfo.current.containerSize.height - WindowInsets.safeDrawing.getBottom(density)
    val tallest = with(density) { (bottom - top).toDp() - 20.dp }.coerceIn(88.dp, 460.dp)
    val provider = remember(at, spare, top, bottom) {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
                val w = popupContentSize.width - spare * 2
                val h = popupContentSize.height - spare * 2
                val x = (anchorBounds.left + (at?.x ?: 0)).coerceIn(0, (windowSize.width - w).coerceAtLeast(0))
                val below = if (at != null) anchorBounds.top + at.y else anchorBounds.bottom + 4
                val above = (if (at != null) anchorBounds.top + at.y else anchorBounds.top - 4) - h
                val y = when { below + h <= bottom -> below; above >= top -> above; else -> (bottom - h).coerceAtLeast(top) }
                return IntOffset(x - spare, y - spare)
            }
        }
    }
    val shown = remember { MutableTransitionState(false) }.apply { targetState = true }
    Popup(popupPositionProvider = provider, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true, clippingEnabled = !touch)) {
        AnimatedVisibility(shown, enter = fadeIn(tween(140)) + scaleIn(tween(220, easing = Motion.EaseOut), initialScale = 0.92f, transformOrigin = TransformOrigin(0f, 0f))) {
            val shape = RoundedCornerShape(if (touch) 20.dp else 14.dp)
            val dark = look.dark
            val aside = if (touch) Modifier.pointerInput(Unit) { detectTapGestures { onDismiss() } } else Modifier        // a tap beside it, in that spare room
            Column(aside.padding(air).width(if (touch) width + 28.dp else width).heightIn(max = tallest)
                .shadow(if (touch) 18.dp else 26.dp, shape, ambientColor = Color(0x80000000), spotColor = Color(0x80000000)).clip(shape)
                .background(if (dark) Color(0xF2282830) else Color(0xF7FAFAFC))
                .border(1.dp, if (dark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.08f), shape)
                .then(if (touch) Modifier.pointerInput(Unit) { detectTapGestures { } } else Modifier)
                .verticalScroll(rememberScrollState()).padding(horizontal = if (touch) 0.dp else 6.dp, vertical = 6.dp), content = content)
        }
    }
}

/**
 * An item in a menu: a rounded highlight under the pointer or the finger, a tick when it's the one in use, red when it removes something.
 * The [icon] only shows on touch screens, where the rows are tall enough for a finger.
 */
@Composable
fun MenuItem(text: String, onClick: () -> Unit, checked: Boolean = false, danger: Boolean = false, note: String? = null, icon: ImageVector? = null) {
    val ia = remember { MutableInteractionSource() }
    val hovered by ia.collectIsHoveredAsState()
    val pressed by ia.collectIsPressedAsState()
    val touch = LocalTouch.current
    val menu = LocalLiftedMenu.current
    val choice = remember { Choice() }
    SideEffect { choice.click = onClick }
    if (menu != null) DisposableEffect(menu) { menu.choices.add(choice); onDispose { menu.choices.remove(choice) } }
    val lit = hovered || touch && pressed || menu != null && menu.under === choice
    val color = when { danger -> if (look.dark) Color(0xFFFF8A8A) else Color(0xFFD93D3D); checked -> look.accent; else -> look.text }
    val row = if (touch) Modifier.padding(horizontal = 6.dp).fillMaxWidth().heightIn(min = 44.dp) else Modifier.fillMaxWidth()
    Row(row.onPlaced { choice.place = it }.clip(RoundedCornerShape(if (touch) 14.dp else 8.dp)).background(if (lit) look.text.copy(alpha = 0.08f) else Color.Transparent)
        .hoverable(ia).clickable(ia, null, role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        if (touch && icon != null) Icon(icon, contentDescription = null, tint = color, modifier = Modifier.padding(end = 13.dp).size(20.dp))
        Text(text, style = Type.body.copy(fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal), color = color, modifier = Modifier.weight(1f))
        if (note != null) Text(note, style = Type.cardSub, color = look.text2, modifier = Modifier.padding(start = 8.dp))
        if (checked) Icon(WebIcons.Check, contentDescription = tr("In use"), tint = look.accent, modifier = Modifier.padding(start = 8.dp).size(if (touch) 20.dp else 16.dp))
    }
}

/** A small heading inside a menu. */
@Composable
fun MenuLabel(text: String) = Text(text, style = Type.meta, color = look.text3,
    modifier = Modifier.padding(start = if (LocalTouch.current) 18.dp else 12.dp, end = 12.dp, top = 6.dp, bottom = 4.dp))

/** A fine line between the groups in a menu (touch screens only). */
@Composable
fun MenuRule() { if (LocalTouch.current) Separator(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) }
