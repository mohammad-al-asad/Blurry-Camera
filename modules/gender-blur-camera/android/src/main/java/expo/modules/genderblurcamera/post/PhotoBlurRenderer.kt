package expo.modules.genderblurcamera.post

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LightingColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import expo.modules.genderblurcamera.render.FastBlurUtils
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Applies the privacy blur to a still photo, from its sidecar and the user's edits.
 * The same mask rules as recordings, so photos and videos look alike.
 */
object PhotoBlurRenderer {
  /**
   * Blurs [photo] (mutable, upright, the size the sidecar was made at) in place: the background
   * behind focused people first (plain blur), then the privacy blur (frosted) on top.
   */
  fun render(photo: Bitmap, sidecar: RecordingSidecar, edits: Edits, mosaic: Boolean, strength: Float) {
    val w = photo.width
    val h = photo.height
    val mapping = FrameMapping(w, h, sidecar.imageWidth, sidecar.imageHeight)
    val blurById = sidecar.resolveBlurDecisions(edits.subjects)
    val spots = edits.spots.map { mapping.toImageSpot(it) }
    val composer = MaskComposer(sidecar, blurById, spots, defaultSize = 512, focusIds = edits.focus)
    val background = composer.backgroundAt(0L)
    if (composer.isEmpty && background == null) return

    val sizes = BlurSizes.of(w, h, sidecar.typicalBlurredFaceWidth(blurById) * mapping.scale, strength)
    val cover = if (mosaic) mosaicOf(photo, sizes.block) else blurOf(photo, sizes.sigma)
    val canvas = Canvas(photo)
    if (background != null) drawThroughMask(canvas, cover, background, sidecar, mapping, tint = false)
    if (!composer.isEmpty) drawThroughMask(canvas, cover, composer.maskAt(0L), sidecar, mapping, tint = true)
    cover.recycle()
  }

  /**
   * Draws [cover] over the photo, kept only where [mask] is opaque. Both are drawn as bitmaps
   * into a layer, as the live preview does, so both scale up with bilinear filtering; drawn
   * through a ComposeShader they were sampled unfiltered, leaving blocks in the blur and
   * stair-steps along the mask's edge.
   */
  private fun drawThroughMask(canvas: Canvas, cover: Bitmap, mask: Bitmap, sidecar: RecordingSidecar, mapping: FrameMapping, tint: Boolean) {
    val w = canvas.width.toFloat()
    val h = canvas.height.toFloat()
    val layer = canvas.saveLayer(0f, 0f, w, h, null)
    val coverPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
      // The privacy blur's frosted slate tint, as in the live preview and videos.
      if (tint) colorFilter = LightingColorFilter(0xE0E0E0, 0x121315)
    }
    canvas.drawBitmap(cover, null, RectF(0f, 0f, w, h), coverPaint)
    // The mask spans the analysis image, which FrameMapping scales to cover the whole photo.
    val toPhoto = Matrix().apply {
      setScale(sidecar.imageWidth * mapping.scale / mask.width, sidecar.imageHeight * mapping.scale / mask.height)
      postTranslate(mapping.offsetX, mapping.offsetY)
    }
    val maskPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    canvas.drawBitmap(mask, toPhoto, maskPaint)
    canvas.restoreToCount(layer)
  }

  /** A small, Gaussian-like blurred copy of [photo]; scaled back up when drawn. */
  private fun blurOf(photo: Bitmap, sigma: Float): Bitmap {
    // Blur at a size where the blur is ~4 pixels wide, then let bilinear upscaling smooth it.
    val factor = (4f / sigma).coerceAtMost(1f)
    val small = downscale(photo, max(2, (photo.width * factor).roundToInt()), max(2, (photo.height * factor).roundToInt()))
    val pixels = IntArray(small.width * small.height)
    small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
    val radius = max(1, (sigma * factor - 0.5f).roundToInt())
    repeat(3) { FastBlurUtils.boxBlur(pixels, small.width, small.height, radius) }
    small.setPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
    return small
  }

  /**
   * The mosaic grid: each block the average colour of its area. The grid is enlarged without
   * filtering, so the filtered draw that follows only softens block edges by a pixel or two.
   */
  private fun mosaicOf(photo: Bitmap, block: Float): Bitmap {
    val bw = max(2, ceil(photo.width / block).toInt())
    val bh = max(2, ceil(photo.height / block).toInt())
    val grid = downscale(photo, bw, bh)
    val k = (photo.width / bw).coerceIn(1, 16)
    if (k == 1) return grid
    val enlarged = Bitmap.createScaledBitmap(grid, bw * k, bh * k, false)
    if (enlarged !== grid) grid.recycle()
    return enlarged
  }

  /** Area-averaged downscale: halves with filtering until close, then a final filtered step. */
  private fun downscale(source: Bitmap, width: Int, height: Int): Bitmap {
    var current = source
    while (current.width / 2 >= width && current.height / 2 >= height) {
      val half = Bitmap.createScaledBitmap(current, current.width / 2, current.height / 2, true)
      if (current !== source) current.recycle()
      current = half
    }
    val out = Bitmap.createScaledBitmap(current, width, height, true)
    if (current !== source && current !== out) current.recycle()
    return if (out.isMutable) out else out.copy(Bitmap.Config.ARGB_8888, true).also { out.recycle() }
  }
}
