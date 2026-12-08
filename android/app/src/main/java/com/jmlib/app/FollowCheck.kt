package com.jmlib.app

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.app.AlarmManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** 追更检查：逐个拉详情比章节数，有增量就记下来并通知。 */
object FollowCheck {

    data class Result(
        val updated: List<FollowItem>,
        val checked: Int,
        val error: String?,
    ) {
        val hasUpdate: Boolean get() = updated.isNotEmpty()
        val newTotal: Int get() = updated.sumOf { it.newChapters }
    }

    suspend fun run(ctx: Context, notify: Boolean = true): Result = withContext(Dispatchers.IO) {
        val list = Store.follows.value
        if (list.isEmpty()) return@withContext Result(emptyList(), 0, null)

        val changed = ArrayList<FollowItem>()
        var error: String? = null
        var checked = 0

        JmApi.refreshImgHost()

        for (item in list) {
            try {
                val d = JmApi.albumDetail(item.albumId)
                checked++
                val now = d.chapterCount
                val baseline = if (item.chapters <= 0) now else item.chapters
                val diff = (now - baseline).coerceAtLeast(0)

                val updated = item.copy(
                    title = d.title.ifEmpty { item.title },
                    author = d.author.ifEmpty { item.author },
                    chapters = maxOf(now, baseline),
                    lastCheck = System.currentTimeMillis(),
                    newChapters = diff,
                )
                Store.updateFollow(updated)
                if (diff > 0) changed.add(updated)

                delay(350) // 串行 + 间隔，避免被限流
            } catch (e: Exception) {
                error = e.message
            }
        }

        Store.lastCheck = System.currentTimeMillis()
        if (notify && changed.isNotEmpty() && Store.settings.notifyEnabled) {
            notifyNew(ctx, changed)
        }
        Result(changed, checked, error)
    }

    fun canNotify(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun notifyNew(ctx: Context, items: List<FollowItem>) {
        if (!canNotify(ctx)) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return

        val total = items.sumOf { it.newChapters }
        val title = if (items.size == 1) {
            "${items[0].title.take(20)} 更新了 ${items[0].newChapters} 话"
        } else {
            "${items.size} 本有更新，共 $total 话"
        }
        val detail = items.take(4).joinToString("\n") { "· ${it.title.take(22)}  +${it.newChapters}" }

        val intent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("tab", "follow")
        }
        val pi = PendingIntent.getActivity(
            ctx, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val n = NotificationCompat.Builder(ctx, App.CHANNEL_FOLLOW)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(items.take(2).joinToString("、") { it.title.take(14) })
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        try {
            nm.notify(NOTIFY_ID, n)
        } catch (_: SecurityException) {
        }
    }

    fun clearNotification(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIFY_ID)
    }

    const val NOTIFY_ID = 1001

    // ---------- 定时 ----------

    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = alarmIntent(ctx)
        am.cancel(pi)

        val hours = Store.settings.intervalHours
        if (hours <= 0) return

        val interval = hours * 3600_000L
        try {
            am.setInexactRepeating(
                AlarmManager.ELAPSED_REALTIME,
                SystemClock.elapsedRealtime() + interval,
                interval,
                pi,
            )
        } catch (_: Exception) {
        }
    }

    fun cancel(ctx: Context) {
        ctx.getSystemService(AlarmManager::class.java)?.cancel(alarmIntent(ctx))
    }

    private fun alarmIntent(ctx: Context): PendingIntent {
        val i = Intent(ctx, FollowAlarmReceiver::class.java)
        return PendingIntent.getBroadcast(
            ctx, 42, i,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
