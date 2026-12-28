package org.telegram.messenger.forkgram

import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.IntentFilter
import android.os.Build
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.BuildConfig
import org.telegram.messenger.BuildVars
import org.telegram.messenger.FileLog
import org.telegram.messenger.LocaleController
import org.telegram.messenger.MessagesController
import org.telegram.messenger.R
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.AlertDialog
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object AppUpdater {

    private const val TITLE = "Darknet update"
    private const val DESC = ""
    private const val PREFS_NAME = "AppUpdaterPrefs"
    private const val KEY_LAST_APK_PATH = "lastApkPath"

    private var downloadBroadcastReceiver: DownloadReceiver? = null
    private var lastTimestampOfCheck = 0L
    var downloadId = 0L

    @JvmStatic
    fun clearCachedInstallers(context: Context) {
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val lastApkPath = prefs.getString(KEY_LAST_APK_PATH, null)

            if (lastApkPath != null) {
                val apkFile = File(lastApkPath)
                if (apkFile.exists()) {
                    apkFile.delete()
                    FileLog.d("Deleted saved APK: $lastApkPath")
                }
                prefs.edit().remove(KEY_LAST_APK_PATH).apply()
            }
        } catch (e: Exception) {
            FileLog.e("Error in clearCachedInstallers", e)
        }
    }

    private fun saveApkPath(context: Context, path: String) {
        try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST_APK_PATH, path)
                .apply()
        } catch (e: Exception) {
            FileLog.e("Error saving APK path", e)
        }
    }

    @JvmStatic
    fun saveApkPathPublic(context: Context, path: String) {
        saveApkPath(context, path)
    }

    @JvmStatic
    fun checkNewVersion(
        parentActivity: Activity,
        context: Context,
        legacyCallback: (AlertDialog.Builder?) -> Int,
        modernCallback: (TLRPC.TL_help_appUpdate?) -> Int,
        manual: Boolean = false
    ) {

        try {
            val updateInterval = MessagesController.getGlobalMainSettings().getLong("updateForkCheckInterval", 30 * 60 * 1000L)
            if (!manual && (updateInterval == 0L || System.currentTimeMillis() - lastTimestampOfCheck < updateInterval)) {
                return
            }
            if (downloadId != 0L) {
                return
            }
            lastTimestampOfCheck = System.currentTimeMillis()
            // Updates come only from this app's own GitHub releases.
            checkUpdateFromGitHub(parentActivity, context, legacyCallback, manual)
        } catch (e: Exception) {
            FileLog.e("Error in checkNewVersion", e)
            if (manual) {
                Toast.makeText(context, "Update check error", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun checkUpdateFromGitHub(
        parentActivity: Activity,
        context: Context,
        callback: (AlertDialog.Builder?) -> Int,
        manual: Boolean
    ) {

        try {
            val userRepo = BuildVars.USER_REPO
            if (userRepo.isEmpty()) {
                return
            }

            httpRequest("GET", "https://api.github.com/repos/$userRepo/releases/latest") { response ->
                try {
                    if (response == null) {
                        FileLog.w("Connection error.")
                        if (manual) {
                            Toast.makeText(context, "No published update found (or no connection)", Toast.LENGTH_SHORT).show()
                        }
                        return@httpRequest
                    }
                    lastTimestampOfCheck = System.currentTimeMillis()

                    val root = JSONObject(response)
                    val tag = root.optString("tag_name")

                    // Release tags are "darknet-<build number>".
                    val latest = tag.removePrefix("darknet-").toIntOrNull() ?: 0
                    if (latest <= BuildConfig.DARKNET_BUILD) {
                        if (manual) {
                            Toast.makeText(context, "No updates", Toast.LENGTH_SHORT).show()
                        }
                        return@httpRequest
                    }

                    // New version!
                    val body = root.optString("body")
                    val assets: JSONArray = root.optJSONArray("assets") ?: run {
                        FileLog.w("No assets in release")
                        return@httpRequest
                    }

                    val apks = (0 until assets.length())
                        .mapNotNull { assets.optJSONObject(it) }
                        .filter { it.optString("name").endsWith(".apk", ignoreCase = true) }

                    val asset = apks.firstOrNull { it.optString("name").contains("compressed", ignoreCase = true) }
                        ?: apks.lastOrNull()
                        ?: run {
                            FileLog.w("No apk asset in release")
                            if (manual) {
                                Toast.makeText(context, "No installable asset in release", Toast.LENGTH_SHORT).show()
                            }
                            return@httpRequest
                        }

                    val url = asset.optString("browser_download_url").takeIf { it.isNotEmpty() } ?: run {
                        FileLog.w("Empty download URL")
                        if (manual) {
                            Toast.makeText(context, "Empty download URL", Toast.LENGTH_SHORT).show()
                        }
                        return@httpRequest
                    }

                    val builder = AlertDialog.Builder(parentActivity)
                    builder.setTitle("New version $tag")
                    builder.setMessage("Release notes:\n$body")
                    builder.setMessageTextViewClickable(false)
                    builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null)
                    builder.setPositiveButton("Install") { _, _ ->
                        try {
                            if (downloadBroadcastReceiver == null) {
                                downloadBroadcastReceiver = DownloadReceiver()
                                val intentFilter = IntentFilter()
                                intentFilter.addAction(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
                                intentFilter.addAction(DownloadManager.ACTION_NOTIFICATION_CLICKED)
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    // The download provider is another app, so the receiver must be exported to hear it.
                                    context.applicationContext.registerReceiver(downloadBroadcastReceiver, intentFilter, Context.RECEIVER_EXPORTED)
                                } else {
                                    context.applicationContext.registerReceiver(downloadBroadcastReceiver, intentFilter)
                                }
                                FileLog.d("DownloadReceiver registered")
                            }

                            val dm = DownloadManagerUtil(context)
                            if (dm.checkDownloadManagerEnable()) {
                                if (downloadId != 0L) {
                                    dm.clearCurrentTask(downloadId)
                                }
                                downloadId = dm.download(url, TITLE, DESC)
                                FileLog.d("Download started with ID: $downloadId")
                                Toast.makeText(context, "Downloading update...", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "Please open Download Manager", Toast.LENGTH_SHORT).show()
                            }
                        } catch (e: Exception) {
                            FileLog.e("Error starting download", e)
                            Toast.makeText(context, "Download failed: ${e.message}", Toast.LENGTH_SHORT).show()
                        }
                    }

                    callback(builder)
                } catch (e: Exception) {
                    FileLog.e("Error processing update check", e)
                    if (manual) {
                        Toast.makeText(context, "Update check failed", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } catch (e: Exception) {
            FileLog.e("Error in checkUpdateFromGitHub", e)
            if (manual) {
                Toast.makeText(context, "Update check error", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private const val HTTP_TIMEOUT = 10 * 1000

    private fun httpRequest(method: String, url: String, callback: (String?) -> Unit) {
        Thread {
            val result = try {
                val connection = URL(url).openConnection() as HttpURLConnection
                connection.readTimeout = HTTP_TIMEOUT
                connection.connectTimeout = HTTP_TIMEOUT
                connection.requestMethod = method
                try {
                    if (connection.responseCode == HttpURLConnection.HTTP_OK) {
                        connection.inputStream.bufferedReader().use { it.readText() }
                    } else {
                        FileLog.w("HTTP error ${connection.responseCode}")
                        null
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (e: Exception) {
                FileLog.e("Network error", e)
                null
            }
            AndroidUtilities.runOnUIThread { callback(result) }
        }.start()
    }
}
