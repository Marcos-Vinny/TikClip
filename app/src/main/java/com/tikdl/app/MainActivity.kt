package com.tikdl.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.button.MaterialButtonToggleGroup

/** Tela inicial: escolhe TikTok ou YouTube. */
class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Link compartilhado de outro app: manda direto pra tela certa
        if (routeSharedLink(intent)) {
            finish()
            return
        }

        setContentView(R.layout.activity_main)

        findViewById<android.view.View>(R.id.cardTikTok).setOnClickListener {
            startActivity(Intent(this, TikTokActivity::class.java))
        }
        findViewById<android.view.View>(R.id.cardYouTube).setOnClickListener {
            startActivity(Intent(this, YouTubeActivity::class.java))
        }

        val prefs = getSharedPreferences("tikdl", Context.MODE_PRIVATE)
        val themeGroup = findViewById<MaterialButtonToggleGroup>(R.id.themeGroup)
        themeGroup.check(
            when (prefs.getInt("theme", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)) {
                AppCompatDelegate.MODE_NIGHT_NO -> R.id.btnLight
                AppCompatDelegate.MODE_NIGHT_YES -> R.id.btnDark
                else -> R.id.btnAuto
            }
        )
        themeGroup.addOnButtonCheckedListener { _, id, checked ->
            if (checked) {
                val mode = when (id) {
                    R.id.btnLight -> AppCompatDelegate.MODE_NIGHT_NO
                    R.id.btnDark -> AppCompatDelegate.MODE_NIGHT_YES
                    else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                }
                prefs.edit().putInt("theme", mode).apply()
                AppCompatDelegate.setDefaultNightMode(mode)
            }
        }
    }

    private fun routeSharedLink(i: Intent?): Boolean {
        if (i?.action != Intent.ACTION_SEND) return false
        val text = i.getStringExtra(Intent.EXTRA_TEXT)
        if (text.isNullOrBlank()) return false
        val target =
            if (Regex("youtube\\.com|youtu\\.be").containsMatchIn(text)) YouTubeActivity::class.java
            else TikTokActivity::class.java
        startActivity(
            Intent(this, target)
                .setAction(Intent.ACTION_SEND)
                .putExtra(Intent.EXTRA_TEXT, text)
        )
        return true
    }
}
