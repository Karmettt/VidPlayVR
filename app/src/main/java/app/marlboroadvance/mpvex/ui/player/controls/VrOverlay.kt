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