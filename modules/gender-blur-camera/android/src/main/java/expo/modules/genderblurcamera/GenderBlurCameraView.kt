package expo.modules.genderblurcamera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.RectF
import android.hardware.camera2.CameraCharacteristics
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import expo.modules.genderblurcamera.ml.FrameUtils
import expo.modules.genderblurcamera.ml.GenderClassifier
import expo.modules.genderblurcamera.ml.MotionSensor
import expo.modules.genderblurcamera.ml.MultiPersonTracker
import expo.modules.genderblurcamera.ml.TrackedSubjectState
import expo.modules.genderblurcamera.post.Edits
import expo.modules.genderblurcamera.post.PhotoBlurRenderer
import expo.modules.genderblurcamera.post.PhotoProcessor
import expo.modules.genderblurcamera.post.RecordingSidecar
import expo.modules.genderblurcamera.post.SidecarJson
import expo.modules.genderblurcamera.render.BlurMaskPainter
import expo.modules.genderblurcamera.render.BlurOverlayView
import expo.modules.genderblurcamera.render.MaskSubject
import expo.modules.genderblurcamera.render.OverlayFrame
import expo.modules.genderblurcamera.render.PersonMaskBuilder
import expo.modules.genderblurcamera.render.PersonMaskResult
import expo.modules.genderblurcamera.render.RenderSubjectItem
import expo.modules.genderblurcamera.utils.BitmapUtils
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.Promise
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView
import org.json.JSONArray
import java.io.File
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.roundToInt

@SuppressLint("ViewConstructor")
class GenderBlurCameraView(context: Context, appContext: AppContext) : ExpoView(context, appContext) {

  private val tag = "GenderBlurCameraView"

  val onFacesDetected by EventDispatcher<Map<String, Any>>()
  val onRecordingFinished by EventDispatcher<Map<String, Any>>()

  // TextureView-backed preview, so it moves correctly with React Native screen transitions.
  private val previewView: PreviewView = PreviewView(context).apply {
    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
    scaleType = PreviewView.ScaleType.FILL_CENTER
  }
  private val blurOverlayView = BlurOverlayView(context).apply {
    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
  }

  private var cameraProvider: ProcessCameraProvider? = null
  private var camera: Camera? = null
  private var imageCapture: ImageCapture? = null
  private var videoCapture: VideoCapture<Recorder>? = null
  private var activeRecording: Recording? = null
  @Volatile private var released = false

  // Live analysis runs on its own thread; photo processing on another, so neither blocks the UI.
  private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
  private val photoExecutor: ExecutorService = Executors.newSingleThreadExecutor()

  private val classifier = GenderClassifier(context)
  private val tracker = MultiPersonTracker()
  private val maskBuilder = PersonMaskBuilder()
  private val faceDetector: FaceDetector = FaceDetection.getClient(
    FaceDetectorOptions.Builder()
      // Accurate mode also finds turned and tilted faces, which fast mode drops.
      .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
      .setMinFaceSize(0.06f)
      .build()
  )
  private val personSegmenter: Segmenter = Segmentation.getClient(
    SelfieSegmenterOptions.Builder()
      .setDetectorMode(SelfieSegmenterOptions.STREAM_MODE)
      .enableRawSizeMask()
      .build()
  )
  // The phone's rotation, so tracking and the live blur follow the scene while the camera moves.
  private val motion = MotionSensor(context)
  /** Lens focal length divided by the sensor's long side; times the image's long side = focal px. */
  @Volatile private var focalPerLongSide = DEFAULT_FOCAL_PER_LONG_SIDE
  private val photoProcessorLazy = lazy { PhotoProcessor(context, classifier) }
  private val photoProcessor by photoProcessorLazy

  /** The camera the use cases are bound to; read by the analysis thread. */
  @Volatile private var boundToFront = false
  /** Set when the tracker must forget everyone (camera flipped); the analysis thread clears it. */
  @Volatile private var resetTracker = false
  @Volatile private var photoInProgress = false
  /** Bumped on every bind and pause, so frames from a previous binding are ignored. */
  @Volatile private var bindGeneration = 0

  // Recording sidecar: who is where in every analysed frame, for the editor.
  /** elapsedRealtime when the recording started, or 0 when not recording. */
  @Volatile private var recordingStartMs = 0L
  /** The blur scope the current recording will be rendered with. */
  @Volatile private var recordingScope = "full_body"
  private val sidecarLock = Any()
  private var sidecarFrames = JSONArray()
  private var sidecarImageWidth = 0
  private var sidecarImageHeight = 0
  private var pendingStopPromise: Promise? = null

  // Throttles onFacesDetected to changes, plus a heartbeat.
  private var lastEventKey = ""
  private var lastEventMs = 0L

  // Props. Written on the UI thread, read by the analysis thread.
  @Volatile var isActive: Boolean = true
    set(value) {
      if (field == value) return
      field = value
      if (value) startCamera() else pauseCamera()
    }

  var cameraFacing: String = "back"
    set(value) {
      if (field != value) {
        field = value
        resetTracker = true
        blurOverlayView.clear()
        startCamera()
      }
    }

  var cameraMode: String = "photo"
    set(value) {
      if (field != value) {
        field = value
        bindCameraUseCases()
      }
    }

  var flashMode: String = "off"
    set(value) {
      field = value
      applyFlashMode()
    }

  @Volatile var blurTarget: String = "female"
  @Volatile var blurScope: String = "full_body"
  @Volatile var blurStyle: String = "gaussian"
  @Volatile var blurRadius: Int = 25
  @Volatile var confidenceThreshold: Float = 0.65f

  /** Blur strength multiplier from the radius setting (25 = 1x). */
  private val blurStrength: Float get() = (blurRadius / 25f).coerceIn(0.4f, 2.5f)

  init {
    addView(previewView)
    addView(blurOverlayView)
    blurOverlayView.motion = motion
  }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    post { startCamera() }
  }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    val width = MeasureSpec.getSize(widthMeasureSpec)
    val height = MeasureSpec.getSize(heightMeasureSpec)
    if (width > 0 && height > 0) {
      val exactW = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)
      val exactH = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
      previewView.measure(exactW, exactH)
      blurOverlayView.measure(exactW, exactH)
      setMeasuredDimension(width, height)
    }
  }

  override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
    super.onLayout(changed, left, top, right, bottom)
    val width = right - left
    val height = bottom - top
    if (width > 0 && height > 0) {
      previewView.layout(0, 0, width, height)
      blurOverlayView.layout(0, 0, width, height)
    }
  }

  // React Native does not lay out native children; do it whenever they ask.
  override fun requestLayout() {
    super.requestLayout()
    post(measureAndLayout)
  }

  private val measureAndLayout = Runnable {
    measure(
      MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
    )
    layout(left, top, right, bottom)
  }

  private fun getLifecycleOwner(): LifecycleOwner? {
    var ctx: Context? = context
    while (ctx is android.content.ContextWrapper) {
      if (ctx is LifecycleOwner) return ctx
      ctx = ctx.baseContext
    }
    return appContext.activityProvider?.currentActivity as? LifecycleOwner
  }

  private fun hasPermission(permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

  private fun startCamera() {
    if (released || !isActive) return
    val future = ProcessCameraProvider.getInstance(context)
    future.addListener({
      try {
        cameraProvider = future.get()
        bindCameraUseCases()
      } catch (e: Exception) {
        Log.e(tag, "Camera initialization failed: ${e.message}", e)
      }
    }, ContextCompat.getMainExecutor(context))
  }

  private fun pauseCamera() {
    activeRecording?.stop()
    activeRecording = null
    cameraProvider?.unbindAll()
    camera = null
    motion.stop()
    bindGeneration++
    resetTracker = true
    blurOverlayView.clear()
  }

  private fun bindCameraUseCases() {
    if (released || !isActive || !isAttachedToWindow) return
    val provider = cameraProvider ?: return
    val lifecycleOwner = getLifecycleOwner() ?: run {
      Log.e(tag, "bindCameraUseCases: lifecycleOwner not found")
      return
    }
    if (!hasPermission(Manifest.permission.CAMERA)) {
      Log.w(tag, "Camera permission not granted")
      return
    }

    val front = cameraFacing == "front"
    val cameraSelector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA

    // Preview, photos and videos are 16:9. Every output must be a centred crop of the analysed
    // frame, so positions map between them by scaling alone ("cover"). In photo mode all streams
    // come straight from the camera, so analysis uses the same 16:9 crop. In video mode the camera
    // may merge preview and video into one stream that CameraX crops itself; analysing the
    // sensor's full 4:3 view then keeps every output a centred crop of what was analysed.
    val video = cameraMode == "video"
    val wide = ResolutionSelector.Builder()
      .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
      .build()
    val preview = Preview.Builder().setResolutionSelector(wide).build().also {
      it.setSurfaceProvider(previewView.surfaceProvider)
    }
    val imageAnalysis = ImageAnalysis.Builder()
      .setResolutionSelector(
        ResolutionSelector.Builder()
          .setAspectRatioStrategy(
            if (video) AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY else AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
          )
          .setResolutionStrategy(
            ResolutionStrategy(
              if (video) Size(1280, 960) else Size(1280, 720),
              ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
            )
          )
          .build()
      )
      .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
      .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
      .build()
    val generation = ++bindGeneration
    imageAnalysis.setAnalyzer(analysisExecutor) { proxy -> analyzeFrame(proxy, generation) }

    val useCases = mutableListOf<UseCase>(preview, imageAnalysis)
    if (video) {
      // Recorded clean into app-private storage. The blur is rendered when the user reviews
      // the clip, so people can still be blurred or unblurred after recording.
      // 720p keeps editor re-renders quick; any other supported quality is the fallback.
      val recorder = Recorder.Builder()
        .setQualitySelector(
          QualitySelector.fromOrderedList(
            listOf(Quality.HD, Quality.FHD, Quality.SD),
            FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
          )
        )
        .build()
      val vCap = VideoCapture.withOutput(recorder)
      videoCapture = vCap
      imageCapture = null
      useCases.add(vCap)
    } else {
      val iCap = ImageCapture.Builder()
        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
        .setResolutionSelector(wide)
        .build()
      imageCapture = iCap
      videoCapture = null
      useCases.add(iCap)
    }

    try {
      provider.unbindAll()
      boundToFront = front
      val bound = provider.bindToLifecycle(lifecycleOwner, cameraSelector, *useCases.toTypedArray())
      camera = bound
      focalPerLongSide = readFocalPerLongSide(bound) ?: DEFAULT_FOCAL_PER_LONG_SIDE
      motion.start()
      applyFlashMode()
    } catch (e: Exception) {
      Log.e(tag, "Failed to bind camera use cases: ${e.message}", e)
      // Nothing is bound: capture calls must fail clearly instead of producing empty files.
      imageCapture = null
      videoCapture = null
      camera = null
    }
  }

  /** Focal length over the sensor's long side, from the camera's characteristics. */
  @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
  private fun readFocalPerLongSide(camera: Camera): Float? = try {
    val info = Camera2CameraInfo.from(camera.cameraInfo)
    val focal = info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
    val sensor = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
    val long = if (sensor != null) maxOf(sensor.width, sensor.height) else 0f
    if (focal != null && focal > 0f && long > 0f) focal / long else null
  } catch (e: Exception) {
    null
  }

  private fun applyFlashMode() {
    imageCapture?.flashMode = when (flashMode) {
      "on" -> ImageCapture.FLASH_MODE_ON
      "auto" -> ImageCapture.FLASH_MODE_AUTO
      else -> ImageCapture.FLASH_MODE_OFF
    }
    try {
      camera?.cameraControl?.enableTorch(flashMode == "on")
    } catch (e: Exception) {
      // No flash unit.
    }
  }

  /** Runs on the analysis thread for every camera frame it can keep up with. */
  @androidx.annotation.OptIn(ExperimentalGetImage::class)
  private fun analyzeFrame(proxy: ImageProxy, generation: Int) {
    try {
      if (released || generation != bindGeneration) return
      val mediaImage = proxy.image ?: return
      if (resetTracker) {
        resetTracker = false
        tracker.clear()
      }

      val rotation = proxy.imageInfo.rotationDegrees
      val nowMs = FrameUtils.captureTimeMs(proxy.imageInfo.timestamp)
      val w = if (rotation % 180 != 0) proxy.height else proxy.width
      val h = if (rotation % 180 != 0) proxy.width else proxy.height
      val target = blurTarget
      val scope = blurScope
      val mosaic = blurStyle == "mosaic"
      val startMs = recordingStartMs
      val recording = startMs > 0L

      val input = InputImage.fromMediaImage(mediaImage, rotation)
      val faces = Tasks.await(faceDetector.process(input)).map { RectF(it.boundingBox) }

      // How far the scene has moved (camera turning) since earlier times, in this frame's pixels.
      val focalPx = focalPerLongSide * maxOf(w, h)
      val front = boundToFront
      val cameraShift = { fromMs: Long -> motion.imageShift(fromMs, nowMs, focalPx, front) }
      val moving = motion.recentSpeed() > MOVING_RAD_PER_S

      val frameBitmap = if (tracker.needsClassification(faces.size, nowMs)) FrameUtils.uprightBitmap(proxy, rotation) else null
      val tracked = try {
        tracker.update(faces, nowMs, frameBitmap, classifier, target, confidenceThreshold, cameraShift, moving)
      } finally {
        frameBitmap?.recycle()
      }

      // Body outlines for full-body blur: live, and for a full-body recording's editor data.
      var outlines: PersonMaskResult? = null
      if (tracked.isNotEmpty() && (scope == "full_body" || (recording && recordingScope == "full_body"))) {
        try {
          val segmentation = Tasks.await(personSegmenter.process(input))
          outlines = maskBuilder.build(
            segmentation, w, h,
            tracked.map { MaskSubject(it.faceBounds, it.shouldBlur) },
            blurUnknown = target != "none"
          )
        } catch (e: Exception) {
          Log.w(tag, "Segmentation failed, using template shapes: ${e.message}")
        }
      }

      if (generation != bindGeneration) return
      val fullBody = scope == "full_body"
      val items = tracked.mapIndexed { i, s ->
        RenderSubjectItem(
          id = s.trackId,
          gender = s.gender,
          confidence = s.confidence,
          isLocked = s.isLocked,
          shouldBlur = s.shouldBlur,
          faceBounds = RectF(s.faceBounds),
          bodyBounds = bodyOf(s, i, outlines),
          coveredByMask = fullBody && outlines?.covered?.getOrNull(i) == true
        )
      }
      // One soft-edged mask for everything blurred: body outlines plus template shapes.
      val mask = BlurMaskPainter.paintLive(w, h, if (fullBody) outlines?.blurMask else null, items, faceOnly = !fullBody)
      val faceFraction = tracked.filter { it.shouldBlur }.maxOfOrNull { it.faceBounds.width() / w } ?: 0f
      val backdrop = if (mask != null) FrameUtils.privacyBackdrop(proxy, rotation, mosaic, blurStrength, faceFraction) else null
      blurOverlayView.setFrame(
        OverlayFrame(
          sourceWidth = w,
          sourceHeight = h,
          mirrored = boundToFront,
          subjects = items,
          mask = mask,
          backdrop = backdrop,
          mosaic = mosaic,
          captureMs = nowMs,
          focalPx = focalPx
        )
      )

      if (recording && nowMs >= startMs) logRecordingFrame(nowMs - startMs, tracked, outlines, w, h)
      emitFaces(tracked, nowMs)
    } catch (e: Exception) {
      if (!released) Log.w(tag, "Frame analysis failed: ${e.message}")
    } finally {
      proxy.close()
    }
  }

  /**
   * The body area to cover when segmentation did not outline the person: ends where segmentation
   * shows them ending, or the generous estimate when segmentation did not run.
   */
  private fun bodyOf(s: TrackedSubjectState, index: Int, outlines: PersonMaskResult?): RectF {
    val body = RectF(s.bodyBounds)
    outlines?.bodyBottoms?.getOrNull(index)?.let { body.bottom = it }
    return body
  }

  private fun logRecordingFrame(timeMs: Long, tracked: List<TrackedSubjectState>, outlines: PersonMaskResult?, w: Int, h: Int) {
    val subjects = JSONArray()
    for ((i, s) in tracked.withIndex()) {
      subjects.put(
        SidecarJson.subject(s.trackId, s.gender, s.isLocked, outlines?.covered?.getOrNull(i) == true, s.faceBounds, bodyOf(s, i, outlines))
      )
    }
    // Square label cells in image space, 256 along the long side.
    val labels = outlines?.labelMap?.let {
      val long = 256
      val lw = if (w >= h) long else (long * w.toFloat() / h).roundToInt()
      val lh = if (w >= h) (long * h.toFloat() / w).roundToInt() else long
      PersonMaskBuilder.downscale(it, lw, lh)
    }
    val frame = SidecarJson.frame(timeMs, subjects, labels)
    synchronized(sidecarLock) {
      if (sidecarFrames.length() == 0) {
        sidecarImageWidth = w
        sidecarImageHeight = h
      }
      sidecarFrames.put(frame)
    }
  }

  private fun emitFaces(tracked: List<TrackedSubjectState>, nowMs: Long) {
    val female = tracked.count { it.gender == "female" }
    val male = tracked.count { it.gender == "male" }
    val blurred = tracked.count { it.shouldBlur }
    val key = "${tracked.size}/$female/$male/$blurred"
    if (key == lastEventKey && nowMs - lastEventMs < 1000L) return
    lastEventKey = key
    lastEventMs = nowMs
    val payload = mapOf(
      "count" to tracked.size,
      "femaleCount" to female,
      "maleCount" to male,
      "blurredCount" to blurred,
      "faces" to tracked.map {
        mapOf(
          "id" to it.trackId,
          "gender" to it.gender,
          "confidence" to it.confidence.toDouble(),
          "isLocked" to it.isLocked,
          "shouldBlur" to it.shouldBlur,
          "x" to it.faceBounds.left.toDouble(),
          "y" to it.faceBounds.top.toDouble(),
          "width" to it.faceBounds.width().toDouble(),
          "height" to it.faceBounds.height().toDouble()
        )
      }
    )
    post { if (!released) onFacesDetected(payload) }
  }

  /**
   * Starts recording a clean video into app-private storage, logging every person's position
   * and outline to a sidecar file for the editor.
   */
  @SuppressLint("MissingPermission")
  fun startRecording(options: Map<String, Any>, promise: Promise) {
    if (activeRecording != null) {
      promise.reject("RECORD_ERROR", "Recording is already in progress", null)
      return
    }
    val capture = videoCapture ?: run {
      if (cameraMode != "video") {
        cameraMode = "video"
        postDelayed({ startRecording(options, promise) }, 400)
        return
      }
      promise.reject("RECORD_ERROR", "The camera could not start video mode on this device", null)
      return
    }

    val id = UUID.randomUUID()
    val videoFile = File(context.cacheDir, "GenderBlur_clean_$id.mp4")
    val metaFile = File(context.cacheDir, "GenderBlur_clean_$id.meta.json")
    val target = blurTarget
    val scope = blurScope
    recordingScope = scope
    synchronized(sidecarLock) {
      sidecarFrames = JSONArray()
      sidecarImageWidth = 0
      sidecarImageHeight = 0
    }

    try {
      var pending = capture.output.prepareRecording(context, FileOutputOptions.Builder(videoFile).build())
      if (hasPermission(Manifest.permission.RECORD_AUDIO)) pending = pending.withAudioEnabled()

      activeRecording = pending.start(ContextCompat.getMainExecutor(context)) { event ->
        when (event) {
          is VideoRecordEvent.Start -> recordingStartMs = SystemClock.elapsedRealtime()
          is VideoRecordEvent.Finalize -> {
            val stopPromise = pendingStopPromise
            pendingStopPromise = null
            recordingStartMs = 0L
            activeRecording = null
            val (frames, imageW, imageH) = synchronized(sidecarLock) {
              val f = sidecarFrames
              sidecarFrames = JSONArray()
              Triple(f, sidecarImageWidth, sidecarImageHeight)
            }

            val usable = !event.hasError() ||
              event.error == VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE ||
              event.error == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED ||
              event.error == VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED
            if (!usable || !videoFile.exists() || videoFile.length() == 0L) {
              videoFile.delete()
              val message = if (event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA) {
                "Nothing was recorded. Hold the shutter a little longer, then try again."
              } else {
                "Recording failed (code ${event.error})"
              }
              if (stopPromise != null) {
                stopPromise.reject("RECORD_ERROR", message, event.cause)
              } else {
                post { if (!released) onRecordingFinished(mapOf("error" to message)) }
              }
              return@start
            }

            val durationMs = event.recordingStats.recordedDurationNanos / 1_000_000
            photoExecutor.execute {
              try {
                SidecarJson.write(
                  metaFile, "video",
                  if (imageW > 0) imageW else 540, if (imageH > 0) imageH else 960,
                  target, scope, durationMs, frames
                )
                val result = mapOf(
                  "videoUri" to "file://${videoFile.absolutePath}",
                  "metaUri" to "file://${metaFile.absolutePath}",
                  "durationMs" to durationMs.toInt()
                )
                // A recording the user did not stop (app backgrounded, screen left) is
                // reported by event instead, so it is not lost.
                if (stopPromise != null) {
                  stopPromise.resolve(result)
                } else {
                  post { if (!released) onRecordingFinished(result) }
                }
              } catch (e: Exception) {
                videoFile.delete()
                val message = "Could not save the recording: ${e.message}"
                if (stopPromise != null) {
                  stopPromise.reject("RECORD_ERROR", message, e)
                } else {
                  post { if (!released) onRecordingFinished(mapOf("error" to message)) }
                }
              }
            }
          }
        }
      }
      promise.resolve(null)
    } catch (e: Exception) {
      activeRecording = null
      videoFile.delete()
      promise.reject("RECORD_ERROR", "Could not start recording: ${e.message}", e)
    }
  }

  /**
   * Stops recording. Resolves once the video file and its sidecar are complete, never before.
   * The clean video stays in app-private storage; it is not added to the gallery.
   */
  fun stopRecording(promise: Promise) {
    val recording = activeRecording ?: run {
      promise.reject("RECORD_ERROR", "No active recording to stop", null)
      return
    }
    if (pendingStopPromise != null) {
      promise.reject("RECORD_ERROR", "The recording is already stopping", null)
      return
    }
    pendingStopPromise = promise
    recording.stop()
  }

  /**
   * Captures a photo. The clean original stays private; the result is a blurred copy, plus a
   * sidecar describing everyone in it so the editor can re-render it with other choices.
   */
  fun takePicture(options: Map<String, Any>, promise: Promise) {
    val capture = imageCapture ?: run {
      promise.reject("CAMERA_ERROR", "Switch to photo mode to take a photo", null)
      return
    }
    if (photoInProgress) {
      promise.reject("CAMERA_BUSY", "Still processing the previous photo", null)
      return
    }
    photoInProgress = true
    val id = UUID.randomUUID()
    val cleanFile = File(context.cacheDir, "GenderBlur_clean_$id.jpg")
    val metaFile = File(context.cacheDir, "GenderBlur_clean_$id.meta.json")
    val target = blurTarget
    val scope = blurScope
    val mosaic = blurStyle == "mosaic"
    val strength = blurStrength
    val threshold = confidenceThreshold

    capture.takePicture(
      ImageCapture.OutputFileOptions.Builder(cleanFile).build(),
      photoExecutor,
      object : ImageCapture.OnImageSavedCallback {
        override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
          try {
            val photo = BitmapUtils.decodeUpright(cleanFile)
            try {
              val analysis = photoProcessor.analyze(photo, metaFile, target, scope, threshold)
              PhotoBlurRenderer.render(photo, RecordingSidecar.load(metaFile), Edits.NONE, mosaic, strength)
              val renderFile = File(context.cacheDir, "GenderBlur_render_${UUID.randomUUID()}.jpg")
              BitmapUtils.writeJpeg(photo, renderFile)
              promise.resolve(
                mapOf(
                  "uri" to "file://${renderFile.absolutePath}",
                  "cleanUri" to "file://${cleanFile.absolutePath}",
                  "metaUri" to "file://${metaFile.absolutePath}",
                  "width" to photo.width,
                  "height" to photo.height,
                  "femaleCount" to analysis.femaleCount,
                  "maleCount" to analysis.maleCount,
                  "faceCount" to analysis.faceCount
                )
              )
            } finally {
              photo.recycle()
            }
          } catch (e: Throwable) {
            // An unprocessed photo must never be returned.
            cleanFile.delete()
            metaFile.delete()
            promise.reject("PROCESSING_ERROR", "Could not process the photo: ${e.message}", e)
          } finally {
            photoInProgress = false
          }
        }

        override fun onError(exception: ImageCaptureException) {
          photoInProgress = false
          cleanFile.delete()
          promise.reject("CAPTURE_ERROR", "Photo capture failed: ${exception.message}", exception)
        }
      }
    )
  }

  /** Pauses the camera while off screen. Everything restarts when the view reattaches. */
  override fun onDetachedFromWindow() {
    super.onDetachedFromWindow()
    pauseCamera()
  }

  /** Frees resources permanently. Called once React Native no longer uses this view. */
  fun release() {
    if (released) return
    released = true
    pauseCamera()
    motion.stop()
    // Close ML resources on the threads that use them, after any work already queued there.
    analysisExecutor.execute {
      faceDetector.close()
      personSegmenter.close()
      photoExecutor.execute {
        if (photoProcessorLazy.isInitialized()) photoProcessor.close()
        classifier.close()
      }
      photoExecutor.shutdown()
    }
    analysisExecutor.shutdown()
  }

  companion object {
    /** Typical phone main camera (about 70 degrees across the long side) when the lens is unknown. */
    private const val DEFAULT_FOCAL_PER_LONG_SIDE = 0.714f
    /** Faster than this (about 35 degrees a second), the camera counts as moving. */
    private const val MOVING_RAD_PER_S = 0.6f
  }
}
