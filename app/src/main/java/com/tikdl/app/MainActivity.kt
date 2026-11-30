package com.tikdl.app

import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val ua = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    private lateinit var etLink: TextInputEditText
    private lateinit var btnDownload: MaterialButton
    private lateinit var btnPaste: MaterialButton
    private lateinit var rbHd: RadioButton
    private lateinit var progress: LinearProgressIndicator
    private lateinit var tvStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        val prefs = getSharedPreferences("tikdl", Context.MODE_PRIVATE)
        AppCompatDelegate.setDefaultNightMode(
            prefs.getInt("theme", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        )
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etLink = findViewById(R.id.etLink)
        btnDownload = findViewById(R.id.btnDownload)
        btnPaste = findViewById(R.id.btnPaste)
        rbHd = findViewById(R.id.rbHd)
        progress = findViewById(R.id.progress)
        tvStatus = findViewById(R.id.tvStatus)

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

        btnPaste.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
            if (text.isNullOrBlank()) toast("Área de transferência vazia")
            else etLink.setText(text)
        }
        btnDownload.setOnClickListener { startDownload() }

        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    // Link compartilhado direto do TikTok
    private fun handleIntent(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND) {
            val t = i.getStringExtra(Intent.EXTRA_TEXT)
            if (!t.isNullOrBlank()) etLink.setText(t)
        }
    }

    private fun startDownload() {
        val raw = etLink.text?.toString().orEmpty()
        val url = Regex("https?://\\S+").find(raw)?.value
        if (url == null) {
            toast("Cole um link válido do TikTok")
            return
        }
        val wantHd = rbHd.isChecked
        setBusy(true)
        setStatus("Buscando vídeo...")
        Thread {
            try {
                val videoUrl = resolve(url, wantHd)
                setStatus("Baixando...")
                download(videoUrl)
                runOnUiThread {
                    setBusy(false)
                    progress.visibility = View.INVISIBLE
                    tvStatus.text = "✅ Salvo na galeria (Movies/TikDL)"
                }
            } catch (e: Exception) {
                runOnUiThread {
                    setBusy(false)
                    progress.visibility = View.INVISIBLE
                    tvStatus.text = "❌ ${e.message ?: "Erro desconhecido"}"
                }
            }
        }.start()
    }

    /** Pega o link do vídeo sem marca d'água. */
    private fun resolve(url: String, wantHd: Boolean): String {
        val body = FormBody.Builder().add("url", url).add("hd", "1").build()
        val req = Request.Builder()
            .url("https://www.tikwm.com/api/")
            .header("User-Agent", ua)
            .post(body)
            .build()
        client.newCall(req).execute().use { r ->
            val txt = r.body?.string() ?: throw IOException("Resposta vazia do servidor")
            val json = JSONObject(txt)
            if (json.optInt("code", -1) != 0) {
                throw IOException(json.optString("msg", "Não foi possível obter o vídeo"))
            }
            val d = json.getJSONObject("data")
            val hd = d.optString("hdplay")
            val sd = d.optString("play")
            var chosen = if (wantHd && hd.isNotBlank()) hd else sd
            if (chosen.isBlank()) throw IOException("Vídeo indisponível")
            if (chosen.startsWith("/")) chosen = "https://www.tikwm.com$chosen"
            return chosen
        }
    }

    /** Baixa e salva direto na galeria (MediaStore). */
    private fun download(videoUrl: String) {
        val req = Request.Builder().url(videoUrl).header("User-Agent", ua).build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Erro no download (${r.code})")
            val body = r.body ?: throw IOException("Download vazio")
            val total = body.contentLength()

            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "tiktok_${System.currentTimeMillis()}.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/TikDL")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Não consegui criar o arquivo na galeria")

            try {
                runOnUiThread {
                    progress.visibility = View.VISIBLE
                    progress.isIndeterminate = total <= 0
                    if (total > 0) {
                        progress.max = 100
                        progress.progress = 0
                    }
                }
                resolver.openOutputStream(uri)!!.use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        var n: Int
                        var lastPct = -1
                        while (input.read(buf).also { n = it } != -1) {
                            out.write(buf, 0, n)
                            done += n
                            if (total > 0) {
                                val pct = (done * 100 / total).toInt()
                                if (pct != lastPct) {
                                    lastPct = pct
                                    runOnUiThread {
                                        progress.progress = pct
                                        tvStatus.text = "Baixando... $pct%"
                                    }
                                }
                            }
                        }
                    }
                }
                val fin = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                resolver.update(uri, fin, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        }
    }

    private fun setBusy(busy: Boolean) = runOnUiThread {
        btnDownload.isEnabled = !busy
        btnPaste.isEnabled = !busy
        if (busy) {
            progress.visibility = View.VISIBLE
            progress.isIndeterminate = true
        }
    }

    private fun setStatus(s: String) = runOnUiThread { tvStatus.text = s }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
