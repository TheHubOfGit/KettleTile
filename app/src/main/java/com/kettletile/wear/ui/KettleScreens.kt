package com.kettletile.wear.ui

import android.app.Activity
import android.app.RemoteInput
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Text
import androidx.wear.input.RemoteInputIntentHelper
import com.kettletile.wear.kettle.KettleController
import com.kettletile.wear.kettle.KettlePrefs
import com.kettletile.wear.kettle.Temp
import kotlin.math.roundToInt

@Composable
fun KettleScreen(onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    val k by KettleController.state.collectAsState()
    val s by KettlePrefs.state.collectAsState()
    LifecycleStartEffect(Unit) {
        KettleController.watch()
        onStopOrDispose { KettleController.unwatch() }
    }
    if (!k.hasKey) {
        KettleKeyScreen()
        return
    }
    val unit = s.tempUnit
    var targetF by remember { mutableStateOf(k.targetF ?: s.lastTargetF) }
    var userEdited by remember { mutableStateOf(false) }
    LaunchedEffect(k.heating) { if (!k.heating) userEdited = false }
    LaunchedEffect(k.targetF) {
        if (!k.heating && !userEdited) {
            k.targetF?.let { if (it in 104..212) targetF = it }
        }
    }
    // While heating, show the target the kettle reports, so a mismatch can't hide behind the watch's own number.
    val heatTargetF = if (k.heating) k.targetF ?: targetF else targetF
    val shownTarget = Temp.fromF(heatTargetF.toDouble(), unit).roundToInt()
    val current = k.currentF?.let { Temp.fromF(it.toDouble(), unit).roundToInt() }
    val focus = rememberFocus()
    val presets = if (unit == "C") listOf(88, 92, 94, 96) else listOf(190, 197, 201, 205)

    fun step(d: Int) {
        // One step is one degree in the shown unit.
        val nextShown = shownTarget + d
        val nextF = Temp.toF(nextShown.toDouble(), unit).roundToInt().coerceIn(104, 212)
        userEdited = true
        targetF = nextF
        KettlePrefs.update { it.copy(lastTargetF = nextF) }
        if (nextShown in presets) Haptics.major(ctx) else Haptics.tick(ctx)
    }

    // While the kettle heats, the crown does nothing: the target is set and the gauge is showing.
    Box(Modifier.fillMaxSize().crown(focus) { if (!k.heating && k.sending == null) step(it) }) {
        if (k.heating) {
            val start = 68.0
            val f = (((k.currentF ?: 68) - start) / (heatTargetF - start).coerceAtLeast(1.0)).toFloat()
            Gauge(f, colorOf = { x -> barColor(x * 9.0) })
        } else {
            // Unobtrusive top pill for °F/°C and key settings when idle.
            Text(
                "°$unit · •••",
                fontSize = 10.sp,
                color = C.dim,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 6.dp)
                    .clip(RoundedCornerShape(50))
                    .clickable(onClick = onOpenSettings)
                    .padding(horizontal = 10.dp, vertical = 3.dp),
            )
        }
        AboveEdge {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                if (k.heating) {
                    Label(if (k.holding) "holding $shownTarget°$unit" else "heating to $shownTarget°$unit")
                    val f = (((k.currentF ?: 68) - 68.0) / (heatTargetF - 68.0).coerceAtLeast(1.0))
                    Big("${current ?: "—"}°", color = barColor(f * 9.0))
                    Text(
                        if (k.holding) "${k.holdRemainingSec / 60} min hold left"
                        else if (k.onBase == false) "off base"
                        else "on base",
                        color = C.dim,
                        fontSize = 12.sp,
                    )
                } else {
                    Label("target")
                    Big("$shownTarget°$unit")
                    Text(
                        if (current != null) "Water now $current°$unit"
                        else if (k.busy) "Connecting to kettle…"
                        else if (k.error != null) "Not connected"
                        else "Turn the crown to set",
                        color = C.dim,
                        fontSize = 12.sp,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        presets.forEach { p ->
                            SmallPill(
                                "$p",
                                {
                                    val nextF = Temp.toF(p.toDouble(), unit).roundToInt().coerceIn(104, 212)
                                    userEdited = true
                                    targetF = nextF
                                    KettlePrefs.update { it.copy(lastTargetF = nextF) }
                                    Haptics.major(ctx)
                                },
                                primary = p == shownTarget,
                            )
                        }
                    }
                }
                k.error?.let {
                    Text(it, color = C.red, fontSize = 10.sp, textAlign = TextAlign.Center)
                }
            }
        }
        when {
            k.sending != null -> BottomButton("${k.sending}…", {}, secondary = true)
            k.heating -> BottomButton("Stop", { KettleController.stop() }, stop = true)
            else -> BottomButton("Heat & hold", { KettleController.start(targetF) })
        }
    }
}

@Composable
fun KettleKeyScreen(onSaved: (() -> Unit)? = null) {
    var msg by remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val text = if (res.resultCode == Activity.RESULT_OK && res.data != null)
            RemoteInput.getResultsFromIntent(res.data!!)?.getCharSequence("key")?.toString() else null
        if (text != null) {
            val err = KettleController.saveKeyHex(text.replace(" ", ""))
            msg = err ?: "Key saved."
            if (err == null) onSaved?.invoke()
        }
    }
    Box(Modifier.fillMaxSize()) {
        AboveEdge {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text("Kettle key", fontSize = 15.sp)
                Text(
                    "Enter the 32-character COSORI pairing key. It is stored in the watch's keystore.",
                    color = C.dim,
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                )
                msg?.let { Text(it, color = C.acc, fontSize = 11.sp, textAlign = TextAlign.Center) }
            }
        }
        BottomButton("Enter key", {
            val intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
            RemoteInputIntentHelper.putRemoteInputsExtra(
                intent,
                listOf(RemoteInput.Builder("key").setLabel("Kettle key (hex)").build()),
            )
            launcher.launch(intent)
        })
    }
}

/** The kettle as a compact live bar that fills while it heats. Tap to start heating or stop. */
@Composable
fun KettleBar(targetF: Int, unit: String, modifier: Modifier = Modifier) {
    val k by KettleController.state.collectAsState()
    if (!k.hasKey) return
    val ctx = LocalContext.current
    fun shown(f: Int) = Temp.fromF(f.toDouble(), unit).roundToInt()
    val goalF = if (k.heating) (k.targetF ?: targetF) else targetF
    val offline = !k.connected && k.error != null
    val fraction = when {
        k.holding -> 1f
        k.heating && k.currentF != null -> ((k.currentF!! - 70f) / (goalF - 70f)).coerceIn(0f, 1f)
        else -> 0f
    }
    val (title, sub) = when {
        k.sending != null -> (if (k.sending == "Stopping") "Stopping kettle…" else "Starting kettle…") to "Sending to the kettle"
        offline -> (if (k.heating) "Stop heating" else "Heat water to ${shown(targetF)}°$unit") to "Kettle offline · tap to retry"
        k.holding -> "${k.currentF?.let { "${shown(it)}°" } ?: "…"} · holding ${shown(goalF)}°$unit" to "Ready · tap to stop"
        k.heating -> "${k.currentF?.let { "${shown(it)}°" } ?: "…"} → ${shown(goalF)}°$unit" to "Heating · tap to stop"
        else -> "Heat water to ${shown(targetF)}°$unit" to (if (k.busy) "Connecting to kettle…" else k.currentF?.let { "Kettle now ${shown(it)}°" } ?: "Kettle")
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(46.dp)
            .background(C.card, RoundedCornerShape(23.dp))
            .clip(RoundedCornerShape(23.dp))
            .clickable(enabled = k.sending == null) {
                if (k.heating) KettleController.stop() else KettleController.start(targetF)
                Haptics.major(ctx)
            },
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction)
                .background(if (k.holding) Color(0xFF4A3418) else Color(0xFF5A2A1C)),
        )
        Column(
            Modifier.fillMaxSize().padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, fontSize = 14.sp, color = if (k.heating) C.red else C.acc, maxLines = 1)
            Text(sub, fontSize = 10.sp, color = C.dim, maxLines = 1)
        }
    }
}

@Composable
fun KettleSettingsScreen(onEditKey: () -> Unit, onKeyCleared: () -> Unit) {
    val s by KettlePrefs.state.collectAsState()
    val k by KettleController.state.collectAsState()
    ListScreen(title = "Settings") {
        item {
            RowButton(
                label = "Temperature unit",
                secondary = if (s.tempUnit == "C") "Celsius (°C)" else "Fahrenheit (°F)",
            ) {
                KettlePrefs.update { it.copy(tempUnit = if (it.tempUnit == "C") "F" else "C") }
            }
        }
        item {
            Toggle(
                label = "Crown haptics",
                checked = s.haptics,
                onChange = { on -> KettlePrefs.update { it.copy(haptics = on) } },
            )
        }
        item {
            Toggle(
                label = "Keep screen on",
                secondary = "While heating",
                checked = s.keepScreenOn,
                onChange = { on -> KettlePrefs.update { it.copy(keepScreenOn = on) } },
            )
        }
        item {
            RowButton(
                label = "Update pairing key",
                secondary = if (k.hasKey) "Key saved" else "Not set",
                onClick = onEditKey,
            )
        }
        if (k.hasKey) {
            item {
                RowButton("Clear pairing key") {
                    KettleController.clearKey()
                    onKeyCleared()
                }
            }
        }
    }
}
