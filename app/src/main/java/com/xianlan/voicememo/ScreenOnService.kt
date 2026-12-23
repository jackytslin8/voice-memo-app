package com.xianlan.voicememo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.IBinder

/**
 * 螢幕開關監聽服務：
 * 熄屏後 1.2 秒內又亮屏 = 快速按兩下電源鈕 → 啟動錄音頁
 */
class ScreenOnService : Service() {

    companion object {
        const val CHANNEL_ID = "voicememo_service"
        private const val DOUBLE_PRESS_MS = 600L
        var isRunning = false
    }

    private var lastScreenEventAt = 0L

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF, Intent.ACTION_SCREEN_ON -> {
                    val now = System.currentTimeMillis()
                    // 任何兩個螢幕事件（開/關）距離 <600ms = 快速雙擊電源鈕
                    // （從熄屏按兩下：ON→OFF；從亮屏按兩下：OFF→ON，都會觸發）
                    if (lastScreenEventAt > 0 && now - lastScreenEventAt < DOUBLE_PRESS_MS) {
                        val i = Intent(ctx, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                                     Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            putExtra("auto_start", true)
                        }
                        try {
                            ctx.startActivity(i)
                        } catch (e: Exception) { e.printStackTrace() }
                        lastScreenEventAt = 0
                    } else {
                        lastScreenEventAt = now
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            registerReceiver(screenReceiver, filter)
        } catch (e: Exception) { e.printStackTrace() }
        try {
            startForeground(1, buildNotification())
        } catch (e: Exception) {
            // FGS 啟動失敗也不讓 app 連坐閃退
            e.printStackTrace()
        }
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "語音記事本背景服務",
                    NotificationManager.IMPORTANCE_LOW))
        }
        val pi = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("🎙️ 語音記事本")
            .setContentText("待命中：快速按兩下電源鈕開錄音")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        unregisterReceiver(screenReceiver)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
