package dev.toolbox.feature.armeasure

import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.util.Log
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * 把相机画面画成整个 GL 画面的背景：ARCore 往一张外部（OES）纹理里写相机图像，这里用一个铺满的四边形把它画出来。
 * 纹理坐标由 `Frame.transformCoordinates2d` 给（处理了画面旋转和按视图比例的裁切），所以画面不会被拉伸。
 *
 * 取景框是圆角的：SurfaceView 在窗口下面单独合成，圆角裁切不一定作用到它，所以着色器自己把四个角涂成取景框外面的底色
 * （分类色），不管系统裁不裁，看起来都是圆角。
 *
 * 只在 GL 线程上用。
 */
internal class ArBackgroundRenderer {

    /** ARCore 写相机图像的纹理（[createOnGlThread] 之后有效）。 */
    var textureId: Int = 0
        private set

    private var program = 0
    private var aPosition = 0
    private var aTexCoord = 0
    private var uSize = 0
    private var uRadius = 0
    private var uOuter = 0
    private var uFill = 0
    private var uUseTexture = 0
    private var uTexture = 0

    private val quad: FloatBuffer = floatBuffer(QUAD_NDC)
    private val texCoords: FloatBuffer = floatBuffer(FloatArray(8))
    private val texArray = FloatArray(8)
    private var hasTexCoords = false

    /** EGL 上下文（重新）建好后调用：建纹理和着色器。 */
    fun createOnGlThread() {
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        textureId = tex[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)

        program = link(compile(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER), compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER))
        aPosition = GLES20.glGetAttribLocation(program, "a_Position")
        aTexCoord = GLES20.glGetAttribLocation(program, "a_TexCoord")
        uSize = GLES20.glGetUniformLocation(program, "u_Size")
        uRadius = GLES20.glGetUniformLocation(program, "u_Radius")
        uOuter = GLES20.glGetUniformLocation(program, "u_Outer")
        uFill = GLES20.glGetUniformLocation(program, "u_Fill")
        uUseTexture = GLES20.glGetUniformLocation(program, "u_UseTexture")
        uTexture = GLES20.glGetUniformLocation(program, "u_Texture")
    }

    /** 画面尺寸或旋转变了以后（第一帧也算），按 ARCore 给的映射更新纹理坐标。 */
    fun updateTexCoords(frame: Frame) {
        if (frame.hasDisplayGeometryChanged() || !hasTexCoords) {
            frame.transformCoordinates2d(
                Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES,
                QUAD_NDC,
                Coordinates2d.TEXTURE_NORMALIZED,
                texArray,
            )
            texCoords.position(0)
            texCoords.put(texArray).position(0)
            hasTexCoords = true
        }
    }

    /**
     * 画一帧。[camera] 为 false 时（还没有相机图像）只画纯色 [fill]。
     * [outer] 是圆角外面的颜色，[radiusPx] 圆角半径（像素），颜色都是 0..1 的 RGBA。
     */
    fun draw(width: Int, height: Int, camera: Boolean, radiusPx: Float, outer: FloatArray, fill: FloatArray) {
        if (program == 0) return
        val useTexture = camera && hasTexCoords
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glUniform1i(uTexture, 0)
        GLES20.glUniform2f(uSize, width.toFloat(), height.toFloat())
        GLES20.glUniform1f(uRadius, radiusPx)
        GLES20.glUniform4fv(uOuter, 1, outer, 0)
        GLES20.glUniform4fv(uFill, 1, fill, 0)
        GLES20.glUniform1f(uUseTexture, if (useTexture) 1f else 0f)
        quad.position(0)
        GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 0, quad)
        texCoords.position(0)
        GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 0, texCoords)
        GLES20.glEnableVertexAttribArray(aPosition)
        GLES20.glEnableVertexAttribArray(aTexCoord)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPosition)
        GLES20.glDisableVertexAttribArray(aTexCoord)
        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            Log.e(TAG, "着色器编译失败：${GLES20.glGetShaderInfoLog(shader)}")
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun link(vs: Int, fs: Int): Int {
        if (vs == 0 || fs == 0) return 0
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            Log.e(TAG, "着色器链接失败：${GLES20.glGetProgramInfoLog(p)}")
            GLES20.glDeleteProgram(p)
            return 0
        }
        return p
    }

    private companion object {
        const val TAG = "ArBackground"

        /** 铺满的四边形（三角带）：左下、右下、左上、右上。 */
        val QUAD_NDC = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)

        fun floatBuffer(data: FloatArray): FloatBuffer =
            ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(data)
                position(0)
            }

        const val VERTEX_SHADER = """
attribute vec4 a_Position;
attribute vec2 a_TexCoord;
varying vec2 v_TexCoord;
void main() {
    gl_Position = a_Position;
    v_TexCoord = a_TexCoord;
}
"""

        // 圆角矩形的有向距离：内部为负；边缘 1 像素内做抗锯齿
        const val FRAGMENT_SHADER = """
#extension GL_OES_EGL_image_external : require
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
varying vec2 v_TexCoord;
uniform samplerExternalOES u_Texture;
uniform vec2 u_Size;
uniform float u_Radius;
uniform vec4 u_Outer;
uniform vec4 u_Fill;
uniform float u_UseTexture;
void main() {
    vec4 inner = u_UseTexture > 0.5 ? texture2D(u_Texture, v_TexCoord) : u_Fill;
    vec2 halfSize = u_Size * 0.5;
    vec2 q = abs(gl_FragCoord.xy - halfSize) - (halfSize - vec2(u_Radius));
    float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - u_Radius;
    float a = clamp(0.5 - d, 0.0, 1.0);
    gl_FragColor = mix(u_Outer, inner, a);
}
"""
    }
}
