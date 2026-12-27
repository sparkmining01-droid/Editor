package com.taller.stopmotion

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.hardware.camera2.CaptureRequest
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.GetContent
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.media3.transformer.Transformer
import java.io.File
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("gustos", MODE_PRIVATE) }
    private val paleta get() = PALETAS[prefs.getInt("paleta", 0).coerceIn(PALETAS.indices)]
    private val fondo get() = File(filesDir, "fondo.jpg")
    private val mascota get() = File(filesDir, "mascota.jpg")
    private val reloj = Handler(Looper.getMainLooper())
    private val trabajo = Executors.newSingleThreadExecutor()

    private var proyecto: Proyecto? = null
    private var elegida = -1
    private var captura: ImageCapture? = null
    private var camara: Camera? = null
    private var camaras: ProcessCameraProvider? = null
    private var tomando = false
    private var automatico = false
    private var reproduciendo = false
    private var exportacion: Transformer? = null

    private lateinit var tira: LinearLayout
    private lateinit var papel: ImageView
    private lateinit var contador: TextView
    private var opacidad = 0.35f
    private var destinoImagen = ""

    private val permiso = registerForActivityResult(RequestPermission()) { ok ->
        if (ok) proyecto?.let { estudio(it) }
        else aviso("Se necesita la cámara para tomar las fotos")
    }

    private val elegirImagen = registerForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) runCatching {
            val archivo = File(filesDir, destinoImagen)
            contentResolver.openInputStream(uri)!!.use { e -> archivo.outputStream().use { e.copyTo(it) } }
            inicio()
        }.onFailure { aviso("No se pudo abrir la imagen") }
    }

    private val elegirMusica = registerForActivityResult(GetContent()) { uri ->
        if (uri != null) crearVideo(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (exportacion != null) aviso("Espera a que termine el video")
                else if (proyecto != null) inicio()
                else finish()
            }
        })
        inicio()
    }

    // ---------- Pantalla de inicio ----------

    private fun inicio() {
        detener()
        camaras?.unbindAll()
        proyecto = null
        val raiz = FrameLayout(this)
        if (fondo.exists()) {
            raiz.addView(ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageBitmap(cargar(fondo))
                setColorFilter(0x66000000)
            })
        } else raiz.addView(Escenario(this, paleta))

        val caja = columna().apply { setPadding(dp(32), dp(72), dp(32), dp(48)) }
        caja.addView(ImageView(this).apply {
            if (mascota.exists()) setImageBitmap(cargar(mascota)) else setImageResource(R.drawable.ic_buho)
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = Madera(paleta.madera, paleta.acento)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }, LinearLayout.LayoutParams(dp(150), dp(150)))
        caja.addView(titulo(prefs.getString("titulo", "Mi Taller")!!, 30f))

        caja.addView(ficha("✦ Nueva historia", paleta) {
            pedirTexto("Nombre de la historia", "") { estudio(Proyecto.crear(this, it)) }
        }, ancho())
        for (p in Proyecto.todos(this)) {
            val boton = ficha("${p.nombre}  ·  ${p.fotos.size} fotos", paleta) { estudio(p) }
            boton.setOnLongClickListener {
                confirmar("¿Borrar \"${p.nombre}\" y todas sus fotos?") {
                    p.carpeta.deleteRecursively()
                    inicio()
                }
                true
            }
            caja.addView(boton, ancho())
        }
        caja.addView(ficha("🎨 Personalizar", paleta) { personalizar() }, ancho())
        caja.addView(titulo("Mantén pulsada una historia para borrarla", 12f))
        raiz.addView(ScrollView(this).apply { addView(caja) })
        setContentView(raiz)
    }

    private fun personalizar() {
        val opciones = arrayOf("Nombre del taller", "Colores", "Foto de fondo", "Imagen de la mascota", "Volver al diseño original")
        AlertDialog.Builder(this).setTitle("Personalizar").setItems(opciones) { _, i ->
            when (i) {
                0 -> pedirTexto("Nombre del taller", prefs.getString("titulo", "Mi Taller")!!) {
                    prefs.edit().putString("titulo", it).apply()
                    inicio()
                }
                1 -> AlertDialog.Builder(this).setItems(PALETAS.map { it.nombre }.toTypedArray()) { _, n ->
                    prefs.edit().putInt("paleta", n).apply()
                    inicio()
                }.show()
                2, 3 -> {
                    destinoImagen = if (i == 2) "fondo.jpg" else "mascota.jpg"
                    elegirImagen.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                }
                4 -> {
                    fondo.delete()
                    mascota.delete()
                    prefs.edit().clear().apply()
                    inicio()
                }
            }
        }.show()
    }

    // ---------- Estudio ----------

    private fun estudio(p: Proyecto) {
        proyecto = p
        elegida = p.fotos.lastIndex
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            permiso.launch(Manifest.permission.CAMERA)
            return
        }
        val raiz = columna().apply { setBackgroundColor(paleta.cielo) }
        contador = titulo("", 14f)
        raiz.addView(contador)

        val visor = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        papel = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        // Marco 9:16: lo que se ve es lo que sale en el video.
        val marco = object : FrameLayout(this) {
            override fun onMeasure(w: Int, h: Int) {
                var an = MeasureSpec.getSize(w)
                var al = MeasureSpec.getSize(h)
                if (an * 16 > al * 9) an = al * 9 / 16 else al = an * 16 / 9
                super.onMeasure(
                    MeasureSpec.makeMeasureSpec(an, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(al, MeasureSpec.EXACTLY)
                )
            }
        }
        marco.addView(visor)
        marco.addView(papel)
        raiz.addView(marco, LinearLayout.LayoutParams(WRAP_CONTENT, 0, 1f))

        raiz.addView(SeekBar(this).apply {
            max = 80
            progress = (opacidad * 100).toInt()
            contentDescription = "Transparencia del papel cebolla"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, valor: Int, u: Boolean) {
                    opacidad = valor / 100f
                    papel.alpha = opacidad
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }, ancho())

        tira = LinearLayout(this)
        raiz.addView(HorizontalScrollView(this).apply { addView(tira) }, LinearLayout.LayoutParams(MATCH_PARENT, dp(80)))

        raiz.addView(fila(
            ficha("◀", paleta) { editar { elegida = p.mover(elegida, -1) } },
            ficha("Copiar", paleta) { editar { p.duplicar(elegida); elegida++ } },
            ficha("Borrar", paleta) {
                editar { p.borrar(elegida); elegida = minOf(elegida, p.fotos.lastIndex) }
            },
            ficha("▶", paleta) { editar { elegida = p.mover(elegida, 1) } }
        ))

        val disparador = Disparador(this, paleta)
        disparador.setOnClickListener { fotografiar() }
        val auto = ficha("Auto: no", paleta) {}
        auto.setOnClickListener {
            automatico = !automatico
            auto.text = if (automatico) "Auto: 4 s" else "Auto: no"
            if (automatico) disparoAutomatico()
        }
        var fijo = false
        val fijar = ficha("Luz libre", paleta) {}
        fijar.setOnClickListener {
            fijo = !fijo
            fijarLuz(fijo)
            fijar.text = if (fijo) "Luz fija" else "Luz libre"
        }
        raiz.addView(fila(auto, disparador.apply {
            layoutParams = LinearLayout.LayoutParams(dp(84), dp(84))
        }, fijar))

        raiz.addView(fila(
            ficha("Ver animación", paleta) { if (reproduciendo) detenerVista() else reproducir() },
            ficha("Velocidad: ${fps()}", paleta) { cambiarVelocidad() },
            ficha("Crear video", paleta) { menuVideo() }
        ))
        setContentView(raiz)
        abrirCamara(visor)
        refrescar()
    }

    private fun abrirCamara(visor: PreviewView) {
        val futuro = ProcessCameraProvider.getInstance(this)
        futuro.addListener({
            if (proyecto == null) return@addListener
            val proveedor = futuro.get()
            camaras = proveedor
            val selector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                .build()
            val previa = Preview.Builder().setResolutionSelector(selector).build()
            previa.setSurfaceProvider(visor.surfaceProvider)
            val foto = ImageCapture.Builder().setResolutionSelector(selector).build()
            runCatching {
                proveedor.unbindAll()
                camara = proveedor.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, previa, foto)
                captura = foto
            }.onFailure { aviso("No se pudo abrir la cámara") }
        }, ContextCompat.getMainExecutor(this))
    }

    /** Evita que el brillo y el color salten entre una foto y otra. */
    private fun fijarLuz(fijo: Boolean) {
        val control = camara?.cameraControl ?: return
        Camera2CameraControl.from(control).captureRequestOptions = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, fijo)
            .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, fijo)
            .build()
    }

    private fun fotografiar() {
        val camaraLista = captura ?: return
        val p = proyecto ?: return
        if (tomando || exportacion != null) return
        detenerVista()
        tomando = true
        camaraLista.takePicture(trabajo, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val ok = runCatching { p.agregar(image.toBitmap(), image.imageInfo.rotationDegrees) }
                image.close()
                runOnUiThread {
                    tomando = false
                    if (ok.isFailure) aviso("No se pudo guardar la foto")
                    else if (proyecto === p) {
                        elegida = p.fotos.lastIndex
                        refrescar()
                    }
                }
            }

            override fun onError(exception: ImageCaptureException) {
                runOnUiThread {
                    tomando = false
                    aviso("No se pudo tomar la foto")
                }
            }
        })
    }

    private fun disparoAutomatico() {
        reloj.postDelayed(object : Runnable {
            override fun run() {
                if (!automatico || proyecto == null) return
                fotografiar()
                reloj.postDelayed(this, 4000)
            }
        }, 4000)
    }

    /** Los botones de volumen también toman la foto, sin mover el teléfono. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (proyecto != null && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (event.repeatCount == 0) fotografiar()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun editar(cambio: () -> Unit) {
        val p = proyecto ?: return
        if (tomando || exportacion != null || elegida !in p.fotos.indices) return
        detenerVista()
        cambio()
        refrescar()
    }

    private fun refrescar() {
        val p = proyecto ?: return
        contador.text = "${p.nombre}  ·  ${p.fotos.size} fotos"
        tira.removeAllViews()
        p.fotos.forEachIndexed { i, f ->
            tira.addView(ImageView(this).apply {
                setImageBitmap(Proyecto.miniatura(f))
                setPadding(dp(3), dp(3), dp(3), dp(3))
                if (i == elegida) setBackgroundColor(paleta.acento)
                setOnClickListener { elegida = i; refrescar() }
            }, LinearLayout.LayoutParams(dp(48), MATCH_PARENT))
        }
        papel.setImageBitmap(p.fotos.getOrNull(elegida)?.let { cargar(it) })
        papel.alpha = opacidad
    }

    // ---------- Animación y video ----------

    private fun fps() = prefs.getInt("fps", 10)

    private fun cambiarVelocidad() {
        val valores = intArrayOf(5, 10, 15)
        val nombres = arrayOf("Lenta (5 fotos por segundo)", "Normal (10)", "Fluida (15)")
        AlertDialog.Builder(this).setItems(nombres) { _, i ->
            prefs.edit().putInt("fps", valores[i]).apply()
            proyecto?.let { estudio(it) }
        }.show()
    }

    private fun reproducir() {
        val p = proyecto ?: return
        if (p.fotos.size < 2) return aviso("Toma al menos 2 fotos")
        reproduciendo = true
        var i = 0
        reloj.post(object : Runnable {
            override fun run() {
                if (!reproduciendo) return
                papel.alpha = 1f
                papel.setImageBitmap(Proyecto.miniatura(p.fotos[i % p.fotos.size], 2))
                i++
                reloj.postDelayed(this, 1000L / fps())
            }
        })
    }

    private fun detenerVista() {
        if (!reproduciendo) return
        reproduciendo = false
        refrescar()
    }

    private fun detener() {
        reproduciendo = false
        automatico = false
        reloj.removeCallbacksAndMessages(null)
    }

    private fun menuVideo() {
        val p = proyecto ?: return
        if (p.fotos.size < 2) return aviso("Toma al menos 2 fotos")
        if (exportacion != null || tomando) return
        AlertDialog.Builder(this).setItems(arrayOf("Sin música", "Con música")) { _, i ->
            if (i == 0) crearVideo(null) else elegirMusica.launch("audio/*")
        }.show()
    }

    private fun crearVideo(musica: android.net.Uri?) {
        val p = proyecto ?: return
        detenerVista()
        automatico = false
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        aviso("Creando el video…")
        exportacion = exportar(this, p.fotos.toList(), fps(), musica) { mensaje ->
            exportacion = null
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            aviso(mensaje)
        }
    }

    override fun onStop() {
        super.onStop()
        automatico = false
    }

    override fun onDestroy() {
        detener()
        exportacion?.cancel()
        trabajo.shutdown()
        super.onDestroy()
    }

    // ---------- Ayudas ----------

    private fun cargar(f: File) = BitmapFactory.Options().let { o ->
        o.inJustDecodeBounds = true
        BitmapFactory.decodeFile(f.path, o)
        o.inSampleSize = 1
        while (maxOf(o.outWidth, o.outHeight) / o.inSampleSize > 1600) o.inSampleSize *= 2
        o.inJustDecodeBounds = false
        BitmapFactory.decodeFile(f.path, o)
    }

    private fun columna() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }

    private fun fila(vararg vistas: View) = LinearLayout(this).apply {
        gravity = Gravity.CENTER
        for (v in vistas) addView(v, v.layoutParams ?: LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }

    private fun ancho() = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) }

    private fun titulo(texto: String, tam: Float) = TextView(this).apply {
        text = texto
        textSize = tam
        gravity = Gravity.CENTER
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
        setTextColor(0xFFFFF1D6.toInt())
        setShadowLayer(8f, 0f, 3f, 0xFF000000.toInt())
        setPadding(0, dp(8), 0, dp(8))
    }

    private fun aviso(texto: String) = Toast.makeText(this, texto, Toast.LENGTH_LONG).show()

    private fun pedirTexto(titulo: String, inicial: String, listo: (String) -> Unit) {
        val campo = EditText(this).apply { setText(inicial); setSingleLine() }
        AlertDialog.Builder(this).setTitle(titulo).setView(campo)
            .setPositiveButton("Aceptar") { _, _ -> listo(campo.text.toString().trim()) }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun confirmar(texto: String, si: () -> Unit) {
        AlertDialog.Builder(this).setMessage(texto)
            .setPositiveButton("Borrar") { _, _ -> si() }
            .setNegativeButton("Cancelar", null).show()
    }
}
