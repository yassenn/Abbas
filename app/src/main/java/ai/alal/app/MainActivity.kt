package ai.alal.app

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import ai.alal.app.agent.AgentNotifications
import ai.alal.app.ui.ChatScreen
import ai.alal.app.ui.theme.GemmaAndroidAppTheme
import ai.alal.app.viewmodel.ChatViewModel
import ai.alal.app.viewmodel.ChatViewModelFactory

class MainActivity : FragmentActivity() {
    /** The run a tapped scheduled-task notification asks for (-1 = just open Agent Tasks). */
    private val openAgentTask = mutableStateOf<Long?>(null)

    private fun readAgentTask(intent: Intent?) {
        if (intent?.hasExtra(AgentNotifications.EXTRA_OPEN_TASK) == true) {
            openAgentTask.value = intent.getLongExtra(AgentNotifications.EXTRA_OPEN_TASK, -1)
            intent.removeExtra(AgentNotifications.EXTRA_OPEN_TASK)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readAgentTask(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) readAgentTask(intent)

        // Keep chat content and knowledge snippets out of screenshots and the
        // Recents thumbnail (L-02).
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        enableEdgeToEdge()
        setContent {
            GemmaAndroidAppTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val chatViewModel: ChatViewModel = viewModel(
                        factory = ChatViewModelFactory(applicationContext)
                    )
                    ChatScreen(
                        viewModel = chatViewModel,
                        openAgentTask = openAgentTask.value,
                        onAgentTaskOpened = { openAgentTask.value = null }
                    )
                }
            }
        }
    }
}
