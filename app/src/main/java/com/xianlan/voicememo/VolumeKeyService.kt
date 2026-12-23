package com.xianlan.voicememo

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * 無障礙服務：全域監聽「音量上」鍵。
 * - 單擊音量上 → 攔下（不調音量）→ 啟動錄音
 * 需要到 設定→無障礙→已下載的服務→語音記事本 開啟。
 * 攔下後音量上鍵不再調整音量（用音量下或通知欄調音量）。
 */
class VolumeKeyService : AccessibilityService() {

    private var lastVolumeKeyAt = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        val info = AccessibilityServiceInfo().apply {
            eventTypes = AccessibilityEvent.TYPE_VIEW_CLICKED or
                         AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            flags = AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
            notificationTimeout = 100
        }
        serviceInfo = info
    }

    /** 攔截全域按鍵：音量上 → 啟動錄音 */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN &&
            event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            val now = System.currentTimeMillis()
            if (now - lastVolumeKeyAt > 800) {  // 防連點
                lastVolumeKeyAt = now
                val i = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                             Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra("auto_start", true)
                }
                startActivity(i)
            }
            return true  // 攔下，不調音量
        }
        return false
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
}
