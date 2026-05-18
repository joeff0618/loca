package com.artificialigorots.locaclient.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowDropUp
import androidx.compose.material3.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.artificialigorots.locaclient.data.model.ScanRecord
import com.artificialigorots.locaclient.viewmodel.HiveViewModel
import kotlin.math.roundToInt

@Composable
fun RecommendationsScreen(innerPadding: PaddingValues, viewModel: HiveViewModel) {
    val scanHistory by viewModel.scanHistory.collectAsState()
    val recommendation = remember(scanHistory) {
        buildRecommendation(scanHistory)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
            .padding(horizontal = 16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Spacer(modifier = Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(width = 80.dp, height = 32.dp)
                    .background(Color.LightGray, RoundedCornerShape(4.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text("logo")
            }
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .background(Color.LightGray, RoundedCornerShape(4.dp))
            )
        }

        Spacer(modifier = Modifier.height(24.dp))


        Text(
            text = "Recommendations",
            style = MaterialTheme.typography.titleLarge
        )

        Spacer(modifier = Modifier.height(16.dp))


        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Status: ${recommendation.status}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = recommendation.summary,
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Average brood ratio: ${recommendation.averageBroodRatioPercent}%",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.Gray
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        CriteriaExpandableCard(
            criteriaName = "Brood Pattern",
            statusColor = recommendation.statusColor,
            recommendationDetails = recommendation.broodPatternDetails
        )

        CriteriaExpandableCard(
            criteriaName = "Care Priority",
            statusColor = recommendation.statusColor,
            recommendationDetails = recommendation.careDetails
        )

        CriteriaExpandableCard(
            criteriaName = "Scan Basis",
            statusColor = MaterialTheme.colorScheme.primary,
            recommendationDetails = recommendation.scanBasis
        )


        Spacer(modifier = Modifier.height(32.dp))
        Spacer(modifier = Modifier.height(80.dp))
    }
}

private data class HiveRecommendation(
    val status: String,
    val summary: String,
    val broodPatternDetails: String,
    val careDetails: String,
    val scanBasis: String,
    val averageBroodRatioPercent: Int,
    val statusColor: Color
)

private fun buildRecommendation(scans: List<ScanRecord>): HiveRecommendation {
    if (scans.isEmpty()) {
        return HiveRecommendation(
            status = "No scan data",
            summary = "Run scans to build a recommendation from hive history.",
            broodPatternDetails = "No brood pattern can be scored until at least one scan is saved.",
            careDetails = "Capture a clear frame or crop of the brood area before reviewing care needs.",
            scanBasis = "Based on 0 past scans.",
            averageBroodRatioPercent = 0,
            statusColor = Color.Gray
        )
    }

    val averageBroodRatio = scans.map { it.broodRatio() }.average().toFloat()
    val averageBroodRatioPercent = (averageBroodRatio * 100f).roundToInt()

    return when {
        averageBroodRatio < 0.20f -> HiveRecommendation(
            status = "Spotty brood",
            summary = "Average brood ratio is below 20%, so the hive needs more care.",
            broodPatternDetails = "Spotty brood pattern detected from past scans. Brood cells are low compared with total detected cells.",
            careDetails = "Inspect the colony, confirm queen activity, and give the hive closer care until the brood pattern improves.",
            scanBasis = "Based on ${scans.size} past ${if (scans.size == 1) "scan" else "scans"}.",
            averageBroodRatioPercent = averageBroodRatioPercent,
            statusColor = Color(0xFFE57373)
        )
        averageBroodRatio < 0.50f -> HiveRecommendation(
            status = "Needs monitoring",
            summary = "Average brood ratio is present but still low.",
            broodPatternDetails = "Brood coverage is mixed across past scans.",
            careDetails = "Continue monitoring brood development and rescan after care actions or normal colony changes.",
            scanBasis = "Based on ${scans.size} past ${if (scans.size == 1) "scan" else "scans"}.",
            averageBroodRatioPercent = averageBroodRatioPercent,
            statusColor = Color(0xFFFFB74D)
        )
        else -> HiveRecommendation(
            status = "Healthy brood pattern",
            summary = "Average brood ratio is in a healthier range across past scans.",
            broodPatternDetails = "Brood cells make up a strong share of the detected cells.",
            careDetails = "Keep regular hive checks and continue recording scans for trend tracking.",
            scanBasis = "Based on ${scans.size} past ${if (scans.size == 1) "scan" else "scans"}.",
            averageBroodRatioPercent = averageBroodRatioPercent,
            statusColor = Color(0xFF81C784)
        )
    }
}

private fun ScanRecord.broodRatio(): Float {
    val broodCells = cappedCount + eggsCount + larvaeCount
    val totalCells = broodCells + otherCount
    return if (totalCells == 0) 0f else broodCells.toFloat() / totalCells.toFloat()
}

@Composable
fun CriteriaExpandableCard(criteriaName: String, statusColor: Color, recommendationDetails: String) {
    var expanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clickable { expanded = !expanded },
        shape = RoundedCornerShape(8.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .background(statusColor, RoundedCornerShape(4.dp))
                )

                Spacer(modifier = Modifier.width(16.dp))

                Text(
                    text = "Per criteria: $criteriaName",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium
                )

                Icon(
                    imageVector = if (expanded) Icons.Default.ArrowDropUp else Icons.Default.ArrowDropDown,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = Color.Gray
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column {
                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(Modifier, thickness = 1.dp, color = Color.LightGray)
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = recommendationDetails,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.DarkGray
                    )
                }
            }
        }
    }
}
