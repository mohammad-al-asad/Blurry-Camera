package expo.modules.genderblurcamera.render

import android.graphics.Bitmap

object FastBlurUtils {
  /** In-place box blur of a bitmap. Three passes approximate a Gaussian blur. */
  fun boxBlur(bitmap: Bitmap, radius: Int) {
    val w = bitmap.width
    val h = bitmap.height
    if (radius < 1 || w <= 0 || h <= 0) return
    val pix = IntArray(w * h)
    bitmap.getPixels(pix, 0, w, 0, 0, w, h)
    boxBlur(pix, w, h, radius)
    bitmap.setPixels(pix, 0, w, 0, 0, w, h)
  }

  /** In-place box blur of one value per pixel (e.g. alpha 0..255), O(w * h). Edges repeat. */
  fun boxBlurChannel(values: IntArray, w: Int, h: Int, radius: Int) {
    if (radius < 1 || w <= 0 || h <= 0) return
    val div = radius + radius + 1
    val tmp = IntArray(w * h)
    for (y in 0 until h) {
      val row = y * w
      var sum = 0
      for (i in -radius..radius) sum += values[row + i.coerceIn(0, w - 1)]
      for (x in 0 until w) {
        tmp[row + x] = sum / div
        sum += values[row + (x + radius + 1).coerceAtMost(w - 1)] - values[row + (x - radius).coerceAtLeast(0)]
      }
    }
    for (x in 0 until w) {
      var sum = 0
      for (i in -radius..radius) sum += tmp[i.coerceIn(0, h - 1) * w + x]
      for (y in 0 until h) {
        values[y * w + x] = sum / div
        sum += tmp[(y + radius + 1).coerceAtMost(h - 1) * w + x] - tmp[(y - radius).coerceAtLeast(0) * w + x]
      }
    }
  }

  /**
   * In-place two-pass (horizontal then vertical) box blur of opaque ARGB pixels, O(w * h).
   * Edges repeat the border pixel.
   */
  fun boxBlur(pix: IntArray, w: Int, h: Int, radius: Int) {
    if (radius < 1 || w <= 0 || h <= 0) return
    val wm = w - 1
    val hm = h - 1
    val div = radius + radius + 1
    val r = IntArray(w * h)
    val g = IntArray(w * h)
    val b = IntArray(w * h)

    var yi = 0
    for (y in 0 until h) {
      val row = y * w
      var rsum = 0
      var gsum = 0
      var bsum = 0
      for (i in -radius..radius) {
        val p = pix[row + i.coerceIn(0, wm)]
        rsum += (p shr 16) and 0xff
        gsum += (p shr 8) and 0xff
        bsum += p and 0xff
      }
      for (x in 0 until w) {
        r[yi] = rsum / div
        g[yi] = gsum / div
        b[yi] = bsum / div
        val p1 = pix[row + (x + radius + 1).coerceAtMost(wm)]
        val p2 = pix[row + (x - radius).coerceAtLeast(0)]
        rsum += ((p1 shr 16) and 0xff) - ((p2 shr 16) and 0xff)
        gsum += ((p1 shr 8) and 0xff) - ((p2 shr 8) and 0xff)
        bsum += (p1 and 0xff) - (p2 and 0xff)
        yi++
      }
    }

    for (x in 0 until w) {
      var rsum = 0
      var gsum = 0
      var bsum = 0
      for (i in -radius..radius) {
        val idx = i.coerceIn(0, hm) * w + x
        rsum += r[idx]
        gsum += g[idx]
        bsum += b[idx]
      }
      for (y in 0 until h) {
        pix[y * w + x] = (0xff shl 24) or ((rsum / div) shl 16) or ((gsum / div) shl 8) or (bsum / div)
        val p1 = (y + radius + 1).coerceAtMost(hm) * w + x
        val p2 = (y - radius).coerceAtLeast(0) * w + x
        rsum += r[p1] - r[p2]
        gsum += g[p1] - g[p2]
        bsum += b[p1] - b[p2]
      }
    }
  }
}
