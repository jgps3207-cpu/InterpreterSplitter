package com.example.interpretersplitter

import android.accessibilityservice.AccessibilityService
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.io.File
import java.util.Locale

class InterpreterAccessibilityService : AccessibilityService(), TextToSpeech.OnInitListener {

    private lateinit var tts: TextToSpeech
    private lateinit var audioManager: AudioManager
    private val handler = Handler(Looper.getMainLooper())

    private var lastSpokenText = ""
    private var pendingText = ""
    private var isTtsReady = false
    private var isServiceEnabled = true // 상단 알림 버튼으로 제어할 ON/OFF 상태

    private val CHANNEL_ID = "interpreter_splitter_channel"
    private val NOTIF_ID = 1001
    private val ACTION_TOGGLE = "com.example.interpretersplitter.ACTION_TOGGLE"

    private val toggleReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_TOGGLE) {
                isServiceEnabled = !isServiceEnabled
                if (!isServiceEnabled) {
                    handler.removeCallbacks(speakRunnable)
                    if (::tts.isInitialized) tts.stop()
                }
                updateNotification()
                val msg = if (isServiceEnabled) "통역 분리기: 켜짐" else "통역 분리기: 일시정지"
                Toast.makeText(this@InterpreterAccessibilityService, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val speakRunnable = Runnable {
        if (isServiceEnabled && pendingText.isNotBlank() && pendingText != lastSpokenText) {
            lastSpokenText = pendingText
            routeAndSpeak(pendingText)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        tts = TextToSpeech(this, this)

        createNotificationChannel()
        val filter = IntentFilter(ACTION_TOGGLE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(toggleReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(toggleReceiver, filter)
        }

        updateNotification()
        Toast.makeText(this, "통역 분리기 연결 완료", Toast.LENGTH_SHORT).show()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "통역 분리기 상태 제어",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun updateNotification() {
        val toggleIntent = Intent(ACTION_TOGGLE).apply {
            setPackage(packageName)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            this,
            0,
            toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val statusText = if (isServiceEnabled) "작동 중 (한국어→안경 / 외국어→스피커)" else "일시정지됨 (소리 출력 안 함)"
        val buttonText = if (isServiceEnabled) "끄기" else "켜기"

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("통역 스피커 분리기")
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, buttonText, pendingIntent)
            .build()

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIF_ID, notification)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            isTtsReady = true
            // 기본 TTS 자체도 접근성 음성 채널을 쓰도록 강제 지정
            val audioAttrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            tts.setAudioAttributes(audioAttrs)

            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onError(utteranceId: String?) {
                    if (lastSpokenText.isNotBlank() && isServiceEnabled) {
                        handler.post { tts.speak(lastSpokenText, TextToSpeech.QUEUE_FLUSH, null, "FALLBACK") }
                    }
                }
                override fun onDone(utteranceId: String?) {
                    utteranceId?.let { id ->
                        if (id == "FALLBACK" || !isServiceEnabled) return
                        val isKorean = id.startsWith("KO_")
                        val file = File(cacheDir, "$id.wav")
                        if (file.exists() && file.length() > 0) {
                            playOnTargetDevice(file, isKorean)
                        }
                    }
                }
            })
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !isServiceEnabled) return
        val pkg = event.packageName?.toString() ?: return

        if (pkg.contains("systemui") || pkg.contains("launcher") || pkg.contains("settings") || pkg == packageName) return

        val rootNode = rootInActiveWindow ?: return
        val extracted = extractLongestText(rootNode).trim()

        if (extracted.length >= 2 && extracted != pendingText && !isUiLabel(extracted)) {
            pendingText = extracted
            handler.removeCallbacks(speakRunnable)
            handler.postDelayed(speakRunnable, 400L)
        }
    }

    private fun extractLongestText(node: AccessibilityNodeInfo?): String {
        if (node == null) return ""
        val currentText = node.text?.toString()?.trim() ?: ""
        var best = if (isUiLabel(currentText)) "" else currentText

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val childText = extractLongestText(child)
            if (childText.length > best.length) {
                best = childText
            }
        }
        return best
    }

    private fun isUiLabel(text: String): Boolean {
        val ignored = listOf("마이크", "듣기", "통역", "한국어", "중국어", "베트남어", "영어", "대화 모드", "듣기 모드", "중국어(간체)")
        return text.length <= 7 && ignored.any { text.contains(it) }
    }

    private fun detectLocale(text: String): Pair<Boolean, Locale> {
        if (text.any { it in '\uAC00'..'\uD7A3' }) return Pair(true, Locale.KOREAN)
        if (text.any { it in '\u4E00'..'\u9FFF' }) return Pair(false, Locale.SIMPLIFIED_CHINESE)
        val vietnameseChars = "ăâđêôơưĂÂĐÊÔƠƯáàảãạấầẩẫậắằẳẵặéèẻẽẹếềểễệíìỉĩịóòỏõọốồổỗộớờởỡợúùủũụứừửữựýỳỷỹỵ"
        if (text.any { it in vietnameseChars }) return Pair(false, Locale("vi", "VN"))
        return Pair(false, Locale.ENGLISH)
    }

    private fun routeAndSpeak(text: String) {
        if (!isTtsReady || !isServiceEnabled) return
        val (isKorean, locale) = detectLocale(text)
        tts.language = locale

        val utteranceId = (if (isKorean) "KO_" else "FX_") + System.currentTimeMillis()
        val outputFile = File(cacheDir, "$utteranceId.wav")

        val res = tts.synthesizeToFile(text, Bundle(), outputFile, utteranceId)
        if (res == TextToSpeech.ERROR) {
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "FALLBACK")
        }
    }

    private fun playOnTargetDevice(audioFile: File, isKorean: Boolean) {
        val targetDevice = findAudioDevice(isKorean)

        try {
            MediaPlayer().apply {
                // 통역 앱의 마이크/오디오 포커스 독점을 무시하기 위해 접근성 음성 채널 사용
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(audioFile.absolutePath)
                if (targetDevice != null) {
                    setPreferredDevice(targetDevice)
                }
                prepare()
                setOnCompletionListener { mp ->
                    mp.release()
                    audioFile.delete()
                }
                start()
            }
        } catch (e: Exception) {
            audioFile.delete()
            if (isServiceEnabled) {
                handler.post { tts.speak(lastSpokenText, TextToSpeech.QUEUE_FLUSH, null, "FALLBACK") }
            }
        }
    }

    private fun findAudioDevice(isBluetooth: Boolean): AudioDeviceInfo? {
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return if (isBluetooth) {
            devices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            } ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        } else {
            devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        }
    }

    override fun onInterrupt() {
        handler.removeCallbacks(speakRunnable)
        if (::tts.isInitialized) tts.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(toggleReceiver)
        } catch (e: Exception) {}
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.cancel(NOTIF_ID)
        if (::tts.isInitialized) tts.shutdown()
    }
}
