package com.artificialigorots.locaclient.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.artificialigorots.locaclient.data.model.ScanRecord
import com.artificialigorots.locaclient.ai.ScanSummary
import com.artificialigorots.locaclient.viewmodel.HiveViewModel
import com.artificialigorots.locaclient.viewmodel.ScanState
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ResultScreen(innerPadding: PaddingValues, viewModel: HiveViewModel) {
    val scanState by viewModel.scanState.collectAsState()
    val selectedScan by viewModel.selectedScan.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "Analysis Results",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(bottom = 24.dp)
        )

        if (selectedScan != null) {
            PastScanContent(scan = selectedScan!!)
        } else {
            when (val state = scanState) {
                is ScanState.Idle -> {
                    ResultMessageBox("Waiting for image...", Color.Gray)
                }

                is ScanState.Analyzing -> {
                    ResultLoadingBox(startTimeMillis = state.startTimeMillis)
                }

                is ScanState.Success -> {
                    ScanImagePreview(model = state.imageUri)
                    Spacer(modifier = Modifier.height(16.dp))
                    ProcessingTimeText(seconds = state.processingTimeSeconds)
                    Spacer(modifier = Modifier.height(16.dp))
                    HiveHealthContent(summary = state.summary)
                }

                is ScanState.Error -> {
                    ResultMessageBox(
                        message = buildString {
                            append("Error: ${state.message}")
                            state.processingTimeSeconds?.let {
                                append("\nProcessing time: ${formatProcessingSeconds(it)} seconds")
                            }
                        },
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
private fun PastScanContent(scan: ScanRecord) {
    ScanImagePreview(model = File(scan.imagePath))
    Spacer(modifier = Modifier.height(16.dp))
    Text(
        text = formatResultTimestamp(scan.timestamp),
        style = MaterialTheme.typography.titleMedium,
        color = Color.Gray,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 16.dp)
    )
    ProcessingTimeText(seconds = scan.processingTimeSeconds)
    Spacer(modifier = Modifier.height(16.dp))
    HiveHealthContent(summary = scan.toSummary())
}

@Composable
private fun ScanImagePreview(model: Any) {
    AsyncImage(
        model = model,
        contentDescription = "Scanned image",
        modifier = Modifier
            .fillMaxWidth()
            .height(220.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.LightGray),
        contentScale = ContentScale.Crop
    )
}

@Composable
private fun HiveHealthContent(summary: ScanSummary) {
    val statusColor = when (summary.healthStatus) {
        "Healthy" -> Color(0xFF2E7D32)
        "Monitor" -> Color(0xFFF9A825)
        "Needs review" -> Color(0xFFEF6C00)
        "Needs attention" -> Color(0xFFC62828)
        else -> Color.Gray
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = statusColor.copy(alpha = 0.12f))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Hive Health",
                style = MaterialTheme.typography.titleMedium,
                color = statusColor
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = summary.healthStatus,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = summary.healthReason,
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }

    Spacer(modifier = Modifier.height(16.dp))

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        MetricCard(
            modifier = Modifier.weight(1f),
            label = "Total Cells",
            value = summary.totalCells.toString(),
            accent = MaterialTheme.colorScheme.primary
        )
        MetricCard(
            modifier = Modifier.weight(1f),
            label = "Brood Ratio",
            value = "${summary.percent(summary.broodCells)}%",
            accent = statusColor
        )
    }

    Spacer(modifier = Modifier.height(16.dp))

    Text(
        text = "Cell Categories",
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(modifier = Modifier.height(12.dp))

    MetricCard(
        modifier = Modifier.fillMaxWidth(),
        label = "Capped",
        value = summary.cappedCount.toString(),
        subValue = "${summary.percent(summary.cappedCount)}% of total",
        accent = Color(0xFF6D4C41)
    )
    Spacer(modifier = Modifier.height(10.dp))
    MetricCard(
        modifier = Modifier.fillMaxWidth(),
        label = "Eggs",
        value = summary.eggsCount.toString(),
        subValue = "${summary.percent(summary.eggsCount)}% of total",
        accent = Color(0xFF00897B)
    )
    Spacer(modifier = Modifier.height(10.dp))
    MetricCard(
        modifier = Modifier.fillMaxWidth(),
        label = "Larvae",
        value = summary.larvaeCount.toString(),
        subValue = "${summary.percent(summary.larvaeCount)}% of total",
        accent = Color(0xFF3949AB)
    )
    Spacer(modifier = Modifier.height(10.dp))
    MetricCard(
        modifier = Modifier.fillMaxWidth(),
        label = "Other",
        value = summary.otherCount.toString(),
        subValue = "${summary.percent(summary.otherCount)}% of total",
        accent = Color(0xFF757575)
    )
}

@Composable
private fun MetricCard(
    modifier: Modifier = Modifier,
    label: String,
    value: String,
    accent: Color,
    subValue: String? = null
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .background(accent, RoundedCornerShape(99.dp))
            )
            Spacer(modifier = Modifier.size(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = label, style = MaterialTheme.typography.titleMedium)
                if (subValue != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = subValue,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray
                    )
                }
            }
            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun ResultMessageBox(message: String, color: Color) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(240.dp)
            .border(2.dp, Color.LightGray, RoundedCornerShape(12.dp))
            .background(Color.White, RoundedCornerShape(12.dp))
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text = message, color = color, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun ResultLoadingBox(startTimeMillis: Long) {
    var elapsedSeconds by remember(startTimeMillis) { mutableIntStateOf(0) }

    LaunchedEffect(startTimeMillis) {
        while (true) {
            elapsedSeconds = ((SystemClock.elapsedRealtime() - startTimeMillis) / 1000).toInt()
            delay(250)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(240.dp)
            .border(2.dp, Color.LightGray, RoundedCornerShape(12.dp))
            .background(Color.White, RoundedCornerShape(12.dp))
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Spacer(modifier = Modifier.height(16.dp))
            Text("Scanning the hive")
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Processing time: $elapsedSeconds seconds",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.Gray
            )
        }
    }
}

@Composable
private fun ProcessingTimeText(seconds: Double) {
    Text(
        text = "Processing time: ${formatProcessingSeconds(seconds)} seconds",
        style = MaterialTheme.typography.titleMedium,
        color = Color.Gray,
        modifier = Modifier.fillMaxWidth()
    )
}

private fun ScanRecord.toSummary(): ScanSummary =
    ScanSummary(
        cappedCount = cappedCount,
        eggsCount = eggsCount,
        larvaeCount = larvaeCount,
        otherCount = otherCount
    )

private fun formatResultTimestamp(timestamp: Long): String =
    SimpleDateFormat("MMM d, yyyy h:mm a", Locale.getDefault()).format(Date(timestamp))

private fun formatProcessingSeconds(seconds: Double): String =
    String.format(Locale.getDefault(), "%.2f", seconds)
