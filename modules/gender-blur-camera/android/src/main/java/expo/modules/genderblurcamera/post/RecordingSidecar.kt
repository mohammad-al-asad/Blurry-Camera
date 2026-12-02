package expo.modules.genderblurcamera.post

import android.graphics.RectF
import expo.modules.genderblurcamera.ml.shouldBlurSubject
import expo.modules.genderblurcamera.render.LabelMap
import expo.modules.genderblurcamera.render.PersonMaskBuilder
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class SidecarSubject(
  val id: Int,
  val gender: String,
  val isLocked: Boolean,
  val covered: Boolean,
  val face: RectF,
  val body: RectF
)

class SidecarFrame(
  val timeMs: Long,
  val subjects: List<SidecarSubject>,
  val labelWidth: Int,
  val labelHeight: Int,
  private val labelsRle: String?
) {
  private var decoded: ByteArray? = null

  /** Label k marks pixels of subjects[k - 1], stretched over the whole analysis image. */
  val labels: ByteArray?
    @Synchronized get() {
      if (labelsRle == null || labelWidth <= 0 || labelHeight <= 0) return null
      return decoded ?: PersonMaskBuilder.decodeRle(labelsRle, labelWidth * labelHeight).also { decoded = it }
    }
}

/**
 * Per-frame person data for a photo or a recording, in upright analysis-image coordinates.
 * A photo has one frame; its analysis image is the photo itself.
 */
class RecordingSidecar(
  val kind: String,
  val imageWidth: Int,
  val imageHeight: Int,
  val blurTarget: String,
  val blurScope: String,
  val frames: List<SidecarFrame>
) {
  val faceOnly: Boolean get() = blurScope == "face_only"

  /**
   * This sidecar with the editor's cover ("full_body" or "face_only") in place of the one it
   * was captured with. A face-only recording has no body outlines, so its whole-body blur uses
   * the body estimate.
   */
  fun withScope(scope: String?): RecordingSidecar =
    if (scope == null || scope == blurScope || scope !in SCOPES) this
    else RecordingSidecar(kind, imageWidth, imageHeight, blurTarget, scope, frames)

  /** Index of the frame nearest to [timeMs], or -1 if there are no frames. */
  fun frameIndexAt(timeMs: Long): Int {
    if (frames.isEmpty()) return -1
    var lo = 0
    var hi = frames.size - 1
    while (lo < hi) {
      val mid = (lo + hi) / 2
      if (frames[mid].timeMs < timeMs) lo = mid + 1 else hi = mid
    }
    if (lo > 0 && timeMs - frames[lo - 1].timeMs < frames[lo].timeMs - timeMs) return lo - 1
    return lo
  }

  /**
   * Whether each person is blurred in the output. Uses the gender the person was settled on
   * across the whole clip, so nobody flickers between blurred and clear, then applies the
   * user's overrides ("blur" or "unblur" by subject id).
   */
  fun resolveBlurDecisions(overrides: Map<Int, String>): Map<Int, Boolean> {
    val lockedVotes = HashMap<Int, HashMap<String, Int>>()
    val seen = HashSet<Int>()
    for (frame in frames) {
      for (s in frame.subjects) {
        seen.add(s.id)
        if (s.isLocked) {
          val votes = lockedVotes.getOrPut(s.id) { HashMap() }
          votes[s.gender] = (votes[s.gender] ?: 0) + 1
        }
      }
    }
    val decisions = seen.associateWith { id ->
      when (overrides[id]) {
        "blur" -> true
        "unblur" -> false
        else -> {
          val settled = lockedVotes[id]?.maxByOrNull { it.value }?.key
          shouldBlurSubject(blurTarget, settled ?: "uncertain", settled != null)
        }
      }
    }.toMutableMap()
    // People whose face was never found are unknown, so blurred unless the user said otherwise.
    decisions[UNKNOWN_ID] = when (overrides[UNKNOWN_ID]) {
      "blur" -> true
      "unblur" -> false
      else -> shouldBlurSubject(blurTarget, "uncertain", false)
    }
    return decisions
  }

  /** A large (90th percentile) face width among blurred people, in image pixels; 0 if none. */
  fun typicalBlurredFaceWidth(blurById: Map<Int, Boolean>): Float {
    val widths = ArrayList<Float>()
    for (frame in frames) for (s in frame.subjects) if (blurById[s.id] == true) widths.add(s.face.width())
    if (widths.isEmpty()) return 0f
    widths.sort()
    return widths[((widths.size - 1) * 0.9f).toInt()]
  }

  /** The id and settled gender of everyone seen, for showing who is blurred. */
  fun settledGender(id: Int): String {
    val votes = HashMap<String, Int>()
    for (frame in frames) for (s in frame.subjects) if (s.id == id && s.isLocked) votes[s.gender] = (votes[s.gender] ?: 0) + 1
    return votes.maxByOrNull { it.value }?.key ?: "uncertain"
  }

  companion object {
    /** Subject id for person areas that belong to no detected face (label 255). */
    const val UNKNOWN_ID = -1

    private val SCOPES = setOf("full_body", "face_only")

    private var cachedPath: String? = null
    private var cachedModified = 0L
    private var cached: RecordingSidecar? = null

    @Synchronized
    fun load(file: File): RecordingSidecar {
      val c = cached
      if (c != null && cachedPath == file.absolutePath && cachedModified == file.lastModified()) return c

      val root = JSONObject(file.readText())
      val framesJson = root.optJSONArray("frames")
      val frames = ArrayList<SidecarFrame>(framesJson?.length() ?: 0)
      if (framesJson != null) {
        for (i in 0 until framesJson.length()) {
          val f = framesJson.getJSONObject(i)
          val subjectsJson = f.optJSONArray("subjects")
          val subjects = ArrayList<SidecarSubject>()
          if (subjectsJson != null) {
            for (j in 0 until subjectsJson.length()) {
              val s = subjectsJson.getJSONObject(j)
              subjects.add(
                SidecarSubject(
                  id = s.getInt("id"),
                  gender = s.optString("gender", "uncertain"),
                  isLocked = s.optBoolean("isLocked", false),
                  covered = s.optBoolean("covered", false),
                  face = RectF(
                    s.getDouble("faceLeft").toFloat(), s.getDouble("faceTop").toFloat(),
                    s.getDouble("faceRight").toFloat(), s.getDouble("faceBottom").toFloat()
                  ),
                  body = RectF(
                    s.getDouble("bodyLeft").toFloat(), s.getDouble("bodyTop").toFloat(),
                    s.getDouble("bodyRight").toFloat(), s.getDouble("bodyBottom").toFloat()
                  )
                )
              )
            }
          }
          frames.add(
            SidecarFrame(
              timeMs = f.getLong("timestampMs"),
              subjects = subjects,
              labelWidth = f.optInt("labelWidth", 0),
              labelHeight = f.optInt("labelHeight", 0),
              labelsRle = if (f.has("labels")) f.getString("labels") else null
            )
          )
        }
      }
      frames.sortBy { it.timeMs }

      val sidecar = RecordingSidecar(
        kind = root.optString("kind", "video"),
        imageWidth = root.optInt("imageWidth", 480),
        imageHeight = root.optInt("imageHeight", 640),
        blurTarget = root.optString("blurTarget", "female"),
        blurScope = root.optString("blurScope", "full_body"),
        frames = frames
      )
      cached = sidecar
      cachedPath = file.absolutePath
      cachedModified = file.lastModified()
      return sidecar
    }
  }
}

/** Writes sidecar JSON. Live recordings and photos share this format. */
object SidecarJson {
  fun subject(id: Int, gender: String, isLocked: Boolean, covered: Boolean, face: RectF, body: RectF): JSONObject =
    JSONObject().apply {
      put("id", id)
      put("gender", gender)
      put("isLocked", isLocked)
      put("covered", covered)
      put("faceLeft", face.left.toDouble())
      put("faceTop", face.top.toDouble())
      put("faceRight", face.right.toDouble())
      put("faceBottom", face.bottom.toDouble())
      put("bodyLeft", body.left.toDouble())
      put("bodyTop", body.top.toDouble())
      put("bodyRight", body.right.toDouble())
      put("bodyBottom", body.bottom.toDouble())
    }

  /** One analysed frame. [labels] marks each subject's pixels (label k = subjects[k - 1]). */
  fun frame(timestampMs: Long, subjects: JSONArray, labels: LabelMap?): JSONObject =
    JSONObject().apply {
      put("timestampMs", timestampMs)
      put("subjects", subjects)
      if (labels != null) {
        put("labelWidth", labels.width)
        put("labelHeight", labels.height)
        put("labels", PersonMaskBuilder.encodeRle(labels.labels))
      }
    }

  fun write(
    file: File,
    kind: String,
    imageWidth: Int,
    imageHeight: Int,
    blurTarget: String,
    blurScope: String,
    durationMs: Long,
    frames: JSONArray
  ) {
    val root = JSONObject().apply {
      put("version", 3)
      put("kind", kind)
      put("durationMs", durationMs)
      put("imageWidth", imageWidth)
      put("imageHeight", imageHeight)
      put("blurTarget", blurTarget)
      put("blurScope", blurScope)
      put("frames", frames)
    }
    file.writeText(root.toString())
  }
}
