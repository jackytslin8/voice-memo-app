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
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast

/**
 * 常駐背景服務：
 * 1. 一直在背景聽「嘿！助理」（鎖屏/任何 App 都有效）
 * 2. 聽到 → 彈出錄音頁（自動開始錄）
 * 3. 錄完存檔（LocalStore），服務繼續待命
 *
 * 前景服務 + SpeechRecognizer：App 沒開也能聽。
 * 注意：Google 辨識器在背景會被系統省電限制，若失效要關閉電池優化。
 */
class VoiceWakeService : Service(), RecognitionListener {

    companion object {
        const val CHANNEL_ID = "voicememo_wake"
        private val WAKE_VARIANTS = listOf(
            "嘿助理", "嘿 助理", "嘿!助理", "嘿,助理", "嘿。助理",
            "欸助理", "嘿里", "助理", "嘿小助", "小助理", "嘿精靈"
        )
        private val END_VARIANTS = listOf(
            "好了存起來", "好了 存起來", "好了,存起來", "好了。存起來",
            "好了幫我記錄", "請幫我記錄", "存起來", "幫我記錄", "記錄"
        )
        var isRunning = false
    }

    private lateinit var speechRecognizer: SpeechRecognizer
    private var isListening = false
    private var isArmed = true
    private var fullText = StringBuilder()
    private var lastSpeechTime = 0L
    private val handler = Handler(Looper.getMainLooper())

    private val silenceCheck = object : Runnable {
        override fun run() {
            if (isListening && System.currentTimeMillis() - lastSpeechTime > 30000) {
                stopAndSave()
            } else if (isListening) {
                handler.postDelayed(this, 5000)
            }
        }
    }

    /** 錄音頁存檔後通知服務回到待命 */
    private val saveReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action == "com.xianlan.voicememo.SAVED") {
                isListening = false
                isArmed = true
                handler.postDelayed({ startArmed() }, 500)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        try {
            startForeground(2, buildNotification())
        } catch (e: Exception) {
            // Android 14 對 microphone FGS 有嚴格時機限制，失敗也不讓 app 連坐閃退
            e.printStackTrace()
        }

        val filter = IntentFilter("com.xianlan.voicememo.SAVED")
        // Android 14 (targetSdk 34)：自訂 action 的動態 receiver 必須指定 export flag
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(saveReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(saveReceiver, filter)
            }
        } catch (e: Exception) { e.printStackTrace() }

        if (SpeechRecognizer.isRecognitionAvailable(this)) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
            speechRecognizer.setRecognitionListener(this)
            startArmed()
        }
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "語音助理喚醒",
                    NotificationManager.IMPORTANCE_LOW))
        }
        val pi = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("🎙️ 語音助理")
            .setContentText("背景待命中…說「嘿！助理」開始記錄")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun startArmed() {
        fullText = StringBuilder()
        isArmed = true
        isListening = false
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                     RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-TW")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 8000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 15000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 5000L)
        }
        try { speechRecognizer.cancel() } catch (e: Exception) {}
        speechRecognizer.startListening(intent)
    }

    private fun restartListening() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                     RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-TW")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 8000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 15000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 5000L)
        }
        speechRecognizer.startListening(intent)
    }

    private fun stopAndSave() {
        isListening = false
        isArmed = false
        handler.removeCallbacks(silenceCheck)
        try { speechRecognizer.stopListening() } catch (e: Exception) {}
        val text = fullText.toString().trim()
        if (text.isNotEmpty()) {
            LocalStore.save(this, text)
            Toast.makeText(this, "✅ 已存檔", Toast.LENGTH_SHORT).show()
        }
        // 存完回待命
        handler.postDelayed({ startArmed() }, 1500)
    }

    private fun launchRecorder() {
        // 喚醒 → 開錄音頁（把語音內容帶過去）
        val i = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra("auto_start", true)
        }
        startActivity(i)
        // 服務先停止辨識（避免跟 Activity 搶麥克風）
        try { speechRecognizer.cancel() } catch (e: Exception) {}
        isListening = false
        isArmed = false
        handler.removeCallbacks(silenceCheck)
    }

    // ---- RecognitionListener ----
    override fun onReadyForSpeech(params: Bundle?) {}
    override fun onBeginningOfSpeech() {
        lastSpeechTime = System.currentTimeMillis()
    }
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onError(error: Int) {
        when (error) {
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                try { speechRecognizer.cancel() } catch (e: Exception) {}
                handler.postDelayed({
                    if (isArmed) startArmed() else if (isListening) restartListening()
                }, 300)
            }
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_NO_MATCH -> {
                if (isArmed) startArmed() else if (isListening) restartListening()
            }
            else -> {
                handler.postDelayed({
                    if (isArmed) startArmed() else if (isListening) restartListening()
                }, 800)
            }
        }
    }
    override fun onResults(results: Bundle?) {
        val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        val candidates = list ?: emptyList()
        if (isArmed) {
            if (candidates.any { matchesAny(it, WAKE_VARIANTS) }) {
                launchRecorder()
            } else {
                startArmed()
            }
        } else if (isListening) {
            if (candidates.any { matchesAny(it, END_VARIANTS) }) {
                stopAndSave()
            } else {
                val heard = candidates.firstOrNull() ?: ""
                if (heard.isNotEmpty()) fullText.append(heard).append(" ")
                lastSpeechTime = System.currentTimeMillis()
                restartListening()
            }
        }
    }
    override fun onPartialResults(partialResults: Bundle?) {
        val list = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        val partial = list?.firstOrNull() ?: return
        if (isArmed && matchesAny(partial, WAKE_VARIANTS)) {
            launchRecorder()
        }
    }
    override fun onEvent(eventType: Int, params: Bundle?) {}

    private fun matchesAny(text: String, variants: List<String>): Boolean {
        val clean = text.replace(Regex("[\\s,.，。!！?？]"), "")
        return variants.any { clean.contains(it.replace(" ", "")) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        unregisterReceiver(saveReceiver)
        handler.removeCallbacks(silenceCheck)
        try { speechRecognizer.destroy() } catch (e: Exception) {}
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
