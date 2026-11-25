package com.example.services.permissions

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.R

/**
 * Central permission checks, runtime request lists, settings intent builders, and
 * safe notification dispatch for All Files Access + Post Notifications.
 */
object AppPermissions {

    private const val SCAN_CHANNEL_ID = "krazy_library_scan"
    private const val SCAN_NOTIFICATION_ID = 4205

    fun hasAllFilesAccess(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            val readOk = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            val writeOk = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
            readOk && writeOk
        }
    }

    fun hasPostNotificationsPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }
    }

    fun hasAllRequiredPermissions(context: Context): Boolean =
        hasAllFilesAccess(context) && hasPostNotificationsPermission(context)

    fun runtimePermissionsNeeded(context: Context): Array<String> {
        val postNotifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val readGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
        val writeGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED

        return requiredRuntimePermissionsForSdk(
            sdkInt = Build.VERSION.SDK_INT,
            postNotificationsGranted = postNotifGranted,
            readStorageGranted = readGranted,
            writeStorageGranted = writeGranted
        ).toTypedArray()
    }

    internal fun requiredRuntimePermissionsForSdk(
        sdkInt: Int,
        postNotificationsGranted: Boolean,
        readStorageGranted: Boolean,
        writeStorageGranted: Boolean
    ): List<String> {
        val list = mutableListOf<String>()
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU && !postNotificationsGranted) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (sdkInt < Build.VERSION_CODES.R) {
            if (!readStorageGranted) list.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            if (sdkInt <= Build.VERSION_CODES.Q && !writeStorageGranted) {
                list.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
        return list
    }

    fun buildAllFilesAccessIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            buildAppDetailsSettingsIntent(context)
        }
    }

    fun buildAllFilesFallbackIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        } else {
            Intent(Settings.ACTION_SETTINGS)
        }
    }

    fun buildNotificationSettingsIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
        } else {
            buildAppDetailsSettingsIntent(context)
        }
    }

    fun buildAppDetailsSettingsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        )
    }

    @SuppressLint("MissingPermission")
    fun notifyScanComplete(context: Context, addedCount: Int, folderCount: Int) {
        if (addedCount <= 0 || !hasPostNotificationsPermission(context)) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = context.getSystemService(NotificationManager::class.java)
            mgr?.createNotificationChannel(
                NotificationChannel(
                    SCAN_CHANNEL_ID,
                    "Library Folder Scans",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        val notification = NotificationCompat.Builder(context, SCAN_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText("Indexed $addedCount new title${if (addedCount == 1) "" else "s"} from $folderCount folder${if (folderCount == 1) "" else "s"}")
            .setAutoCancel(true)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(SCAN_NOTIFICATION_ID, notification)
        }
    }
}
