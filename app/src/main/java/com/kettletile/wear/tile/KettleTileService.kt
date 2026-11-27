package com.kettletile.wear.tile

import android.content.Context
import android.graphics.Color
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.kettletile.wear.MainActivity
import com.kettletile.wear.kettle.KettleController
import com.kettletile.wear.kettle.KettlePrefs
import com.kettletile.wear.kettle.KettleUi
import com.kettletile.wear.kettle.Temp
import kotlin.math.roundToInt

private const val ID_HEAT = "tile_heat"
private const val ID_STOP = "tile_stop"
private const val ID_OPEN = "tile_open"

private const val COLOR_BG = 0xFF000000.toInt()
private const val COLOR_ACC = 0xFFF0B565.toInt()
private const val COLOR_ACC_INK = 0xFF2A1904.toInt()
private const val COLOR_FG = 0xFFF2EBE1.toInt()
private const val COLOR_DIM = 0xFFA59C92.toInt()
private const val COLOR_TRACK = 0xFF2C2723.toInt()
private const val COLOR_CARD2 = 0xFF2C2723.toInt()
private const val COLOR_RED = 0xFFFF8A7A.toInt()
private const val COLOR_STOP_BG = 0xFF5A231D.toInt()

fun requestKettleTileUpdate(context: Context) {
    runCatching {
        TileService.getUpdater(context).requestUpdate(KettleTileService::class.java)
    }
}

class KettleTileService : TileService() {

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        KettlePrefs.init(this)
        KettleController.init(this)

        val clickedId = requestParams.currentState.lastClickableId
        when (clickedId) {
            ID_HEAT -> KettleController.start(KettlePrefs.current.lastTargetF)
            ID_STOP -> KettleController.stop()
            else -> KettleController.pollOnceAsync()
        }

        val k = KettleController.state.value
        val s = KettlePrefs.current
        val layout = buildLayout(k, s.tempUnit, s.lastTargetF)

        val freshnessMs = when {
            k.sending != null -> 5_000L
            k.heating && !k.holding -> 15_000L
            k.holding -> 60_000L
            else -> 15L * 60_000L
        }

        val timeline = TimelineBuilders.Timeline.Builder()
            .addTimelineEntry(
                TimelineBuilders.TimelineEntry.Builder()
                    .setLayout(LayoutElementBuilders.Layout.Builder().setRoot(layout).build())
                    .build(),
            )
            .build()

        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion("1")
            .setFreshnessIntervalMillis(freshnessMs)
            .setTileTimeline(timeline)
            .build()

        return Futures.immediateFuture(tile)
    }

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> {
        val res = ResourceBuilders.Resources.Builder()
            .setVersion(requestParams.version.ifEmpty { "1" })
            .build()
        return Futures.immediateFuture(res)
    }

    private fun buildLayout(k: KettleUi, unit: String, lastTargetF: Int): LayoutElementBuilders.LayoutElement {
        val heatTargetF = if (k.heating) k.targetF ?: lastTargetF else (k.targetF ?: lastTargetF)
        val shownTarget = Temp.fromF(heatTargetF.toDouble(), unit).roundToInt()
        val current = k.currentF?.let { Temp.fromF(it.toDouble(), unit).roundToInt() }

        val fraction = if (k.heating) {
            (((k.currentF ?: 68) - 68.0) / (heatTargetF - 68.0).coerceAtLeast(1.0)).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }
        val gaugeColor = argb(barColorInt(fraction * 9.0))

        val launchAction = ActionBuilders.LaunchAction.Builder()
            .setAndroidActivity(
                ActionBuilders.AndroidActivity.Builder()
                    .setPackageName(packageName)
                    .setClassName(MainActivity::class.java.name)
                    .build(),
            )
            .build()

        val root = LayoutElementBuilders.Box.Builder()
            .setWidth(DimensionBuilders.expand())
            .setHeight(DimensionBuilders.expand())
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(argb(COLOR_BG))
                            .build(),
                    )
                    .setClickable(
                        ModifiersBuilders.Clickable.Builder()
                            .setId(ID_OPEN)
                            .setOnClick(launchAction)
                            .build(),
                    )
                    .build(),
            )

        // Concentric 250° gauge arc when heating/holding (mirrors Compose Gauge).
        if (k.heating) {
            val sweep = 250f
            val trackArc = LayoutElementBuilders.Arc.Builder()
                .setAnchorAngle(DimensionBuilders.degrees(0f))
                .setAnchorType(LayoutElementBuilders.ARC_ANCHOR_CENTER)
                .addContent(
                    LayoutElementBuilders.ArcLine.Builder()
                        .setLength(DimensionBuilders.degrees(sweep))
                        .setThickness(DimensionBuilders.dp(7f))
                        .setColor(argb(COLOR_TRACK))
                        .build(),
                )
                .build()
            root.addContent(trackArc)

            val fillDeg = (sweep * fraction).coerceAtLeast(2f)
            val fillArc = LayoutElementBuilders.Arc.Builder()
                .setAnchorAngle(DimensionBuilders.degrees(-sweep / 2f))
                .setAnchorType(LayoutElementBuilders.ARC_ANCHOR_START)
                .addContent(
                    LayoutElementBuilders.ArcLine.Builder()
                        .setLength(DimensionBuilders.degrees(fillDeg))
                        .setThickness(DimensionBuilders.dp(7f))
                        .setColor(gaugeColor)
                        .build(),
                )
                .build()
            root.addContent(fillArc)
        }

        val labelText = when {
            !k.hasKey -> "COSORI KETTLE"
            k.holding -> "HOLDING $shownTarget°$unit"
            k.heating -> "HEATING TO $shownTarget°$unit"
            else -> "TARGET"
        }

        val bigText = when {
            !k.hasKey -> "Setup"
            k.heating -> "${current ?: "—"}°"
            else -> "$shownTarget°$unit"
        }
        val bigColor = when {
            !k.hasKey -> COLOR_ACC
            k.heating -> barColorInt(fraction * 9.0)
            else -> COLOR_FG
        }

        val subText = when {
            !k.hasKey -> "Add 32-char pairing key"
            k.error != null -> "Kettle offline"
            k.holding -> "${k.holdRemainingSec / 60} min hold left"
            k.heating -> if (k.onBase == false) "off base" else "on base"
            current != null -> "Water now $current°$unit"
            k.busy -> "Connecting…"
            else -> "Tap to adjust"
        }

        val centerCol = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(textEl(labelText, 10f, COLOR_DIM, bold = false))
            .addContent(spacer(2f))
            .addContent(textEl(bigText, 38f, bigColor, bold = false))
            .addContent(spacer(2f))
            .addContent(textEl(subText, 11f, if (k.error != null) COLOR_RED else COLOR_DIM, bold = false))
            .addContent(spacer(10f))
            .addContent(actionButton(k, launchAction))
            .build()

        root.addContent(centerCol)
        return root.build()
    }

    private fun actionButton(
        k: KettleUi,
        launchAction: ActionBuilders.Action,
    ): LayoutElementBuilders.LayoutElement {
        val (label, bg, ink, id, action) = when {
            !k.hasKey -> ButtonSpec("Add key", COLOR_ACC, COLOR_ACC_INK, ID_OPEN, launchAction)
            k.sending != null -> ButtonSpec("${k.sending}…", COLOR_CARD2, COLOR_FG, ID_OPEN, launchAction)
            k.heating -> ButtonSpec(
                "Stop",
                COLOR_STOP_BG,
                COLOR_RED,
                ID_STOP,
                ActionBuilders.LoadAction.Builder().build(),
            )
            else -> ButtonSpec(
                "Heat & hold",
                COLOR_ACC,
                COLOR_ACC_INK,
                ID_HEAT,
                ActionBuilders.LoadAction.Builder().build(),
            )
        }

        return LayoutElementBuilders.Box.Builder()
            .setWidth(DimensionBuilders.dp(126f))
            .setHeight(DimensionBuilders.dp(36f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(argb(bg))
                            .setCorner(
                                ModifiersBuilders.Corner.Builder()
                                    .setRadius(DimensionBuilders.dp(18f))
                                    .build(),
                            )
                            .build(),
                    )
                    .setClickable(
                        ModifiersBuilders.Clickable.Builder()
                            .setId(id)
                            .setOnClick(action)
                            .build(),
                    )
                    .build(),
            )
            .addContent(textEl(label, 14f, ink, bold = true))
            .build()
    }

    private data class ButtonSpec(
        val label: String,
        val bg: Int,
        val ink: Int,
        val id: String,
        val action: ActionBuilders.Action,
    )

    private fun textEl(text: String, sp: Float, color: Int, bold: Boolean): LayoutElementBuilders.Text =
        LayoutElementBuilders.Text.Builder()
            .setText(text)
            .setMaxLines(1)
            .setFontStyle(
                LayoutElementBuilders.FontStyle.Builder()
                    .setSize(DimensionBuilders.sp(sp))
                    .setColor(argb(color))
                    .setWeight(
                        if (bold) LayoutElementBuilders.FONT_WEIGHT_BOLD
                        else LayoutElementBuilders.FONT_WEIGHT_NORMAL,
                    )
                    .build(),
            )
            .build()

    private fun spacer(dp: Float): LayoutElementBuilders.Spacer =
        LayoutElementBuilders.Spacer.Builder()
            .setHeight(DimensionBuilders.dp(dp))
            .build()

    private fun barColorInt(bar: Double): Int {
        val stops = listOf(
            0.0 to 0xFF4FCB6B.toInt(),
            4.5 to 0xFFF2D44A.toInt(),
            6.0 to 0xFFF7B23B.toInt(),
            7.5 to 0xFFF47F37.toInt(),
            9.0 to 0xFFEF4136.toInt(),
        )
        if (bar <= stops.first().first) return stops.first().second
        for (i in 1 until stops.size) {
            val (b, cb) = stops[i]
            if (bar <= b) {
                val (a, ca) = stops[i - 1]
                val t = ((bar - a) / (b - a)).toFloat()
                val r = (Color.red(ca) + (Color.red(cb) - Color.red(ca)) * t).roundToInt()
                val g = (Color.green(ca) + (Color.green(cb) - Color.green(ca)) * t).roundToInt()
                val bl = (Color.blue(ca) + (Color.blue(cb) - Color.blue(ca)) * t).roundToInt()
                return Color.rgb(r, g, bl)
            }
        }
        return stops.last().second
    }
}
