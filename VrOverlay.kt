package app.marlboroadvance.mpvex.ui.player.controls

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.widget.Toast
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.view.Surface
import android.view.SurfaceView
import android.view.View
import androidx.compose.ui.viewinterop.AndroidView
import app.marlboroadvance.mpvex.R
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.marlboroadvance.mpvex.preferences.DecoderPreferences
import `is`.xyz.mpv.MPVLib
import org.koin.compose.koinInject
import kotlin.math.asin
import kotlin.math.atan2

private enum class VrMode(val label: String, val half: Boolean = false, val sx: Float = 1f, val sy: Float = 1f) {
  OFF("VR mati"),
  MONO360("360° mono"),
  TB360("360° 3D atas-bawah", sy = .5f),
  SBS360("360° 3D kiri-kanan", sx = .5f),
  MONO180("180° mono", half = true),
  SBS180("180° 3D kiri-kanan", half = true, sx = .5f),
  TB180("180° 3D atas-bawah", half = true, sy = .5f),
}

private const val VERTEX = """
attribute vec2 pos;
varying vec2 p;
void main() { p = pos; gl_Position = vec4(pos, 0.0, 1.0); }
"""

private const val FRAGMENT = """#extension GL_OES_EGL_image_external : require
precision highp float;
uniform samplerExternalOES tex;
uniform mat4 st;
uniform vec3 view;
uniform float aspect;
uniform float dome;
uniform vec2 scale;
varying vec2 p;
void main() {
  vec3 a = radians(view);
  float t = tan(a.z * 0.5);
  vec3 d = normalize(vec3(p.x * t, p.y * t / aspect, 1.0));
  float cp = cos(a.y), sp = sin(a.y);
  d = vec3(d.x, d.y * cp + d.z * sp, d.z * cp - d.y * sp);
  float cw = cos(a.x), sw = sin(a.x);
  d = vec3(d.x * cw + d.z * sw, d.y, d.z * cw - d.x * sw);
  float lon = atan(d.x, d.z);
  float lat = asin(clamp(d.y, -1.0, 1.0));
  if (dome > 0.5 && abs(lon) > 1.5708) { gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0); return; }
  float span = dome > 0.5 ? 3.14159265 : 6.28318531;
  vec2 uv = vec2(lon / span + 0.5, 0.5 - lat / 3.14159265) * scale;
  gl_FragColor = texture2D(tex, (st * vec4(uv.x, 1.0 - uv.y, 0.0, 1.0)).xy);
}
"""

/** mpv menggambar frame ke SurfaceTexture, lalu frame itu diproyeksikan di sini 60x per detik. */
private class VrGlView(context: Context) : GLSurfaceView(context), GLSurfaceView.Renderer {
  @Volatile var mode = VrMode.MONO360
  @Volatile var yaw = 0f
  @Volatile var pitch = 0f
  @Volatile var fov = 90f
  var vo = "gpu"
  var onHidden: () -> Unit = {}

  @Volatile private var texture: SurfaceTexture? = null
  private var output: Surface? = null
  private var player: SurfaceView? = null
  private var program = 0
  private var aspect = 1f
  private val matrix = FloatArray(16)
  private val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
    put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    position(0)
  }

  init {
    setEGLContextClientVersion(2)
    setZOrderMediaOverlay(true)
    setRenderer(this)
  }

  override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
    val ids = IntArray(1)
    GLES20.glGenTextures(1, ids, 0)
    val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
    GLES20.glBindTexture(target, ids[0])
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    program = GLES20.glCreateProgram()
    listOf(GLES20.GL_VERTEX_SHADER to VERTEX, GLES20.GL_FRAGMENT_SHADER to FRAGMENT).forEach { (type, code) ->
      val shader = GLES20.glCreateShader(type)
      GLES20.glShaderSource(shader, code)
      GLES20.glCompileShader(shader)
      GLES20.glAttachShader(program, shader)
    }
    GLES20.glLinkProgram(program)
    val st = SurfaceTexture(ids[0])
    post { attach(st) }
  }

  override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
    GLES20.glViewport(0, 0, width, height)
    aspect = width.toFloat() / height
  }

  override fun onDrawFrame(gl: GL10?) {
    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
    val st = texture ?: return
    st.updateTexImage()
    st.getTransformMatrix(matrix)
    GLES20.glUseProgram(program)
    val pos = GLES20.glGetAttribLocation(program, "pos")
    GLES20.glEnableVertexAttribArray(pos)
    GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, quad)
    fun loc(name: String) = GLES20.glGetUniformLocation(program, name)
    GLES20.glUniformMatrix4fv(loc("st"), 1, false, matrix, 0)
    GLES20.glUniform3f(loc("view"), yaw, pitch, fov)
    GLES20.glUniform1f(loc("aspect"), aspect)
    GLES20.glUniform1f(loc("dome"), if (mode.half) 1f else 0f)
    GLES20.glUniform2f(loc("scale"), mode.sx, mode.sy)
    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
  }

  private fun attach(st: SurfaceTexture) {
    if (!isAttachedToWindow) {
      st.release()
      return
    }
    val w = (MPVLib.getPropertyInt("video-params/w") ?: 1920).coerceIn(2, 4096)
    val h = (MPVLib.getPropertyInt("video-params/h") ?: 1080).coerceIn(2, 4096)
    st.setDefaultBufferSize(w, h)
    val surface = Surface(st)
    texture = st
    output = surface
    MPVLib.setPropertyString("keepaspect", "no")
    MPVLib.setPropertyString("panscan", "0")
    MPVLib.setPropertyString("video-zoom", "0")
    moveVideo(surface, w, h)
  }

  private fun moveVideo(surface: Surface, w: Int, h: Int) {
    MPVLib.setPropertyString("vo", "null")
    MPVLib.detachSurface()
    MPVLib.attachSurface(surface)
    MPVLib.setPropertyString("android-surface-size", "${w}x$h")
    MPVLib.setPropertyString("vo", vo)
  }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    player = rootView.findViewById<SurfaceView>(R.id.player)
  }

  override fun onWindowVisibilityChanged(visibility: Int) {
    super.onWindowVisibilityChanged(visibility)
    if (visibility != View.VISIBLE && output != null) onHidden()
  }

  override fun onDetachedFromWindow() {
    if (output != null) {
      MPVLib.setPropertyString("keepaspect", "yes")
      player?.let { if (it.holder.surface.isValid) moveVideo(it.holder.surface, it.width, it.height) }
    }
    super.onDetachedFromWindow()
    output?.release()
    texture?.release()
    output = null
    texture = null
  }
}

@Composable
fun VrOverlay(controlsShown: Boolean, locked: Boolean, onToggleControls: () -> Unit) {
  val context = LocalContext.current
  val prefs = koinInject<DecoderPreferences>()
  var mode by remember { mutableStateOf(VrMode.OFF) }
  var yaw by remember { mutableFloatStateOf(0f) }
  var pitch by remember { mutableFloatStateOf(0f) }
  var fov by remember { mutableFloatStateOf(90f) }
  var gyro by remember { mutableStateOf(false) }
  var menu by remember { mutableStateOf(false) }
  val toggle by rememberUpdatedState(onToggleControls)
  val on = mode != VrMode.OFF

  DisposableEffect(gyro && on) {
    val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    val listener = object : SensorEventListener {
      val r = FloatArray(9)
      var last: Pair<Float, Float>? = null
      override fun onSensorChanged(e: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(r, e.values)
        // arah pandang kamera belakang di koordinat dunia
        val y = Math.toDegrees(atan2(-r[2], -r[5]).toDouble()).toFloat()
        val p = Math.toDegrees(asin((-r[8]).coerceIn(-1f, 1f)).toDouble()).toFloat()
        last?.let { (ly, lp) ->
          yaw = wrap(yaw + wrap(y - ly))
          pitch = (pitch + p - lp).coerceIn(-90f, 90f)
        }
        last = y to p
      }
      override fun onAccuracyChanged(s: Sensor?, accuracy: Int) = Unit
    }
    if (gyro && on) {
      sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        ?.let { sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }
        ?: Toast.makeText(context, "HP ini tidak punya sensor gyro", Toast.LENGTH_SHORT).show()
    }
    onDispose { sm.unregisterListener(listener) }
  }

  Box(Modifier.fillMaxSize()) {
    if (on) {
      AndroidView(
        factory = {
          VrGlView(it).also { glView ->
            glView.vo = if (prefs.gpuNext.get()) "gpu-next" else "gpu"
            glView.onHidden = { mode = VrMode.OFF }
          }
        },
        update = {
          it.mode = mode
          it.yaw = yaw
          it.pitch = pitch
          it.fov = fov
        },
        modifier = Modifier.fillMaxSize(),
      )
    }
    if (on && !locked) {
      Box(
        Modifier
          .fillMaxSize()
          .pointerInput(Unit) { detectTapGestures(onTap = { toggle() }) }
          .pointerInput(Unit) {
            detectTransformGestures { _, pan, zoom, _ ->
              fov = (fov / zoom).coerceIn(40f, 120f)
              yaw = wrap(yaw - pan.x * fov / size.width)
              pitch = (pitch + pan.y * fov / size.width).coerceIn(-90f, 90f)
            }
          },
      )
    }
    if (controlsShown && !locked) {
      Column(Modifier.align(Alignment.CenterStart).padding(start = 24.dp)) {
        FilledTonalButton(onClick = { menu = true }) { Text("VR") }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
          VrMode.entries.forEach { m ->
            DropdownMenuItem(
              text = { Text((if (m == mode) "✓ " else "") + m.label) },
              onClick = {
                menu = false
                mode = m
                yaw = 0f
                pitch = 0f
              },
            )
          }
          if (on) {
            DropdownMenuItem(
              text = { Text(if (gyro) "✓ Gyro" else "Gyro") },
              onClick = { gyro = !gyro; menu = false },
            )
          }
        }
      }
    }
  }
}

private fun wrap(deg: Float) = ((deg + 540f) % 360f) - 180f
