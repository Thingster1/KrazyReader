package krazy.books.reader.services.sync

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

object OAuthBridge {
    private val client = OkHttpClient()
    private val prefsName = "krazy_oauth"
    private val _token = MutableStateFlow<String?>(null)
    val token: StateFlow<String?> = _token.asStateFlow()

    fun startGoogle(context: Context, clientId: String) {
        if (clientId.isBlank() || clientId.startsWith("YOUR_")) {
            throw IllegalArgumentException("Configure GOOGLE_DRIVE_CLIENT_ID before starting Google sign-in.")
        }
        val verifier = newVerifier(context)
        val challenge = sha256(verifier)
        val state = newState(context)
        val url = Uri.parse("https://accounts.google.com/o/oauth2/v2/auth")
            .buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("redirect_uri", "krazyreader://oauth/google")
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", "https://www.googleapis.com/auth/drive.file")
            .appendQueryParameter("prompt", "select_account")
            .appendQueryParameter("access_type", "offline")
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("state", state)
            .build()
        context.startActivity(Intent(Intent.ACTION_VIEW, url))
    }

    fun startMicrosoft(context: Context, clientId: String) {
        if (clientId.isBlank() || clientId.startsWith("YOUR_")) {
            throw IllegalArgumentException("Configure MICROSOFT_GRAPH_CLIENT_ID before starting Microsoft sign-in.")
        }
        val verifier = newVerifier(context)
        val challenge = sha256(verifier)
        val state = newState(context)
        val url = Uri.parse("https://login.microsoftonline.com/common/oauth2/v2.0/authorize")
            .buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("redirect_uri", "krazyreader://oauth/microsoft")
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", "openid profile offline_access Files.ReadWrite.OneNote")
            .appendQueryParameter("prompt", "select_account")
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("state", state)
            .build()
        context.startActivity(Intent(Intent.ACTION_VIEW, url))
    }

    suspend fun handleCallback(context: Context, uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            val state = uri.getQueryParameter("state").orEmpty()
            val savedState = prefs.getString("oauth_state", null).orEmpty()
            require(state.isNotBlank() && state == savedState) { "OAuth state validation failed." }
            val code = uri.getQueryParameter("code")
                ?: throw IllegalArgumentException(uri.getQueryParameter("error_description")
                    ?: "OAuth sign-in did not return an authorization code.")
            val verifier = prefs.getString("oauth_verifier", null)
                ?: throw IllegalStateException("OAuth verifier was not retained.")
            val provider = uri.host
            val (clientId, tokenUrl, redirectUri) = when (provider) {
                "google" -> Triple(
                    context.packageNameAndConfig("GOOGLE_DRIVE_CLIENT_ID"),
                    "https://oauth2.googleapis.com/token",
                    "krazyreader://oauth/google"
                )
                "microsoft" -> Triple(
                    context.packageNameAndConfig("MICROSOFT_GRAPH_CLIENT_ID"),
                    "https://login.microsoftonline.com/common/oauth2/v2.0/token",
                    "krazyreader://oauth/microsoft"
                )
                else -> throw IllegalArgumentException("Unknown OAuth provider.")
            }
            require(clientId.isNotBlank() && !clientId.startsWith("YOUR_")) {
                "OAuth client ID is not configured."
            }
            val form = FormBody.Builder()
                .add("client_id", clientId)
                .add("code", code)
                .add("code_verifier", verifier)
                .add("grant_type", "authorization_code")
                .add("redirect_uri", redirectUri)
                .build()
            val request = Request.Builder().url(tokenUrl).post(form).build()
            client.newCall(request).execute().use { response ->
                val jsonText = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw IllegalArgumentException("OAuth token exchange failed: $jsonText")
                val accessToken = JSONObject(jsonText).optString("access_token")
                require(accessToken.isNotBlank()) { "OAuth token exchange returned no access token." }
                prefs.edit().putString("access_token", accessToken).remove("oauth_verifier").remove("oauth_state").apply()
                _token.value = accessToken
                accessToken
            }
        }
    }

    fun cachedToken(context: Context): String? =
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).getString("access_token", null)

    private fun newVerifier(context: Context): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val verifier = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .edit().putString("oauth_verifier", verifier).apply()
        return verifier
    }

    private fun newState(context: Context): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        val state = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .edit().putString("oauth_state", state).apply()
        return state
    }

    private fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun Context.packageNameAndConfig(name: String): String =
        try {
            val buildConfig = Class.forName("$packageName.BuildConfig")
            buildConfig.getField(name).get(null) as? String ?: ""
        } catch (_: Throwable) {
            ""
        }
}
