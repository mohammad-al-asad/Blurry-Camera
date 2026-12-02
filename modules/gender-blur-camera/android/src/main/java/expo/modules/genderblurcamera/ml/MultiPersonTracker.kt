package expo.modules.genderblurcamera.ml

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class TrackedSubjectState(
  val trackId: Int,
  var gender: String = "pending", // "female", "male", "uncertain", "pending"
  var confidence: Float = 0.5f,
  var isLocked: Boolean = false,
  var shouldBlur: Boolean = false,
  var faceBounds: RectF = RectF(),
  var bodyBounds: RectF = RectF(),
  var lastSeenMs: Long = 0L,
  /** The time [faceBounds] describes: last seen, or moved on since with the camera's motion. */
  var positionMs: Long = 0L,
  var lastClassifiedMs: Long = 0L,
  val recentFemaleProbabilities: ArrayDeque<Float> = ArrayDeque()
)

/**
 * Fails closed: a subject is only left unblurred once confirmed as a non-target gender.
 * Anything unknown or uncertain is blurred.
 */
fun shouldBlurSubject(blurTarget: String, gender: String, isConfirmed: Boolean): Boolean =
  when (blurTarget) {
    "female" -> !(isConfirmed && gender == "male")
    "male" -> !(isConfirmed && gender == "female")
    "all" -> true
    else -> false
  }

/**
 * Generous body estimate below a face, used when segmentation did not outline the person.
 */
fun estimateBodyBoundsFromFace(face: RectF): RectF {
  val bodyWidth = face.width() * 2.8f
  val bodyHeight = face.height() * 5.0f
  val top = face.top - face.height() * 0.20f
  return RectF(face.centerX() - bodyWidth / 2f, top, face.centerX() + bodyWidth / 2f, top + bodyHeight)
}

/**
 * Follows people across frames by their face boxes, and settles each person's gender on the
 * average of several classifications, so one bad frame cannot flip a blur decision.
 *
 * Not thread-safe: use it from one thread (the camera analysis thread).
 */
class MultiPersonTracker {
  private var nextTrackId = 1
  private val activeTracks = mutableListOf<TrackedSubjectState>()

  /** Faces missed this briefly (blink, motion blur, head turn) stay covered where they were. */
  private val visibleGraceMs = 400L
  /** While the camera moves, detection misses blurred faces more often: cover them for longer. */
  private val movingGraceMs = 900L
  /** Lost people are remembered this long, so someone stepping back in keeps their gender. */
  private val rememberMs = 1500L
  /** Locked decisions are re-checked this often, so a wrong lock can recover. */
  private val recheckIntervalMs = 1500L
  /** While undecided, classify at most this often (every analysed frame on most devices). */
  private val minClassifyIntervalMs = 60L
  private val voteWindowSize = 6
  private val minVotesToLock = 3
  private val minDecisionConfidence = 0.55f
  /** Farther than this (face widths) from the expected spot, a confirmed person is re-checked. */
  private val maxLockedJumpFaceWidths = 0.6f

  /** True if an update with [faceCount] faces at [nowMs] would classify, and so needs a frame bitmap. */
  fun needsClassification(faceCount: Int, nowMs: Long): Boolean {
    if (faceCount == 0) return false
    val visible = activeTracks.filter { nowMs - it.lastSeenMs <= visibleGraceMs }
    if (faceCount > visible.count { it.isLocked }) return true
    return visible.any { needsVote(it, nowMs) }
  }

  private fun needsVote(track: TrackedSubjectState, nowMs: Long): Boolean {
    val since = nowMs - track.lastClassifiedMs
    return if (track.isLocked) since >= recheckIntervalMs else since >= minClassifyIntervalMs
  }

  /**
   * Updates tracks with this frame's faces (upright image coordinates) and returns the people
   * to show: those seen now or within the grace period.
   *
   * [cameraShift] gives how far the image moved since a time (the camera turning), so remembered
   * people are moved with the scene before matching. [moving] extends the grace period.
   */
  fun update(
    faces: List<RectF>,
    nowMs: Long,
    frameBitmap: Bitmap?,
    genderClassifier: GenderClassifier,
    blurTarget: String,
    confidenceThreshold: Float,
    cameraShift: ((fromMs: Long) -> PointF?)? = null,
    moving: Boolean = false
  ): List<TrackedSubjectState> {
    // Move everyone remembered along with the camera, so a pan does not lose them.
    if (cameraShift != null) {
      for (track in activeTracks) {
        val d = cameraShift(track.positionMs) ?: continue
        track.faceBounds.offset(d.x, d.y)
        track.bodyBounds.offset(d.x, d.y)
        track.positionMs = nowMs
      }
    }

    val matchedFaces = BooleanArray(faces.size)
    val matchedTracks = HashSet<TrackedSubjectState>()

    // 1. Associate faces with tracks, best pairs first. Distance as well as overlap counts,
    // so a face that moved fast (camera pan) keeps its identity.
    val pairs = mutableListOf<Triple<Float, TrackedSubjectState, Int>>()
    for (track in activeTracks) {
      for (i in faces.indices) {
        val cost = matchCost(track, faces[i], nowMs)
        if (cost != null) pairs.add(Triple(cost, track, i))
      }
    }
    pairs.sortBy { it.first }
    for ((_, track, i) in pairs) {
      if (matchedFaces[i] || track in matchedTracks) continue
      matchedFaces[i] = true
      matchedTracks.add(track)
      // A confirmed person whose face turns up well away from where they were expected may be
      // someone else (a mix-up while the camera moves): confirm them again, blurred meanwhile.
      val jump = hypot(faces[i].centerX() - track.faceBounds.centerX(), faces[i].centerY() - track.faceBounds.centerY()) /
        track.faceBounds.width().coerceAtLeast(1f)
      if (track.isLocked && jump > maxLockedJumpFaceWidths) reconfirm(track)
      track.lastSeenMs = nowMs
      track.positionMs = nowMs
      track.faceBounds = RectF(faces[i])
      if (needsVote(track, nowMs)) {
        classifyAndVote(track, frameBitmap, nowMs, genderClassifier, confidenceThreshold)
      }
    }

    // 2. New people entering the scene.
    for (i in faces.indices) {
      if (matchedFaces[i]) continue
      val track = TrackedSubjectState(trackId = nextTrackId++, faceBounds = RectF(faces[i]), lastSeenMs = nowMs, positionMs = nowMs)
      classifyAndVote(track, frameBitmap, nowMs, genderClassifier, confidenceThreshold)
      activeTracks.add(track)
    }

    // 3. Body estimate and blur decision.
    for (track in activeTracks) {
      track.bodyBounds = estimateBodyBoundsFromFace(track.faceBounds)
      track.shouldBlur = shouldBlurSubject(blurTarget, track.gender, track.isLocked)
    }

    activeTracks.removeAll { nowMs - it.lastSeenMs > rememberMs }
    val grace = if (moving) movingGraceMs else visibleGraceMs
    return activeTracks.filter { nowMs - it.lastSeenMs <= grace }
  }

  /** Forgets a person's gender, so it is decided again from new votes (blurred until then). */
  private fun reconfirm(track: TrackedSubjectState) {
    track.isLocked = false
    track.gender = "pending"
    track.confidence = 0.5f
    track.recentFemaleProbabilities.clear()
    track.lastClassifiedMs = 0L
  }

  /** Re-derives blur decisions after the target or threshold setting changed. */
  fun refreshDecisions(blurTarget: String) {
    for (track in activeTracks) track.shouldBlur = shouldBlurSubject(blurTarget, track.gender, track.isLocked)
  }

  /**
   * Cost of matching a face to a track, or null if they are clearly different people.
   * Lower is better. Recently lost tracks may match further away, since the person moved.
   */
  private fun matchCost(track: TrackedSubjectState, face: RectF, nowMs: Long): Float? {
    val prev = track.faceBounds
    val prevW = prev.width().coerceAtLeast(1f)
    val sizeRatio = face.width() / prevW
    if (sizeRatio < 0.6f || sizeRatio > 1.65f) return null

    val iou = calculateIoU(prev, face)
    val dist = hypot(face.centerX() - prev.centerX(), face.centerY() - prev.centerY()) / prevW
    val maxDist = if (nowMs - track.lastSeenMs <= 150L) 0.9f else 1.4f
    if (iou < 0.15f && dist > maxDist) return null
    return dist - iou
  }

  /**
   * Adds one classification to the subject's rolling average and re-derives its state.
   * A subject locks only on a clear average over several votes. With no frame, no vote is cast.
   */
  private fun classifyAndVote(
    track: TrackedSubjectState,
    frameBitmap: Bitmap?,
    nowMs: Long,
    genderClassifier: GenderClassifier,
    confidenceThreshold: Float
  ) {
    if (frameBitmap == null || frameBitmap.width <= 0 || frameBitmap.height <= 0) return
    val result = genderClassifier.classifyFace(frameBitmap, track.faceBounds)
    track.lastClassifiedMs = nowMs
    // A face too small or blurred to classify casts no vote.
    if (result === GenderClassifier.UNCERTAIN) return

    track.recentFemaleProbabilities.addLast(result.femaleProbability)
    while (track.recentFemaleProbabilities.size > voteWindowSize) track.recentFemaleProbabilities.removeFirst()

    val avgFemale = track.recentFemaleProbabilities.average().toFloat()
    val avgMale = 1f - avgFemale
    val cutoff = max(confidenceThreshold, minDecisionConfidence)
    track.gender = when {
      avgFemale >= cutoff -> "female"
      avgMale >= cutoff -> "male"
      else -> "uncertain"
    }
    track.confidence = max(avgFemale, avgMale)
    track.isLocked = track.gender != "uncertain" && track.recentFemaleProbabilities.size >= minVotesToLock
  }

  private fun calculateIoU(a: RectF, b: RectF): Float {
    val interLeft = max(a.left, b.left)
    val interTop = max(a.top, b.top)
    val interRight = min(a.right, b.right)
    val interBottom = min(a.bottom, b.bottom)
    if (interLeft >= interRight || interTop >= interBottom) return 0f
    val intersection = (interRight - interLeft) * (interBottom - interTop)
    val union = a.width() * a.height() + b.width() * b.height() - intersection
    return if (union > 0) intersection / union else 0f
  }

  /** Forgets everyone. Ids keep counting up, so they stay unique within a recording. */
  fun clear() {
    activeTracks.clear()
  }
}
