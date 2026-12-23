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
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * 螢幕開關監聽服務：
 * - 螢幕關閉（按電源鈕熄屏）時，若是「短按」…其實無法區分短按長按，
 *   改用「熄屏後 1.5 秒內又亮屏 = 快速按兩下電源鈕」→ 啟動錄音 Activity
 *   （比對螢幕 OFF→ON 時間差，<1200ms 視為雙擊）
 * - 另外提供通知欄常駐：點通知直接開錄音頁
 */
class ScreenOnService : Service() {

    companion object {
        const val CHANNEL_ID = "voicememo_service"
        private const val DOUBLE_PRESS_MS = 1200L
        var isRunning = false
    }

    private var screenOffAt = 0L
    private val handler = Handler(Looper.getMainLooper())

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenOffAt = System.currentTimeMillis()
                }
                Intent.ACTION_SCREEN_ON -> {
                    val now = System.currentTimeMillis()
                    if (screenOffAt > 0 && now - screenOffAt < DOUBLE_PRESS_MS) {
                        // 快速熄屏又亮屏 = 雙擊電源鈕 → 開錄音
                        val i = Intent(ctx, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                                     Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            putExtra("auto_start", true)
                        }
                        ctx.startActivity(i)
                        screenOffAt = 0
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        registerReceiver(screenReceiver, filter)
        startForeground(1, buildNotification())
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
