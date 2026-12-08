package com.jmlib.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 开机后把定时检查重新排上（重启会清掉 AlarmManager 里的闹钟）。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext
        FollowCheck.schedule(app)

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // 开机顺手查一次，省得用户等一个周期
                if (Store.follows.value.isNotEmpty()) {
                    FollowCheck.run(app, notify = false)
                }
            } catch (_: Exception) {
            } finally {
                pending.finish()
            }
        }
    }
}
