package com.artificialigorots.locaclient.ui.screens

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import com.artificialigorots.locaclient.viewmodel.ImageCrop
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun CameraScreen(innerPadding: PaddingValues, onAnalyzeClicked: (Uri, ImageCrop) -> Unit) {
    val context = LocalContext.current
    var tempPhotoUri by remember { mutableStateOf<Uri?>(null) }
    var capturedImageUri by remember { mutableStateOf<Uri?>(null) }
    var imageCrop by remember { mutableStateOf(ImageCrop()) }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        if (success) {
            capturedImageUri = tempPhotoUri
            imageCrop = ImageCrop()
        }
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { selectedImageUri ->
        if (selectedImageUri != null) {
            capturedImageUri = selectedImageUri
            imageCrop = ImageCrop()
        }
    }

    fun createTempImageUri(context: Context): Uri {
        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val imageFile = File.createTempFile("HIVE_$timeStamp", ".jpg", context.cacheDir)
        return FileProvider.getUriForFile(
            context,
            "com.artificialigorots.locaclient.provider",
            imageFile
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        if (capturedImageUri == null) {
            Text("Scan hive", style = MaterialTheme.typography.titleLarge)
            Spacer(modifier = Modifier.height(24.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Button(
                    onClick = {
                        tempPhotoUri = createTempImageUri(context)
                        cameraLauncher.launch(tempPhotoUri!!)
                    },
                    modifier = Modifier.size(width = 200.dp, height = 56.dp)
                ) {
                    Text("Open Camera")
                }
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedButton(
                    onClick = { imagePickerLauncher.launch("image/*") },
                    modifier = Modifier.size(width = 200.dp, height = 56.dp)
                ) {
                    Text("Import Image")
                }
            }
        } else {
            AspectRatioCropPreview(
                imageUri = capturedImageUri!!,
                crop = imageCrop,
                onCropChange = { imageCrop = it },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(24.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                OutlinedButton(onClick = {
                    tempPhotoUri = createTempImageUri(context)
                    cameraLauncher.launch(tempPhotoUri!!)
                }) {
                    Text("Retake")
                }

                OutlinedButton(onClick = { imagePickerLauncher.launch("image/*") }) {
                    Text("Import")
                }

                Button(onClick = { onAnalyzeClicked(capturedImageUri!!, imageCrop) }) {
                    Text("Analyze")
                }
            }
        }
    }
}

@Composable
private fun AspectRatioCropPreview(
    imageUri: Uri,
    crop: ImageCrop,
    onCropChange: (ImageCrop) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var imageAspectRatio by remember(imageUri) { mutableFloatStateOf(1f) }

    LaunchedEffect(imageUri) {
        imageAspectRatio = readImageAspectRatio(context, imageUri)
    }

    BoxWithConstraints(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        val containerAspectRatio = if (maxHeight.value == 0f) 1f else maxWidth.value / maxHeight.value
        val imageWidth = if (imageAspectRatio >= containerAspectRatio) {
            maxWidth
        } else {
            maxHeight * imageAspectRatio
        }
        val imageHeight = if (imageAspectRatio >= containerAspectRatio) {
            maxWidth / imageAspectRatio
        } else {
            maxHeight
        }

        Box(
            modifier = Modifier
                .size(width = imageWidth, height = imageHeight)
                .border(2.dp, MaterialTheme.colorScheme.primary)
        ) {
            AsyncImage(
                model = imageUri,
                contentDescription = "Hive Scan Preview",
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize()
            )
            FreeformCropOverlay(
                crop = crop,
                onCropChange = onCropChange,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
private fun FreeformCropOverlay(
    crop: ImageCrop,
    onCropChange: (ImageCrop) -> Unit,
    modifier: Modifier = Modifier
) {
    var overlaySize by remember { mutableStateOf(IntSize.Zero) }
    val minCropSize = 0.10f

    BoxWithConstraints(
        modifier = modifier.onSizeChanged { overlaySize = it }
    ) {
        val cropWidth = maxWidth * (crop.right - crop.left)
        val cropHeight = maxHeight * (crop.bottom - crop.top)

        Box(
            modifier = Modifier
                .offset(x = maxWidth * crop.left, y = maxHeight * crop.top)
                .size(width = cropWidth, height = cropHeight)
                .background(Color.Black.copy(alpha = 0.08f))
                .border(2.dp, Color.White)
                .pointerInput(overlaySize, crop) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        if (overlaySize.width == 0 || overlaySize.height == 0) return@detectDragGestures

                        val dx = dragAmount.x / overlaySize.width
                        val dy = dragAmount.y / overlaySize.height
                        val width = crop.right - crop.left
                        val height = crop.bottom - crop.top
                        val left = (crop.left + dx).coerceIn(0f, 1f - width)
                        val top = (crop.top + dy).coerceIn(0f, 1f - height)
                        onCropChange(
                            crop.copy(
                                left = left,
                                top = top,
                                right = left + width,
                                bottom = top + height
                            )
                        )
                    }
                }
        ) {
            CropHandle(
                modifier = Modifier.align(Alignment.TopStart),
                overlaySize = overlaySize,
                onDrag = { dx, dy ->
                    onCropChange(
                        crop.copy(
                            left = (crop.left + dx).coerceIn(0f, crop.right - minCropSize),
                            top = (crop.top + dy).coerceIn(0f, crop.bottom - minCropSize)
                        )
                    )
                }
            )
            CropHandle(
                modifier = Modifier.align(Alignment.TopEnd),
                overlaySize = overlaySize,
                onDrag = { dx, dy ->
                    onCropChange(
                        crop.copy(
                            right = (crop.right + dx).coerceIn(crop.left + minCropSize, 1f),
                            top = (crop.top + dy).coerceIn(0f, crop.bottom - minCropSize)
                        )
                    )
                }
            )
            CropHandle(
                modifier = Modifier.align(Alignment.BottomStart),
                overlaySize = overlaySize,
                onDrag = { dx, dy ->
                    onCropChange(
                        crop.copy(
                            left = (crop.left + dx).coerceIn(0f, crop.right - minCropSize),
                            bottom = (crop.bottom + dy).coerceIn(crop.top + minCropSize, 1f)
                        )
                    )
                }
            )
            CropHandle(
                modifier = Modifier.align(Alignment.BottomEnd),
                overlaySize = overlaySize,
                onDrag = { dx, dy ->
                    onCropChange(
                        crop.copy(
                            right = (crop.right + dx).coerceIn(crop.left + minCropSize, 1f),
                            bottom = (crop.bottom + dy).coerceIn(crop.top + minCropSize, 1f)
                        )
                    )
                }
            )
        }
    }
}

@Composable
private fun CropHandle(
    modifier: Modifier,
    overlaySize: IntSize,
    onDrag: (Float, Float) -> Unit
) {
    Box(
        modifier = modifier
            .size(30.dp)
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.9f))
            .border(1.dp, Color.White)
            .pointerInput(overlaySize) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    if (overlaySize.width == 0 || overlaySize.height == 0) return@detectDragGestures
                    onDrag(
                        dragAmount.x / overlaySize.width,
                        dragAmount.y / overlaySize.height
                    )
                }
            }
    )
}

private fun readImageAspectRatio(context: Context, uri: Uri): Float {
    return try {
        context.contentResolver.openInputStream(uri)?.use { inputStream ->
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeStream(inputStream, null, options)
            if (options.outWidth > 0 && options.outHeight > 0) {
                options.outWidth.toFloat() / options.outHeight.toFloat()
            } else {
                1f
            }
        } ?: 1f
    } catch (e: Exception) {
        1f
    }
}
