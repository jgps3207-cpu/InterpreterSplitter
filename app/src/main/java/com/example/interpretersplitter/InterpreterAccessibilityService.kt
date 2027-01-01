package com.example.interpretersplitter

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import java.io.File
import java.util.Locale

class InterpreterAccessibilityService : AccessibilityService(), TextToSpeech.OnInitListener {

    private lateinit var tts: TextToSpeech
    private lateinit var audioManager: AudioManager
    private val handler = Handler(Looper.getMainLooper())

    private var lastSpokenText = ""
    private var pendingText = ""
    private var isTtsReady = false

    private val speakRunnable = Runnable {
        if (pendingText.isNotBlank() && pendingText != lastSpokenText) {
            lastSpokenText = pendingText
            routeAndSpeak(pendingText)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        tts = TextToSpeech(this, this)
        Toast.makeText(this, "통역 분리기 감시 시작됨", Toast.LENGTH_SHORT).show()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            isTtsReady = true
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onError(utteranceId: String?) {
                    // 파일 합성 실패 시 기본 TTS로 즉시 대체 출력
                    if (lastSpokenText.isNotBlank()) {
                        handler.post { tts.speak(lastSpokenText, TextToSpeech.QUEUE_FLUSH, null, "FALLBACK") }
                    }
                }
                override fun onDone(utteranceId: String?) {
                    utteranceId?.let { id ->
                        if (id == "FALLBACK") return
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
        if (event == null || !isTtsReady) return
        val pkg = event.packageName?.toString() ?: return

        // 삼성 통역 관련 모든 패키지 허용 (설정, 시스템 UI, 런처 제외)
        val isIgnored = pkg.contains("systemui") || pkg.contains("launcher") || pkg.contains("settings")
        val isInterpreter = pkg.contains("interpreter", ignoreCase = true) ||
                            pkg.contains("samsung.android", ignoreCase = true) ||
                            pkg.contains("translate", ignoreCase = true) ||
                            pkg.contains("bixby", ignoreCase = true) ||
                            pkg.contains("call", ignoreCase = true)

        if (isIgnored || !isInterpreter) return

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
            val childText = extractLongestText(node.getChild(i))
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
        val (isKorean, locale) = detectLocale(text)
        tts.language = locale

        // 감지 여부를 눈으로 바로 확인하는 짧은 토스트
        handler.post {
            val tag = if (isKorean) "[한국어→안경]" else "[외국어→스피커]"
            Toast.makeText(this, "$tag $text", Toast.LENGTH_SHORT).show()
        }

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
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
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
            handler.post { tts.speak(lastSpokenText, TextToSpeech.QUEUE_FLUSH, null, "FALLBACK") }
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
        if (::tts.isInitialized) tts.shutdown()
    }
}
