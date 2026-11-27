package com.kettletile.wear

import android.app.Application
import android.content.pm.ApplicationInfo
import com.kettletile.wear.kettle.KettleController
import com.kettletile.wear.kettle.KettlePrefs
import java.io.File

class KettleWearApp : Application() {
    override fun onCreate() {
        super.onCreate()
        KettlePrefs.init(this)
        KettleController.init(this)
        // Debug builds: `adb shell run-as com.kettletile.wear touch files/demo` simulates a kettle.
        val debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (debuggable && File(filesDir, "demo").exists()) {
            KettleController.simulate()
        }
    }
}
