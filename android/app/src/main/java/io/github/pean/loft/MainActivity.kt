package io.github.pean.loft

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import kotlin.concurrent.thread

private const val GMAIL_MODIFY = "https://www.googleapis.com/auth/gmail.modify"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { LoftTheme { SignInSpike() } }
    }
}

@Composable
fun LoftTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scheme =
        if (isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    MaterialTheme(colorScheme = scheme, content = content)
}

/**
 * Throwaway sign-in spike: checks that an unverified Android OAuth client can be
 * granted gmail.modify, and that the token works against the Gmail API.
 */
@Composable
fun SignInSpike() {
    val context = LocalContext.current
    var status by remember { mutableStateOf("Not signed in.") }

    fun onAuthorized(result: AuthorizationResult) {
        val token = result.accessToken
        if (token == null) {
            status = "Authorized, but no access token came back."
            return
        }
        status = "Got a token for ${result.grantedScopes}. Asking Gmail…"
        thread {
            val text =
                try {
                    val request =
                        Request.Builder()
                            .url("https://gmail.googleapis.com/gmail/v1/users/me/profile")
                            .header("Authorization", "Bearer $token")
                            .build()
                    OkHttpClient().newCall(request).execute().use { response ->
                        val body = response.body.string()
                        if (response.isSuccessful) {
                            val json = JSONObject(body)
                            "PASS: ${json.getString("emailAddress")} has ${json.getInt("messagesTotal")} messages."
                        } else {
                            "FAIL: Gmail answered ${response.code}: $body"
                        }
                    }
                } catch (e: Exception) {
                    "FAIL: ${e.message}"
                }
            status = text
        }
    }

    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { activityResult ->
            try {
                val intent: Intent = activityResult.data ?: run {
                    status = "Cancelled."
                    return@rememberLauncherForActivityResult
                }
                onAuthorized(Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(intent))
            } catch (e: Exception) {
                status = "FAIL: ${e.message}"
            }
        }

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("loft sign-in spike", style = MaterialTheme.typography.headlineMedium)
            Text("Asks Google for gmail.modify, then reads your Gmail profile.")
            Button(
                onClick = {
                    val request =
                        AuthorizationRequest.builder()
                            .setRequestedScopes(listOf(Scope(GMAIL_MODIFY)))
                            .build()
                    Identity.getAuthorizationClient(context)
                        .authorize(request)
                        .addOnSuccessListener { result ->
                            val pending = result.pendingIntent
                            if (result.hasResolution() && pending != null) {
                                launcher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                            } else {
                                onAuthorized(result)
                            }
                        }
                        .addOnFailureListener { status = "FAIL: ${it.message}" }
                }
            ) {
                Text("Add account")
            }
            Text(status)
        }
    }
}
