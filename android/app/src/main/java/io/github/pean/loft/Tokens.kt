package io.github.pean.loft

import android.accounts.Account
import android.app.Application
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.Scope
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine

const val GMAIL_MODIFY = "https://www.googleapis.com/auth/gmail.modify"

class NeedsConsent(email: String) : Exception("$email needs access again")

/** Google's sign-in, as access tokens for Gmail. [testToken] stands in for it in tests. */
class Tokens(private val app: Application, private val testToken: ((String) -> String)? = null) {
    /** Accounts Google no longer lets loft read: they need signing in again. */
    val signedOut = MutableStateFlow<Set<String>>(emptySet())

    suspend fun get(email: String): String =
        try {
            ask(email).also { signedOut.value -= email }
        } catch (e: NeedsConsent) {
            signedOut.value += email
            throw e
        }

    /** The account was signed in again, or removed. */
    fun forget(email: String) {
        signedOut.value -= email
    }

    /** Takes loft's access to the account back. Gmail's cache is the caller's to delete. */
    fun revoke(email: String) {
        try {
            val request =
                RevokeAccessRequest.builder()
                    .setAccount(Account(email, "com.google"))
                    .setScopes(listOf(Scope(GMAIL_MODIFY)))
                    .build()
            Identity.getAuthorizationClient(app).revokeAccess(request)
        } catch (_: Exception) {
            // The cache is gone either way; the grant can be removed in Google's account settings.
        }
    }

    private suspend fun ask(email: String): String =
        testToken?.invoke(email) ?: suspendCancellableCoroutine { cont ->
            val request =
                AuthorizationRequest.builder()
                    .setRequestedScopes(listOf(Scope(GMAIL_MODIFY)))
                    .setAccount(Account(email, "com.google"))
                    .build()
            Identity.getAuthorizationClient(app)
                .authorize(request)
                .addOnSuccessListener { result ->
                    val token = result.accessToken
                    if (result.hasResolution() || token == null) cont.resumeWithException(NeedsConsent(email))
                    else cont.resume(token)
                }
                .addOnFailureListener { cont.resumeWithException(it) }
        }
}
