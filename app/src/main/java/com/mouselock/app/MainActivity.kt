package com.mouselock.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val btnStart = findViewById<Button>(R.id.btnStart)
        val btnStop = findViewById<Button>(R.id.btnStop)
        val seekSensitivity = findViewById<SeekBar>(R.id.seekSensitivity)
        val tvSensitivity = findViewById<TextView>(R.id.tvSensitivity)

        // Sensitivity seekbar (0.5 → 3.0)
        seekSensitivity.max = 25
        seekSensitivity.progress = 10  // default 1.5
        tvSensitivity.text = "Độ nhạy: 1.5"
        seekSensitivity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                val v = 0.5f + p * 0.1f
                tvSensitivity.text = "Độ nhạy: %.1f".format(v)
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })

        btnStart.setOnClickListener {
            if (!checkOverlayPermission()) return@setOnClickListener
            val intent = Intent(this, MouseLockService::class.java)
            startForegroundService(intent)
            Toast.makeText(this, "Mouse Lock đang chạy!", Toast.LENGTH_SHORT).show()
        }

        btnStop.setOnClickListener {
            val intent = Intent(this, MouseLockService::class.java)
            intent.action = MouseLockService.ACTION_STOP
            startService(intent)
            Toast.makeText(this, "Đã dừng Mouse Lock", Toast.LENGTH_SHORT).show()
        }
    }

    private fun checkOverlayPermission(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
                Toast.makeText(this, "Cấp quyền hiển thị trên ứng dụng khác rồi quay lại", Toast.LENGTH_LONG).show()
                return false
            }
        }
        return true
    }
}
