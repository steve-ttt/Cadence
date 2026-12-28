package tech.thorley.cadence

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.lifecycle.viewmodel.compose.viewModel
import tech.thorley.cadence.ui.AppRoot
import tech.thorley.cadence.ui.AppViewModel
import tech.thorley.cadence.ui.theme.CadenceTheme

class MainActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CadenceTheme {
                val windowSizeClass = calculateWindowSizeClass(this)
                val vm: AppViewModel = viewModel()
                AppRoot(viewModel = vm, widthSizeClass = windowSizeClass.widthSizeClass)
            }
        }
    }
}
