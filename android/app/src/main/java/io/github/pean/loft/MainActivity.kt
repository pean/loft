package io.github.pean.loft

import android.Manifest
import android.accounts.Account
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        vm.incoming(intent)
    }

    override fun onStart() {
        super.onStart()
        // You are here: what loft said about new mail is out of date.
        getSystemService(NotificationManager::class.java).cancelAll()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A restart (turning the phone, Android ending the app) brings the same intent back: it was handled the first time.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) vm.incoming(intent)
        scheduleMailChecks(this)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        setContent {
            LoftTheme {
                // Poll while the app is on screen: now, then every minute. Nothing runs in the background.
                val owner = LocalLifecycleOwner.current
                LaunchedEffect(owner) {
                    owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        while (true) {
                            vm.mailboxes.refresh()
                            delay(60_000)
                        }
                    }
                }
                // Fetch conversations that aren't on the phone yet, so they open at once and offline.
                LaunchedEffect(owner) {
                    owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { vm.conversations.prefetch() }
                }
                // Android may end the app once it is off screen, so what you are writing is saved first.
                LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.composer.leaving() }
                AskToNotify(vm)
                val authorize = rememberAuthorize(vm)
                LoftApp(vm, onAddAccount = { authorize(null) }, onSignIn = { authorize(it) })
            }
        }
    }
}

/**
 * Opens Google's account picker and consent for gmail.modify, or the consent alone for the account given, to sign it
 * in again. The approved token goes to the view model.
 */
@Composable
private fun rememberAuthorize(vm: MainViewModel): (String?) -> Unit {
    val context = LocalContext.current
    fun done(result: AuthorizationResult) {
        val token = result.accessToken
        if (token == null) vm.message.value = "Google did not return access" else vm.authorized(token)
    }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { activityResult ->
            val intent = activityResult.data
            if (intent == null) {
                // Backing out and a signing key Google doesn't know can both end here, without a reason.
                vm.message.value = "No account added. If you picked one, Google may not know this build's signing key."
                return@rememberLauncherForActivityResult
            }
            try {
                done(Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(intent))
            } catch (e: Exception) {
                vm.message.value = "Could not add the account: ${e.message}"
            }
        }
    return { signIn ->
        // Without the prompt, Google hands back the account it approved last and a second one can't be added.
        val request =
            AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope(GMAIL_MODIFY)))
                .apply {
                    if (signIn == null) setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
                    else setAccount(Account(signIn, "com.google"))
                }
                .build()
        Identity.getAuthorizationClient(context)
            .authorize(request)
            .addOnSuccessListener { result ->
                val pending = result.pendingIntent
                if (result.hasResolution() && pending != null) {
                    launcher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                } else {
                    done(result)
                }
            }
            .addOnFailureListener { vm.message.value = "Could not add the account: ${it.message}" }
    }
}

/** Asks once there is an account to tell you about, and for as long as Android lets loft ask. */
@Composable
private fun AskToNotify(vm: MainViewModel) {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val signedIn = vm.mailboxes.state.collectAsStateWithLifecycle().value.accounts.isNotEmpty()
    LaunchedEffect(signedIn) {
        val granted = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (signedIn && !granted) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
