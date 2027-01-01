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
import java.io.File
import java.util.Locale

class InterpreterAccessibilityService : AccessibilityService(), TextToSpeech.OnInitListener {

    private lateinit var tts: TextToSpeech
    private lateinit var audioManager: AudioManager
    private val handler = Handler(Looper.getMainLooper())

    private var lastSpokenText = ""
    private var pendingText = ""
    private var isTtsReady = false

    // 텍스트 갱신이 멈춘 뒤 0.45초 후 즉시 출력 (딜레이 최소화 + 말 겹침 방지)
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
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            isTtsReady = true
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onError(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    utteranceId?.let { id ->
                        val isKorean = id.startsWith("KO_")
                        val file = File(cacheDir, "$id.wav")
                        if (file.exists()) {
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

        // 갤럭시 통역 앱이 실행 중일 때만 자동 동작 (다른 앱일 땐 대기 상태)
        val isInterpreterApp = pkg.contains("interpreter", ignoreCase = true) ||
                               pkg.contains("samsung.android.app.interpreter", ignoreCase = true) ||
                               pkg.contains("samsung.android.bixby", ignoreCase = true)

        if (!isInterpreterApp) return

        val rootNode = rootInActiveWindow ?: return
        val extracted = extractLongestText(rootNode).trim()

        if (extracted.length >= 2 && extracted != pendingText) {
            pendingText = extracted
            handler.removeCallbacks(speakRunnable)
            handler.postDelayed(speakRunnable, 450L)
        }
    }

    // 버튼 이름 등 짧은 UI 문구를 제외하고 가장 긴 통역 문장 추출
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
        val ignored = listOf("마이크", "듣기", "통역", "한국어", "중국어", "베트남어", "영어", "대화 모드", "듣기 모드")
        return text.length <= 4 && ignored.any { text.contains(it) }
    }

    // 언어 판별 (한글 → 한국어, 한자 → 중국어, 베트남어 성조 문자 → 베트남어, 기타 → 영어)
    private fun detectLocale(text: String): Pair<Boolean, Locale> {
        val hasKorean = text.any { it in '\uAC00'..'\uD7A3' }
        if (hasKorean) return Pair(true, Locale.KOREAN)

        val hasChinese = text.any { it in '\u4E00'..'\u9FFF' }
        if (hasChinese) return Pair(false, Locale.SIMPLIFIED_CHINESE)

        val vietnameseChars = "ăâđêôơưĂÂĐÊÔƠƯáàảãạấầẩẫậắằẳẵặéèẻẽẹếềểễệíìỉĩịóòỏõọốồổỗộớờởỡợúùủũụứừửữựýỳỷỹỵ"
        if (text.any { it in vietnameseChars }) return Pair(false, Locale("vi", "VN"))

        return Pair(false, Locale.ENGLISH)
    }

    private fun routeAndSpeak(text: String) {
        val (isKorean, locale) = detectLocale(text)
        tts.language = locale

        val utteranceId = (if (isKorean) "KO_" else "FX_") + System.currentTimeMillis()
        val outputFile = File(cacheDir, "$utteranceId.wav")

        val params = Bundle()
        tts.synthesizeToFile(text, params, outputFile, utteranceId)
    }

    // 한국어는 블루투스 스마트 안경, 외국어는 휴대폰 내장 스피커로 강제 분리 출력
    private fun playOnTargetDevice(audioFile: File, isKorean: Boolean) {
        val targetDevice = findAudioDevice(isKorean) ?: return

        try {
            MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(audioFile.absolutePath)
                setPreferredDevice(targetDevice)
                prepare()
                setOnCompletionListener { mp ->
                    mp.release()
                    audioFile.delete()
                }
                start()
            }
        } catch (e: Exception) {
            e.printStackTrace()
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
