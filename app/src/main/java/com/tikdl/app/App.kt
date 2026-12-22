package com.tikdl.app

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val prefs = getSharedPreferences("tikdl", MODE_PRIVATE)
        AppCompatDelegate.setDefaultNightMode(
            prefs.getInt("theme", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        )
        NewPipe.init(DownloaderImpl, Localization("pt", "BR"), ContentCountry("BR"))
    }
}
