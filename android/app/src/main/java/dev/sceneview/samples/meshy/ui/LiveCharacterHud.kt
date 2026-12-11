package dev.sceneview.samples.meshy.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val CharacterOrange = Color(0xFFF97316)
private val Glass = Color(0xFF0B0F1A)
private val GlassBorder = Color.White.copy(alpha = .14f)
private val PrimaryText = Color(0xFFF8FAFC)
private val SecondaryText = Color(0xFFE2E8F0)
private val InactiveChip = Color(0xFF161E31)

internal val CharacterActions = listOf(
    "Big_Wave_Hello" to "Wave",
    "Hip_Hop_Dance" to "Dance",
    "jumping_jacks" to "Jumping Jacks",
    "Idle" to "Idle",
)

internal fun characterActionLabel(clip: String, generatedClip: String?, generatedLabel: String?): String =
    if (clip == generatedClip) generatedLabel?.take(28) ?: "Make it…"
    else CharacterActions.firstOrNull { it.first == clip }?.second ?: clip.replace('_', ' ')

/** All chrome is translucent; the AR camera continues behind the safe drawing insets. */
@Composable
internal fun CharacterTopBar(
    status: String,
    generating: Boolean,
    onBack: () -> Unit,
    onRecenter: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CharacterRoundButton("Back", onBack) { HudIcon(HudSymbol.Back) }
        Box(Modifier.weight(1f)) {
            Row(Modifier.glass(.72f, CircleShape).heightIn(min = 40.dp)
                .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (generating) {
                    val pulse = rememberInfiniteTransition(label = "Motion request")
                    val alpha by pulse.animateFloat(.35f, 1f,
                        infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "Request pulse")
                    Box(Modifier.size(6.dp).background(CharacterOrange.copy(alpha = alpha), CircleShape))
                }
                Text(status, color = PrimaryText, fontSize = 12.sp, lineHeight = 16.sp,
                    fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        CharacterRoundButton("Recenter", onRecenter) { HudIcon(HudSymbol.Recenter) }
    }
}

/** 116 dp at default font size: two compact rows and the always-visible cost caption. */
@Composable
internal fun CharacterDock(
    availableClips: Set<String>,
    activeClip: String?,
    generatedClip: String?,
    generatedLabel: String?,
    placed: Boolean,
    generating: Boolean,
    prompt: String,
    onPromptChange: (String) -> Unit,
    onPlay: (String) -> Unit,
    onGenerate: (() -> Unit)?,
    message: String?,
    onResume: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val canSend = onGenerate != null && !generating && prompt.isNotBlank()
    val send = {
        if (canSend) {
            keyboard?.hide()
            focus.clearFocus()
            onGenerate?.invoke()
        }
    }
    Column(modifier.glass(.78f, RoundedCornerShape(24.dp)).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val chips = CharacterActions + listOfNotNull(generatedClip?.let {
                it to (generatedLabel?.take(28) ?: "Make it…")
            })
            chips.forEach { (clip, label) ->
                val enabled = placed && !generating && clip in availableClips
                val selected = activeClip == clip
                Box(Modifier.clip(CircleShape)
                    .background(if (selected) CharacterOrange else InactiveChip)
                    .selectable(selected, enabled = enabled, role = Role.Tab, onClick = { onPlay(clip) })
                    .heightIn(min = 32.dp).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                    Text(label, color = (if (selected) Color.White else SecondaryText)
                        .copy(alpha = if (enabled || selected) 1f else .5f), fontSize = 11.sp, lineHeight = 14.sp,
                        fontWeight = FontWeight.Medium, maxLines = 1)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BasicTextField(value = prompt, onValueChange = { onPromptChange(it.take(400)) },
                modifier = Modifier.weight(1f).clip(CircleShape).background(InactiveChip)
                    .semantics { contentDescription = "Make it… motion prompt" }
                    .padding(horizontal = 12.dp, vertical = 11.dp),
                enabled = !generating && onGenerate != null, singleLine = true,
                textStyle = TextStyle(color = PrimaryText, fontSize = 12.sp, lineHeight = 16.sp),
                cursorBrush = SolidColor(CharacterOrange),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                decorationBox = { field ->
                    Box {
                        if (prompt.isEmpty()) Text("Type a motion… e.g. moonwalk", color = SecondaryText.copy(alpha = .65f),
                            fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                })
            CharacterRoundButton(if (generating) "Generating motion" else "Send motion · 6 credits",
                send, enabled = canSend, orange = true) {
                if (generating) CircularProgressIndicator(Modifier.size(17.dp), color = Color.White,
                    strokeWidth = 1.5.dp, trackColor = Color.Transparent)
                else HudIcon(HudSymbol.Send)
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (generating) Text("Meshy Text-to-Motion", color = SecondaryText, fontSize = 10.sp, lineHeight = 12.sp,
                modifier = Modifier.background(InactiveChip, CircleShape).padding(horizontal = 6.dp, vertical = 1.dp))
            Text("6 credits", color = SecondaryText.copy(alpha = .7f), fontSize = 10.sp, lineHeight = 12.sp)
        }
        // Failures and resumable tasks remain reachable without a modal hiding the floor.
        if (!generating && message != null) Text(message, color = SecondaryText, fontSize = 11.sp, lineHeight = 14.sp,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp))
        if (onResume != null) Text("Resume task", color = CharacterOrange, fontSize = 12.sp, lineHeight = 16.sp,
            modifier = Modifier.clip(CircleShape).clickable(onClick = onResume).padding(8.dp))
    }
}

internal fun Modifier.glass(alpha: Float, shape: androidx.compose.ui.graphics.Shape): Modifier =
    clip(shape).background(Glass.copy(alpha = alpha)).border(1.dp, GlassBorder, shape)

@Composable
internal fun CharacterRoundButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    orange: Boolean = false,
    content: @Composable () -> Unit,
) {
    val background = if (orange) Modifier.background(CharacterOrange.copy(alpha = if (enabled) 1f else .7f), CircleShape)
        else Modifier.glass(.72f, CircleShape)
    Box(Modifier.size(40.dp).clip(CircleShape).then(background)
        .semantics { contentDescription = label }
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        content()
    }
}

internal enum class HudSymbol { Back, Recenter, Send }

@Composable
internal fun HudIcon(symbol: HudSymbol) {
    Canvas(Modifier.size(20.dp)) {
        val stroke = 1.8.dp.toPx()
        fun point(x: Float, y: Float) = Offset(size.width * x, size.height * y)
        when (symbol) {
            HudSymbol.Back -> {
                drawLine(PrimaryText, point(.8f, .5f), point(.2f, .5f), stroke, StrokeCap.Round)
                drawPath(Path().apply {
                    moveTo(size.width * .45f, size.height * .2f)
                    lineTo(size.width * .15f, size.height * .5f)
                    lineTo(size.width * .45f, size.height * .8f)
                }, PrimaryText, style = Stroke(stroke, cap = StrokeCap.Round))
            }
            HudSymbol.Recenter -> {
                drawCircle(PrimaryText, size.width * .27f, style = Stroke(stroke))
                listOf(.05f to .25f, .75f to .95f).forEach { (from, to) ->
                    drawLine(PrimaryText, point(from, .5f), point(to, .5f), stroke, StrokeCap.Round)
                    drawLine(PrimaryText, point(.5f, from), point(.5f, to), stroke, StrokeCap.Round)
                }
            }
            HudSymbol.Send -> {
                drawPath(Path().apply {
                    moveTo(size.width * .2f, size.height * .4f)
                    lineTo(size.width * .5f, size.height * .1f)
                    lineTo(size.width * .8f, size.height * .4f)
                }, Color.White, style = Stroke(stroke, cap = StrokeCap.Round))
                drawLine(Color.White, point(.5f, .15f), point(.5f, .85f), stroke, StrokeCap.Round)
            }
        }
    }
}
