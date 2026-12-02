package expo.modules.genderblurcamera.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import expo.modules.genderblurcamera.ml.MotionSensor
import kotlin.math.max
import kotlin.math.min

data class RenderSubjectItem(
  val id: Int,
  val gender: String,
  val confidence: Float,
  val isLocked: Boolean,
  val shouldBlur: Boolean,
  val faceBounds: RectF,
  val bodyBounds: RectF,
  /** True when the person mask covers this subject, so no template shape is needed. */
  val coveredByMask: Boolean = false
)

/**
 * Everything the overlay draws for one analysed camera frame. Immutable: the analysis thread
 * builds it and the UI thread draws it. Coordinates are in the upright analysis image.
 */
class OverlayFrame(
  val sourceWidth: Int,
  val sourceHeight: Int,
  /** Front camera: the preview is mirrored, the analysis image is not. */
  val mirrored: Boolean,
  val subjects: List<RenderSubjectItem>,
  /**
   * Blur mask over the whole analysis image, with soft edges: opaque where people must be
   * blurred (outlines and template shapes alike). Null when nothing is blurred.
   */
  val mask: Bitmap?,
  /** Small blurred or pixelated copy of the analysis frame, drawn inside the mask. */
  val backdrop: Bitmap?,
  val mosaic: Boolean,
  /** When the analysed frame was captured (elapsedRealtime ms). */
  val captureMs: Long = 0L,
  /** Camera focal length in analysis-image pixels, to follow camera motion. */
  val focalPx: Float = 0f
)

/**
 * Draws the live privacy blur over the camera preview. The preview fills the view with a
 * centred crop ("cover"), and so does this overlay, so both line up.
 */
class BlurOverlayView(context: Context) : View(context) {

  @Volatile
  private var frame: OverlayFrame? = null

  /**
   * The camera's rotation, used to keep the blur on the scene while the phone moves: between
   * analysed frames, everything is shifted by how far the image has moved since its capture.
   */
  var motion: MotionSensor? = null

  private val shieldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.parseColor("#FF1B2532")
    style = Paint.Style.FILL
  }
  private val backdropPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.parseColor("#26DDE6F0")
    style = Paint.Style.FILL
  }
  private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    isFilterBitmap = true
    xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
  }
  private val reticlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    style = Paint.Style.STROKE
    strokeWidth = 5f
    strokeCap = Paint.Cap.ROUND
    setShadowLayer(6f, 0f, 2f, Color.parseColor("#80000000"))
  }
  private val badgeBackgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.parseColor("#D91F2432")
    style = Paint.Style.FILL
  }
  private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    textSize = 32f
    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    setShadowLayer(4f, 0f, 2f, Color.BLACK)
  }

  private val toView = Matrix()
  private val scratchMatrix = Matrix()

  /** Shows a new frame. Safe to call from any thread. */
  fun setFrame(newFrame: OverlayFrame?) {
    frame = newFrame
    postInvalidate()
  }

  fun clear() = setFrame(null)

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    val f = frame ?: return
    if (f.subjects.isEmpty() || width == 0 || height == 0 || f.sourceWidth == 0 || f.sourceHeight == 0) return

    // Analysis image -> view, matching PreviewView's FILL_CENTER (and its front-camera mirror).
    val scale = max(width.toFloat() / f.sourceWidth, height.toFloat() / f.sourceHeight)
    toView.reset()
    // Follow the camera since this frame was captured, to what the preview shows now (it lags
    // the sensor by a frame or two).
    val sensor = motion
    if (sensor != null && f.captureMs > 0L && f.focalPx > 0f) {
      val shownMs = SystemClock.elapsedRealtime() - PREVIEW_LATENCY_MS
      val fromMs = maxOf(f.captureMs, shownMs - MAX_FOLLOW_MS)
      sensor.imageShift(fromMs, shownMs, f.focalPx, f.mirrored)?.let { toView.postTranslate(it.x, it.y) }
    }
    toView.postScale(scale, scale)
    toView.postTranslate((width - f.sourceWidth * scale) / 2f, (height - f.sourceHeight * scale) / 2f)
    if (f.mirrored) toView.postScale(-1f, 1f, width / 2f, 0f)

    // The cover, kept only where the (soft-edged) mask is.
    val mask = f.mask
    if (mask != null && !mask.isRecycled) {
      val layer = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
      drawCover(canvas, f)
      scratchMatrix.set(toView)
      scratchMatrix.preScale(f.sourceWidth.toFloat() / mask.width, f.sourceHeight.toFloat() / mask.height)
      canvas.drawBitmap(mask, scratchMatrix, maskPaint)
      canvas.restoreToCount(layer)
    }

    for (item in f.subjects) {
      val face = RectF(item.faceBounds).also { toView.mapRect(it) }
      if (item.shouldBlur) {
        val percent = (item.confidence * 100).toInt()
        val label = when {
          !item.isLocked -> "Verifying…"
          item.gender == "male" -> "♂ Protected ($percent%)"
          item.gender == "female" -> "♀ Protected ($percent%)"
          else -> "Protected"
        }
        drawBadge(canvas, label, face.centerX(), face.top - 30f)
      } else {
        drawCornerBrackets(canvas, face)
      }
    }

    // Keep following at display rate while the phone moves.
    if (sensor != null && sensor.recentSpeed() > MOVING_RAD_PER_S) postInvalidateOnAnimation()
  }

  /** Fills the layer with the privacy cover: an opaque shield, the blurred frame, a frost tint. */
  private fun drawCover(canvas: Canvas, f: OverlayFrame) {
    canvas.drawPaint(shieldPaint)
    val backdrop = f.backdrop
    if (backdrop != null && !backdrop.isRecycled) {
      scratchMatrix.set(toView)
      scratchMatrix.preScale(f.sourceWidth.toFloat() / backdrop.width, f.sourceHeight.toFloat() / backdrop.height)
      backdropPaint.isFilterBitmap = !f.mosaic
      canvas.drawBitmap(backdrop, scratchMatrix, backdropPaint)
    }
    canvas.drawPaint(tintPaint)
  }

  private fun drawCornerBrackets(canvas: Canvas, rect: RectF) {
    val pad = 12f
    val l = rect.left - pad
    val t = rect.top - pad
    val r = rect.right + pad
    val b = rect.bottom + pad
    val cornerLen = min(min(rect.width(), rect.height()) * 0.25f, 40f)
    canvas.drawLine(l, t + cornerLen, l, t, reticlePaint)
    canvas.drawLine(l, t, l + cornerLen, t, reticlePaint)
    canvas.drawLine(r - cornerLen, t, r, t, reticlePaint)
    canvas.drawLine(r, t, r, t + cornerLen, reticlePaint)
    canvas.drawLine(l, b - cornerLen, l, b, reticlePaint)
    canvas.drawLine(l, b, l + cornerLen, b, reticlePaint)
    canvas.drawLine(r - cornerLen, b, r, b, reticlePaint)
    canvas.drawLine(r, b, r, b - cornerLen, reticlePaint)
  }

  private fun drawBadge(canvas: Canvas, label: String, centerX: Float, centerY: Float) {
    val textWidth = textPaint.measureText(label)
    val badgeHeight = 48f
    val badgeWidth = textWidth + 36f
    val left = (centerX - badgeWidth / 2f).coerceIn(8f, max(8f, width - badgeWidth - 8f))
    val top = (centerY - badgeHeight / 2f).coerceAtLeast(8f)
    val rect = RectF(left, top, left + badgeWidth, top + badgeHeight)
    canvas.drawRoundRect(rect, 24f, 24f, badgeBackgroundPaint)
    canvas.drawText(label, left + 18f, top + 34f, textPaint)
  }

  companion object {
    /** Roughly how far the on-screen preview trails the camera sensor. */
    private const val PREVIEW_LATENCY_MS = 35L
    /** Never follow motion further back than this (a stale frame is replaced soon anyway). */
    private const val MAX_FOLLOW_MS = 800L
    private const val MOVING_RAD_PER_S = 0.05f
  }
}
