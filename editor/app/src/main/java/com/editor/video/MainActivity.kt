package com.editor.video

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.WindowManager
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File

class MainActivity : ComponentActivity() {
    private var video: Uri? = null
    private var background: Bitmap? = null
    private var transformer: Transformer? = null
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var colors: Spinner
    private lateinit var buttons: List<Button>

    private val colorNames = arrayOf("Verde", "Negro", "Blanco", "Azul")
    private val colorValues = arrayOf(
        floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, 0f, 0f),
        floatArrayOf(1f, 1f, 1f), floatArrayOf(0.1f, 0.3f, 0.9f)
    )

    private val pickVideo = registerForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) {
            video = uri
            status.text = "Video elegido"
        }
    }

    private val pickImage = registerForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val max = maxOf(info.size.width, info.size.height)
                if (max > 1920) d.setTargetSampleSize((max + 1919) / 1920)
            }.copy(Bitmap.Config.ARGB_8888, false)
        }.onSuccess {
            background = it
            status.text = "Imagen de fondo elegida"
        }.onFailure { status.text = "No se pudo abrir la imagen" }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }
        fun button(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            setOnClickListener { action() }
            box.addView(this)
        }

        val chooseVideo = button("1. Elegir video") {
            pickVideo.launch(PickVisualMediaRequest(PickVisualMedia.VideoOnly))
        }
        box.addView(TextView(this).apply { text = "2. Color del nuevo fondo" })
        colors = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item, colorNames)
        }
        box.addView(colors)
        val chooseImage = button("O usar una imagen de fondo") {
            pickImage.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
        }
        val clearImage = button("Quitar imagen (usar color)") {
            background = null
            status.text = "Se usará el color"
        }
        val export = button("3. Cambiar fondo y guardar") { export() }
        buttons = listOf(chooseVideo, chooseImage, clearImage, export)

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        box.addView(progress)
        status = TextView(this).apply { text = "Elige un video corto para probar" }
        box.addView(status)
        setContentView(ScrollView(this).apply { addView(box) })
    }

    private fun export() {
        val input = video ?: run { status.text = "Primero elige un video"; return }
        val output = File(cacheDir, "salida.mp4").apply { delete() }
        setBusy(true)
        status.text = "Procesando con alta calidad... puede tardar varios minutos. No cierres la app"

        val effect = BackgroundEffect(colorValues[colors.selectedItemPosition], background)
        val item = EditedMediaItem.Builder(MediaItem.fromUri(input))
            .setEffects(Effects(emptyList(), listOf(effect)))
            .build()

        val t = Transformer.Builder(this)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setMaxDelayBetweenMuxerSamplesMs(60_000)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    finishExport(output)
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    transformer = null
                    setBusy(false)
                    status.text = "Error: ${exportException.errorCodeName}\n${exportException.cause}"
                }
            })
            .build()
        transformer = t
        t.start(item, output.absolutePath)
        updateProgress()
    }

    private fun updateProgress() {
        val t = transformer ?: return
        val holder = ProgressHolder()
        if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
            progress.progress = holder.progress
        }
        handler.postDelayed({ updateProgress() }, 500)
    }

    private fun finishExport(file: File) {
        transformer = null
        status.text = "Guardando..."
        Thread {
            val result = runCatching { saveToGallery(file) }
            runOnUiThread {
                setBusy(false)
                progress.progress = if (result.isSuccess) 100 else 0
                status.text = if (result.isSuccess) "Listo. Está en la galería, carpeta Movies/EditorVideo"
                else "No se pudo guardar: ${result.exceptionOrNull()?.message}"
            }
        }.start()
    }

    private fun saveToGallery(file: File) {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "editado_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/EditorVideo")
        }
        val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("sin acceso a la galería")
        contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        file.delete()
    }

    private fun setBusy(busy: Boolean) {
        buttons.forEach { it.isEnabled = !busy }
        colors.isEnabled = !busy
        if (busy) {
            progress.progress = 0
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    override fun onDestroy() {
        transformer?.cancel()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
