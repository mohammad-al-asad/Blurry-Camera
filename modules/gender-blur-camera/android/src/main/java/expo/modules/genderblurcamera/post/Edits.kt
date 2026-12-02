package expo.modules.genderblurcamera.post

import kotlin.math.max

/**
 * A manual blur spot the user tapped onto the media. [x] and [y] are 0..1 across the upright
 * photo or video, and [r] is the radius as a fraction of its width.
 */
class EditSpot(val x: Float, val y: Float, val r: Float)

/** A spot in analysis-image coordinates, as fractions of the image width and height. */
class ImageSpot(val cx: Float, val cy: Float, val rx: Float, val ry: Float)

/**
 * The user's edits: per-person "blur" / "unblur" overrides by subject id, manual spots, and the
 * people kept sharp in front of a blurred background ([focus]).
 */
class Edits(val subjects: Map<Int, String>, val spots: List<EditSpot>, val focus: Set<Int> = emptySet()) {
  companion object {
    val NONE = Edits(emptyMap(), emptyList())

    /**
     * Parses [{ type: "blur" | "unblur" | "focus", subjectId } | { type: "spot", x, y, r }].
     */
    fun parse(raw: Any?): Edits {
      val list = raw as? List<*> ?: return NONE
      val subjects = HashMap<Int, String>()
      val spots = ArrayList<EditSpot>()
      val focus = HashSet<Int>()
      for (entry in list) {
        val map = entry as? Map<*, *> ?: continue
        when (val type = map["type"] as? String) {
          "blur", "unblur" -> {
            val id = (map["subjectId"] as? Number)?.toInt() ?: continue
            subjects[id] = type
          }
          "focus" -> {
            val id = (map["subjectId"] as? Number)?.toInt() ?: continue
            focus.add(id)
          }
          "spot" -> {
            val x = (map["x"] as? Number)?.toFloat() ?: continue
            val y = (map["y"] as? Number)?.toFloat() ?: continue
            val r = (map["r"] as? Number)?.toFloat() ?: continue
            if (r > 0f) spots.add(EditSpot(x, y, r.coerceAtMost(1f)))
          }
        }
      }
      return Edits(subjects, spots, focus)
    }
  }
}

/**
 * How an upright photo or video frame relates to the analysis image it was recorded with.
 * Both are centred crops of the same camera view, so the frame is the image scaled to cover it.
 * For photos the analysis image is the photo itself, so this is the identity.
 */
class FrameMapping(val frameWidth: Int, val frameHeight: Int, val imageWidth: Int, val imageHeight: Int) {
  val scale = max(frameWidth.toFloat() / imageWidth, frameHeight.toFloat() / imageHeight)
  val offsetX = (frameWidth - imageWidth * scale) / 2f
  val offsetY = (frameHeight - imageHeight * scale) / 2f

  /** Frame position (0..1 across the frame) -> analysis-image pixels. */
  fun toImageX(x: Float) = (x * frameWidth - offsetX) / scale
  fun toImageY(y: Float) = (y * frameHeight - offsetY) / scale

  fun toImageSpot(spot: EditSpot): ImageSpot {
    val radiusPx = spot.r * frameWidth / scale
    return ImageSpot(
      toImageX(spot.x) / imageWidth,
      toImageY(spot.y) / imageHeight,
      radiusPx / imageWidth,
      radiusPx / imageHeight
    )
  }
}
