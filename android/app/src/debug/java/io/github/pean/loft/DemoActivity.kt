package io.github.pean.loft

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.json.JSONObject

/** Shows a conversation from fixtures/ without an account, for screenshots of made-up mail. Debug builds only. */
class DemoActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        val name = if (intent.getStringExtra("thread") == "newsletter") "newsletter" else "planning"
        val json = assets.open("$name.json").bufferedReader().readText()
        val row = parseThread("me@acme.example", json)
        val messages = parseMessages("me@acme.example", JSONObject(json))
        setContent {
            LoftTheme {
                var imagesOn by remember { mutableStateOf(emptySet<String>()) }
                ConversationScreen(
                    row = row,
                    account = AccountRow("me@acme.example", "Acme", 0, 0),
                    place = "1 of 7",
                    conversation = Conversation(messages),
                    imagesOn = imagesOn,
                    snackbar = remember { SnackbarHostState() },
                    onBack = ::finish,
                    onRetry = {},
                    onImages = { sender, on -> imagesOn = if (on) imagesOn + sender else imagesOn - sender },
                    onLink = {},
                    onAttachment = {},
                    onSave = {},
                    onArchive = {},
                    onDelete = {},
                    onMove = {},
                    onStar = {},
                    onSnooze = {},
                    onUnread = {},
                    onReply = {},
                    onForward = {},
                )
            }
        }
    }
}
