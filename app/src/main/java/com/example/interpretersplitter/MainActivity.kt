package com.example.interpretersplitter

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.BLUETOOTH_CONNECT),
                    100
                )
            }
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(64, 64, 64, 64)
        }

        val guideText = TextView(this).apply {
            text = "1. 아래 버튼으로 접근성 권한을 켭니다.\n" +
                   "2. 배터리를 '제한 없음'으로 설정합니다.\n" +
                   "3. 이후 갤럭시 통역 앱을 켜면 자동으로 작동합니다.\n" +
                   "(통역 앱 자체 음성 출력은 꺼두세요)"
            textSize = 15f
            setPadding(0, 0, 0, 48)
        }

        val btnAccessibility = Button(this).apply {
            text = "1. 접근성 설정 열기 (필수)"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        val btnBattery = Button(this).apply {
            text = "2. 배터리 제한 해제 열기 (필수)"
            setOnClickListener {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            }
        }

        layout.addView(guideText)
        layout.addView(btnAccessibility)
        layout.addView(btnBattery)
        setContentView(layout)
    }
}
