package com.codinglyrics.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.codinglyrics.app.ui.AppViewModel
import com.codinglyrics.app.ui.EditScreen
import com.codinglyrics.app.ui.PreviewScreen
import com.codinglyrics.app.ui.Screen
import com.codinglyrics.app.ui.theme.CodingLyricsTheme

class MainActivity : ComponentActivity() {

    private val viewModel: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            CodingLyricsTheme {
                val state by viewModel.state.collectAsStateWithLifecycle()
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    when (state.screen) {
                        Screen.EDIT -> EditScreen(state, viewModel)
                        Screen.PREVIEW -> PreviewScreen(state, viewModel)
                    }
                }
            }
        }
    }

    override fun onStop() {
        viewModel.pause()
        super.onStop()
    }
}
