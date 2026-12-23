package com.xianlan.voicememo

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity(), RecognitionListener {

    companion object {
        private const val WAKE_WORD = "嘿 助理"
        private const val END_PHRASE = "好了 存起來"
        private const val SILENCE_TIMEOUT_MS = 30000L
        // 喚醒詞/結束詞的寬鬆比對（語音辨識標點/空格會浮動）
        private val WAKE_VARIANTS = listOf(
            "嘿助理", "嘿 助理", "嘿!助理", "嘿!助理", "嘿,助理", "嘿。助理",
            "欸助理", "欸 助理", "嘿里", "嘿!里", "助理",
            "嘿小助", "小助理", "嘿精靈", "嘿!精靈"
        )
        private val END_VARIANTS = listOf(
            "好了存起來", "好了 存起來", "好了,存起來", "好了。存起來",
            "好了幫我記錄", "請幫我記錄", "好了 幫我記錄",
            "存起來", "幫我記錄", "好了記錄", "記錄"
        )
    }

    private lateinit var speechRecognizer: SpeechRecognizer
    private lateinit var statusText: TextView
    private lateinit var resultText: TextView
    private lateinit var historyBtn: Button
    private lateinit var startBtn: Button
    private var isListening = false
    private var isArmed = false           // 待命（等喚醒詞）
    private var fullText = StringBuilder()
    private var lastSpeechTime = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val silenceCheck = object : Runnable {
        override fun run() {
            if (isListening && System.currentTimeMillis() - lastSpeechTime > SILENCE_TIMEOUT_MS) {
                // 30 秒没講話 → 自動停止並存檔
                runOnUiThread { statusText.text = "30 秒没聲音，自動存檔" }
                stopAndSave()
            } else if (isListening) {
                handler.postDelayed(this, 5000)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        resultText = findViewById(R.id.resultText)
        startBtn = findViewById(R.id.startBtn)
        historyBtn = findViewById(R.id.historyBtn)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        }

        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            statusText.text = "⚠️ 此手機不支援語音辨識"
            startBtn.isEnabled = false
            return
        }

        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer.setRecognitionListener(this)

        startBtn.setOnClickListener {
            if (!isListening) startArmed()
            else stopAndSave()
        }
        historyBtn.setOnClickListener { showHistory() }

        // 啟動背景服務（監聽雙擊電源鈕）
        try {
            startForegroundService(Intent(this, ScreenOnService::class.java))
        } catch (e: Exception) { e.printStackTrace() }

        // 進 App 自動待命（聽喚醒詞）
        // 從鎖屏雙擊電源鈕／耳機按鍵／音量上鍵進來 → 自動開始錄音
        if (intent?.getBooleanExtra("auto_start", false) == true) {
            startArmed()
            wakeUp()
        } else {
            startArmed()
        }

        // 若無障礙服務（音量上鍵觸發）還没開 → 提示一次
        if (!isAccessibilityEnabled()) {
            AlertDialog.Builder(this)
                .setTitle("🔊 音量上鍵啟動錄音")
                .setMessage("要到「設定 → 無障礙 → 已下載的服務 → 語音記事本」開啟，按音量上鍵才會啟動錄音。\n\n（攔下後音量上鍵不再調大音量，調音量請用音量下鍵或通知欄）")
                .setPositiveButton("去設定") { _, _ ->
                    try {
                        startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    } catch (e: Exception) { e.printStackTrace() }
                }
                .setNegativeButton("以後再說", null)
                .show()
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val enabled = android.provider.Settings.Secure.getString(
            contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        return enabled?.contains("$packageName/.VolumeKeyService") == true ||
               enabled?.contains("$packageName.VolumeKeyService") == true
    }

    /** 偵測目前收音裝置（藍牙/手機） */
    private fun currentMicName(): String {
        return try {
            val am = getSystemService(AUDIO_SERVICE) as AudioManager
            val devices = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
            when {
                devices.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                              it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP } -> "藍牙耳機"
                devices.any { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                              it.type == AudioDeviceInfo.TYPE_USB_HEADSET } -> "有線耳機"
                else -> "手機麥克風"
            }
        } catch (e: Exception) { "未知" }
    }

    /** 待命模式：只聽喚醒詞「嘿！助理」 */
    private fun startArmed() {
        fullText = StringBuilder()
        isArmed = true
        isListening = false
        startBtn.text = "⏹ 停止"
        // 注意：待命時「不開」SCO——SCO 會搶走藍牙音樂且音量變小
        // 待命用手機麥克風即可；正式錄音（wakeUp）才切藍牙
        statusText.text = "🎧 待命中…說「嘿！助理」開始"

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                     RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-TW")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            // 待命時延長聆聽窗（預設幾秒沒聲音就斷，重啟空檔會漏接喚醒詞）
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 8000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 15000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 5000L)
        }
        try {
            speechRecognizer.cancel()  // 清掉上一輪殘留狀態，避免 startListening 靜默失敗
        } catch (e: Exception) {}
        speechRecognizer.startListening(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // 已開著 App 時又從鎖屏雙擊進來 → 直接開錄
        if (intent.getBooleanExtra("auto_start", false) && !isListening) {
            wakeUp()
        }
    }

    override fun onResume() {
        super.onResume()
        // 從 Gmail（或其他 App）回到本頁時，辨識器可能已被系統停掉 → 重新待命
        if (isArmed && !isListening) {
            startArmed()
        }
    }

    /** 從待命喚醒 → 開始正式記錄 */
    private fun wakeUp() {
        isArmed = false
        isListening = true
        fullText = StringBuilder()
        resultText.text = ""
        lastSpeechTime = System.currentTimeMillis()
        startBtn.text = "⏹ 停止並存檔"
        statusText.text = "🎙️ 錄音中…講完說「好了，存起來」"
        handler.postDelayed(silenceCheck, SILENCE_TIMEOUT_MS)
        restartListening()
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

    private fun stopAndSave(silent: Boolean = false) {
        isListening = false
        isArmed = false
        handler.removeCallbacks(silenceCheck)
        speechRecognizer.stopListening()
        startBtn.text = "🎙️ 開始記錄"
        if (!silent) statusText.text = "已停止"
        val text = toTraditional(fullText.toString().trim())
        if (text.isNotEmpty()) {
            LocalStore.save(this, text)
            resultText.text = "✅ 已存檔（可開「歷史」查看）：\n\n$text"
            Toast.makeText(this, "✅ 已存檔", Toast.LENGTH_SHORT).show()
        } else if (!silent) {
            statusText.text = "（没有錄到內容）"
        }
        // 存完回到待命
        handler.postDelayed({ if (!isListening) startArmed() }, 1500)
    }

    /** 簡體 → 繁體（常用字對照） */
    private fun toTraditional(s: String): String {
        val map = mapOf<String, String>(
            "个" to "個", "为" to "為", "会" to "會", "们" to "們", "来" to "來",
            "对" to "對", "时" to "時", "开" to "開", "关" to "關", "说" to "說",
            "还" to "還", "这" to "這", "吗" to "嗎",
            "什么" to "什麼", "记" to "記", "录" to "錄", "讲" to "講", "话" to "話",
            "听" to "聽", "写" to "寫", "读" to "讀", "学习" to "學習", "电" to "電",
            "车" to "車", "门" to "門", "问" to "問", "间" to "間", "东" to "東",
            "发" to "發", "现" to "現",
            "实" to "實", "应" to "應", "该" to "該", "经" to "經", "过" to "過",
            "边" to "邊", "里" to "裡", "后" to "後",
            "号" to "號", "钟" to "鐘", "点" to "點"
        )
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            var matched = false
            // 先試 2 字詞
            if (i + 1 < s.length) {
                val two = s.substring(i, i + 2)
                if (map.containsKey(two)) {
                    sb.append(map[two]); i += 2; matched = true
                }
            }
            if (!matched) {
                val c = s[i].toString()
                sb.append(map[c] ?: c)
                i++
            }
        }
        return sb.toString()
    }

    private fun matchesAny(text: String, variants: List<String>): Boolean {
        val clean = text.replace(Regex("[\\s,.，。!！?？]"), "")
        return variants.any { clean.contains(it.replace(" ", "")) }
    }

    // ---- RecognitionListener ----
    override fun onReadyForSpeech(params: Bundle?) {
        statusText.text = if (isArmed) "🎧 待命中…說「嘿！助理」開始" else "🎙️ 請開始講話…"
    }
    override fun onBeginningOfSpeech() {
        lastSpeechTime = System.currentTimeMillis()
    }
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {
        if (isListening) statusText.text = "處理中…"
    }
    override fun onError(error: Int) {
        // 待命/聆聽中斷都自動重啟（App 開著就一直聽）
        when (error) {
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                // 辨識器卡住：強制重置再重啟
                try { speechRecognizer.cancel() } catch (e: Exception) {}
                handler.postDelayed({
                    if (isArmed) startArmed() else if (isListening) restartListening()
                }, 300)
            }
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_NO_MATCH -> {
                // 沒聽到聲音：直接重啟
                if (isArmed) startArmed() else if (isListening) restartListening()
            }
            else -> {
                // 其他錯誤（網路等）：稍等再重啟
                handler.postDelayed({
                    if (isArmed) startArmed() else if (isListening) restartListening()
                }, 800)
            }
        }
    }
    override fun onResults(results: Bundle?) {
        val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        // 檢查所有候選（MAX_RESULTS=3），不只第一個——藍牙辨識常把喚醒詞排第 2、3 名
        val candidates = list ?: emptyList()
        if (isArmed) {
            // 待命：任一候選命中喚醒詞
            if (candidates.any { matchesAny(it, WAKE_VARIANTS) }) {
                wakeUp()
            } else {
                startArmed()  // 没匹配，繼續待命
            }
        } else if (isListening) {
            // 記錄中：任一候選命中結束詞
            if (candidates.any { matchesAny(it, END_VARIANTS) }) {
                stopAndSave()
            } else {
                val heard = candidates.firstOrNull() ?: ""
                if (heard.isNotEmpty()) {
                    fullText.append(heard).append(" ")
                    resultText.text = toTraditional(fullText.toString())
                }
                lastSpeechTime = System.currentTimeMillis()
                restartListening()
            }
        }
    }
    override fun onPartialResults(partialResults: Bundle?) {
        val list = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        val partial = list?.firstOrNull() ?: return
        if (isListening) {
            resultText.text = toTraditional(fullText.toString() + partial)
        } else if (isArmed) {
            // 待命中也檢查「部分結果」——喚醒詞講到一半就會先出現 partial，
            // 等 final results 才查會慢一拍甚至漏掉（尤其藍牙耳機延遲更大）
            if (matchesAny(partial, WAKE_VARIANTS)) {
                wakeUp()
            }
        }
    }
    override fun onEvent(eventType: Int, params: Bundle?) {}

    private fun showHistory() {
        val memos = LocalStore.loadAll(this)
        if (memos.isEmpty()) {
            Toast.makeText(this, "還没有記錄", Toast.LENGTH_SHORT).show()
            return
        }
        val items = memos.map { it.second }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("📋 歷史記錄（${memos.size} 筆）")
            .setItems(items) { _, which ->
                // 點一下 → 選單：刪除/關閉
                val id = memos[which].first
                AlertDialog.Builder(this)
                    .setTitle("這筆記錄")
                    .setMessage(items[which])
                    .setPositiveButton("刪除") { _, _ ->
                        LocalStore.delete(this, id)
                        Toast.makeText(this, "已刪除", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("關閉", null)
                    .show()
            }
            .setPositiveButton("📖 全部筆記", { _, _ -> openNotebook() })
            .setNegativeButton("關閉", null)
            .show()
    }

    /** 內建記事本：用 ListView 列出全部筆記，點一下可看全文，長按刪除 */
    private fun openNotebook() {
        val layout = LinearLayout(this)
        layout.orientation = LinearLayout.VERTICAL
        val pad = (16 * resources.displayMetrics.density).toInt()
        layout.setPadding(pad, pad, pad, pad)

        val listView = ListView(this)
        val memos = LocalStore.loadAll(this)
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1,
            memos.map { it.second })
        listView.adapter = adapter

        listView.setOnItemClickListener { _, _, pos, _ ->
            AlertDialog.Builder(this)
                .setTitle("筆記內容")
                .setMessage(memos[pos].second)
                .setPositiveButton("複製") { _, _ ->
                    val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                            as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText(
                        "memo", memos[pos].second))
                    Toast.makeText(this, "已複製", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("關閉", null)
                .show()
        }
        listView.setOnItemLongClickListener { _, _, pos, _ ->
            AlertDialog.Builder(this)
                .setTitle("刪除這筆？")
                .setMessage(memos[pos].second)
                .setPositiveButton("刪除") { _, _ ->
                    LocalStore.delete(this, memos[pos].first)
                    openNotebook()  // 重新整理列表
                }
                .setNegativeButton("取消", null)
                .show()
            true
        }

        layout.addView(listView)
        val dialog = AlertDialog.Builder(this)
            .setTitle("📖 記事本（${memos.size} 筆）")
            .setView(layout)
            .setPositiveButton("關閉", null)
            .create()
        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            (resources.displayMetrics.heightPixels * 0.8).toInt())
    }

    override fun onDestroy() {
        handler.removeCallbacks(silenceCheck)
        speechRecognizer.destroy()
        super.onDestroy()
    }
}

object LocalStore {
    private const val PREF = "voicememo"
    fun save(ctx: android.content.Context, text: String) {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.TAIWAN).format(Date())
        val prefs = ctx.getSharedPreferences(PREF, Activity.MODE_PRIVATE)
        val count = prefs.getInt("count", 0) + 1
        prefs.edit().putString("memo_$count", "[$ts] $text").putInt("count", count).apply()
    }
    fun loadAll(ctx: android.content.Context): List<Pair<Int, String>> {
        val prefs = ctx.getSharedPreferences(PREF, Activity.MODE_PRIVATE)
        val count = prefs.getInt("count", 0)
        val list = mutableListOf<Pair<Int, String>>()
        for (i in count downTo 1) {
            val s = prefs.getString("memo_$i", null) ?: continue
            list.add(i to s)
        }
        return list
    }
    fun delete(ctx: android.content.Context, id: Int) {
        val prefs = ctx.getSharedPreferences(PREF, Activity.MODE_PRIVATE)
        prefs.edit().remove("memo_$id").apply()
    }
}

