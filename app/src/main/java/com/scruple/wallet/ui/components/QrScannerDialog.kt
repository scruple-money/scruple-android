package com.scruple.wallet.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Size as AndroidSize
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.scruple.wallet.core.crypto.MultisigPairingCodec
import com.scruple.wallet.ui.theme.ScrupleColors
import com.scruple.wallet.ui.theme.ScrupleRadius
import com.scruple.wallet.ui.theme.ScrupleSpacing
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full-screen CameraX + ZXing QR scanner dialog with runtime CAMERA permission flow,
 * minimal `#78A47B` viewfinder overlay, torch toggle, and single-shot main-thread delivery.
 */
@Composable
fun QrScannerDialog(
    onScanned: (String) -> Unit,
    onDismiss: () -> Unit,
    autoRequestPermission: Boolean = true,
    caption: String = "Scan Scruple QR code",
    permissionRationale: String = "Grant camera access to scan Scruple addresses and vault pairing QR codes.",
) {
    val context = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasPermission = granted
    }

    LaunchedEffect(autoRequestPermission) {
        if (autoRequestPermission && !hasPermission) {
            runCatching { permissionLauncher.launch(Manifest.permission.CAMERA) }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        if (!hasPermission) {
            CameraPermissionFallbackView(
                rationale = permissionRationale,
                onRequestPermission = {
                    runCatching { permissionLauncher.launch(Manifest.permission.CAMERA) }
                },
                onDismiss = onDismiss,
            )
        } else {
            CameraXQrScannerView(
                caption = caption,
                onScanned = onScanned,
                onDismiss = onDismiss,
            )
        }
    }
}

@Composable
private fun CameraPermissionFallbackView(
    rationale: String,
    onRequestPermission: () -> Unit,
    onDismiss: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ScrupleColors.DarkBackground)
            .statusBarsPadding()
            .padding(ScrupleSpacing.screenHorizontal),
    ) {
        IconButton(
            onClick = onDismiss,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(top = ScrupleSpacing.sm)
                .clip(CircleShape)
                .background(ScrupleColors.DarkSurface),
        ) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = "Close",
                tint = ScrupleColors.DarkOnSurface,
            )
        }

        ScrupleCard(
            modifier = Modifier.align(Alignment.Center),
            containerColor = ScrupleColors.DarkSurface,
            borderColor = ScrupleColors.DarkOutline,
            contentPadding = PaddingValues(ScrupleSpacing.lg),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.md),
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(ScrupleColors.BrandSage.copy(alpha = ScrupleColors.BadgeTintAlpha)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CameraAlt,
                        contentDescription = null,
                        tint = ScrupleColors.BrandSage,
                        modifier = Modifier.size(26.dp),
                    )
                }

                Text(
                    text = "Camera Permission Required",
                    style = MaterialTheme.typography.titleLarge,
                    color = ScrupleColors.DarkOnSurface,
                    textAlign = TextAlign.Center,
                )

                Text(
                    text = rationale,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ScrupleColors.DarkOnSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(ScrupleSpacing.xs))

                Button(
                    onClick = onRequestPermission,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text("Grant Camera Permission")
                }

                OutlinedButton(
                    onClick = onDismiss,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text("Close")
                }
            }
        }
    }
}

@Composable
private fun CameraXQrScannerView(
    caption: String,
    onScanned: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnScanned by rememberUpdatedState(onScanned)

    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val delivered = remember { AtomicBoolean(false) }
    val chunkAssembler = remember { MultisigPairingCodec.ChunkedQrAssembler() }

    var cameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var hasFlash by remember { mutableStateOf(false) }
    var torchEnabled by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var chunkProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    val reader = remember {
        MultiFormatReader().apply {
            setHints(
                mapOf(
                    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                    DecodeHintType.TRY_HARDER to true,
                ),
            )
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { cameraProvider?.unbindAll() }
            runCatching { analysisExecutor.shutdownNow() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val previewView = PreviewView(ctx).apply {
                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                }

                val providerFuture = ProcessCameraProvider.getInstance(ctx)
                providerFuture.addListener(
                    {
                        runCatching {
                            val provider = providerFuture.get()
                            cameraProvider = provider

                            val preview = Preview.Builder().build().also {
                                it.setSurfaceProvider(previewView.surfaceProvider)
                            }

                            val analysisResolution = ResolutionSelector.Builder()
                                .setResolutionStrategy(
                                    ResolutionStrategy(
                                        AndroidSize(1280, 720),
                                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                                    ),
                                )
                                .build()

                            val analysis = ImageAnalysis.Builder()
                                .setResolutionSelector(analysisResolution)
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()
                                .also { imageAnalysis ->
                                    imageAnalysis.setAnalyzer(analysisExecutor) { imageProxy ->
                                        decodeQrFromImageProxy(
                                            imageProxy = imageProxy,
                                            reader = reader,
                                            delivered = delivered,
                                            chunkAssembler = chunkAssembler,
                                            onChunkProgress = { got, tot ->
                                                mainHandler.post { chunkProgress = got to tot }
                                            },
                                        ) { decodedText ->
                                            mainHandler.post { latestOnScanned(decodedText) }
                                        }
                                    }
                                }

                            val selector = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                                CameraSelector.DEFAULT_BACK_CAMERA
                            } else {
                                CameraSelector.DEFAULT_FRONT_CAMERA
                            }

                            provider.unbindAll()
                            val camera = provider.bindToLifecycle(
                                lifecycleOwner,
                                selector,
                                preview,
                                analysis,
                            )
                            boundCamera = camera
                            hasFlash = camera.cameraInfo.hasFlashUnit()
                        }.onFailure { err ->
                            cameraError = err.message ?: "Unable to start camera preview"
                        }
                    },
                    ContextCompat.getMainExecutor(ctx),
                )
                previewView
            },
        )

        // Minimal Scruple viewfinder cut-out with BrandSage (#78A47B) corner brackets
        ScannerViewfinderOverlay(modifier = Modifier.fillMaxSize())

        // Top controls: Close (left) & Torch toggle (right when flash unit available)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = ScrupleSpacing.screenHorizontal, vertical = ScrupleSpacing.md)
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f)),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Close scanner",
                    tint = Color.White,
                )
            }

            if (hasFlash) {
                IconButton(
                    onClick = {
                        val next = !torchEnabled
                        torchEnabled = next
                        runCatching { boundCamera?.cameraControl?.enableTorch(next) }
                    },
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(
                            if (torchEnabled) {
                                ScrupleColors.BrandSage.copy(alpha = 0.85f)
                            } else {
                                Color.Black.copy(alpha = 0.55f)
                            },
                        ),
                ) {
                    Icon(
                        imageVector = if (torchEnabled) Icons.Outlined.FlashOn else Icons.Outlined.FlashOff,
                        contentDescription = if (torchEnabled) "Turn torch off" else "Turn torch on",
                        tint = if (torchEnabled) ScrupleColors.DarkOnPrimary else Color.White,
                    )
                }
            }
        }

        // Caption pill below viewfinder
        Surface(
            color = Color.Black.copy(alpha = 0.62f),
            shape = CircleShape,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 84.dp),
        ) {
            val displayCaption = chunkProgress?.let { (got, tot) ->
                "Scanning animated QR · $got / $tot"
            } ?: caption
            Text(
                text = displayCaption,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
            )
        }

        if (!cameraError.isNullOrBlank()) {
            ScrupleCard(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = ScrupleSpacing.screenHorizontal),
                containerColor = ScrupleColors.DarkSurface,
                borderColor = ScrupleColors.NegativeDark.copy(alpha = 0.5f),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(ScrupleSpacing.sm),
                ) {
                    Text(
                        text = "Camera Unavailable",
                        style = MaterialTheme.typography.titleMedium,
                        color = ScrupleColors.DarkOnSurface,
                    )
                    Text(
                        text = cameraError.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = ScrupleColors.DarkOnSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    OutlinedButton(onClick = onDismiss, shape = CircleShape) {
                        Text("Close")
                    }
                }
            }
        }
    }
}

@Composable
private fun ScannerViewfinderOverlay(modifier: Modifier = Modifier) {
    Canvas(
        modifier = modifier.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen),
    ) {
        val boxSize = (size.minDimension * 0.68f).coerceIn(220.dp.toPx(), 280.dp.toPx())
        val left = (size.width - boxSize) / 2f
        val top = (size.height - boxSize) / 2f - 24.dp.toPx()
        val cornerRadius = ScrupleRadius.lg.toPx()

        // Dimmed dark scrim
        drawRect(color = Color.Black.copy(alpha = 0.62f))

        // Clear rounded viewfinder window
        drawRoundRect(
            color = Color.Transparent,
            topLeft = Offset(left, top),
            size = Size(boxSize, boxSize),
            cornerRadius = CornerRadius(cornerRadius, cornerRadius),
            blendMode = BlendMode.Clear,
        )

        // Subtle inner hairline frame
        drawRoundRect(
            color = Color.White.copy(alpha = 0.18f),
            topLeft = Offset(left, top),
            size = Size(boxSize, boxSize),
            cornerRadius = CornerRadius(cornerRadius, cornerRadius),
            style = Stroke(width = 1.dp.toPx()),
        )

        // BrandSage (#78A47B) corner brackets
        val arm = 28.dp.toPx()
        val stroke = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
        val right = left + boxSize
        val bottom = top + boxSize
        val r = cornerRadius

        val brackets = Path().apply {
            // Top-left
            moveTo(left, top + arm)
            lineTo(left, top + r)
            quadraticTo(left, top, left + r, top)
            lineTo(left + arm, top)

            // Top-right
            moveTo(right - arm, top)
            lineTo(right - r, top)
            quadraticTo(right, top, right, top + r)
            lineTo(right, top + arm)

            // Bottom-right
            moveTo(right, bottom - arm)
            lineTo(right, bottom - r)
            quadraticTo(right, bottom, right - r, bottom)
            lineTo(right - arm, bottom)

            // Bottom-left
            moveTo(left + arm, bottom)
            lineTo(left + r, bottom)
            quadraticTo(left, bottom, left, bottom - r)
            lineTo(left, bottom - arm)
        }
        drawPath(path = brackets, color = ScrupleColors.BrandSage, style = stroke)
    }
}

private fun decodeQrFromImageProxy(
    imageProxy: ImageProxy,
    reader: MultiFormatReader,
    delivered: AtomicBoolean,
    chunkAssembler: MultisigPairingCodec.ChunkedQrAssembler,
    onChunkProgress: (Int, Int) -> Unit,
    onResult: (String) -> Unit,
) {
    try {
        if (delivered.get()) return
        val yPlane = imageProxy.planes.firstOrNull() ?: return
        val width = imageProxy.width
        val height = imageProxy.height
        if (width <= 0 || height <= 0) return

        val luma = extractTightLumaPlane(
            buffer = yPlane.buffer,
            width = width,
            height = height,
            rowStride = yPlane.rowStride,
            pixelStride = yPlane.pixelStride,
        )

        val source = PlanarYUVLuminanceSource(
            luma,
            width,
            height,
            0,
            0,
            width,
            height,
            false,
        )

        val text = runCatching {
            reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
        }.getOrNull() ?: run {
            reader.reset()
            runCatching {
                reader.decodeWithState(BinaryBitmap(GlobalHistogramBinarizer(source))).text
            }.getOrNull()
        }
        reader.reset()

        if (!text.isNullOrBlank()) {
            if (MultisigPairingCodec.isChunkFrame(text)) {
                val prog = runCatching { chunkAssembler.feed(text) }.getOrNull() ?: return
                onChunkProgress(prog.received, prog.total)
                val assembled = prog.completed
                if (!assembled.isNullOrBlank() && delivered.compareAndSet(false, true)) {
                    onResult(assembled)
                }
            } else if (delivered.compareAndSet(false, true)) {
                onResult(text)
            }
        }
    } finally {
        imageProxy.close()
    }
}

/**
 * Extracts a tightly packed `width * height` luminance array from a CameraX Y-plane buffer,
 * cleanly handling padded `rowStride != width` or `pixelStride != 1`.
 */
internal fun extractTightLumaPlane(
    buffer: ByteBuffer,
    width: Int,
    height: Int,
    rowStride: Int,
    pixelStride: Int,
): ByteArray {
    val dup = buffer.duplicate()
    dup.rewind()
    val out = ByteArray(width * height)

    if (rowStride == width && pixelStride == 1) {
        dup.get(out, 0, minOf(out.size, dup.remaining()))
        return out
    }

    val rowBuffer = ByteArray(rowStride)
    val capacity = dup.limit()
    for (row in 0 until height) {
        val rowStart = row * rowStride
        if (rowStart >= capacity) break
        val toRead = minOf(rowStride, capacity - rowStart)
        dup.position(rowStart)
        dup.get(rowBuffer, 0, toRead)
        val outOffset = row * width
        if (pixelStride == 1) {
            val copyLen = minOf(width, toRead)
            System.arraycopy(rowBuffer, 0, out, outOffset, copyLen)
        } else {
            for (col in 0 until width) {
                val srcIdx = col * pixelStride
                if (srcIdx < toRead) {
                    out[outOffset + col] = rowBuffer[srcIdx]
                }
            }
        }
    }
    return out
}
