package expo.modules.genderblurcamera.ml

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.support.common.ops.NormalizeOp
import org.tensorflow.lite.support.image.ImageProcessor
import org.tensorflow.lite.support.image.TensorImage
import org.tensorflow.lite.support.image.ops.ResizeOp
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.roundToInt

data class GenderClassificationResult(
  val gender: String, // "female", "male", or "uncertain"
  val femaleProbability: Float,
  val maleProbability: Float,
  val confidence: Float
)

/**
 * The square face crop the classifier is fed, so live, photo and video results agree.
 *
 * The model was trained on square, tightly framed faces (brow to chin, cheek to cheek) and its
 * accuracy drops sharply when it sees more hair or background, or a face squashed into a square.
 * So the crop is a square around the detector's box, centred slightly below the box centre.
 * The square is kept inside the image; returns null if the face is too small to classify.
 */
fun faceCropSquare(face: RectF, imageWidth: Int, imageHeight: Int): Rect? {
  // A face cut off by the frame edge (the detector's box runs past it) would be judged on part
  // of a face, which the model gets wrong. It stays unclassified, and so blurred, until in view.
  val mx = face.width() * EDGE_TOLERANCE
  val my = face.height() * EDGE_TOLERANCE
  if (face.left < -mx || face.top < -my || face.right > imageWidth + mx || face.bottom > imageHeight + my) return null
  val side = (max(face.width(), face.height()) * CROP_SCALE).coerceAtMost(minOf(imageWidth, imageHeight).toFloat())
  if (side < MIN_FACE_PIXELS) return null
  val cx = face.centerX()
  val cy = face.centerY() + face.height() * CROP_SHIFT_DOWN
  val left = (cx - side / 2f).coerceIn(0f, imageWidth - side)
  val top = (cy - side / 2f).coerceIn(0f, imageHeight - side)
  val s = side.roundToInt().coerceAtLeast(1)
  val l = left.roundToInt().coerceIn(0, imageWidth - s)
  val t = top.roundToInt().coerceIn(0, imageHeight - s)
  return Rect(l, t, l + s, t + s)
}

/** Crop size relative to the detector's face box (longest side). Tuned on ML Kit boxes. */
internal const val CROP_SCALE = 0.9f
/** How far below the box centre the crop is centred, as a fraction of the box height. */
internal const val CROP_SHIFT_DOWN = 0.06f
/** How far (fraction of the face box) a face may run past the frame edge and still be classified. */
private const val EDGE_TOLERANCE = 0.05f
/** Faces smaller than this carry too little detail to classify reliably. */
private const val MIN_FACE_PIXELS = 24f

/**
 * On-device gender classifier (128x128 RGB, [0..1] input, softmax output [male, female]).
 * Thread-safe: the TFLite interpreter is used by one caller at a time.
 */
class GenderClassifier(private val context: Context) {
  private val tag = "GenderClassifier"
  private var interpreter: Interpreter? = null
  private val inputImageSize = 128
  private val modelFilename = "gender_classifier.tflite"

  private val inputImageProcessor = ImageProcessor.Builder()
    .add(ResizeOp(inputImageSize, inputImageSize, ResizeOp.ResizeMethod.BILINEAR))
    .add(NormalizeOp(0f, 255f))
    .build()

  private val cropPaint = Paint(Paint.FILTER_BITMAP_FLAG)
  private val outputBuffer = Array(1) { FloatArray(2) }

  init {
    loadModel()
  }

  private fun loadModel() {
    try {
      val buffer = try {
        val assetFd: AssetFileDescriptor = context.assets.openFd(modelFilename)
        FileInputStream(assetFd.fileDescriptor).channel.map(
          FileChannel.MapMode.READ_ONLY,
          assetFd.startOffset,
          assetFd.declaredLength
        )
      } catch (e: Exception) {
        // The asset is compressed in the APK; read it into a direct buffer instead.
        val bytes = context.assets.open(modelFilename).use { it.readBytes() }
        ByteBuffer.allocateDirect(bytes.size).apply {
          order(ByteOrder.nativeOrder())
          put(bytes)
          rewind()
        }
      }
      interpreter = Interpreter(buffer, Interpreter.Options().apply { setNumThreads(2) })
      Log.i(tag, "Loaded TFLite model: $modelFilename")
    } catch (e: Exception) {
      Log.e(tag, "Could not load TFLite model '$modelFilename': ${e.message}", e)
      interpreter = null
    }
  }

  fun isTfliteModelLoaded(): Boolean = interpreter != null

  /**
   * Classifies the face at [face] (upright image coordinates) in [image]. The crop and its
   * mirror image are both classified and averaged, which steadies borderline faces.
   */
  @Synchronized
  fun classifyFace(image: Bitmap, face: RectF): GenderClassificationResult {
    val current = interpreter ?: return UNCERTAIN
    val crop = faceCropSquare(face, image.width, image.height) ?: return UNCERTAIN
    val size = inputImageSize
    val square = squareInput(image, crop, size)
    return try {
      val pFemale = run(current, square)
      // Mirror in place and classify again.
      val mirrored = Bitmap.createBitmap(square, 0, 0, size, size, Matrix().apply { setScale(-1f, 1f) }, false)
      val pFemaleMirrored = run(current, mirrored)
      mirrored.recycle()
      toResult((pFemale + pFemaleMirrored) / 2f)
    } catch (e: Exception) {
      Log.e(tag, "Inference error: ${e.message}")
      UNCERTAIN
    } finally {
      square.recycle()
    }
  }

  /**
   * Scales [crop] of [image] to a size x size bitmap. Large crops are halved step by step first,
   * so the downscale averages pixels instead of skipping them (a single bilinear pass aliases).
   */
  private fun squareInput(image: Bitmap, crop: Rect, size: Int): Bitmap {
    var current = Bitmap.createBitmap(image, crop.left, crop.top, crop.width(), crop.height())
    while (current.width >= size * 2) {
      val half = Bitmap.createScaledBitmap(current, current.width / 2, current.height / 2, true)
      if (current !== image) current.recycle()
      current = half
    }
    val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    Canvas(out).drawBitmap(current, null, Rect(0, 0, size, size), cropPaint)
    if (current !== image) current.recycle()
    return out
  }

  /** Female probability for a 128x128 face image. */
  private fun run(interpreter: Interpreter, faceBitmap: Bitmap): Float {
    val processed = inputImageProcessor.process(TensorImage.fromBitmap(faceBitmap)).buffer
    interpreter.run(processed, outputBuffer)
    val male = outputBuffer[0][0]
    val female = outputBuffer[0][1]
    val sum = male + female
    // The model ends in softmax; normalise anyway in case of rounding.
    return if (sum > 0f) female / sum else 0.5f
  }

  private fun toResult(pFemale: Float): GenderClassificationResult {
    val pMale = 1f - pFemale
    val gender = when {
      pFemale >= DECISION_FLOOR && pFemale > pMale -> "female"
      pMale >= DECISION_FLOOR && pMale >= pFemale -> "male"
      else -> "uncertain"
    }
    val confidence = when (gender) {
      "female" -> pFemale
      "male" -> pMale
      else -> 0.5f
    }
    return GenderClassificationResult(gender, pFemale, pMale, confidence)
  }

  @Synchronized
  fun close() {
    interpreter?.close()
    interpreter = null
  }

  companion object {
    private const val DECISION_FLOOR = 0.55f
    val UNCERTAIN = GenderClassificationResult("uncertain", 0.5f, 0.5f, 0.5f)
  }
}
