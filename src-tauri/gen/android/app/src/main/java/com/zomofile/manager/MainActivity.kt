package com.zomofile.manager

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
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
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MainActivity : TauriActivity() {
  override val handleBackNavigation: Boolean = false
  private var webViewRef: WebView? = null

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
