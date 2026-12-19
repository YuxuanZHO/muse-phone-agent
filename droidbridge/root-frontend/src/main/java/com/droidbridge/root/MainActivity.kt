package com.droidbridge.root

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        consumeOpenPrivateChannel(intent)
        enableEdgeToEdge()
        val graph = (application as RootApplication).graph
        val viewModel = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                RootViewModel(graph.settings, graph.connection) as T
        })[RootViewModel::class.java]
        setContent {
            RootUi(viewModel, graph)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeOpenPrivateChannel(intent)
    }

    /** 通知点击直达私密频道：标记给导航层消费（冷启动/热启动都走这里）。 */
    private fun consumeOpenPrivateChannel(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_PRIVATE_CHANNEL, false) == true) {
            PrivateChannelSession.openPrivateChannelRequested = true
            intent.removeExtra(EXTRA_OPEN_PRIVATE_CHANNEL)
        }
    }
}
