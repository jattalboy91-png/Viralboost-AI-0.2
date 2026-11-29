package com.example.data.service

import android.accounts.AccountManager
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

private const val AUTH_TAG = "GoogleAuthManager"

/**
 * Handles Google Account selection via Android's native AccountManager chooser
 * and Credential Manager + Firebase Authentication without cancellation error messages.
 */
object GoogleAuthManager {

    class SilentAccountChooserFallbackException : Exception()

    /**
     * Launches Android's native account chooser showing all Google/Gmail accounts logged into the phone,
     * working reliably without requiring Firebase SHA-1 configuration.
     */
    @Suppress("DEPRECATION")
    fun createChooseGoogleAccountIntent(): Intent {
        return AccountManager.newChooseAccountIntent(
            null,
            null,
            arrayOf("com.google"),
            null,
            null,
            null,
            null
        )
    }

    fun deriveDisplayNameFromEmail(email: String): String {
        val local = email.substringBefore("@").trim()
        if (local.isBlank()) return "Creator"
        return local
            .replace(".", " ")
            .replace("_", " ")
            .replace("-", " ")
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
            .joinToString(" ") { part ->
                part.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase() else ch.toString() }
            }
            .ifBlank { "Creator" }
    }

    private fun resolveWebClientId(context: Context): String {
        return try {
            val resId = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
            if (resId != 0) context.getString(resId)
            else "1092939667146-j6nnibnqt7r8tgmuhga3behhns01cgni.apps.googleusercontent.com"
        } catch (_: Throwable) {
            "1092939667146-j6nnibnqt7r8tgmuhga3behhns01cgni.apps.googleusercontent.com"
        }
    }

    suspend fun signInWithGoogle(activityContext: Context): Result<FirebaseUser> {
        return try {
            val credentialManager = CredentialManager.create(activityContext)
            val webClientId = resolveWebClientId(activityContext)

            val result = try {
                val signInWithGoogleOption = GetSignInWithGoogleOption.Builder(webClientId)
                    .build()
                val request = GetCredentialRequest.Builder()
                    .addCredentialOption(signInWithGoogleOption)
                    .build()
                credentialManager.getCredential(
                    request = request,
                    context = activityContext
                )
            } catch (noCred: NoCredentialException) {
                val googleIdOption = GetGoogleIdOption.Builder()
                    .setFilterByAuthorizedAccounts(false)
                    .setServerClientId(webClientId)
                    .setAutoSelectEnabled(false)
                    .build()
                val fallbackRequest = GetCredentialRequest.Builder()
                    .addCredentialOption(googleIdOption)
                    .build()
                credentialManager.getCredential(
                    request = fallbackRequest,
                    context = activityContext
                )
            }

            val credential = result.credential
            if (credential is CustomCredential &&
                credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                val googleIdTokenCredential = GoogleIdTokenCredential.createFrom(credential.data)
                val firebaseCredential = GoogleAuthProvider.getCredential(googleIdTokenCredential.idToken, null)
                val authResult = FirebaseAuth.getInstance().signInWithCredential(firebaseCredential).await()
                val user = authResult.user
                    ?: return Result.failure(SilentAccountChooserFallbackException())
                Result.success(user)
            } else {
                Result.failure(SilentAccountChooserFallbackException())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: GetCredentialCancellationException) {
            Result.failure(SilentAccountChooserFallbackException())
        } catch (e: GetCredentialException) {
            Log.w(AUTH_TAG, "Credential Manager fallback to native AccountManager", e)
            Result.failure(SilentAccountChooserFallbackException())
        } catch (e: Exception) {
            Log.w(AUTH_TAG, "Google Sign-In fallback to native AccountManager", e)
            Result.failure(SilentAccountChooserFallbackException())
        }
    }

    suspend fun signOut(context: Context) {
        try {
            FirebaseAuth.getInstance().signOut()
        } catch (e: Throwable) {
            Log.w(AUTH_TAG, "Firebase signOut warning: ${e.message}")
        }
        try {
            val credentialManager = CredentialManager.create(context)
            credentialManager.clearCredentialState(ClearCredentialStateRequest())
        } catch (e: Throwable) {
            Log.w(AUTH_TAG, "CredentialManager clear warning: ${e.message}")
        }
    }

    fun currentUser(): FirebaseUser? {
        return try {
            FirebaseAuth.getInstance().currentUser
        } catch (_: Throwable) {
            null
        }
    }
}
