package app.marlboroadvance.mpvex.ui.player.controls

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.widget.Toast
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
import kotlinx.coroutines.delay
import org.koin.compose.koinInject
import java.io.File
import java.util.Locale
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

private fun shader(m: VrMode, yaw: Float, pitch: Float, fov: Float): String {
  fun glslFloat(name: String, v: Float) = "const float $name = %.4f;".format(Locale.US, v)
  val span = if (m.half) "3.14159265" else "6.28318531"
  val mask = if (m.half) "if (abs(lon) > 1.57079633) return vec4(0.0, 0.0, 0.0, 1.0);" else ""
  return """
//!HOOK MAIN
//!BIND HOOKED
//!WIDTH OUTPUT.w
//!HEIGHT OUTPUT.h
//!DESC VR
${glslFloat("vr_yaw", yaw)}
${glslFloat("vr_pitch", pitch)}
${glslFloat("vr_fov", fov)}
vec4 hook() {
  vec2 p = (HOOKED_pos - 0.5) * 2.0;
  float a = target_size.x / target_size.y;
  float t = tan(radians(vr_fov) * 0.5);
  vec3 d = normalize(vec3(p.x * t, -p.y * t / a, 1.0));
  float cp = cos(radians(vr_pitch)), sp = sin(radians(vr_pitch));
  d = vec3(d.x, d.y * cp + d.z * sp, d.z * cp - d.y * sp);
  float cw = cos(radians(vr_yaw)), sw = sin(radians(vr_yaw));
  d = vec3(d.x * cw + d.z * sw, d.y, d.z * cw - d.x * sw);
  float lon = atan(d.x, d.z);
  float lat = asin(clamp(d.y, -1.0, 1.0));
  $mask
  vec2 uv = vec2(lon / $span + 0.5, 0.5 - lat / 3.14159265);
  return HOOKED_tex(uv * vec2(${m.sx}, ${m.sy}));
}
"""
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

  DisposableEffect(on) {
    val old = if (on) MPVLib.getPropertyString("glsl-shaders").orEmpty() else ""
    if (on) {
      MPVLib.setPropertyString("keepaspect", "no")
      MPVLib.setPropertyString("panscan", "0")
      MPVLib.setPropertyString("video-zoom", "0")
    }
    onDispose {
      if (on) {
        MPVLib.setPropertyString("glsl-shaders", old)
        MPVLib.setPropertyString("keepaspect", "yes")
      }
    }
  }

  LaunchedEffect(mode) {
    if (mode == VrMode.OFF) return@LaunchedEffect
    val dir = File(context.cacheDir, "vr").apply { deleteRecursively(); mkdirs() }
    var last: Triple<Float, Float, Float>? = null
    var path = ""
    while (true) {
      val view = Triple(yaw, pitch, fov)
      if (view != last) {
        // Nama file harus baru, karena mpv menyimpan cache isi shader per path
        val file = File(dir, "${System.nanoTime()}.glsl")
        file.writeText(shader(mode, yaw, pitch, fov))
        path = file.path
        last = view
        MPVLib.setPropertyString("glsl-shaders", path)
      } else if (MPVLib.getPropertyString("glsl-shaders") != path) {
        MPVLib.setPropertyString("glsl-shaders", path)
      }
      delay(80)
    }
  }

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
                if (m != VrMode.OFF && prefs.gpuNext.get() && !prefs.useVulkan.get()) {
                  prefs.gpuNext.set(false)
                  Toast.makeText(context, "gpu-next dimatikan. Tutup aplikasi lalu buka lagi videonya.", Toast.LENGTH_LONG).show()
                } else {
                  mode = m
                  yaw = 0f
                  pitch = 0f
                }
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
