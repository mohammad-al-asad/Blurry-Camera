package expo.modules.genderblurcamera.ml

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.os.SystemClock
import androidx.camera.core.ImageProxy
import expo.modules.genderblurcamera.render.FastBlurUtils
import kotlin.math.max
import kotlin.math.roundToInt

object FrameUtils {
  /**
   * When the frame was captured, in [SystemClock.elapsedRealtime] milliseconds.
   * Camera timestamps use the elapsed-realtime or the uptime clock depending on the device,
   * so this measures the frame's age on whichever clock it is recent on.
   */
  fun captureTimeMs(timestampNs: Long): Long {
    val nowRealtimeNs = SystemClock.elapsedRealtimeNanos()
    val ageOnRealtime = nowRealtimeNs - timestampNs
    val ageOnUptime = System.nanoTime() - timestampNs
    val ageNs = when {
      ageOnRealtime in 0..MAX_FRAME_AGE_NS -> ageOnRealtime
      ageOnUptime in 0..MAX_FRAME_AGE_NS -> ageOnUptime
      else -> 0L
    }
    return (nowRealtimeNs - ageNs) / 1_000_000L
  }

  private const val MAX_FRAME_AGE_NS = 2_000_000_000L

  /** The frame as an upright ARGB bitmap (the frame the face boxes refer to). */
  fun uprightBitmap(image: ImageProxy, rotation: Int): Bitmap {
    val raw = image.toBitmap()
    if (rotation == 0) return raw
    val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
    if (rotated !== raw) raw.recycle()
    return rotated
  }

  /**
   * A small, heavily blurred (or pixelated) upright copy of the frame, drawn inside the live
   * privacy masks. Sampled straight from the YUV planes, so it costs well under a millisecond.
   *
   * [strength] scales the blur (1 = default). [faceFraction] is the largest blurred face's width
   * as a fraction of the upright frame width, so close-up faces get a proportionally stronger blur.
   */
  fun privacyBackdrop(image: ImageProxy, rotation: Int, mosaic: Boolean, strength: Float, faceFraction: Float): Bitmap? {
    if (image.format != ImageFormat.YUV_420_888 || image.planes.size < 3) return null
    val uprightW = if (rotation % 180 != 0) image.height else image.width
    val uprightH = if (rotation % 180 != 0) image.width else image.height
    val outW = BACKDROP_WIDTH
    val outH = max(1, (BACKDROP_WIDTH.toFloat() * uprightH / uprightW).roundToInt())
    val pixels = sampleUprightRgb(image, rotation, outW, outH)

    if (!mosaic) {
      val sigma = max(0.035f, 0.2f * faceFraction) * strength * outW
      val radius = (sigma - 0.5f).roundToInt().coerceIn(2, outW / 3)
      repeat(3) { FastBlurUtils.boxBlur(pixels, outW, outH, radius) }
      return Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
    }

    // Mosaic: average blocks, then draw the block grid unfiltered.
    val block = (max(0.045f, 0.25f * faceFraction) * strength * outW).roundToInt().coerceIn(2, outW / 2)
    val bw = (outW + block - 1) / block
    val bh = (outH + block - 1) / block
    val blocks = IntArray(bw * bh)
    for (by in 0 until bh) {
      for (bx in 0 until bw) {
        var r = 0; var g = 0; var b = 0; var n = 0
        for (y in by * block until minOf(outH, (by + 1) * block)) {
          for (x in bx * block until minOf(outW, (bx + 1) * block)) {
            val p = pixels[y * outW + x]
            r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF; n++
          }
        }
        blocks[by * bw + bx] = if (n == 0) 0xFF000000.toInt() else
          (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
      }
    }
    return Bitmap.createBitmap(blocks, bw, bh, Bitmap.Config.ARGB_8888)
  }

  /** Point-samples an upright outW x outH RGB image from a YUV_420_888 frame. */
  private fun sampleUprightRgb(image: ImageProxy, rotation: Int, outW: Int, outH: Int): IntArray {
    val w = image.width
    val h = image.height
    val yPlane = image.planes[0]
    val uPlane = image.planes[1]
    val vPlane = image.planes[2]
    val yBuf = yPlane.buffer
    val uBuf = uPlane.buffer
    val vBuf = vPlane.buffer
    val yRow = yPlane.rowStride
    val yPix = yPlane.pixelStride
    val uRow = uPlane.rowStride
    val uPix = uPlane.pixelStride
    val vRow = vPlane.rowStride
    val vPix = vPlane.pixelStride
    val out = IntArray(outW * outH)

    for (oy in 0 until outH) {
      val ny = (oy + 0.5f) / outH
      for (ox in 0 until outW) {
        val nx = (ox + 0.5f) / outW
        // Upright position -> sensor-image position, undoing the clockwise [rotation].
        val sxN: Float
        val syN: Float
        when (rotation) {
          90 -> { sxN = ny; syN = 1f - nx }
          180 -> { sxN = 1f - nx; syN = 1f - ny }
          270 -> { sxN = 1f - ny; syN = nx }
          else -> { sxN = nx; syN = ny }
        }
        val sx = (sxN * w).toInt().coerceIn(0, w - 1)
        val sy = (syN * h).toInt().coerceIn(0, h - 1)
        val yy = (yBuf.get(sy * yRow + sx * yPix).toInt() and 0xFF).toFloat()
        val cx = sx / 2
        val cy = sy / 2
        val u = (uBuf.get(cy * uRow + cx * uPix).toInt() and 0xFF) - 128f
        val v = (vBuf.get(cy * vRow + cx * vPix).toInt() and 0xFF) - 128f
        val r = (yy + 1.402f * v).toInt().coerceIn(0, 255)
        val g = (yy - 0.344136f * u - 0.714136f * v).toInt().coerceIn(0, 255)
        val b = (yy + 1.772f * u).toInt().coerceIn(0, 255)
        out[oy * outW + ox] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
      }
    }
    return out
  }

  private const val BACKDROP_WIDTH = 120
}
