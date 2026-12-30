package com.raiz.app.ui.qr

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.google.zxing.client.android.Intents
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.raiz.app.R

/**
 * Abre la cámara para leer un QR, con [prompt] en la pantalla. [onText] recibe lo que leyó; si se cierra sin leer nada, no se llama.
 * Sin permiso para usar la cámara, un aviso dice cómo darlo. Con dos toques seguidos se abre una sola: al cerrarla aparecería la otra.
 */
@Composable
internal fun rememberQrScanner(prompt: String, onText: (String) -> Unit): () -> Unit {
    val noCamera = stringResource(R.string.wallet_scan_no_camera)
    var open by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ScanContract()) { result ->
        open = false
        result.contents?.takeIf { it.isNotBlank() }?.let(onText)
    }
    return {
        if (!open) {
            open = true
            launcher.launch(
                ScanOptions()
                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    .setBeepEnabled(false)
                    // Se abre como esté el teléfono, y mientras lee no gira.
                    .setOrientationLocked(true)
                    .setPrompt(prompt)
                    // Van juntos: con el aviso y sin su texto, la biblioteca falla.
                    .addExtra(Intents.Scan.SHOW_MISSING_CAMERA_PERMISSION_DIALOG, true)
                    .addExtra(Intents.Scan.MISSING_CAMERA_PERMISSION_DIALOG_MESSAGE, noCamera),
            )
        }
    }
}
