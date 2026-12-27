package com.editor.video

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLUtils
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** Sustituye todo lo que no sea una persona por un color o una imagen. */
class BackgroundEffect(private val color: FloatArray, private val image: Bitmap?) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        BackgroundProgram(context, useHdr, color, image)
}

private const val VERTEX = """
attribute vec4 aPosition;
varying vec2 vUv;
void main() {
  gl_Position = aPosition;
  vUv = aPosition.xy * 0.5 + 0.5;
}
"""

// Copia reducida y volteada del fotograma, para que el modelo lo reciba derecho.
private const val COPY = """
precision mediump float;
uniform sampler2D uTex;
varying vec2 vUv;
void main() { gl_FragColor = texture2D(uTex, vec2(vUv.x, 1.0 - vUv.y)); }
"""

private const val COMPOSE = """
precision mediump float;
uniform sampler2D uTex;
uniform sampler2D uMask;
uniform sampler2D uBg;
uniform sampler2D uFg;
uniform vec3 uColor;
uniform float uUseImage;
varying vec2 vUv;
void main() {
  vec2 flipped = vec2(vUv.x, 1.0 - vUv.y);
  float a = smoothstep(0.03, 0.97, texture2D(uMask, flipped).r);
  vec3 bg = mix(uColor, texture2D(uBg, flipped).rgb, uUseImage);
  // En los bordes se usa el color limpio del modelo para quitar el halo del fondo original.
  vec3 fg = mix(texture2D(uFg, flipped).rgb, texture2D(uTex, vUv).rgb, smoothstep(0.8, 0.98, a));
  gl_FragColor = vec4(mix(bg, fg, a), 1.0);
}
"""

private class BackgroundProgram(
    context: Context,
    useHdr: Boolean,
    private val color: FloatArray,
    private val image: Bitmap?
) : BaseGlShaderProgram(useHdr, 1) {

    // Robust Video Matting: recuerda los fotogramas anteriores (estados r1..r4).
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(
        context.assets.open("rvm.onnx").use { it.readBytes() },
        OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) }
    )
    private val zero = OnnxTensor.createTensor(env, direct(1), longArrayOf(1, 1, 1, 1))
    private var state: OrtSession.Result? = null
    private var ratio: OnnxTensor? = null
    private var source: OnnxTensor? = null
    private lateinit var input: FloatBuffer
    private var fgTex = 0

    private val copy = GlProgram(VERTEX, COPY)
    private val compose = GlProgram(VERTEX, COMPOSE)

    private var smallW = 0
    private var smallH = 0
    private var smallTex = 0
    private var smallFbo = 0
    private var maskTex = 0
    private var bgTex = 0
    private lateinit var pixels: ByteBuffer

    init {
        for (p in listOf(copy, compose)) {
            p.setBufferAttribute(
                "aPosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
            )
        }
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        deleteTextures()
        val scale = minOf(1f, 960f / maxOf(inputWidth, inputHeight))
        smallW = (inputWidth * scale).toInt().coerceAtLeast(1)
        smallH = (inputHeight * scale).toInt().coerceAtLeast(1)
        pixels = ByteBuffer.allocateDirect(smallW * smallH * 4).order(ByteOrder.nativeOrder())
        state?.close()
        state = null
        source?.close()
        ratio?.close()
        input = direct(3 * smallW * smallH)
        source = OnnxTensor.createTensor(env, input, longArrayOf(1, 3, smallH.toLong(), smallW.toLong()))
        val r = direct(1).apply { put(0, minOf(1f, 512f / maxOf(smallW, smallH))) }
        ratio = OnnxTensor.createTensor(env, r, longArrayOf(1))

        smallTex = newTexture()
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, smallW, smallH, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        val old = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, old, 0)
        val fbo = IntArray(1)
        GLES20.glGenFramebuffers(1, fbo, 0)
        smallFbo = fbo[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, smallFbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D, smallTex, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, old[0])

        maskTex = newTexture()
        fgTex = newTexture()
        bgTex = newTexture()
        val bg = image?.let { cropTo(it, inputWidth, inputHeight) }
            ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bg, 0)
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val oldFbo = IntArray(1)
            val viewport = IntArray(4)
            GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, oldFbo, 0)
            GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, viewport, 0)

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, smallFbo)
            GLES20.glViewport(0, 0, smallW, smallH)
            copy.use()
            copy.setSamplerTexIdUniform("uTex", inputTexId, 0)
            copy.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            pixels.rewind()
            GLES20.glReadPixels(0, 0, smallW, smallH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
            runModel()

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, oldFbo[0])
            GLES20.glViewport(viewport[0], viewport[1], viewport[2], viewport[3])
            compose.use()
            compose.setSamplerTexIdUniform("uTex", inputTexId, 0)
            compose.setSamplerTexIdUniform("uMask", maskTex, 1)
            compose.setSamplerTexIdUniform("uBg", bgTex, 2)
            compose.setSamplerTexIdUniform("uFg", fgTex, 3)
            compose.setFloatsUniform("uColor", color)
            compose.setFloatUniform("uUseImage", if (image != null) 1f else 0f)
            compose.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        } catch (e: Exception) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    private fun runModel() {
        val n = smallW * smallH
        for (i in 0 until n) {
            for (c in 0 until 3) {
                input.put(c * n + i, (pixels.get(i * 4 + c).toInt() and 255) / 255f)
            }
        }
        val prev = state
        val inputs = HashMap<String, OnnxTensor>()
        inputs["src"] = source!!
        inputs["downsample_ratio"] = ratio!!
        for (i in 1..4) {
            inputs["r${i}i"] = prev?.let { it.get("r${i}o").get() as OnnxTensor } ?: zero
        }
        val result = session.run(inputs)
        prev?.close()
        state = result

        val alpha = (result.get("pha").get() as OnnxTensor).floatBuffer
        val fg = (result.get("fgr").get() as OnnxTensor).floatBuffer
        val a = ByteBuffer.allocateDirect(n)
        val rgba = ByteBuffer.allocateDirect(n * 4)
        for (i in 0 until n) {
            a.put(i, toByte(alpha.get(i)))
            for (c in 0 until 3) rgba.put(i * 4 + c, toByte(fg.get(c * n + i)))
            rgba.put(i * 4 + 3, -1)
        }
        upload(GLES20.GL_TEXTURE1, maskTex, GLES20.GL_LUMINANCE, a)
        upload(GLES20.GL_TEXTURE3, fgTex, GLES20.GL_RGBA, rgba)
    }

    private fun toByte(v: Float): Byte = (v.coerceIn(0f, 1f) * 255f).toInt().toByte()

    private fun direct(size: Int): FloatBuffer =
        ByteBuffer.allocateDirect(size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    private fun upload(unit: Int, texture: Int, format: Int, data: ByteBuffer) {
        GLES20.glActiveTexture(unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, format, smallW, smallH, 0,
            format, GLES20.GL_UNSIGNED_BYTE, data)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4)
    }

    private fun newTexture(): Int {
        val id = IntArray(1)
        GLES20.glGenTextures(1, id, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
        for ((name, value) in listOf(
            GLES20.GL_TEXTURE_MIN_FILTER to GLES20.GL_LINEAR,
            GLES20.GL_TEXTURE_MAG_FILTER to GLES20.GL_LINEAR,
            GLES20.GL_TEXTURE_WRAP_S to GLES20.GL_CLAMP_TO_EDGE,
            GLES20.GL_TEXTURE_WRAP_T to GLES20.GL_CLAMP_TO_EDGE
        )) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, name, value)
        return id[0]
    }

    private fun cropTo(src: Bitmap, w: Int, h: Int): Bitmap {
        val ratio = w.toFloat() / h
        val cw = minOf(src.width, (src.height * ratio).toInt()).coerceAtLeast(1)
        val ch = minOf(src.height, (src.width / ratio).toInt()).coerceAtLeast(1)
        return Bitmap.createBitmap(src, (src.width - cw) / 2, (src.height - ch) / 2, cw, ch)
    }

    private fun deleteTextures() {
        if (smallTex == 0) return
        GLES20.glDeleteTextures(4, intArrayOf(smallTex, maskTex, bgTex, fgTex), 0)
        GLES20.glDeleteFramebuffers(1, intArrayOf(smallFbo), 0)
        smallTex = 0
    }

    override fun release() {
        super.release()
        deleteTextures()
        copy.delete()
        compose.delete()
        state?.close()
        source?.close()
        ratio?.close()
        zero.close()
        session.close()
    }
}
