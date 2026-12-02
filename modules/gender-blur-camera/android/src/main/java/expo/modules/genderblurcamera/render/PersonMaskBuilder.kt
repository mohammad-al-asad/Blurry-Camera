package expo.modules.genderblurcamera.render

import android.graphics.Bitmap
import android.graphics.RectF
import com.google.mlkit.vision.segmentation.SegmentationMask
import expo.modules.genderblurcamera.ml.estimateBodyBoundsFromFace
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max

/** A detected person, in upright camera-image coordinates. */
data class MaskSubject(val face: RectF, val shouldBlur: Boolean)

/**
 * Per-pixel owner of a person mask. labels[i] is 0 for background, k for subjects[k - 1], or
 * [PersonMaskBuilder.UNKNOWN_LABEL] for a person whose face was not found (turned away, or the
 * face is out of frame). The map is stretched over the whole camera image.
 */
class LabelMap(val width: Int, val height: Int, val labels: ByteArray)

class PersonMaskResult(
  val blurMask: Bitmap,
  /** Per subject: true if segmentation found enough of their body to rely on. */
  val covered: BooleanArray,
  /** Per subject: where their fallback body shape should end (image y), from segmentation. */
  val bodyBottoms: FloatArray,
  val labelMap: LabelMap
)

/**
 * Turns a person-segmentation mask (all people in one mask) into per-person regions.
 *
 * Each person pixel is given to the nearest face, measured in face widths, so people
 * standing close together are split between them. Every face's head oval is always part
 * of its owner, even where segmentation missed it.
 */
class PersonMaskBuilder {
  private var pixels = IntArray(0)

  /**
   * Builds per-person regions from [mask]. The returned blur mask is a new bitmap that is never
   * changed afterwards, so another thread may draw it.
   */
  fun build(
    mask: SegmentationMask,
    imageWidth: Int,
    imageHeight: Int,
    subjects: List<MaskSubject>,
    /** Blur people whose face was not found. True unless nobody is to be blurred (fail closed). */
    blurUnknown: Boolean
  ): PersonMaskResult {
    val mw = mask.width
    val mh = mask.height
    val n = mw * mh
    if (pixels.size != n) pixels = IntArray(n)
    val labels = ByteArray(n)

    val sx = imageWidth.toFloat() / mw
    val sy = imageHeight.toFloat() / mh

    val buffer = mask.buffer.duplicate().order(ByteOrder.nativeOrder())
    buffer.rewind()
    val person = BooleanArray(n)
    for (i in 0 until n) person[i] = buffer.float >= personThreshold

    // Separate people are separate regions of the mask. A region is owned by the faces in it (or
    // just above it: the body below a face); a region with no face is someone whose face was not
    // found, so it can never be credited to a neighbour and unblurred along with them.
    val regions = connectedRegions(person, mw, mh)
    val regionCount = (regions.maxOrNull() ?: -1) + 1
    val owners = arrayOfNulls<MutableList<Int>>(regionCount)
    for ((s, subject) in subjects.withIndex()) {
      if (s >= MAX_SUBJECTS) break
      val f = subject.face
      val probes = arrayOf(
        f.centerX() to f.centerY(),
        f.centerX() to f.bottom + f.height() * 0.25f,
        f.centerX() to f.bottom + f.height() * 0.6f
      )
      for ((px, py) in probes) {
        val x = (px / sx).toInt()
        val y = (py / sy).toInt()
        if (x !in 0 until mw || y !in 0 until mh) continue
        val region = regions[y * mw + x]
        if (region < 0) continue
        val list = owners[region] ?: ArrayList<Int>().also { owners[region] = it }
        if (s !in list) list.add(s)
      }
    }

    val ownerFaces = Array(regionCount) { r -> owners[r]?.map { subjects[it] } }
    for (y in 0 until mh) {
      val py = (y + 0.5f) * sy
      for (x in 0 until mw) {
        val i = y * mw + x
        if (!person[i]) continue
        val region = regions[i]
        val candidates = owners[region]
        val best = if (candidates == null) -1 else {
          val local = clearOwner((x + 0.5f) * sx, py, ownerFaces[region]!!)
          if (local >= 0) candidates[local] else -1
        }
        // Pixels too far from every face in their region, or caught between a blurred and a clear
        // person, belong to nobody known: blurred unless the user unblurs unidentified people.
        labels[i] = if (best >= 0) (best + 1).toByte() else UNKNOWN_LABEL
      }
    }
    // Small faceless fragments (a lock of hair cut off by a gap) go to whoever is clearly
    // nearest; only fragments near nobody are discarded as segmentation noise.
    resolveSmallUnknownBlobs(labels, mw, mh, (n * minUnknownAreaFraction).toInt()) { i ->
      val px = (i % mw + 0.5f) * sx
      val py = (i / mw + 0.5f) * sy
      val owner = clearOwner(px, py, subjects)
      when {
        owner in 0 until MAX_SUBJECTS -> (owner + 1).toByte()
        nearestSubject(px, py, subjects) >= 0 -> UNKNOWN_LABEL
        else -> 0
      }
    }
    // Where segmentation says each person ends, before head ovals are painted in.
    val lowestRow = IntArray(subjects.size) { -1 }
    for (y in 0 until mh) {
      for (x in 0 until mw) {
        val k = labels[y * mw + x].toInt() and 0xFF
        if (k in 1..subjects.size) lowestRow[k - 1] = y
      }
    }
    val bodyBottoms = FloatArray(subjects.size) { s ->
      val face = subjects[s].face
      bodyBottomFromEvidence(face, if (lowestRow[s] >= 0) (lowestRow[s] + 1) * sy else face.bottom)
    }
    paintHeads(labels, mw, mh, sx, sy, subjects)

    val counts = IntArray(subjects.size)
    for (v in labels) {
      val k = v.toInt() and 0xFF
      if (k in 1..subjects.size) counts[k - 1]++
    }

    val blurByLabel = BooleanArray(256) { k ->
      when {
        k == 0 -> false
        k == UNKNOWN -> blurUnknown
        k <= subjects.size -> subjects[k - 1].shouldBlur
        else -> false
      }
    }
    composeMask(labels, mw, mh, blurByLabel, pixels)
    val bmp = Bitmap.createBitmap(pixels, mw, mh, Bitmap.Config.ARGB_8888)

    val covered = BooleanArray(subjects.size) { s ->
      val f = subjects[s].face
      counts[s] >= f.width() * f.height() * minBodyAreaInFaces / (sx * sy)
    }
    return PersonMaskResult(bmp, covered, bodyBottoms, LabelMap(mw, mh, labels))
  }

  companion object {
    /** Label of person pixels that belong to no detected face. */
    const val UNKNOWN = 255
    val UNKNOWN_LABEL: Byte = UNKNOWN.toByte()
    /** Labels 1..254 are subjects; more people than this in one frame share the unknown label. */
    private const val MAX_SUBJECTS = 254

    private const val personThreshold = 0.5f
    // A body spans about 1.5 face widths either side of its face; further out is someone else.
    private const val maxReachFaceWidths = 2.5f
    // Closer than this to both a blurred and a clear person, a pixel is not attributed to either.
    private const val ambiguityMarginFaceWidths = 0.3f
    private const val belowCostPerFaceHeight = 0.35f
    // Smaller unattributed person areas are segmentation noise.
    private const val minUnknownAreaFraction = 0.004f
    private const val maxAboveFaceHeights = 0.8f
    // Grows outlines to cover their edges and movement between analysed frames.
    private const val dilatePasses = 2
    // Segmentation reaching this far below the chin (face heights) shows a real body continues.
    private const val realBodyBelowFaceHeights = 1.5f
    // Otherwise the fallback shape covers neck and shoulders at least, plus a margin past the
    // segmented outline for movement between analysed frames.
    private const val minBodyBelowFaceHeights = 1.0f
    private const val bodyMarginFaceHeights = 0.5f
    // A body visible below the face covers at least this many face areas (head included).
    private const val minBodyAreaInFaces = 2.5f

    /**
     * Where a person's fallback body shape should end. Segmentation reaching well below the chin
     * means a real body continues (maybe further than it found), so the generous template stays.
     * When it shows the person ending near the chin (a face in a photo or on a screen, a head
     * above a wall or counter), the shape stops there instead of covering a body that isn't there.
     */
    fun bodyBottomFromEvidence(face: RectF, segmentedBottom: Float): Float {
      val fh = face.height().coerceAtLeast(1f)
      if ((segmentedBottom - face.bottom) / fh >= realBodyBelowFaceHeights) {
        return estimateBodyBoundsFromFace(face).bottom
      }
      return max(face.bottom + minBodyBelowFaceHeights * fh, segmentedBottom + bodyMarginFaceHeights * fh)
    }

    /** Index of the subject a person pixel belongs to, or -1 if none is close enough. */
    fun nearestSubject(px: Float, py: Float, subjects: List<MaskSubject>): Int {
      var best = -1
      var bestScore = Float.MAX_VALUE
      for (s in subjects.indices) {
        val score = reachScore(px, py, subjects[s].face)
        if (score < bestScore) {
          bestScore = score
          best = s
        }
      }
      return best
    }

    /**
     * Like [nearestSubject], but -1 when the pixel is about as close to a person who is blurred
     * as to one who is not: then it is not known whose it is, and it must not be left clear.
     */
    private fun clearOwner(px: Float, py: Float, subjects: List<MaskSubject>): Int {
      var best = -1
      var bestScore = Float.MAX_VALUE
      var second = -1
      var secondScore = Float.MAX_VALUE
      for (s in subjects.indices) {
        val score = reachScore(px, py, subjects[s].face)
        if (score == Float.MAX_VALUE) continue
        if (score < bestScore) {
          second = best
          secondScore = bestScore
          best = s
          bestScore = score
        } else if (score < secondScore) {
          second = s
          secondScore = score
        }
      }
      if (best >= 0 && second >= 0 &&
        subjects[best].shouldBlur != subjects[second].shouldBlur &&
        secondScore - bestScore < ambiguityMarginFaceWidths
      ) {
        return -1
      }
      return best
    }

    /** How far a pixel is from a face, in face widths; MAX_VALUE if out of that person's reach. */
    private fun reachScore(px: Float, py: Float, f: RectF): Float {
      val fw = f.width().coerceAtLeast(1f)
      val fh = f.height().coerceAtLeast(1f)
      val dx = abs(px - f.centerX()) / fw
      if (dx > maxReachFaceWidths) return Float.MAX_VALUE
      // A body hangs below its face; pixels well above the head belong to someone else.
      val above = (f.top - py) / fh
      if (above > maxAboveFaceHeights) return Float.MAX_VALUE
      if (above > 0f) return dx + above * 2f
      // Below several faces, the nearest face above usually owns the pixel: that person stands
      // in front, hiding the bodies of people further up the picture.
      val below = (py - f.bottom) / fh
      return dx + if (below > 0f) below * belowCostPerFaceHeight else 0f
    }

    /** Region id (4-connected) of every person pixel, or -1 for background. */
    private fun connectedRegions(person: BooleanArray, w: Int, h: Int): IntArray {
      val region = IntArray(person.size) { -1 }
      val queue = IntArray(person.size)
      var next = 0
      for (start in person.indices) {
        if (!person[start] || region[start] >= 0) continue
        val id = next++
        var head = 0
        var tail = 0
        queue[tail++] = start
        region[start] = id
        while (head < tail) {
          val i = queue[head++]
          val x = i % w
          val y = i / w
          if (x > 0 && person[i - 1] && region[i - 1] < 0) { region[i - 1] = id; queue[tail++] = i - 1 }
          if (x < w - 1 && person[i + 1] && region[i + 1] < 0) { region[i + 1] = id; queue[tail++] = i + 1 }
          if (y > 0 && person[i - w] && region[i - w] < 0) { region[i - w] = id; queue[tail++] = i - w }
          if (y < h - 1 && person[i + w] && region[i + w] < 0) { region[i + w] = id; queue[tail++] = i + w }
        }
      }
      return region
    }

    /** Relabels each pixel of connected unknown-person areas smaller than [minArea] with [relabel]. */
    private inline fun resolveSmallUnknownBlobs(labels: ByteArray, w: Int, h: Int, minArea: Int, relabel: (Int) -> Byte) {
      val seen = BooleanArray(labels.size)
      val queue = IntArray(labels.size)
      for (start in labels.indices) {
        if (seen[start] || labels[start] != UNKNOWN_LABEL) continue
        var head = 0
        var tail = 0
        queue[tail++] = start
        seen[start] = true
        while (head < tail) {
          val i = queue[head++]
          val x = i % w
          val y = i / w
          if (x > 0 && !seen[i - 1] && labels[i - 1] == UNKNOWN_LABEL) { seen[i - 1] = true; queue[tail++] = i - 1 }
          if (x < w - 1 && !seen[i + 1] && labels[i + 1] == UNKNOWN_LABEL) { seen[i + 1] = true; queue[tail++] = i + 1 }
          if (y > 0 && !seen[i - w] && labels[i - w] == UNKNOWN_LABEL) { seen[i - w] = true; queue[tail++] = i - w }
          if (y < h - 1 && !seen[i + w] && labels[i + w] == UNKNOWN_LABEL) { seen[i + w] = true; queue[tail++] = i + w }
        }
        if (tail < minArea) for (k in 0 until tail) labels[queue[k]] = relabel(queue[k])
      }
    }

    private fun paintHeads(labels: ByteArray, mw: Int, mh: Int, sx: Float, sy: Float, subjects: List<MaskSubject>) {
      for ((index, s) in subjects.withIndex()) {
        val f = s.face
        val cx = f.centerX() / sx
        val cy = f.centerY() / sy
        val rx = f.width() * 0.62f / sx
        val ry = f.height() * 0.78f / sy
        val x0 = (cx - rx).toInt().coerceIn(0, mw - 1)
        val x1 = (cx + rx).toInt().coerceIn(0, mw - 1)
        val y0 = (cy - ry).toInt().coerceIn(0, mh - 1)
        val y1 = (cy + ry).toInt().coerceIn(0, mh - 1)
        for (y in y0..y1) {
          val ny = (y + 0.5f - cy) / ry
          for (x in x0..x1) {
            val nx = (x + 0.5f - cx) / rx
            if (nx * nx + ny * ny <= 1f) labels[y * mw + x] = (index + 1).toByte()
          }
        }
      }
    }

    /**
     * Writes an alpha mask into [out]: opaque over pixels whose label should be blurred,
     * grown a little to cover edges and motion.
     */
    fun composeMask(labels: ByteArray, w: Int, h: Int, blurByLabel: BooleanArray, out: IntArray) {
      val n = w * h
      var keep = BooleanArray(n) { i ->
        val v = labels[i].toInt() and 0xFF
        v > 0 && v < blurByLabel.size && blurByLabel[v]
      }
      repeat(dilatePasses) {
        val src = keep
        keep = BooleanArray(n) { i ->
          if (src[i]) return@BooleanArray true
          val x = i % w
          val y = i / w
          (x > 0 && src[i - 1]) || (x < w - 1 && src[i + 1]) ||
            (y > 0 && src[i - w]) || (y < h - 1 && src[i + w])
        }
      }
      // Crisp here; the finished mask is feathered (BlurMaskPainter.featherOutward).
      for (i in 0 until n) out[i] = if (keep[i]) 0xFF shl 24 else 0
    }

    /** Nearest-neighbour downscale of a label map, to keep the recording sidecar small. */
    fun downscale(map: LabelMap, w: Int, h: Int): LabelMap {
      if (map.width <= w && map.height <= h) return map
      val out = ByteArray(w * h)
      for (y in 0 until h) {
        val sy = (y * map.height / h)
        for (x in 0 until w) {
          out[y * w + x] = map.labels[sy * map.width + (x * map.width / w)]
        }
      }
      return LabelMap(w, h, out)
    }

    /** Run-length encodes labels as "value:count,value:count,...". */
    fun encodeRle(labels: ByteArray): String {
      if (labels.isEmpty()) return ""
      val sb = StringBuilder()
      var current = labels[0]
      var count = 0
      for (v in labels) {
        if (v == current) {
          count++
        } else {
          sb.append(current.toInt() and 0xFF).append(':').append(count).append(',')
          current = v
          count = 1
        }
      }
      sb.append(current.toInt() and 0xFF).append(':').append(count)
      return sb.toString()
    }

    fun decodeRle(rle: String, size: Int): ByteArray {
      val out = ByteArray(size)
      if (rle.isEmpty()) return out
      var pos = 0
      for (run in rle.split(',')) {
        val colon = run.indexOf(':')
        if (colon < 0) continue
        val v = run.substring(0, colon).toInt().toByte()
        val c = run.substring(colon + 1).toInt()
        val end = minOf(pos + c, size)
        if (v.toInt() != 0) java.util.Arrays.fill(out, pos, end, v)
        pos = end
        if (pos >= size) break
      }
      return out
    }
  }
}
