package expo.modules.genderblurcamera.post

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import expo.modules.genderblurcamera.render.BlurMaskPainter
import expo.modules.genderblurcamera.render.PersonMaskBuilder
import kotlin.math.max

/**
 * Builds the blur masks for any moment of a photo or recording from its sidecar. Masks are
 * stretched over the whole analysis image: the privacy mask is opaque wherever something must be
 * blurred; the background mask (with [focusIds]) is opaque everywhere except the people kept sharp.
 *
 * Reuses its bitmaps: draw or upload results before the next call. Not thread-safe.
 */
class MaskComposer(
  private val sidecar: RecordingSidecar,
  private val blurById: Map<Int, Boolean>,
  private val spots: List<ImageSpot>,
  /** Without person outlines in the sidecar, masks are drawn at this size. */
  defaultSize: Int = 256,
  /** People kept sharp in front of a blurred background; empty for no background blur. */
  private val focusIds: Set<Int> = emptySet()
) {
  val width = sidecar.frames.firstOrNull { it.labelWidth > 0 }?.labelWidth ?: defaultSize
  val height = sidecar.frames.firstOrNull { it.labelHeight > 0 }?.labelHeight ?: defaultSize

  private val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
  private val canvas = Canvas(bitmap)
  private val pixels = IntArray(width * height)
  private val keep = ByteArray(width * height)
  private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
  private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
  // Template shapes are drawn on their own layer, so clear heads can be cut out of them.
  private val templates = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
  private val templateCanvas = Canvas(templates)
  private val keepLabel = booleanArrayOf(false, true)
  private val sx = width.toFloat() / sidecar.imageWidth
  private val sy = height.toFloat() / sidecar.imageHeight

  /** True if this composer never blurs anything (nobody to blur and no spots). */
  val isEmpty: Boolean = spots.isEmpty() && blurById.values.none { it }

  /** True if the background is blurred behind [focusIds]. */
  val hasBackgroundBlur: Boolean get() = focusIds.isNotEmpty()

  private val background = if (focusIds.isEmpty()) null else Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
  private val backgroundCanvas = background?.let { Canvas(it) }
  private val backgroundPixels = if (focusIds.isEmpty()) IntArray(0) else IntArray(width * height)

  fun maskAt(timeMs: Long): Bitmap {
    java.util.Arrays.fill(keep, 0)
    val center = sidecar.frameIndexAt(timeMs)
    val shapes = ArrayList<SidecarSubject>()

    // Union with the neighbouring frames, so movement between analysed frames stays covered.
    if (center >= 0) {
      for (i in max(0, center - 1)..minOf(sidecar.frames.size - 1, center + 1)) {
        val frame = sidecar.frames[i]
        val labels = if (sidecar.faceOnly) null else frame.labels
        val usable = labels != null && frame.labelWidth == width && frame.labelHeight == height
        for ((index, s) in frame.subjects.withIndex()) {
          if (blurById[s.id] != true) continue
          // Their outlined pixels always count; a body segmentation barely found also gets the
          // template shape on top.
          if (usable) {
            val label = (index + 1).toByte()
            for (p in labels!!.indices) if (labels[p] == label) keep[p] = 1
          }
          if (!usable || !s.covered) shapes.add(s)
        }
        // People whose face was never found (turned away, face out of frame).
        if (usable && blurById[RecordingSidecar.UNKNOWN_ID] == true) {
          for (p in labels!!.indices) if (labels[p] == PersonMaskBuilder.UNKNOWN_LABEL) keep[p] = 1
        }
      }
    }

    PersonMaskBuilder.composeMask(keep, width, height, keepLabel, pixels)
    bitmap.setPixels(pixels, 0, width, 0, 0, width, height)

    // Face-only blur, or people segmentation did not outline: a head oval and, for full-body
    // blur, a generous body block. A body estimate must not hide a person who stays clear
    // (the front row of a group photo), so their heads are cut out; blurred heads always win.
    if (shapes.isNotEmpty()) {
      templates.eraseColor(0)
      for (s in shapes) templateCanvas.drawPath(templateShape(s), fillPaint)
      if (center >= 0) {
        for (s in sidecar.frames[center].subjects) {
          if (blurById[s.id] != true) templateCanvas.drawPath(headOval(s, 0.6f, 0.75f), clearPaint)
        }
      }
      for (s in shapes) templateCanvas.drawPath(headOval(s, 0.68f, 0.85f), fillPaint)
      canvas.drawBitmap(templates, 0f, 0f, null)
    }

    for (spot in spots) {
      val cx = spot.cx * width
      val cy = spot.cy * height
      val rx = spot.rx * width
      val ry = spot.ry * height
      canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, fillPaint)
    }
    // Soft edges that fade outward, so the covered area stays fully covered.
    BlurMaskPainter.featherOutward(bitmap)
    return bitmap
  }

  /**
   * The background-blur mask at [timeMs]: opaque everywhere except the focused people, who stay
   * sharp with a soft edge that fades into the blur. Null without focused people.
   */
  fun backgroundAt(timeMs: Long): Bitmap? {
    val mask = background ?: return null
    val canvas = backgroundCanvas!!
    java.util.Arrays.fill(backgroundPixels, 0)
    val shapes = ArrayList<SidecarSubject>()
    val center = sidecar.frameIndexAt(timeMs)
    // The focused people over neighbouring frames too, so they never blur at their moving edges.
    if (center >= 0) {
      for (i in max(0, center - 1)..minOf(sidecar.frames.size - 1, center + 1)) {
        val frame = sidecar.frames[i]
        val labels = frame.labels
        val usable = labels != null && frame.labelWidth == width && frame.labelHeight == height
        for ((index, s) in frame.subjects.withIndex()) {
          if (s.id !in focusIds) continue
          if (usable) {
            val label = (index + 1).toByte()
            for (p in labels!!.indices) if (labels[p] == label) backgroundPixels[p] = OPAQUE
          }
          if (!usable || !s.covered) shapes.add(s)
        }
      }
    }
    mask.setPixels(backgroundPixels, 0, width, 0, 0, width, height)
    // Head always; a whole-body shape where segmentation did not outline them (whatever the
    // privacy blur's scope: the person kept sharp is the whole person).
    for (s in shapes) canvas.drawPath(templateShape(s, faceOnly = false), fillPaint)
    if (center >= 0) {
      for (s in sidecar.frames[center].subjects) if (s.id in focusIds) canvas.drawPath(headOval(s, 0.68f, 0.85f), fillPaint)
    }
    // Soften the kept area's edge outward, then invert: what is kept is unblurred.
    mask.getPixels(backgroundPixels, 0, width, 0, 0, width, height)
    BlurMaskPainter.featherOutward(backgroundPixels, width, height)
    for (i in backgroundPixels.indices) backgroundPixels[i] = (255 - (backgroundPixels[i] ushr 24)) shl 24
    mask.setPixels(backgroundPixels, 0, width, 0, 0, width, height)
    return mask
  }

  /** Oval around a subject's head in mask pixels, with radii [kx] and [ky] times the face box size. */
  private fun headOval(s: SidecarSubject, kx: Float, ky: Float): Path {
    val f = RectF(s.face.left * sx, s.face.top * sy, s.face.right * sx, s.face.bottom * sy)
    val rx = f.width() * kx
    val ry = f.height() * ky
    return Path().apply { addOval(f.centerX() - rx, f.centerY() - ry, f.centerX() + rx, f.centerY() + ry, Path.Direction.CW) }
  }

  private fun templateShape(s: SidecarSubject, faceOnly: Boolean = sidecar.faceOnly): Path {
    val f = RectF(s.face.left * sx, s.face.top * sy, s.face.right * sx, s.face.bottom * sy)
    val path = headOval(s, 0.68f, 0.85f)
    val rx = f.width() * 0.68f
    if (faceOnly) return path
    val halfW = max(s.body.width() * sx / 2f, f.width() * 1.4f)
    val top = f.bottom - f.height() * 0.15f
    val bottom = max(s.body.bottom * sy, top + f.height())
    path.addRoundRect(RectF(f.centerX() - halfW, top, f.centerX() + halfW, bottom), rx, rx, Path.Direction.CW)
    return path
  }

  private companion object {
    const val OPAQUE = 0xFF shl 24
  }
}
