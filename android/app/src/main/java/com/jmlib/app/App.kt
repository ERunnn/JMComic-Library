package com.jmlib.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build

class App : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannels()
        Store.init(this)
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(
            CHANNEL_FOLLOW,
            "追更提醒",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "关注的漫画有新章节时提醒你"
            enableVibration(true)
        }
        nm.createNotificationChannel(ch)
    }

    companion object {
        const val CHANNEL_FOLLOW = "follow_updates"
        lateinit var instance: App
            private set
    }
}
