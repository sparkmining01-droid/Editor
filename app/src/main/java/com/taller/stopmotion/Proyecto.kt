package com.taller.stopmotion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import java.io.File
import java.util.UUID

/** Un proyecto es una carpeta con fotos y un archivo que guarda el orden. */
class Proyecto(val carpeta: File) {
    val nombre: String get() = carpeta.name
    private val indice = File(carpeta, "orden.txt")
    val fotos: MutableList<File> =
        if (indice.exists()) indice.readLines().map { File(carpeta, it) }.filter { it.exists() }.toMutableList()
        else mutableListOf()

    fun guardar() {
        val temporal = File(carpeta, "orden.tmp")
        temporal.writeText(fotos.joinToString("\n") { it.name })
        temporal.renameTo(indice)
    }

    private fun nueva() = File(carpeta, "${UUID.randomUUID()}.jpg")

    /** Gira, recorta a 9:16 y reduce a 720x1280. */
    fun agregar(original: Bitmap, grados: Int) {
        val girada = Bitmap.createBitmap(original, 0, 0, original.width, original.height,
            Matrix().apply { postRotate(grados.toFloat()) }, true)
        val ancho = minOf(girada.width, girada.height * 9 / 16)
        val alto = minOf(girada.height, girada.width * 16 / 9)
        val recorte = Bitmap.createBitmap(girada, (girada.width - ancho) / 2, (girada.height - alto) / 2, ancho, alto)
        val final = Bitmap.createScaledBitmap(recorte, 720, 1280, true)
        val archivo = nueva()
        archivo.outputStream().use { final.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        synchronized(this) {
            fotos.add(archivo)
            guardar()
        }
    }

    fun duplicar(i: Int) {
        val copia = nueva()
        fotos[i].copyTo(copia)
        fotos.add(i + 1, copia)
        guardar()
    }

    fun borrar(i: Int) {
        fotos.removeAt(i).delete()
        guardar()
    }

    fun mover(i: Int, paso: Int): Int {
        val j = i + paso
        if (j !in fotos.indices) return i
        fotos.add(j, fotos.removeAt(i))
        guardar()
        return j
    }

    companion object {
        private fun raiz(c: Context) = File(c.filesDir, "proyectos").apply { mkdirs() }

        fun todos(c: Context): List<Proyecto> =
            raiz(c).listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }.map { Proyecto(it) }

        fun crear(c: Context, nombre: String): Proyecto {
            val limpio = nombre.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().ifEmpty { "Historia" }
            var carpeta = File(raiz(c), limpio)
            var n = 2
            while (carpeta.exists()) carpeta = File(raiz(c), "$limpio $n").also { n++ }
            carpeta.mkdirs()
            return Proyecto(carpeta)
        }

        fun miniatura(f: File, reduccion: Int = 8): Bitmap? =
            BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = reduccion })
    }
}
