package com.kettletile.wear.kettle

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class KettleSettings(
    val tempUnit: String = "F",
    val haptics: Boolean = true,
    val keepScreenOn: Boolean = true,
    val lastTargetF: Int = 200,
    val deviceAddress: String = "",
)

object KettlePrefs {
    private lateinit var sp: SharedPreferences
    private val _state = MutableStateFlow(KettleSettings())
    val state: StateFlow<KettleSettings> = _state.asStateFlow()
    val current: KettleSettings get() = _state.value

    fun init(context: Context) {
        sp = context.applicationContext.getSharedPreferences("kettle_prefs", Context.MODE_PRIVATE)
        val d = KettleSettings()
        _state.value = KettleSettings(
            tempUnit = sp.getString("tempUnit", d.tempUnit) ?: d.tempUnit,
            haptics = sp.getBoolean("haptics", d.haptics),
            keepScreenOn = sp.getBoolean("keepScreenOn", d.keepScreenOn),
            lastTargetF = sp.getInt("lastTargetF", d.lastTargetF).coerceIn(104, 212),
            deviceAddress = sp.getString("deviceAddress", d.deviceAddress) ?: d.deviceAddress,
        )
    }

    fun update(change: (KettleSettings) -> KettleSettings) {
        val next = change(_state.value).let { it.copy(lastTargetF = it.lastTargetF.coerceIn(104, 212)) }
        _state.value = next
        if (::sp.isInitialized) {
            sp.edit()
                .putString("tempUnit", next.tempUnit)
                .putBoolean("haptics", next.haptics)
                .putBoolean("keepScreenOn", next.keepScreenOn)
                .putInt("lastTargetF", next.lastTargetF)
                .putString("deviceAddress", next.deviceAddress)
                .apply()
        }
    }
}

object Temp {
    fun cToF(c: Double) = c * 9.0 / 5.0 + 32.0
    fun fToC(f: Double) = (f - 32.0) * 5.0 / 9.0
    fun fromF(f: Double, unit: String) = if (unit == "C") fToC(f) else f
    fun toF(v: Double, unit: String) = if (unit == "C") cToF(v) else v
}
