package com.medyastudyosu.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.viewmodel.compose.viewModel
import com.medyastudyosu.app.ui.MedyaStudyosuApp
import com.medyastudyosu.app.ui.MedyaStudyosuTheme
import com.medyastudyosu.app.ui.StudioViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MedyaStudyosuTheme {
                val vm: StudioViewModel = viewModel()
                MedyaStudyosuApp(vm)
            }
        }
    }
}
