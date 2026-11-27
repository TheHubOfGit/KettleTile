package com.kettletile.wear.complication

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.MonochromaticImageComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.data.SmallImage
import androidx.wear.watchface.complications.data.SmallImageComplicationData
import androidx.wear.watchface.complications.data.SmallImageType
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import com.kettletile.wear.MainActivity
import com.kettletile.wear.R
import com.kettletile.wear.kettle.KettleController
import com.kettletile.wear.kettle.KettlePrefs
import com.kettletile.wear.kettle.KettleUi
import com.kettletile.wear.kettle.Temp
import kotlin.math.roundToInt

fun requestKettleComplicationUpdate(context: Context) {
    runCatching {
        ComplicationDataSourceUpdateRequester.create(
            context.applicationContext,
            ComponentName(context.applicationContext, KettleComplicationService::class.java),
        ).requestUpdateAll()
    }
}

class KettleComplicationService : SuspendingComplicationDataSourceService() {

    override fun getPreviewData(type: ComplicationType): ComplicationData? {
        val sample = KettleUi(
            hasKey = true,
            connected = true,
            currentF = 186,
            targetF = 201,
            heating = true,
            holding = false,
            onBase = true,
        )
        return buildData(type, sample, "F", 201, tapAction = null)
    }

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        KettlePrefs.init(this)
        KettleController.init(this)
        val k = KettleController.state.value
        val s = KettlePrefs.current
        return buildData(request.complicationType, k, s.tempUnit, s.lastTargetF, tapAction = launchAppIntent())
    }

    private fun buildData(
        type: ComplicationType,
        k: KettleUi,
        unit: String,
        lastTargetF: Int,
        tapAction: PendingIntent?,
    ): ComplicationData? {
        val icon = Icon.createWithResource(this, R.drawable.ic_kettle_complication)
        val monoImage = MonochromaticImage.Builder(icon).build()
        val smallImage = SmallImage.Builder(icon, SmallImageType.ICON).build()

        // When not actively heating: show only the kettle icon, one tap opens the app.
        if (!k.heating) {
            val desc = PlainComplicationText.Builder("Open COSORI Kettle").build()
            return when (type) {
                ComplicationType.MONOCHROMATIC_IMAGE -> MonochromaticImageComplicationData.Builder(
                    monochromaticImage = monoImage,
                    contentDescription = desc,
                ).setTapAction(tapAction).build()

                ComplicationType.SMALL_IMAGE -> SmallImageComplicationData.Builder(
                    smallImage = smallImage,
                    contentDescription = desc,
                ).setTapAction(tapAction).build()

                ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(
                    text = PlainComplicationText.Builder("").build(),
                    contentDescription = desc,
                ).setMonochromaticImage(monoImage)
                    .setTapAction(tapAction)
                    .build()

                ComplicationType.RANGED_VALUE -> RangedValueComplicationData.Builder(
                    value = 0f,
                    min = 0f,
                    max = 1f,
                    contentDescription = desc,
                ).setMonochromaticImage(monoImage)
                    .setTapAction(tapAction)
                    .build()

                else -> null
            }
        }

        // Actively heating or holding: show live temperature and progress toward target.
        val goalF = (k.targetF ?: lastTargetF).coerceIn(104, 212)
        val shownTarget = Temp.fromF(goalF.toDouble(), unit).roundToInt()
        val shownCurrent = k.currentF?.let { Temp.fromF(it.toDouble(), unit).roundToInt() }
        val tempText = PlainComplicationText.Builder(if (shownCurrent != null) "${shownCurrent}°" else "—°").build()
        val titleText = PlainComplicationText.Builder(if (k.holding) "HOLD" else "${shownTarget}°").build()
        val desc = PlainComplicationText.Builder(
            if (k.holding) "Kettle holding $shownTarget°$unit"
            else "Kettle heating ${shownCurrent ?: "—"} to $shownTarget°$unit",
        ).build()

        val progress = if (k.holding) {
            1f
        } else {
            (((k.currentF ?: 68) - 68f) / (goalF - 68f).coerceAtLeast(1f)).coerceIn(0f, 1f)
        }

        return when (type) {
            ComplicationType.RANGED_VALUE -> RangedValueComplicationData.Builder(
                value = progress,
                min = 0f,
                max = 1f,
                contentDescription = desc,
            ).setText(tempText)
                .setTitle(titleText)
                .setMonochromaticImage(monoImage)
                .setTapAction(tapAction)
                .build()

            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(
                text = tempText,
                contentDescription = desc,
            ).setTitle(titleText)
                .setMonochromaticImage(monoImage)
                .setTapAction(tapAction)
                .build()

            ComplicationType.MONOCHROMATIC_IMAGE -> MonochromaticImageComplicationData.Builder(
                monochromaticImage = monoImage,
                contentDescription = desc,
            ).setTapAction(tapAction).build()

            ComplicationType.SMALL_IMAGE -> SmallImageComplicationData.Builder(
                smallImage = smallImage,
                contentDescription = desc,
            ).setTapAction(tapAction).build()

            else -> null
        }
    }

    private fun launchAppIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
