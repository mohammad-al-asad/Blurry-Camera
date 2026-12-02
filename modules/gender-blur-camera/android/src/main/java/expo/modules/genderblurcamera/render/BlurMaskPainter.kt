package expo.modules.genderblurcamera.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Paints blur masks: alpha is opaque where something must be blurred. Masks get soft edges that
 * fade outward, so everything that must be covered stays fully covered.
 */
object BlurMaskPainter {
  /** Long side of the live mask grid; cells are square in image space. */
  private const val LIVE_MASK_LONG_SIDE = 256
  /** Feather width in mask cells (two box passes of this radius). */
  private const val FEATHER_RADIUS = 2

  private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
  private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
  private val scalePaint = Paint(Paint.FILTER_BITMAP_FLAG)

  /**
   * Softens a mask's edges outward: inside the painted area stays fully opaque, and the edge
   * fades to clear over a few cells beyond it. Only alpha is kept.
   */
  fun featherOutward(pixels: IntArray, w: Int, h: Int) {
    val alpha = IntArray(pixels.size) { pixels[it] ushr 24 }
    FastBlurUtils.boxBlurChannel(alpha, w, h, FEATHER_RADIUS)
    FastBlurUtils.boxBlurChannel(alpha, w, h, FEATHER_RADIUS)
    // A blurred edge sits at half strength on the original outline; doubling puts it back at
    // full strength there, so the feather only grows outward.
    for (i in pixels.indices) pixels[i] = min(255, alpha[i] * 2) shl 24
  }

  /** Feathers a mutable mask bitmap in place. */
  fun featherOutward(mask: Bitmap) {
    val w = mask.width
    val h = mask.height
    val pixels = IntArray(w * h)
    mask.getPixels(pixels, 0, w, 0, 0, w, h)
    featherOutward(pixels, w, h)
    mask.setPixels(pixels, 0, w, 0, 0, w, h)
  }

  /**
   * The live blur mask for one analysed frame, over the whole [w] x [h] analysis image, or null
   * if nothing is to be blurred. [personMask] is the segmentation blur mask (stretched over the
   * image), used in full-body mode. People it does not outline get template shapes.
   */
  fun paintLive(w: Int, h: Int, personMask: Bitmap?, subjects: List<RenderSubjectItem>, faceOnly: Boolean): Bitmap? {
    val useMask = personMask != null && !personMask.isRecycled && !faceOnly
    val templated = subjects.filter { it.shouldBlur && !(useMask && it.coveredByMask) }
    if (!useMask && templated.isEmpty()) return null

    val gw: Int
    val gh: Int
    if (w >= h) {
      gw = LIVE_MASK_LONG_SIDE
      gh = max(1, (LIVE_MASK_LONG_SIDE * h.toFloat() / w).roundToInt())
    } else {
      gh = LIVE_MASK_LONG_SIDE
      gw = max(1, (LIVE_MASK_LONG_SIDE * w.toFloat() / h).roundToInt())
    }
    val mask = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(mask)
    if (useMask) canvas.drawBitmap(personMask!!, null, Rect(0, 0, gw, gh), scalePaint)

    if (templated.isNotEmpty()) {
      // On their own layer, so the heads of people who stay clear can be cut out of other
      // people's body shapes (the front row of a group). Blurred heads always win.
      val layer = canvas.saveLayer(0f, 0f, gw.toFloat(), gh.toFloat(), null)
      canvas.scale(gw.toFloat() / w, gh.toFloat() / h)
      for (item in templated) canvas.drawPath(silhouette(item.faceBounds, item.bodyBounds, faceOnly), fillPaint)
      for (item in subjects) if (!item.shouldBlur) canvas.drawPath(headOval(item.faceBounds, 0.6f, 0.75f), clearPaint)
      for (item in templated) canvas.drawPath(headOval(item.faceBounds, 0.68f, 0.85f), fillPaint)
      canvas.restoreToCount(layer)
    }

    val pixels = IntArray(gw * gh)
    mask.getPixels(pixels, 0, gw, 0, 0, gw, gh)
    if (pixels.none { it != 0 }) {
      mask.recycle()
      return null
    }
    featherOutward(pixels, gw, gh)
    mask.setPixels(pixels, 0, gw, 0, 0, gw, gh)
    return mask
  }

  /** Oval around a head, with radii [kx] and [ky] times the face box size. Image coordinates. */
  fun headOval(face: RectF, kx: Float, ky: Float): Path {
    val rx = face.width() * kx
    val ry = face.height() * ky
    return Path().apply {
      addOval(face.centerX() - rx, face.centerY() - ry, face.centerX() + rx, face.centerY() + ry, Path.Direction.CW)
    }
  }

  /** Head oval, plus a rounded body block below it for full-body blur. Image coordinates. */
  fun silhouette(face: RectF, body: RectF, faceOnly: Boolean): Path {
    val path = headOval(face, 0.68f, 0.85f)
    if (faceOnly) return path
    val halfW = max(body.width() / 2f, face.width() * 1.4f)
    val top = face.bottom - face.height() * 0.15f
    val bottom = max(body.bottom, top + face.height())
    val radius = face.width() * 0.6f
    path.addRoundRect(RectF(face.centerX() - halfW, top, face.centerX() + halfW, bottom), radius, radius, Path.Direction.CW)
    return path
  }
}
