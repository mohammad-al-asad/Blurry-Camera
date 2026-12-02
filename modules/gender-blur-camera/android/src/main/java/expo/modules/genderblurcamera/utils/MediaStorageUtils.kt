package expo.modules.genderblurcamera.utils

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object MediaStorageUtils {
  private const val TAG = "MediaStorageUtils"

  /**
   * Saves a video file into the system Camera folder (DCIM/Camera) via MediaStore
   * so it appears immediately in the phone's Gallery, Google Photos, and Camera roll.
   */
  fun saveVideoToCameraFolder(context: Context, sourceFile: File, title: String = "GenderBlur"): Uri? {
    if (!sourceFile.exists()) {
      Log.e(TAG, "Source video does not exist: ${sourceFile.absolutePath}")
      return null
    }

    val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    val filename = "${title}_$timestamp.mp4"

    return try {
      val contentValues = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, filename)
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.DATE_ADDED, System.currentTimeMillis() / 1000)
        put(MediaStore.Video.Media.DATE_TAKEN, System.currentTimeMillis())

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          put(MediaStore.Video.Media.RELATIVE_PATH, "DCIM/Camera")
          put(MediaStore.Video.Media.IS_PENDING, 1)
        }
      }

      val contentResolver = context.contentResolver
      val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
      } else {
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
      }

      val itemUri = contentResolver.insert(collection, contentValues)
      if (itemUri == null) {
        Log.e(TAG, "Failed to create MediaStore entry for video")
        return fallbackLegacySaveVideo(sourceFile, filename)
      }

      contentResolver.openOutputStream(itemUri)?.use { outStream ->
        FileInputStream(sourceFile).use { inStream ->
          inStream.copyTo(outStream)
        }
      }

      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        contentValues.clear()
        contentValues.put(MediaStore.Video.Media.IS_PENDING, 0)
        contentResolver.update(itemUri, contentValues, null, null)
      }

      // Force media scanner update
      try {
        MediaScannerConnection.scanFile(
          context,
          arrayOf(sourceFile.absolutePath),
          arrayOf("video/mp4")
        ) { path, uri ->
          Log.i(TAG, "Scanned video into gallery: $path -> $uri")
        }
      } catch (ignored: Exception) {}

      Log.i(TAG, "Video saved successfully to DCIM/Camera: $itemUri")
      itemUri
    } catch (e: Exception) {
      Log.e(TAG, "Error saving video to camera folder: ${e.message}", e)
      fallbackLegacySaveVideo(sourceFile, filename)
    }
  }

  /**
   * Saves a photo file into the system Camera folder (DCIM/Camera) via MediaStore.
   */
  fun savePhotoToCameraFolder(context: Context, sourceFile: File, title: String = "GenderBlur"): Uri? {
    if (!sourceFile.exists()) {
      Log.e(TAG, "Source photo does not exist: ${sourceFile.absolutePath}")
      return null
    }

    val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    val filename = "${title}_$timestamp.jpg"

    return try {
      val contentValues = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, filename)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.DATE_ADDED, System.currentTimeMillis() / 1000)
        put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/Camera")
          put(MediaStore.Images.Media.IS_PENDING, 1)
        }
      }

      val contentResolver = context.contentResolver
      val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
      } else {
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI
      }

      val itemUri = contentResolver.insert(collection, contentValues)
      if (itemUri == null) {
        return fallbackLegacySavePhoto(sourceFile, filename)
      }

      contentResolver.openOutputStream(itemUri)?.use { outStream ->
        FileInputStream(sourceFile).use { inStream ->
          inStream.copyTo(outStream)
        }
      }

      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        contentValues.clear()
        contentValues.put(MediaStore.Images.Media.IS_PENDING, 0)
        contentResolver.update(itemUri, contentValues, null, null)
      }

      try {
        MediaScannerConnection.scanFile(
          context,
          arrayOf(sourceFile.absolutePath),
          arrayOf("image/jpeg")
        ) { path, uri ->
          Log.i(TAG, "Scanned photo into gallery: $path -> $uri")
        }
      } catch (ignored: Exception) {}

      Log.i(TAG, "Photo saved successfully to DCIM/Camera: $itemUri")
      itemUri
    } catch (e: Exception) {
      Log.e(TAG, "Error saving photo to camera folder: ${e.message}", e)
      fallbackLegacySavePhoto(sourceFile, filename)
    }
  }

  private fun fallbackLegacySaveVideo(sourceFile: File, filename: String): Uri? {
    return try {
      val dcimDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), "Camera")
      if (!dcimDir.exists()) dcimDir.mkdirs()
      val destFile = File(dcimDir, filename)
      sourceFile.copyTo(destFile, overwrite = true)
      Uri.fromFile(destFile)
    } catch (e: Exception) {
      Log.e(TAG, "Legacy video save fallback failed: ${e.message}")
      null
    }
  }

  private fun fallbackLegacySavePhoto(sourceFile: File, filename: String): Uri? {
    return try {
      val dcimDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), "Camera")
      if (!dcimDir.exists()) dcimDir.mkdirs()
      val destFile = File(dcimDir, filename)
      sourceFile.copyTo(destFile, overwrite = true)
      Uri.fromFile(destFile)
    } catch (e: Exception) {
      Log.e(TAG, "Legacy photo save fallback failed: ${e.message}")
      null
    }
  }
}
