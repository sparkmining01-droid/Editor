package com.taller.stopmotion

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.*
import java.io.File

/** Une las fotos en un MP4, con música opcional, y lo guarda en la galería. */
fun exportar(
    contexto: Context,
    fotos: List<File>,
    fps: Int,
    musica: Uri?,
    terminado: (String) -> Unit
): Transformer {
    val duracionMs = Math.round(1000.0 / fps)
    val encuadre = Presentation.createForWidthAndHeight(720, 1280, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
    val cuadros = fotos.map {
        val item = MediaItem.Builder().setUri(Uri.fromFile(it)).setImageDurationMs(duracionMs).build()
        EditedMediaItem.Builder(item)
            .setDurationUs(duracionMs * 1000)
            .setFrameRate(30)
            .setEffects(Effects(emptyList(), listOf(encuadre)))
            .build()
    }
    val pistas = mutableListOf(EditedMediaItemSequence(cuadros))
    if (musica != null) {
        val audio = EditedMediaItem.Builder(MediaItem.fromUri(musica)).setRemoveVideo(true).build()
        pistas.add(EditedMediaItemSequence(listOf(audio), true))
    }

    val salida = File(contexto.cacheDir, "video.mp4").apply { delete() }
    val transformer = Transformer.Builder(contexto)
        .setVideoMimeType(MimeTypes.VIDEO_H264)
        .addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                val ok = runCatching { aGaleria(contexto, salida) }
                terminado(
                    if (ok.isSuccess) "¡Listo! Está en la galería, en Movies/MiTaller"
                    else "No se pudo guardar: ${ok.exceptionOrNull()?.message}"
                )
            }

            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                terminado("Error al crear el video: ${exportException.errorCodeName}")
            }
        })
        .build()
    transformer.start(Composition.Builder(pistas).build(), salida.absolutePath)
    return transformer
}

private fun aGaleria(c: Context, archivo: File) {
    val datos = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, "stopmotion_${System.currentTimeMillis()}.mp4")
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/MiTaller")
    }
    val uri = c.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, datos)
        ?: error("sin acceso a la galería")
    c.contentResolver.openOutputStream(uri)!!.use { out -> archivo.inputStream().use { it.copyTo(out) } }
    archivo.delete()
}
