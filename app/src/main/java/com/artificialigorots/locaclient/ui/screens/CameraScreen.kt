package com.artificialigorots.locaclient.ui.screens

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

@Composable
fun CameraScreen(innerPadding: PaddingValues, onAnalyzeClicked: (Uri) -> Unit) {
    val context = LocalContext.current
    var tempPhotoUri by remember { mutableStateOf<Uri?>(null) }
    var capturedImageUri by remember { mutableStateOf<Uri?>(null) }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        if (success) {
            capturedImageUri = tempPhotoUri
        }
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { selectedImageUri ->
        if (selectedImageUri != null) {
            capturedImageUri = selectedImageUri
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
            // preview
            AsyncImage(
                model = capturedImageUri,
                contentDescription = "Hive Scan Preview",
                modifier = Modifier.weight(1f).fillMaxWidth()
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

                Button(onClick = { onAnalyzeClicked(capturedImageUri!!) }) {
                    Text("Analyze")
                }
            }
        }
    }
}
