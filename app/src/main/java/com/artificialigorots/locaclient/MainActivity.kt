package com.artificialigorots.locaclient

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FabPosition
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.artificialigorots.locaclient.ui.screens.CameraScreen
import com.artificialigorots.locaclient.ui.screens.DashboardScreen
import com.artificialigorots.locaclient.ui.screens.RecommendationsScreen
import com.artificialigorots.locaclient.ui.screens.ResultScreen
import com.artificialigorots.locaclient.ui.theme.LOCATheme
import com.artificialigorots.locaclient.viewmodel.HiveViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LOCATheme {
                AppScaffold()
            }
        }
    }
}

@Composable
fun AppScaffold(viewModel: HiveViewModel = viewModel()) {
    val navController = rememberNavController()

    Scaffold(
        floatingActionButtonPosition = FabPosition.Center,
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { navController.navigate("camera") },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ) {
                Text("Scan")
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = "home"
        ) {
            composable("home") {
                DashboardScreen(
                    innerPadding = innerPadding,
                    viewModel = viewModel,
                    onResultsClick = { navController.navigate("results") },
                    onRecommendationsClick = { navController.navigate("recommendations") }
                )
            }
            composable("camera") {
                CameraScreen(
                    innerPadding = innerPadding,
                    onAnalyzeClicked = { imageUri, crop ->
                        viewModel.analyzeImage(imageUri, crop)
                        navController.navigate("results")
                    }
                )
            }
            composable("results") {
                ResultScreen(innerPadding = innerPadding, viewModel = viewModel)
            }
            composable("recommendations") {
                RecommendationsScreen(innerPadding = innerPadding, viewModel = viewModel)
            }
        }
    }
}
