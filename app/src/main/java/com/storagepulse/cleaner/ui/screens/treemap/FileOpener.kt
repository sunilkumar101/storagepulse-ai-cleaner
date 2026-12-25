package com.storagepulse.cleaner.ui.screens.treemap

import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import com.storagepulse.cleaner.R
import com.storagepulse.cleaner.data.storage.FileClassifier
import java.io.File

/** Opens a file in the app the user picks. Only that one file is shared, read-only. */
object FileOpener {
    fun open(context: Context, file: File) {
        val opened = runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            val mime = MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(FileClassifier.extensionOf(file.name)) ?: "*/*"
            context.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
        }.isSuccess
        if (!opened) Toast.makeText(context, R.string.preview_cannot_open, Toast.LENGTH_SHORT).show()
    }
}
