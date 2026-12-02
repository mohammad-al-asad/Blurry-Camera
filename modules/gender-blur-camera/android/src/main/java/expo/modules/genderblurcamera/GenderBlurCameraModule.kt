package expo.modules.genderblurcamera

import android.content.Context
import android.view.View
import expo.modules.genderblurcamera.post.Edits
import expo.modules.genderblurcamera.post.PhotoBlurRenderer
import expo.modules.genderblurcamera.post.RecordingSidecar
import expo.modules.genderblurcamera.post.SubjectFinder
import expo.modules.genderblurcamera.post.VideoBlurRenderer
import expo.modules.genderblurcamera.utils.BitmapUtils
import expo.modules.genderblurcamera.utils.MediaStorageUtils
import expo.modules.kotlin.Promise
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import java.io.File
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** The file for a file:// uri, only if it exists inside the app cache. */
private fun cacheFile(context: Context, uri: String?): File? {
  if (uri.isNullOrEmpty()) return null
  val file = File(uri.removePrefix("file://")).canonicalFile
  val cacheDir = context.cacheDir.canonicalFile
  if (!file.path.startsWith(cacheDir.path + File.separator) || !file.exists()) return null
  return file
}

private fun Map<String, Any?>.float(key: String, default: Float) = (this[key] as? Number)?.toFloat() ?: default

class GenderBlurCameraModule : Module() {
  // Renders and lookups can take seconds; keep them off the shared async-function thread.
  private var workerInstance: ExecutorService? = null
  private val worker: ExecutorService
    @Synchronized get() = workerInstance ?: Executors.newSingleThreadExecutor().also { workerInstance = it }

  /** Reports a render's progress (0..1) to JS, tagged with the caller's render id. */
  private fun progressReporter(options: Map<String, Any?>): (Float) -> Unit {
    val renderId = (options["renderId"] as? Number)?.toInt() ?: 0
    var last = -1f
    return { progress ->
      val p = progress.coerceIn(0f, 1f)
      if (p - last >= 0.01f || p >= 1f) {
        last = p
        sendEvent("onRenderProgress", mapOf("renderId" to renderId, "progress" to p.toDouble()))
      }
    }
  }

  private fun runOnWorker(promise: Promise, code: String, block: () -> Unit) {
    worker.execute {
      try {
        block()
      } catch (e: Throwable) {
        promise.reject(code, e.message ?: e.toString(), e)
      }
    }
  }

  override fun definition() = ModuleDefinition {
    Name("GenderBlurCamera")

    Events("onRenderProgress")

    // Captures are private until saved, and the editor deletes them when it closes. A new app
    // process has no editor open, so anything left over (the app was killed mid-edit) goes.
    OnCreate {
      val context = appContext.reactContext ?: return@OnCreate
      worker.execute {
        context.cacheDir.listFiles { file -> file.isFile && file.name.startsWith("GenderBlur_") }
          ?.forEach { it.delete() }
      }
    }

    OnDestroy {
      workerInstance?.shutdown()
    }

    Function("isAvailable") {
      true
    }

    AsyncFunction("takePictureAsync") { viewTag: Int, options: Map<String, Any>, promise: Promise ->
      withView(viewTag, promise) { it.takePicture(options, promise) }
    }

    AsyncFunction("startRecordingAsync") { viewTag: Int, options: Map<String, Any>, promise: Promise ->
      withView(viewTag, promise) { it.startRecording(options, promise) }
    }

    AsyncFunction("stopRecordingAsync") { viewTag: Int, promise: Promise ->
      withView(viewTag, promise) { it.stopRecording(promise) }
    }

    // Renders a clean recording into a new video with the privacy blur applied.
    // Resolves { uri, width, height }.
    AsyncFunction("renderBlurredVideoAsync") { options: Map<String, Any?>, promise: Promise ->
      val context = appContext.reactContext ?: run {
        promise.reject("CONTEXT_ERROR", "ReactContext unavailable", null)
        return@AsyncFunction
      }
      val videoFile = cacheFile(context, options["videoUri"] as? String)
      val metaFile = cacheFile(context, options["metaUri"] as? String)
      if (videoFile == null || metaFile == null) {
        promise.reject("FILE_NOT_FOUND", "The recording or its data is missing", null)
        return@AsyncFunction
      }
      runOnWorker(promise, "RENDER_ERROR") {
        VideoBlurRenderer.render(
          context,
          videoFile,
          metaFile,
          Edits.parse(options["overrides"]),
          mosaic = options["blurStyle"] == "mosaic",
          strength = options.float("blurStrength", 1f),
          scope = options["blurScope"] as? String,
          onProgress = progressReporter(options),
          onDone = { out ->
            val size = VideoBlurRenderer.uprightVideoSize(out)
            promise.resolve(
              mapOf(
                "uri" to "file://${out.absolutePath}",
                "width" to (size?.first ?: 0),
                "height" to (size?.second ?: 0)
              )
            )
          },
          onError = { e -> promise.reject("RENDER_ERROR", "Could not apply the blur: ${e.message}", e) }
        )
      }
    }

    // Renders a clean photo into a new JPEG with the privacy blur applied.
    // Resolves { uri, width, height }.
    AsyncFunction("renderBlurredPhotoAsync") { options: Map<String, Any?>, promise: Promise ->
      val context = appContext.reactContext ?: run {
        promise.reject("CONTEXT_ERROR", "ReactContext unavailable", null)
        return@AsyncFunction
      }
      val photoFile = cacheFile(context, options["photoUri"] as? String)
      val metaFile = cacheFile(context, options["metaUri"] as? String)
      if (photoFile == null || metaFile == null) {
        promise.reject("FILE_NOT_FOUND", "The photo or its data is missing", null)
        return@AsyncFunction
      }
      runOnWorker(promise, "RENDER_ERROR") {
        val progress = progressReporter(options)
        progress(0.05f)
        val photo = BitmapUtils.decodeUpright(photoFile)
        try {
          progress(0.35f)
          PhotoBlurRenderer.render(
            photo,
            RecordingSidecar.load(metaFile).withScope(options["blurScope"] as? String),
            Edits.parse(options["overrides"]),
            mosaic = options["blurStyle"] == "mosaic",
            strength = options.float("blurStrength", 1f)
          )
          progress(0.8f)
          val out = File(context.cacheDir, "GenderBlur_render_${UUID.randomUUID()}.jpg")
          BitmapUtils.writeJpeg(photo, out)
          progress(1f)
          promise.resolve(mapOf("uri" to "file://${out.absolutePath}", "width" to photo.width, "height" to photo.height))
        } finally {
          photo.recycle()
        }
      }
    }

    // Finds the person at a point of a photo or recording. x and y are 0..1 across the upright
    // media. Resolves { id, gender, blurred } or null when nobody is there.
    AsyncFunction("findSubjectAtAsync") { options: Map<String, Any?>, promise: Promise ->
      val context = appContext.reactContext ?: run {
        promise.reject("CONTEXT_ERROR", "ReactContext unavailable", null)
        return@AsyncFunction
      }
      val mediaFile = cacheFile(context, options["mediaUri"] as? String)
      val metaFile = cacheFile(context, options["metaUri"] as? String)
      if (mediaFile == null || metaFile == null) {
        promise.reject("FILE_NOT_FOUND", "The media or its data is missing", null)
        return@AsyncFunction
      }
      runOnWorker(promise, "LOOKUP_ERROR") {
        // The editor's cover decides whether a tap on someone's body finds them.
        val sidecar = RecordingSidecar.load(metaFile).withScope(options["blurScope"] as? String)
        // A photo's sidecar is made at the photo's own upright size.
        val size = if (sidecar.kind == "photo") {
          sidecar.imageWidth to sidecar.imageHeight
        } else {
          VideoBlurRenderer.uprightVideoSize(mediaFile) ?: throw IllegalStateException("Could not read the recording")
        }
        promise.resolve(
          SubjectFinder.find(
            sidecar,
            size.first,
            size.second,
            (options["timeMs"] as? Number)?.toLong() ?: 0L,
            options.float("x", 0f),
            options.float("y", 0f),
            Edits.parse(options["overrides"]).subjects
          )
        )
      }
    }

    // Deletes app-cache files (clean captures, sidecars, renders). Other paths are ignored.
    AsyncFunction("deleteFilesAsync") { uris: List<String> ->
      val context = appContext.reactContext ?: return@AsyncFunction
      for (uri in uris) cacheFile(context, uri)?.delete()
    }

    AsyncFunction("saveToCameraFolderAsync") { fileUri: String, promise: Promise ->
      val context = appContext.reactContext ?: run {
        promise.reject("CONTEXT_ERROR", "ReactContext unavailable", null)
        return@AsyncFunction
      }
      val file = File(fileUri.removePrefix("file://"))
      if (!file.exists()) {
        promise.reject("FILE_NOT_FOUND", "File not found", null)
        return@AsyncFunction
      }
      runOnWorker(promise, "SAVE_FAILED") {
        val isVideo = file.name.endsWith(".mp4", ignoreCase = true)
        val galleryUri = if (isVideo) {
          MediaStorageUtils.saveVideoToCameraFolder(context, file, "GenderBlur")
        } else {
          MediaStorageUtils.savePhotoToCameraFolder(context, file, "GenderBlur")
        }
        if (galleryUri != null) {
          promise.resolve(mapOf("success" to true, "galleryUri" to galleryUri.toString()))
        } else {
          promise.reject("SAVE_FAILED", "Failed to save media to the Camera folder", null)
        }
      }
    }

    View(GenderBlurCameraView::class) {
      Events("onFacesDetected", "onRecordingFinished")

      OnViewDestroys { view: GenderBlurCameraView ->
        view.release()
      }

      Prop("active") { view: GenderBlurCameraView, active: Boolean ->
        view.isActive = active
      }

      Prop("facing") { view: GenderBlurCameraView, facing: String ->
        view.cameraFacing = facing
      }

      Prop("mode") { view: GenderBlurCameraView, mode: String ->
        view.cameraMode = mode
      }

      Prop("flash") { view: GenderBlurCameraView, flash: String ->
        view.flashMode = flash
      }

      Prop("blurTarget") { view: GenderBlurCameraView, target: String ->
        view.blurTarget = target
      }

      Prop("blurScope") { view: GenderBlurCameraView, scope: String ->
        view.blurScope = scope
      }

      Prop("blurStyle") { view: GenderBlurCameraView, style: String ->
        view.blurStyle = style
      }

      Prop("blurRadius") { view: GenderBlurCameraView, radius: Int ->
        view.blurRadius = radius
      }

      Prop("confidenceThreshold") { view: GenderBlurCameraView, threshold: Float ->
        view.confidenceThreshold = threshold
      }
    }
  }

  /** Runs [block] on the UI thread with the camera view for [viewTag], or rejects. */
  private fun withView(viewTag: Int, promise: Promise, block: (GenderBlurCameraView) -> Unit) {
    val activity = appContext.activityProvider?.currentActivity ?: run {
      promise.reject("NO_ACTIVITY", "The app is not in the foreground", null)
      return
    }
    activity.runOnUiThread {
      val view = appContext.findView<View>(viewTag)
      if (view is GenderBlurCameraView) {
        block(view)
      } else {
        promise.reject("VIEW_NOT_FOUND", "Could not find the camera view", null)
      }
    }
  }
}
