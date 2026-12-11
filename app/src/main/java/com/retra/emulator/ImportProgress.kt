package com.retra.emulator

import android.net.Uri
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/**
 * Imports a picked ROM while the Library shows an "Importing" card for it, so a
 * large file (a DS ROM can be hundreds of MB to copy and check) is visibly on
 * its way instead of appearing only when it is done. The page side is
 * library-import-progress.js.
 */
internal fun MainActivity.importUriShowingProgress(uri: Uri): NativeLibraryItem {
    val token = UUID.randomUUID().toString()
    val fileName = fileOps.queryDisplayName(uri) ?: "ROM"
    val system = inferSystemFromExtension(fileName.substringAfterLast('.', "").lowercase(Locale.US))
    val started = JSONObject()
        .put("token", token)
        .put("fileName", fileName)
        .put("system", if (system == "ARCHIVE" || system == "mGBA" || system == "ROM") "" else system)
        .toString()
    runOnUiThread { evaluateImportProgressScript("window.retraNativeImportStarted", started) }
    try {
        return importUri(uri)
    } finally {
        runOnUiThread { evaluateImportProgressScript("window.retraNativeImportFinished", token) }
    }
}

private fun MainActivity.evaluateImportProgressScript(function: String, argument: String) {
    if (!hasBinding()) return
    binding.webView.evaluateJavascript("$function && $function(${jsQuote(argument)})", null)
}
