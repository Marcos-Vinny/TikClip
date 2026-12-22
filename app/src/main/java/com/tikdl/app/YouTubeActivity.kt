package com.tikdl.app

import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMuxer
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.format.Formatter
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.radiobutton.MaterialRadioButton
import com.google.android.material.textfield.TextInputEditText
import okhttp3.Request
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

class YouTubeActivity : AppCompatActivity() {

    private class Opt(
        val label: String,
        val size: Long,
        val video: VideoStream?,
        val audio: AudioStream?,
        val audioOnly: Boolean
    )

    private val http = DownloaderImpl.client
    private val ua = DownloaderImpl.USER_AGENT
    private val sizeCache = HashMap<String, Long>()

    private var videoOpts: List<Opt> = emptyList()
    private var audioOpts: List<Opt> = emptyList()
    private var audioMode = false
    private var busy = false
    private var currentTitle = "youtube"
    private var lastPct = -1

    private lateinit var etLink: TextInputEditText
    private lateinit var btnPaste: MaterialButton
    private lateinit var btnAnalyze: MaterialButton
    private lateinit var btnDownload: MaterialButton
    private lateinit var modeGroup: MaterialButtonToggleGroup
    private lateinit var rgOptions: RadioGroup
    private lateinit var infoBox: View
    private lateinit var ivThumb: ImageView
    private lateinit var tvTitle: TextView
    private lateinit var tvMeta: TextView
    private lateinit var tvStatus: TextView
    private lateinit var progress: LinearProgressIndicator

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_youtube)

        etLink = findViewById(R.id.etLink)
        btnPaste = findViewById(R.id.btnPaste)
        btnAnalyze = findViewById(R.id.btnAnalyze)
        btnDownload = findViewById(R.id.btnDownload)
        modeGroup = findViewById(R.id.modeGroup)
        rgOptions = findViewById(R.id.rgOptions)
        infoBox = findViewById(R.id.infoBox)
        ivThumb = findViewById(R.id.ivThumb)
        tvTitle = findViewById(R.id.tvTitle)
        tvMeta = findViewById(R.id.tvMeta)
        tvStatus = findViewById(R.id.tvStatus)
        progress = findViewById(R.id.progress)

        btnPaste.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
            if (text.isNullOrBlank()) toast("Área de transferência vazia")
            else etLink.setText(text)
        }
        btnAnalyze.setOnClickListener { analyze() }
        btnDownload.setOnClickListener { startDownload() }

        modeGroup.check(R.id.btnModeVideo)
        modeGroup.addOnButtonCheckedListener { _, id, checked ->
            if (checked) {
                audioMode = id == R.id.btnModeAudio
                renderOptions()
            }
        }

        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND) {
            val t = i.getStringExtra(Intent.EXTRA_TEXT)
            if (!t.isNullOrBlank()) {
                etLink.setText(t)
                analyze()
            }
        }
    }

    // ------------------------------------------------------------------
    // 1) Buscar informações e qualidades disponíveis
    // ------------------------------------------------------------------
    private fun analyze() {
        if (busy) return
        val raw = etLink.text?.toString().orEmpty()
        val url = Regex("https?://\\S+").find(raw)?.value
        if (url == null || !Regex("youtube\\.com|youtu\\.be").containsMatchIn(url)) {
            toast("Cole um link válido do YouTube")
            return
        }
        infoBox.visibility = View.GONE
        setBusy(true)
        setStatus("Buscando informações do vídeo...")
        Thread {
            try {
                val info = StreamInfo.getInfo(url)
                val opts = buildOptions(info)
                val thumb = loadThumb(info)
                val title = info.name
                val meta = listOf(info.uploaderName.orEmpty(), formatDuration(info.duration))
                    .filter { it.isNotBlank() }.joinToString(" · ")
                runOnUiThread {
                    currentTitle = title
                    videoOpts = opts.first
                    audioOpts = opts.second
                    tvTitle.text = title
                    tvMeta.text = meta
                    if (thumb != null) ivThumb.setImageBitmap(thumb)
                    infoBox.visibility = View.VISIBLE
                    setBusy(false)
                    renderOptions()
                    tvStatus.text = ""
                }
            } catch (e: Exception) {
                val msg = e.message?.lines()?.firstOrNull()?.take(160).orEmpty()
                runOnUiThread {
                    setBusy(false)
                    progress.visibility = View.INVISIBLE
                    tvStatus.text = "❌ Não consegui ler esse vídeo. $msg"
                }
            }
        }.start()
    }

    private fun heightOf(v: VideoStream): Int =
        v.height.takeIf { it > 0 }
            ?: v.resolution.takeWhile { it.isDigit() }.toIntOrNull()
            ?: 0

    private fun buildOptions(info: StreamInfo): Pair<List<Opt>, List<Opt>> {
        // ---- áudios (prefere a faixa original, sem dublagem)
        var audios = info.audioStreams.filter {
            it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.content.isNotBlank() &&
                    (it.format == MediaFormat.M4A || it.format == MediaFormat.WEBMA ||
                            it.format == MediaFormat.WEBMA_OPUS)
        }
        val originals = audios.filter {
            it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL
        }
        if (originals.isNotEmpty()) audios = originals

        val m4a = audios.filter { it.format == MediaFormat.M4A }.maxByOrNull { it.averageBitrate }
        val webmA = audios.filter { it.format != MediaFormat.M4A }.maxByOrNull { it.averageBitrate }

        val audioOpts = audios
            .distinctBy { it.format to it.averageBitrate }
            .sortedByDescending { it.averageBitrate }
            .map { a ->
                val s = sizeOf(a)
                Opt(audioLabel(a, s), s, null, a, true)
            }

        // ---- vídeos (vídeo sem áudio + áudio, juntados depois)
        val videoOnly = info.videoOnlyStreams.filter {
            it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP &&
                    it.content.isNotBlank() &&
                    it.codec?.startsWith("av01") != true &&
                    heightOf(it) > 0
        }
        val groups = videoOnly.groupBy { heightOf(it) to (if (it.fps > 30) it.fps else 30) }
        val keys = groups.keys.sortedWith(
            compareByDescending<Pair<Int, Int>> { it.first }.thenByDescending { it.second }
        )

        val videoOpts = ArrayList<Opt>()
        val heightsCovered = HashSet<Int>()
        for (k in keys) {
            val g = groups[k] ?: continue
            val mp4 = if (m4a != null)
                g.filter { it.format == MediaFormat.MPEG_4 }.maxByOrNull { it.bitrate } else null
            val webm = if (webmA != null)
                g.filter { it.format == MediaFormat.WEBM }.maxByOrNull { it.bitrate } else null
            val v = mp4 ?: webm ?: continue
            val a = if (v === mp4) m4a!! else webmA!!
            val vs = sizeOf(v)
            val asz = sizeOf(a)
            val total = if (vs > 0 && asz > 0) vs + asz else -1L
            videoOpts += Opt(videoLabel(v, total), total, v, a, false)
            heightsCovered += k.first
        }

        // ---- vídeos prontos (já com áudio), só pra resoluções que faltaram
        info.videoStreams
            .filter {
                it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && !it.isVideoOnly &&
                        it.content.isNotBlank() && heightOf(it) > 0 &&
                        heightOf(it) !in heightsCovered
            }
            .forEach { v ->
                val s = sizeOf(v)
                videoOpts += Opt(videoLabel(v, s), s, v, null, false)
            }

        val sorted = videoOpts.sortedByDescending { heightOf(it.video!!) * 1000 + it.video.fps }
        return Pair(sorted, audioOpts)
    }

    private fun fmtName(f: MediaFormat?): String = when (f) {
        MediaFormat.MPEG_4 -> "MP4"
        MediaFormat.WEBM -> "WebM"
        else -> f?.suffix?.uppercase() ?: "?"
    }

    private fun sizeText(b: Long): String =
        if (b > 0) "≈ " + Formatter.formatShortFileSize(this, b) else "tamanho desconhecido"

    private fun videoLabel(v: VideoStream, size: Long): String =
        "${v.resolution} · ${fmtName(v.format)} — ${sizeText(size)}"

    private fun audioLabel(a: AudioStream, size: Long): String {
        val kind = if (a.format == MediaFormat.M4A) "M4A (AAC)" else "WebM (Opus)"
        val br = if (a.averageBitrate > 0) " · ${a.averageBitrate} kbps" else ""
        return "$kind$br — ${sizeText(size)}"
    }

    /** Tamanho do arquivo em bytes (ou -1 se o YouTube não informar). */
    private fun sizeOf(s: Stream): Long {
        sizeCache[s.content]?.let { return it }
        var len = s.itagItem?.contentLength ?: -1L
        if (len <= 0) len = probeLength(s.content)
        sizeCache[s.content] = len
        return len
    }

    private fun probeLength(url: String): Long = try {
        val req = Request.Builder().url(url)
            .header("User-Agent", ua)
            .header("Range", "bytes=0-0")
            .build()
        http.newCall(req).execute().use { r ->
            val fromRange = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
            fromRange
                ?: r.header("Content-Length")?.toLongOrNull()?.takeIf { r.code == 200 }
                ?: -1L
        }
    } catch (e: Exception) {
        -1L
    }

    private fun loadThumb(info: StreamInfo): Bitmap? = try {
        val url = info.thumbnails.maxByOrNull { it.height }?.url
        if (url == null) null else {
            http.newCall(Request.Builder().url(url).header("User-Agent", ua).build())
                .execute().use { r -> r.body?.byteStream()?.let { BitmapFactory.decodeStream(it) } }
        }
    } catch (e: Exception) {
        null
    }

    private fun formatDuration(sec: Long): String {
        if (sec <= 0) return ""
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%d:%02d", m, s)
    }

    private fun renderOptions() {
        rgOptions.removeAllViews()
        val list = if (audioMode) audioOpts else videoOpts
        list.forEachIndexed { i, o ->
            val rb = MaterialRadioButton(this)
            rb.id = View.generateViewId()
            rb.tag = i
            rb.text = o.label + if (i == 0) "  ★ máxima" else ""
            rb.layoutParams = RadioGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            rgOptions.addView(rb)
            if (i == 0) rb.isChecked = true
        }
        btnDownload.text = if (audioMode) "Baixar áudio" else "Baixar vídeo"
        btnDownload.isEnabled = list.isNotEmpty() && !busy
    }

    // ------------------------------------------------------------------
    // 2) Baixar
    // ------------------------------------------------------------------
    private fun startDownload() {
        if (busy) return
        val list = if (audioMode) audioOpts else videoOpts
        val sel = rgOptions.checkedRadioButtonId
        if (sel == -1) {
            toast("Escolha uma qualidade")
            return
        }
        val opt = list[rgOptions.findViewById<View>(sel).tag as Int]
        val name = safeName(currentTitle)
        setBusy(true)
        lastPct = -1
        Thread {
            val temps = ArrayList<File>()
            try {
                val where = when {
                    opt.audioOnly -> saveAudioOnly(opt, name)
                    opt.audio == null -> saveProgressive(opt, name)
                    else -> saveMuxed(opt, name, temps)
                }
                runOnUiThread {
                    setBusy(false)
                    progress.visibility = View.INVISIBLE
                    tvStatus.text = "✅ Salvo na galeria ($where)"
                }
            } catch (e: Exception) {
                runOnUiThread {
                    setBusy(false)
                    progress.visibility = View.INVISIBLE
                    tvStatus.text = "❌ ${e.message ?: "Erro desconhecido"}"
                }
            } finally {
                temps.forEach { it.delete() }
            }
        }.start()
    }

    private fun safeName(s: String): String {
        val c = s.replace(Regex("[\\\\/:*?\"<>|\\n\\r]"), "_").trim().take(80)
        return c.ifBlank { "youtube_${System.currentTimeMillis()}" }
    }

    private fun saveAudioOnly(opt: Opt, name: String): String {
        val a = opt.audio!!
        val ext = a.format?.suffix ?: "m4a"
        val mime = a.format?.mimeType ?: "audio/mp4"
        val uri = newItem(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            "$name.$ext", mime, Environment.DIRECTORY_MUSIC + "/TikDL"
        )
        try {
            val size = sizeOf(a)
            var done = 0L
            contentResolver.openOutputStream(uri)!!.use { out ->
                fetch(a.content, size, out) { n ->
                    done += n
                    report(done, size, "Baixando áudio...")
                }
            }
            publish(uri)
        } catch (e: Exception) {
            contentResolver.delete(uri, null, null)
            throw e
        }
        return "Music/TikDL"
    }

    private fun saveProgressive(opt: Opt, name: String): String {
        val v = opt.video!!
        val ext = v.format?.suffix ?: "mp4"
        val mime = v.format?.mimeType ?: "video/mp4"
        val uri = newItem(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            "$name [${v.resolution}].$ext", mime, Environment.DIRECTORY_MOVIES + "/TikDL"
        )
        try {
            val size = sizeOf(v)
            var done = 0L
            contentResolver.openOutputStream(uri)!!.use { out ->
                fetch(v.content, size, out) { n ->
                    done += n
                    report(done, size, "Baixando vídeo...")
                }
            }
            publish(uri)
        } catch (e: Exception) {
            contentResolver.delete(uri, null, null)
            throw e
        }
        return "Movies/TikDL"
    }

    private fun saveMuxed(opt: Opt, name: String, temps: MutableList<File>): String {
        val v = opt.video!!
        val a = opt.audio!!
        val vExt = v.format?.suffix ?: "mp4"
        val aExt = a.format?.suffix ?: "m4a"
        val isWebm = vExt == "webm"

        val dir = File(cacheDir, "yt").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val vf = File(dir, "v.$vExt")
        val af = File(dir, "a.$aExt")
        val of = File(dir, "out.$vExt")
        temps += listOf(vf, af, of)

        val vSize = sizeOf(v)
        val aSize = sizeOf(a)
        val total = if (vSize > 0 && aSize > 0) vSize + aSize else -1L
        var done = 0L

        FileOutputStream(vf).use { out ->
            fetch(v.content, vSize, out) { n ->
                done += n
                report(done, total, "Baixando vídeo...")
            }
        }
        FileOutputStream(af).use { out ->
            fetch(a.content, aSize, out) { n ->
                done += n
                report(done, total, "Baixando áudio...")
            }
        }

        setStatus("Juntando áudio e vídeo...", indeterminate = true)
        try {
            mux(vf, af, of, isWebm)
        } catch (e: Exception) {
            throw IOException("Falha ao juntar áudio e vídeo (${e.message}). Tente outra qualidade.")
        }
        vf.delete()
        af.delete()

        setStatus("Salvando na galeria...", indeterminate = true)
        val mime = if (isWebm) "video/webm" else "video/mp4"
        val uri = newItem(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            "$name [${v.resolution}].$vExt", mime, Environment.DIRECTORY_MOVIES + "/TikDL"
        )
        try {
            contentResolver.openOutputStream(uri)!!.use { out ->
                FileInputStream(of).use { it.copyTo(out) }
            }
            publish(uri)
        } catch (e: Exception) {
            contentResolver.delete(uri, null, null)
            throw e
        }
        return "Movies/TikDL"
    }

    // ------------------------------------------------------------------
    // Rede: download em pedaços (Range), como o NewPipe faz
    // ------------------------------------------------------------------
    private fun fetch(url: String, total: Long, out: OutputStream, onBytes: (Long) -> Unit) {
        if (total <= 0) {
            val req = Request.Builder().url(url).header("User-Agent", ua).build()
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw IOException("Erro no download (${r.code})")
                val body = r.body ?: throw IOException("Download vazio")
                copyStream(body.byteStream(), out, onBytes)
            }
            return
        }
        val chunk = 4L * 1024 * 1024
        var start = 0L
        while (start < total) {
            val end = minOf(start + chunk - 1, total - 1)
            val req = Request.Builder().url(url)
                .header("User-Agent", ua)
                .header("Range", "bytes=$start-$end")
                .build()
            http.newCall(req).execute().use { r ->
                if (r.code != 206 && r.code != 200) throw IOException("Erro no download (${r.code})")
                if (r.code == 200 && start > 0) throw IOException("O servidor ignorou o trecho pedido")
                val body = r.body ?: throw IOException("Download vazio")
                val n = copyStream(body.byteStream(), out, onBytes)
                if (r.code == 200) start = total
                else {
                    if (n <= 0) throw IOException("Download interrompido")
                    start += n
                }
            }
        }
    }

    private fun copyStream(input: InputStream, out: OutputStream, onBytes: (Long) -> Unit): Long {
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
            onBytes(n.toLong())
        }
        return total
    }

    // ------------------------------------------------------------------
    // Juntar vídeo + áudio (MediaMuxer nativo do Android, sem ffmpeg)
    // ------------------------------------------------------------------
    private fun pickTrack(ex: MediaExtractor, prefix: String): Int {
        for (i in 0 until ex.trackCount) {
            val mime = ex.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith(prefix)) return i
        }
        return -1
    }

    private fun mux(video: File, audio: File, out: File, webm: Boolean) {
        val ve = MediaExtractor()
        val ae = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            ve.setDataSource(video.absolutePath)
            ae.setDataSource(audio.absolutePath)
            val vt = pickTrack(ve, "video/")
            val at = pickTrack(ae, "audio/")
            if (vt < 0 || at < 0) throw IOException("faixa de áudio/vídeo não encontrada")
            ve.selectTrack(vt)
            ae.selectTrack(at)

            val m = MediaMuxer(
                out.absolutePath,
                if (webm) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
                else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            )
            muxer = m
            val vOut = m.addTrack(ve.getTrackFormat(vt))
            val aOut = m.addTrack(ae.getTrackFormat(at))
            m.start()

            val buf = ByteBuffer.allocate(8 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            var vTime = ve.sampleTime
            var aTime = ae.sampleTime
            while (vTime >= 0 || aTime >= 0) {
                val useVideo = vTime >= 0 && (aTime < 0 || vTime <= aTime)
                val ex = if (useVideo) ve else ae
                buf.clear()
                val size = ex.readSampleData(buf, 0)
                if (size < 0) {
                    if (useVideo) vTime = -1 else aTime = -1
                    continue
                }
                info.set(0, size, ex.sampleTime, ex.sampleFlags)
                m.writeSampleData(if (useVideo) vOut else aOut, buf, info)
                ex.advance()
                if (useVideo) vTime = ve.sampleTime else aTime = ae.sampleTime
            }
            m.stop()
        } finally {
            try { muxer?.release() } catch (e: Exception) {}
            ve.release()
            ae.release()
        }
    }

    // ------------------------------------------------------------------
    // Galeria (MediaStore)
    // ------------------------------------------------------------------
    private fun newItem(collection: Uri, displayName: String, mime: String, path: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, path)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return contentResolver.insert(collection, values)
            ?: throw IOException("Não consegui criar o arquivo na galeria")
    }

    private fun publish(uri: Uri) {
        val v = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        contentResolver.update(uri, v, null, null)
    }

    // ------------------------------------------------------------------
    // UI
    // ------------------------------------------------------------------
    private fun report(done: Long, total: Long, stage: String) {
        if (total <= 0) {
            if (lastPct != -2) {
                lastPct = -2
                setStatus(stage, indeterminate = true)
            }
            return
        }
        val pct = (done * 100 / total).toInt().coerceIn(0, 100)
        if (pct == lastPct) return
        lastPct = pct
        runOnUiThread {
            progress.visibility = View.VISIBLE
            if (progress.isIndeterminate) progress.isIndeterminate = false
            progress.setProgressCompat(pct, true)
            tvStatus.text = "$stage $pct%"
        }
    }

    private fun setStatus(s: String, indeterminate: Boolean = false) = runOnUiThread {
        tvStatus.text = s
        if (indeterminate) {
            progress.visibility = View.VISIBLE
            progress.isIndeterminate = true
        }
    }

    private fun setBusy(b: Boolean) = runOnUiThread {
        busy = b
        btnAnalyze.isEnabled = !b
        btnPaste.isEnabled = !b
        btnDownload.isEnabled = !b && (if (audioMode) audioOpts else videoOpts).isNotEmpty()
        if (b) {
            progress.visibility = View.VISIBLE
            progress.isIndeterminate = true
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
