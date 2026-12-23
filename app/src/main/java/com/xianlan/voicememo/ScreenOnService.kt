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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.KeyEvent

/**
 * 常駐服務：
 * 1. 耳機按鍵（有線耳機線控 / 藍牙耳機播放鍵，單擊）→ 啟動錄音
 * 2. 螢幕快速開關（雙擊電源鈕）→ 啟動錄音
 *
 * 耳機按鍵會廣播 ACTION_MEDIA_BUTTON，App 用高優先級 receiver 攔下。
 * 注意：攔下後「播放/暫停鍵」就不再控制音樂（要用音樂 App 本身的按鈕或通知欄控制）。
 */
class ScreenOnService : Service() {

    companion object {
        const val CHANNEL_ID = "voicememo_service"
        private const val DOUBLE_PRESS_MS = 1200L
        var isRunning = false
    }

    private var screenOffAt = 0L
    private var lastHeadsetKeyAt = 0L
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
                        launchRecorder()
                        screenOffAt = 0
                    }
                }
            }
        }
    }

    /** 耳機按鍵 receiver（有線 KEYCODE_HEADSETHOOK / 藍牙 MEDIA_PLAY_PAUSE） */
    private val mediaReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_MEDIA_BUTTON) return
            val event = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
            else
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
            event ?: return
            if (event.action != KeyEvent.ACTION_DOWN) return
            when (event.keyCode) {
                KeyEvent.KEYCODE_HEADSETHOOK,      // 有線耳機線控單擊
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {  // 藍牙耳機播放/暫停鍵
                    val now = System.currentTimeMillis()
                    if (now - lastHeadsetKeyAt > 800) {  // 防連點（雙擊快進等）
                        lastHeadsetKeyAt = now
                        launchRecorder()
                    }
                    abortBroadcast()  // 攔下，不給音樂 App
                }
            }
        }
    }

    private fun launchRecorder() {
        val i = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra("auto_start", true)
        }
        startActivity(i)
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        registerReceiver(screenReceiver, filter)
        val mediaFilter = IntentFilter(Intent.ACTION_MEDIA_BUTTON)
        mediaFilter.priority = IntentFilter.SYSTEM_HIGH_PRIORITY - 1
        registerReceiver(mediaReceiver, mediaFilter)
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
            .setContentText("待命中：耳機按鍵／雙擊電源鈕 開錄音")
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
        unregisterReceiver(mediaReceiver)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
