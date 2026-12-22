package com.zomofile.manager

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.core.content.FileProvider
import org.json.JSONArray
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MainActivity : TauriActivity() {
  override val handleBackNavigation: Boolean = false
  private var webViewRef: WebView? = null
  private val thumbPool = Executors.newFixedThreadPool(2)

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    requestAllFilesAccessIfNeeded()

    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
      override fun handleOnBackPressed() {
        val wv = webViewRef
        if (wv == null) {
          finish()
          return
        }
        wv.evaluateJavascript("(function(){ return window.__zomoBack ? window.__zomoBack() : false; })()") { res ->
          if (res != "true") {
            finish()
          }
        }
      }
    })
  }

  @SuppressLint("SetJavaScriptEnabled")
  override fun onWebViewCreate(webView: WebView) {
    super.onWebViewCreate(webView)
    webViewRef = webView
    webView.settings.mediaPlaybackRequiresUserGesture = false
    webView.addJavascriptInterface(ZomoBridge(), "ZomoAndroid")
  }

  private fun resolveMime(file: File, hint: String?): String {
    if (!hint.isNullOrBlank() && hint != "*/*") return hint
    val ext = file.extension.lowercase()
    if (ext == "apk") return "application/vnd.android.package-archive"
    if (ext == "apks" || ext == "xapk") return "application/octet-stream"
    if (ext == "md") return "text/plain"
    if (ext == "log") return "text/plain"
    if (ext == "json") return "application/json"
    if (ext == "pdf") return "application/pdf"
    val detected = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
    return detected ?: "*/*"
  }

  private fun requestAllFilesAccessIfNeeded() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
      openAllFilesSettingsInternal()
    }
  }

  private fun openAllFilesSettingsInternal() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      try {
        val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
          data = Uri.parse("package:$packageName")
        }
        startActivity(intent)
      } catch (_: Exception) {
        try {
          startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        } catch (_: Exception) { }
      }
    }
  }

  inner class ZomoBridge {
    @JavascriptInterface
    fun openFile(path: String, mimeHint: String?): String {
      return try {
        val file = File(path)
        if (!file.exists()) return "File does not exist"
        val mime = resolveMime(file, mimeHint)
        val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", file)

        if (file.extension.equals("apk", ignoreCase = true) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          if (!packageManager.canRequestPackageInstalls()) {
            runOnUiThread {
              Toast.makeText(this@MainActivity, "Allow installing unknown apps for Rustfiles", Toast.LENGTH_LONG).show()
              val settingsIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:$packageName")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
              }
              startActivity(settingsIntent)
            }
            return "PERMISSION_INSTALL"
          }
        }

        val intent = Intent(Intent.ACTION_VIEW).apply {
          setDataAndType(uri, mime)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(intent, "Open with").apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runOnUiThread {
          try {
            startActivity(intent)
          } catch (_: ActivityNotFoundException) {
            try {
              startActivity(chooser)
            } catch (_: Exception) {
              Toast.makeText(this@MainActivity, "No app found to open this file", Toast.LENGTH_SHORT).show()
            }
          }
        }
        "OK"
      } catch (e: Exception) {
        e.message ?: "Failed to open file"
      }
    }

    @JavascriptInterface
    fun openWithChooser(path: String, mimeHint: String?): String {
      return try {
        val file = File(path)
        if (!file.exists()) return "File does not exist"
        val mime = resolveMime(file, mimeHint)
        val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
          setDataAndType(uri, mime)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(intent, "Open with").apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runOnUiThread {
          try {
            startActivity(chooser)
          } catch (_: Exception) {
            Toast.makeText(this@MainActivity, "No app found to open this file", Toast.LENGTH_SHORT).show()
          }
        }
        "OK"
      } catch (e: Exception) {
        e.message ?: "Failed to open chooser"
      }
    }

    @JavascriptInterface
    fun shareFile(path: String, mimeHint: String?): String {
      return try {
        val file = File(path)
        if (!file.exists()) return "File does not exist"
        val mime = resolveMime(file, mimeHint)
        val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
          type = mime
          putExtra(Intent.EXTRA_STREAM, uri)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "Share ${file.name}").apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runOnUiThread { startActivity(chooser) }
        "OK"
      } catch (e: Exception) {
        e.message ?: "Failed to share file"
      }
    }

    @JavascriptInterface
    fun shareMultiple(pathsJson: String): String {
      return try {
        val arr = JSONArray(pathsJson)
        val uris = ArrayList<Uri>()
        for (i in 0 until arr.length()) {
          val file = File(arr.getString(i))
          if (file.exists() && file.isFile) {
            uris.add(FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", file))
          }
        }
        if (uris.isEmpty()) return "No files to share"
        val intent = if (uris.size == 1) {
          Intent(Intent.ACTION_SEND).apply {
            type = "*/*"
            putExtra(Intent.EXTRA_STREAM, uris[0])
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
          }
        } else {
          Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
          }
        }
        val chooser = Intent.createChooser(intent, "Share ${uris.size} file(s)").apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runOnUiThread { startActivity(chooser) }
        "OK"
      } catch (e: Exception) {
        e.message ?: "Failed to share files"
      }
    }

    private fun zipAddFile(zos: ZipOutputStream, file: File, entryName: String) {
      if (file.isDirectory) {
        val children = file.listFiles() ?: return
        if (children.isEmpty()) {
          val dirName = if (entryName.endsWith("/")) entryName else "$entryName/"
          zos.putNextEntry(ZipEntry(dirName))
          zos.closeEntry()
        } else {
          for (child in children) {
            zipAddFile(zos, child, "$entryName/${child.name}")
          }
        }
        return
      }
      val buf = ByteArray(16384)
      BufferedInputStream(FileInputStream(file), buf.size).use { bis ->
        zos.putNextEntry(ZipEntry(entryName))
        var n: Int
        while (bis.read(buf).also { n = it } != -1) {
          zos.write(buf, 0, n)
        }
        zos.closeEntry()
      }
    }

    @JavascriptInterface
    fun compressToZip(pathsJson: String, outZipPath: String): String {
      return try {
        val arr = JSONArray(pathsJson)
        if (arr.length() == 0) return "Nothing selected"
        var target = File(outZipPath)
        if (target.exists()) {
          val base = target.nameWithoutExtension
          val parent = target.parentFile
          var idx = 1
          while (target.exists() && idx < 1000) {
            target = File(parent, "$base ($idx).zip")
            idx++
          }
        }
        ZipOutputStream(BufferedOutputStream(FileOutputStream(target))).use { zos ->
          for (i in 0 until arr.length()) {
            val file = File(arr.getString(i))
            if (file.exists() && file.absolutePath != target.absolutePath) {
              zipAddFile(zos, file, file.name)
            }
          }
        }
        "OK:${target.name}"
      } catch (e: Exception) {
        e.message ?: "Compression failed"
      }
    }

    private fun thumbCacheFile(path: String, modified: Long, suffix: String): File {
      val dir = File(cacheDir, "zomo_thumbs").apply { if (!exists()) mkdirs() }
      val raw = "$path|$modified|$suffix"
      val md = MessageDigest.getInstance("SHA-1").digest(raw.toByteArray())
      val hex = md.joinToString("") { "%02x".format(it) }
      return File(dir, "$hex.jpg")
    }

    private fun scaleBitmap(src: Bitmap, maxDim: Int): Bitmap {
      val w = src.width
      val h = src.height
      if (w <= maxDim && h <= maxDim) return src
      val ratio = w.toFloat() / h.toFloat()
      val nw = if (ratio >= 1f) maxDim else (maxDim * ratio).toInt().coerceAtLeast(1)
      val nh = if (ratio >= 1f) (maxDim / ratio).toInt().coerceAtLeast(1) else maxDim
      return Bitmap.createScaledBitmap(src, nw, nh, true)
    }

    private fun bitmapToDataUrl(bmp: Bitmap, quality: Int = 72): String {
      val out = ByteArrayOutputStream()
      bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
      return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun fileToDataUrl(f: File): String {
      val bytes = f.readBytes()
      return "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun saveJpeg(bmp: Bitmap, target: File, quality: Int = 72) {
      FileOutputStream(target).use { fos -> bmp.compress(Bitmap.CompressFormat.JPEG, quality, fos) }
    }

    private fun drawableToBitmap(d: Drawable, size: Int): Bitmap {
      if (d is BitmapDrawable && d.bitmap != null) return scaleBitmap(d.bitmap, size)
      val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
      val canvas = Canvas(bmp)
      canvas.drawColor(Color.WHITE)
      d.setBounds(0, 0, size, size)
      d.draw(canvas)
      return bmp
    }

    private fun deliverThumbResult(cbId: String, payloadJson: String) {
      val wv = webViewRef ?: return
      runOnUiThread {
        wv.evaluateJavascript("window.__zomoThumbCb && window.__zomoThumbCb('$cbId', $payloadJson)", null)
      }
    }

    @JavascriptInterface
    fun requestThumbAsync(path: String, kind: String, cbId: String) {
      thumbPool.execute {
        try {
          val file = File(path)
          if (!file.exists()) {
            deliverThumbResult(cbId, "null")
            return@execute
          }
          val mod = file.lastModified()
          when (kind) {
            "video" -> {
              // Generate up to 3 evenly spaced frames for moving video thumbnail preview
              val c0 = thumbCacheFile(path, mod, "v0")
              val c1 = thumbCacheFile(path, mod, "v1")
              val c2 = thumbCacheFile(path, mod, "v2")
              val urls = JSONArray()
              if (c0.exists() && c1.exists() && c2.exists()) {
                urls.put(fileToDataUrl(c0))
                urls.put(fileToDataUrl(c1))
                urls.put(fileToDataUrl(c2))
                deliverThumbResult(cbId, urls.toString())
                return@execute
              }
              val mmr = MediaMetadataRetriever()
              try {
                mmr.setDataSource(path)
                val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val marks = if (durMs > 1500L) {
                  listOf((durMs * 150L) to c0, (durMs * 450L) to c1, (durMs * 750L) to c2)
                } else {
                  listOf(0L to c0)
                }
                for ((timeUs, cacheF) in marks) {
                  val raw = mmr.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: continue
                  val scaled = scaleBitmap(raw, 260)
                  saveJpeg(scaled, cacheF, 70)
                  urls.put(bitmapToDataUrl(scaled, 70))
                  if (scaled !== raw) raw.recycle()
                  scaled.recycle()
                }
              } finally {
                try { mmr.release() } catch (_: Exception) { }
              }
              deliverThumbResult(cbId, if (urls.length() > 0) urls.toString() else "null")
            }
            "pdf" -> {
              val cacheF = thumbCacheFile(path, mod, "pdf")
              if (cacheF.exists()) {
                deliverThumbResult(cbId, JSONArray().put(fileToDataUrl(cacheF)).toString())
                return@execute
              }
              val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
              pfd.use {
                PdfRenderer(it).use { renderer ->
                  if (renderer.pageCount > 0) {
                    renderer.openPage(0).use { page ->
                      val maxW = 240
                      val scale = maxW.toFloat() / page.width.coerceAtLeast(1)
                      val h = (page.height * scale).toInt().coerceIn(100, 340)
                      val bmp = Bitmap.createBitmap(maxW, h, Bitmap.Config.ARGB_8888)
                      bmp.eraseColor(Color.WHITE)
                      page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                      saveJpeg(bmp, cacheF, 76)
                      val url = bitmapToDataUrl(bmp, 76)
                      bmp.recycle()
                      deliverThumbResult(cbId, JSONArray().put(url).toString())
                      return@execute
                    }
                  }
                }
              }
              deliverThumbResult(cbId, "null")
            }
            "apk" -> {
              val cacheF = thumbCacheFile(path, mod, "apk")
              if (cacheF.exists()) {
                deliverThumbResult(cbId, JSONArray().put(fileToDataUrl(cacheF)).toString())
                return@execute
              }
              val pm = packageManager
              val pkgInfo = pm.getPackageArchiveInfo(path, 0)
              val appInfo = pkgInfo?.applicationInfo
              if (appInfo != null) {
                appInfo.sourceDir = path
                appInfo.publicSourceDir = path
                val icon = appInfo.loadIcon(pm)
                val bmp = drawableToBitmap(icon, 160)
                saveJpeg(bmp, cacheF, 82)
                val url = bitmapToDataUrl(bmp, 82)
                bmp.recycle()
                deliverThumbResult(cbId, JSONArray().put(url).toString())
                return@execute
              }
              deliverThumbResult(cbId, "null")
            }
            else -> deliverThumbResult(cbId, "null")
          }
        } catch (_: Exception) {
          deliverThumbResult(cbId, "null")
        }
      }
    }

    @JavascriptInterface
    fun openAllFilesSettings() {
      runOnUiThread { openAllFilesSettingsInternal() }
    }

    @JavascriptInterface
    fun hasAllFilesAccess(): Boolean {
      return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
      } else {
        true
      }
    }
  }
}
