package expo.modules.genderblurcamera.ml

import android.content.Context
import android.graphics.PointF
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Follows how the phone rotates (gyroscope), so blur and tracking can follow the scene while the
 * camera moves, between analysed frames. Thread-safe.
 *
 * The camera image shifts by about focalLength x angle when the phone turns, so the scene moves
 * a known number of pixels without waiting for the next detection.
 */
class MotionSensor(context: Context) : SensorEventListener {
  private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
  private val gyroscope = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

  // Ring buffer of recent samples: time (elapsedRealtime ns) and rates (rad/s) about device X, Y.
  private val capacity = 512
  private val times = LongArray(capacity)
  private val rateX = FloatArray(capacity)
  private val rateY = FloatArray(capacity)
  private var newest = -1
  private var count = 0
  private val lock = Any()
  private var running = false

  val isAvailable: Boolean get() = gyroscope != null

  fun start() {
    val sensor = gyroscope ?: return
    synchronized(lock) {
      if (running) return
      running = true
      count = 0
      newest = -1
    }
    sensorManager?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
  }

  fun stop() {
    synchronized(lock) {
      if (!running) return
      running = false
    }
    sensorManager?.unregisterListener(this)
  }

  override fun onSensorChanged(event: SensorEvent) {
    synchronized(lock) {
      newest = (newest + 1) % capacity
      times[newest] = event.timestamp
      rateX[newest] = event.values[0]
      rateY[newest] = event.values[1]
      count = min(count + 1, capacity)
    }
  }

  override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

  /**
   * How far the upright camera image moved between two instants (elapsedRealtime ms), in image
   * pixels, for a camera with [focalPx] focal length in those pixels. Null without a gyroscope.
   *
   * Turning the phone left moves the scene right; tilting it up moves the scene down. The front
   * camera's (unmirrored) image moves the same way sideways and the opposite way vertically.
   */
  fun imageShift(fromMs: Long, toMs: Long, focalPx: Float, front: Boolean): PointF? {
    if (gyroscope == null || toMs <= fromMs) return null
    val (ax, ay) = rotationBetween(fromMs * 1_000_000L, toMs * 1_000_000L) ?: return null
    return PointF(focalPx * ay, if (front) -focalPx * ax else focalPx * ax)
  }

  /** Recent rotation speed (rad/s) about the axes that move the image. */
  fun recentSpeed(): Float {
    synchronized(lock) {
      if (count == 0) return 0f
      val nowNs = SystemClock.elapsedRealtimeNanos()
      if (nowNs - times[newest] > 200_000_000L) return 0f
      var peak = 0f
      var i = newest
      for (k in 0 until min(count, 6)) {
        peak = max(peak, sqrt(rateX[i] * rateX[i] + rateY[i] * rateY[i]))
        i = (i - 1 + capacity) % capacity
      }
      return peak
    }
  }

  /** Rotation (rad) about device X and Y between two times (ns), integrating the rates. */
  private fun rotationBetween(fromNs: Long, toNs: Long): Pair<Float, Float>? {
    synchronized(lock) {
      if (count == 0) return null
      var ax = 0.0
      var ay = 0.0
      // Each sample's rate holds from the previous sample's time up to its own.
      val oldest = (newest - count + 1 + capacity) % capacity
      var prevTime = times[oldest]
      var i = oldest
      for (k in 0 until count) {
        val t = times[i]
        val start = max(prevTime, fromNs)
        val end = min(t, toNs)
        if (end > start) {
          val dt = (end - start) / 1e9
          ax += rateX[i] * dt
          ay += rateY[i] * dt
        }
        prevTime = t
        i = (i + 1) % capacity
      }
      // Past the newest sample, assume the phone keeps turning at its latest rate (briefly).
      val tail = min(toNs, times[newest] + 100_000_000L) - max(fromNs, times[newest])
      if (tail > 0) {
        ax += rateX[newest] * tail / 1e9
        ay += rateY[newest] * tail / 1e9
      }
      return ax.toFloat() to ay.toFloat()
    }
  }
}
