package com.aether.controlcenter.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast

object StorageActions {
    /** Opens Android's Storage settings page (always available on stock/Samsung Android). */
    fun openSystemStorageSettings(context: Context) {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS))
        }.onFailure {
            try {
                context.startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (_: Exception) {
                toast(context, "No system storage settings app found")
            }
        }
    }

    /** Opens the system Files (DocumentsUI) folder picker so user can browse device storage directly. */
    fun openDeviceFolderPicker(context: Context, initialDir: String = "Download") {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            val enc = java.net.URLEncoder.encode(initialDir, "UTF-8")
            putExtra("android.provider.extra.INITIAL_URI", Uri.parse("content://com.android.externalstorage.documents/document/primary%3A$enc"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("content://com.android.externalstorage.documents/root/primary")))
            }.onFailure { openSystemStorageSettings(context) }
        } catch (_: Exception) {
            openSystemStorageSettings(context)
        }
    }

    fun openAllFilesAccessSettings(context: Context) {
        try {
            val i = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
            context.startActivity(i)
        } catch (_: Exception) {
            try {
                context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (_: Exception) {
                openSystemStorageSettings(context)
            }
        }
    }

    fun toast(context: Context, msg: String) {
        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
    }
}
