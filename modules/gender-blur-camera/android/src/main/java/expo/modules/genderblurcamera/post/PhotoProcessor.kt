package expo.modules.genderblurcamera.post

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import expo.modules.genderblurcamera.ml.GenderClassifier
import expo.modules.genderblurcamera.ml.estimateBodyBoundsFromFace
import expo.modules.genderblurcamera.ml.shouldBlurSubject
import expo.modules.genderblurcamera.render.MaskSubject
import expo.modules.genderblurcamera.render.PersonMaskBuilder
import org.json.JSONArray
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.max

/** What was found in a photo. */
class PhotoAnalysis(val faceCount: Int, val femaleCount: Int, val maleCount: Int)

/**
 * Finds and classifies everyone in a still photo and writes the photo's sidecar, so the editor
 * can re-render it with different choices. Blocking: call it on a background thread.
 */
class PhotoProcessor(context: Context, private val classifier: GenderClassifier) {
  private val tag = "PhotoProcessor"

  // A photo has no later frames to catch a missed face, so favour recall over speed.
  private val faceDetector = FaceDetection.getClient(
    FaceDetectorOptions.Builder()
      .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
      .setMinFaceSize(0.03f)
      .build()
  )
  private val segmenter = Segmentation.getClient(
    SelfieSegmenterOptions.Builder()
      .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
      .enableRawSizeMask()
      .build()
  )
  private val maskBuilder = PersonMaskBuilder()

  fun analyze(
    photo: Bitmap,
    metaFile: File,
    blurTarget: String,
    blurScope: String,
    confidenceThreshold: Float
  ): PhotoAnalysis {
    val input = InputImage.fromBitmap(photo, 0)
    val faces = Tasks.await(faceDetector.process(input), 20, TimeUnit.SECONDS)
      .map { RectF(it.boundingBox) }

    var female = 0
    var male = 0
    val cutoff = max(confidenceThreshold, 0.55f)
    data class Found(val face: RectF, val gender: String, val confident: Boolean, val blur: Boolean)
    val found = faces.map { face ->
      val result = classifier.classifyFace(photo, face)
      if (result.gender == "female") female++ else if (result.gender == "male") male++
      val confident = result.gender != "uncertain" && result.confidence >= cutoff
      Found(face, result.gender, confident, shouldBlurSubject(blurTarget, result.gender, confident))
    }

    // Body outlines, so the editor can blur whole people. Optional: shapes are the fallback.
    var labels: expo.modules.genderblurcamera.render.LabelMap? = null
    var covered = BooleanArray(found.size)
    var bodyBottoms: FloatArray? = null
    if (found.isNotEmpty()) {
      try {
        val mask = Tasks.await(segmenter.process(input), 20, TimeUnit.SECONDS)
        val result = maskBuilder.build(
          mask, photo.width, photo.height,
          found.map { MaskSubject(it.face, it.blur) },
          blurUnknown = blurTarget != "none"
        )
        labels = result.labelMap
        covered = result.covered
        bodyBottoms = result.bodyBottoms
        result.blurMask.recycle()
      } catch (e: Exception) {
        Log.w(tag, "Segmentation failed, using template shapes: ${e.message}")
      }
    }

    val subjects = JSONArray()
    for ((i, f) in found.withIndex()) {
      subjects.put(
        SidecarJson.subject(
          id = i + 1,
          gender = f.gender,
          isLocked = f.confident,
          covered = covered.getOrElse(i) { false },
          face = f.face,
          // Ends where segmentation shows the person ending; the generous estimate without it.
          body = estimateBodyBoundsFromFace(f.face).apply { bodyBottoms?.getOrNull(i)?.let { bottom = it } }
        )
      )
    }
    val frames = JSONArray().put(SidecarJson.frame(0L, subjects, labels))
    SidecarJson.write(metaFile, "photo", photo.width, photo.height, blurTarget, blurScope, 0L, frames)
    return PhotoAnalysis(found.size, female, male)
  }

  fun close() {
    faceDetector.close()
    segmenter.close()
  }
}
