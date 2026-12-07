package com.scruple.wallet.ui.components

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.scruple.wallet.ui.theme.ScrupleRadius
import com.scruple.wallet.ui.theme.ScrupleSpacing
import com.scruple.wallet.ui.theme.ScrupleStroke
import com.scruple.wallet.ui.theme.scrupleColors

/**
 * Generates a crisp black-on-white QR [Bitmap] via ZXing [QRCodeWriter].
 * Uses `ErrorCorrectionLevel.L` for longer payloads (`> 260` chars, e.g. `xslms1:r:` / `v:` / `k:`)
 * to keep QR modules maximally large and crisp for 720p/1080p laptop webcams, and enforces a full
 * ISO 18004 4-module white quiet zone.
 */
fun generateQrBitmap(
    content: String,
    sizePx: Int = 512,
    quietZone: Int = 4,
): Bitmap? {
    if (content.isBlank() || sizePx <= 0) return null
    return runCatching {
        val ecc = if (content.length > 260) ErrorCorrectionLevel.L else ErrorCorrectionLevel.M
        val hints = mapOf(
            EncodeHintType.MARGIN to quietZone,
            EncodeHintType.ERROR_CORRECTION to ecc,
            EncodeHintType.CHARACTER_SET to "UTF-8",
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val w = matrix.width
        val h = matrix.height
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val offset = y * w
            for (x in 0 until w) {
                pixels[offset + x] = if (matrix.get(x, y)) AndroidColor.BLACK else AndroidColor.WHITE
            }
        }
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, w, 0, 0, w, h)
        }
    }.getOrNull()
}

/**
 * High-contrast QR container that always renders dark modules on a pure white surface with a
 * generous quiet zone (even in dark mode) for reliable phone and laptop webcam scanning.
 * Leaves screen brightness at the user's normal level (over-bright screens wash out laptop webcams)
 * and supports tap-to-expand full-screen viewing.
 */
@Composable
fun QrCodeCard(
    content: String,
    modifier: Modifier = Modifier,
    qrSize: Dp = 220.dp,
    caption: String? = null,
    expandable: Boolean = false,
) {
    val bitmap = remember(content) { generateQrBitmap(content) }
    var expanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
    ) {
        Surface(
            shape = RoundedCornerShape(ScrupleRadius.lg),
            color = Color.White,
            border = BorderStroke(ScrupleStroke.hairline, MaterialTheme.scrupleColors.hairline),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            modifier = if (expandable && bitmap != null) {
                Modifier.clickable { expanded = true }
            } else {
                Modifier
            },
        ) {
            Box(
                modifier = Modifier
                    .background(Color.White)
                    .padding(18.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "QR code",
                        filterQuality = FilterQuality.None,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(qrSize),
                    )
                } else {
                    Box(
                        modifier = Modifier.size(qrSize),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Unable to render QR",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.scrupleColors.negative,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }

        if (!caption.isNullOrBlank()) {
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }

    if (expanded && bitmap != null) {
        Dialog(
            onDismissRequest = { expanded = false },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.White)
                    .clickable { expanded = false }
                    .statusBarsPadding()
                    .padding(24.dp),
            ) {
                IconButton(
                    onClick = { expanded = false },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .clip(CircleShape)
                        .background(Color(0x18000000)),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "Close full-screen QR",
                        tint = Color.Black,
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "Full-screen QR code",
                        filterQuality = FilterQuality.None,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .size(340.dp),
                    )
                    Text(
                        text = "Hold up to your PC's webcam · Dim screen slightly if it looks washed out · Tap anywhere to close",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFF333333),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}
