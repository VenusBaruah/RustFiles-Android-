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
import java.io.File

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
