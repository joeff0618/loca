package com.artificialigorots.locaclient.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.artificialigorots.locaclient.viewmodel.HiveViewModel
import com.artificialigorots.locaclient.viewmodel.ScanState

@Composable
fun ResultScreen(innerPadding: PaddingValues, viewModel: HiveViewModel) {
    val scanState by viewModel.scanState.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "Analysis Results",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(bottom = 24.dp)
        )

        // Result box
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(400.dp)
                .border(2.dp, Color.LightGray, RoundedCornerShape(12.dp))
                .background(Color.White, RoundedCornerShape(12.dp))
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            when (val state = scanState) {
                is ScanState.Idle -> Text("Waiting for image...", color = Color.Gray)

                is ScanState.Analyzing -> {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(16.dp))
                        Text("scanning the hive")
                    }
                }

                is ScanState.Success -> {
                    Text(
                        text = state.results.toString(),
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.Black
                    )
                }

                is ScanState.Error -> Text("Error: ${state.message}", color = Color.Red)
            }
        }
    }
}