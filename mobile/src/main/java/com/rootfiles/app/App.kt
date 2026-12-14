package com.rootfiles.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.rootfiles.app.data.Prefs
import com.rootfiles.app.data.Store
import com.rootfiles.app.ops.OpService
import com.rootfiles.app.ops.Operations
import com.rootfiles.app.shell.ShizukuAccess
import java.io.File

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        Prefs.init(this)
        Store.init(this)
        ShizukuAccess.init(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(OpService.CHANNEL, "Background operations", NotificationManager.IMPORTANCE_LOW),
        )
        Operations.onBusy = { OpService.start(this) }
        // temporary copies from earlier sessions
        Thread {
            listOf("archives", "unpacked", "open", "edit", "thumbs").forEach { File(cacheDir, it).deleteRecursively() }
        }.start()
    }

    companion object {
        lateinit var instance: App
            private set
    }
}
