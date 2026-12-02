package expo.modules.genderblurcamera.post

import android.content.Context
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import expo.modules.genderblurcamera.render.MaskSubject
import expo.modules.genderblurcamera.render.PersonMaskBuilder
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/**
 * Blur sizes for an output, in output pixels. Scaled to the largest face being blurred, so a
 * close-up face is as unrecognisable as a distant one. [strength] 1 is the default.
 */
class BlurSizes(val sigma: Float, val block: Float) {
  companion object {
    fun of(frameWidth: Int, frameHeight: Int, faceWidth: Float, strength: Float): BlurSizes {
      val short = min(frameWidth, frameHeight).toFloat()
      val s = strength.coerceIn(0.4f, 2.5f)
      return BlurSizes(
        sigma = max(0.035f * short, 0.2f * faceWidth) * s,
        block = max(0.045f * short, 0.25f * faceWidth) * s
      )
    }
  }
}

@OptIn(UnstableApi::class)
private class MaskBlurEffect(
  private val composer: MaskComposer,
  private val mapping: FrameMapping,
  private val sizes: BlurSizes,
  private val mosaic: Boolean
) : GlEffect {
  override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
    MaskBlurShaderProgram(composer, mapping, sizes, mosaic, useHdr)
}

/** Blurs each video frame wherever the composer's mask is opaque. */
@OptIn(UnstableApi::class)
private class MaskBlurShaderProgram(
  private val composer: MaskComposer,
  private val mapping: FrameMapping,
  private val sizes: BlurSizes,
  private val mosaic: Boolean,
  useHdr: Boolean
) : BaseGlShaderProgram(useHdr, 1) {

  private val glProgram = GlProgram(VERTEX_SHADER, FRAGMENT_SHADER)
  private var maskTexId = 0
  private var backgroundTexId = 0
  private var frameWidth = 0
  private var frameHeight = 0
  private var firstPresentationUs = C.TIME_UNSET

  init {
    glProgram.setBufferAttribute(
      "aFramePosition",
      GlUtil.getNormalizedCoordinateBounds(),
      GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
    )
  }

  override fun configure(inputWidth: Int, inputHeight: Int): Size {
    frameWidth = inputWidth
    frameHeight = inputHeight
    if (inputWidth != mapping.frameWidth || inputHeight != mapping.frameHeight) {
      Log.w(TAG, "Frame ${inputWidth}x$inputHeight differs from the expected ${mapping.frameWidth}x${mapping.frameHeight}")
    }
    return Size(inputWidth, inputHeight)
  }

  override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
    if (firstPresentationUs == C.TIME_UNSET) firstPresentationUs = presentationTimeUs
    val timeMs = (presentationTimeUs - firstPresentationUs) / 1000
    if (maskTexId == 0) maskTexId = createMaskTexture()
    upload(maskTexId, composer.maskAt(timeMs), GLES20.GL_TEXTURE1)
    val background = composer.backgroundAt(timeMs)
    if (background != null) {
      if (backgroundTexId == 0) backgroundTexId = createMaskTexture()
      upload(backgroundTexId, background, GLES20.GL_TEXTURE2)
    }
    GLES20.glActiveTexture(GLES20.GL_TEXTURE0)

    // Frame -> analysis image ("cover" crop), then -> mask texture coordinates.
    val fw = frameWidth.toFloat()
    val fh = frameHeight.toFloat()
    val iw = mapping.imageWidth * mapping.scale
    val ih = mapping.imageHeight * mapping.scale
    glProgram.use()
    glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
    glProgram.setSamplerTexIdUniform("uMaskSampler", maskTexId, 1)
    // Without a background blur, sample the privacy mask again; uHasBackground ignores it.
    glProgram.setSamplerTexIdUniform("uBackgroundSampler", if (background != null) backgroundTexId else maskTexId, 2)
    glProgram.setFloatUniform("uHasBackground", if (background != null) 1f else 0f)
    glProgram.setFloatsUniform("uMaskTransform", floatArrayOf(fw / iw, fh / ih, -mapping.offsetX / iw, -mapping.offsetY / ih))
    glProgram.setFloatsUniform("uAspect", floatArrayOf(1f, fw / fh))
    // A disc of radius 2 sigma approximates a Gaussian blur of that sigma.
    glProgram.setFloatUniform("uRadius", 2f * sizes.sigma / fw)
    glProgram.setFloatUniform("uBlock", sizes.block / fw)
    glProgram.setFloatUniform("uMosaic", if (mosaic) 1f else 0f)
    glProgram.bindAttributesAndUniforms()
    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
  }

  private fun createMaskTexture(): Int {
    val ids = IntArray(1)
    GLES20.glGenTextures(1, ids, 0)
    GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    return ids[0]
  }

  private fun upload(textureId: Int, bitmap: android.graphics.Bitmap, unit: Int) {
    GLES20.glActiveTexture(unit)
    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
  }

  override fun release() {
    super.release()
    glProgram.delete()
    if (maskTexId != 0) GLES20.glDeleteTextures(1, intArrayOf(maskTexId), 0)
    if (backgroundTexId != 0) GLES20.glDeleteTextures(1, intArrayOf(backgroundTexId), 0)
  }

  companion object {
    private const val TAG = "MaskBlurShader"

    private const val VERTEX_SHADER = """
attribute vec4 aFramePosition;
varying vec2 vTexSamplingCoord;
void main() {
  gl_Position = aFramePosition;
  vTexSamplingCoord = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
}
"""

    // GL texture space has y = 0 at the bottom of the frame; the mask bitmap is top-down.
    private const val FRAGMENT_SHADER = """
precision highp float;
uniform sampler2D uTexSampler;
uniform sampler2D uMaskSampler;
uniform sampler2D uBackgroundSampler;
uniform float uHasBackground;
uniform vec4 uMaskTransform;
uniform vec2 uAspect;
uniform float uRadius;
uniform float uBlock;
uniform float uMosaic;
varying vec2 vTexSamplingCoord;

float hash(vec2 p) {
  return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453);
}

void main() {
  vec2 uv = vTexSamplingCoord;
  vec4 src = texture2D(uTexSampler, uv);
  vec2 imageUv = vec2(uv.x, 1.0 - uv.y);
  vec2 maskUv = imageUv * uMaskTransform.xy + uMaskTransform.zw;
  float m = 0.0;
  // Outside the analysed image there is nobody to keep sharp: all background.
  float b = uHasBackground;
  if (maskUv.x >= 0.0 && maskUv.x <= 1.0 && maskUv.y >= 0.0 && maskUv.y <= 1.0) {
    m = texture2D(uMaskSampler, maskUv).a;
    if (uHasBackground > 0.5) b = texture2D(uBackgroundSampler, maskUv).a;
  }
  if (m < 0.004 && b < 0.004) {
    gl_FragColor = src;
    return;
  }

  vec3 cover = vec3(0.0);
  if (uMosaic > 0.5) {
    // Square blocks on a grid fixed for the whole clip, each averaged from 9 samples.
    vec2 block = vec2(uBlock, uBlock * uAspect.y);
    vec2 c = (floor(uv / block) + 0.5) * block;
    for (int i = -1; i <= 1; i++) {
      for (int j = -1; j <= 1; j++) {
        cover += texture2D(uTexSampler, c + vec2(float(i), float(j)) * block * 0.33).rgb;
      }
    }
    cover /= 9.0;
  } else {
    // Wide frosted blur: a jittered spiral of taps over a disc, so no detail survives.
    float jitter = hash(uv) * 6.2831853;
    for (int k = 0; k < 64; k++) {
      float fk = float(k);
      float a = fk * 2.3999632 + jitter;
      float r = uRadius * sqrt((fk + 0.5) / 64.0);
      vec2 offset = vec2(cos(a), sin(a) * uAspect.y) * r;
      cover += texture2D(uTexSampler, uv + offset).rgb;
    }
    cover /= 64.0;
  }
  // Background blur is plain; privacy blur gets the frosted slate tint of the preview and photos.
  vec3 background = mix(src.rgb, cover, b);
  vec3 frosted = cover * 0.88 + vec3(0.071, 0.075, 0.082);
  gl_FragColor = vec4(mix(background, frosted, m), src.a);
}
"""
  }
}

/** Renders clean recordings into new videos with the privacy blur applied. */
@OptIn(UnstableApi::class)
object VideoBlurRenderer {
  private const val TAG = "VideoBlurRenderer"
  private val main = Handler(Looper.getMainLooper())

  /** The export in progress; a new render cancels it. Main thread only. */
  private var active: Pair<Transformer, (Exception) -> Unit>? = null

  fun render(
    context: Context,
    videoFile: File,
    metaFile: File,
    edits: Edits,
    mosaic: Boolean,
    strength: Float,
    /** The editor's cover; null keeps the one the recording was made with. */
    scope: String?,
    onProgress: (Float) -> Unit,
    onDone: (File) -> Unit,
    onError: (Exception) -> Unit
  ) {
    val sidecar = RecordingSidecar.load(metaFile).withScope(scope)
    val (vw, vh) = uprightVideoSize(videoFile) ?: throw IllegalStateException("Could not read the recording")
    val mapping = FrameMapping(vw, vh, sidecar.imageWidth, sidecar.imageHeight)
    val blurById = sidecar.resolveBlurDecisions(edits.subjects)
    val composer = MaskComposer(sidecar, blurById, edits.spots.map { mapping.toImageSpot(it) }, focusIds = edits.focus)
    val sizes = BlurSizes.of(vw, vh, sidecar.typicalBlurredFaceWidth(blurById) * mapping.scale, strength)
    val output = File(context.cacheDir, "GenderBlur_render_${UUID.randomUUID()}.mp4")
    val effect = MaskBlurEffect(composer, mapping, sizes, mosaic)

    // Transformer must be created, started and cancelled on a thread with a Looper.
    main.post {
      active?.let { (previous, previousError) ->
        previous.cancel()
        previousError(InterruptedException("Replaced by a newer render"))
      }
      try {
        lateinit var transformer: Transformer
        transformer = Transformer.Builder(context)
          .setVideoMimeType(MimeTypes.VIDEO_H264)
          .addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
              if (active?.first === transformer) active = null
              onDone(output)
            }

            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
              if (active?.first === transformer) active = null
              output.delete()
              Log.e(TAG, "Export failed", exportException)
              onError(exportException)
            }
          })
          .build()
        val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(videoFile)))
          .setEffects(Effects(emptyList(), listOf(effect)))
          .build()
        active = transformer to { e: Exception -> output.delete(); onError(e) }
        transformer.start(item, output.absolutePath)
        reportProgress(transformer, onProgress)
      } catch (e: Exception) {
        active = null
        output.delete()
        onError(e)
      }
    }
  }

  /** Polls the export's progress (0..1) while it is the active one. Main thread. */
  private fun reportProgress(transformer: Transformer, onProgress: (Float) -> Unit) {
    val holder = ProgressHolder()
    val poll = object : Runnable {
      override fun run() {
        if (active?.first !== transformer) return
        if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
          onProgress(holder.progress / 100f)
        }
        main.postDelayed(this, 150)
      }
    }
    main.postDelayed(poll, 150)
  }

  fun uprightVideoSize(videoFile: File): Pair<Int, Int>? {
    val retriever = MediaMetadataRetriever()
    return try {
      retriever.setDataSource(videoFile.absolutePath)
      val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: return null
      val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: return null
      val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
      if (rotation == 90 || rotation == 270) h to w else w to h
    } catch (e: Exception) {
      null
    } finally {
      retriever.release()
    }
  }
}

/** Finds who is at a point of a photo or recording, for the editor's tap tools. */
object SubjectFinder {
  /**
   * [x] and [y] are 0..1 across the upright photo or video frame ([frameWidth] x [frameHeight]).
   * Returns { id, gender, blurred } for the person there, or null if nobody is.
   */
  fun find(
    sidecar: RecordingSidecar,
    frameWidth: Int,
    frameHeight: Int,
    timeMs: Long,
    x: Float,
    y: Float,
    overrides: Map<Int, String>
  ): Map<String, Any>? {
    val center = sidecar.frameIndexAt(timeMs)
    if (center < 0) return null
    val mapping = FrameMapping(frameWidth, frameHeight, sidecar.imageWidth, sidecar.imageHeight)
    val ax = mapping.toImageX(x)
    val ay = mapping.toImageY(y)

    // The exact frame first, then its neighbours: people move between analysed frames.
    val order = listOf(center, center - 1, center + 1, center - 2, center + 2)
      .filter { it in sidecar.frames.indices }
    var foundId: Int? = null
    for (i in order) {
      foundId = subjectAt(sidecar.frames[i], sidecar, ax, ay)
      if (foundId != null) break
    }
    val id = foundId ?: return null
    val blurred = sidecar.resolveBlurDecisions(overrides)[id] ?: true
    val gender = if (id == RecordingSidecar.UNKNOWN_ID) "unknown" else sidecar.settledGender(id)
    return mapOf("id" to id, "gender" to gender, "blurred" to blurred)
  }

  /** Id of the subject at a point, [RecordingSidecar.UNKNOWN_ID] for a person whose face was not found, or null. */
  private fun subjectAt(frame: SidecarFrame, sidecar: RecordingSidecar, ax: Float, ay: Float): Int? {
    val labels = if (sidecar.faceOnly) null else frame.labels
    if (labels != null) {
      val lx = (ax / sidecar.imageWidth * frame.labelWidth).toInt()
      val ly = (ay / sidecar.imageHeight * frame.labelHeight).toInt()
      if (lx in 0 until frame.labelWidth && ly in 0 until frame.labelHeight) {
        val label = labels[ly * frame.labelWidth + lx].toInt() and 0xFF
        if (label == PersonMaskBuilder.UNKNOWN) return RecordingSidecar.UNKNOWN_ID
        if (label > 0) frame.subjects.getOrNull(label - 1)?.let { return it.id }
      }
    }
    if (frame.subjects.isEmpty()) return null
    // A tap on the head, or on the body below it.
    for (s in frame.subjects) {
      val head = RectF(s.face).apply { inset(-s.face.width() * 0.35f, -s.face.height() * 0.35f) }
      if (head.contains(ax, ay)) return s.id
    }
    if (sidecar.faceOnly) return null
    val nearest = PersonMaskBuilder.nearestSubject(ax, ay, frame.subjects.map { MaskSubject(it.face, true) })
    if (nearest < 0) return null
    val s = frame.subjects[nearest]
    // Only within the estimated body, so taps on empty background do not pick someone.
    return if (RectF(s.body).apply { inset(-s.face.width() * 0.3f, 0f) }.contains(ax, ay)) s.id else null
  }
}
