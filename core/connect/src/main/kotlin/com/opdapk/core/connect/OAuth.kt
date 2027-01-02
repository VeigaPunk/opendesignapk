package com.opdapk.core.connect

import com.opdapk.core.model.long
import com.opdapk.core.model.string
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient

/** Where and how a service signs people in with OAuth 2.0 in the browser. */
class OAuthPlan(
    val name: String,
    val authorize: String,
    val token: String,
    val revoke: String?,
    val scopes: List<String>,
    val separator: String = " ",
    /** What the service calls the client ID; TikTok says `client_key`. */
    val clientKey: String = "client_id",
    /** TikTok wants the PKCE challenge in hex where the standard says Base64. */
    val hexChallenge: Boolean = false,
    /** A secret goes into the Authorization header instead of the form. */
    val basic: Boolean = false,
    /** The service compares the redirect address letter by letter, so the port cannot change. */
    val fixedPort: Boolean = false,
    val extra: List<Pair<String, String>> = emptyList(),
)

/** What a sign-in or a renewal gave. */
class Tokens(val access: String, val refresh: String?, val expiresAt: Long?, val scope: String?, val answer: JsonObject)

/**
 * Signs in on the service's own page in the browser. The answer comes back to an address on this phone
 * that only listens for as long as the sign-in lasts, and is useless to another app without the secret
 * this one keeps to itself (PKCE).
 */
class OAuth(private val client: OkHttpClient, private val plan: OAuthPlan, private val app: AppClient, private val clock: () -> Long) {
    private val caller = Caller(client, plan.name) { listOf(app.secret) }

    suspend fun signIn(appName: String, open: suspend (String) -> Unit): Tokens = Loopback.open(if (plan.fixedPort) FIXED_PORT else 0).use { receiver ->
        val redirect = "http://127.0.0.1:${receiver.port}$REDIRECT_PATH"
        val verifier = random(48)
        val state = random(24)
        val answer = try {
            withTimeout(PATIENCE) {
                val answer = async { receiver.await(REDIRECT_PATH, state, appName) }
                open(pageAddress(redirect, state, verifier))
                answer.await()
            }
        } catch (_: TimeoutCancellationException) {
            throw ServiceException(Problem.SIGNED_OUT, "The sign-in to ${plan.name} was not finished in time. Try again.")
        }
        val code = answer["code"]
        if (code.isNullOrBlank()) {
            val reason = answer["error_description"] ?: answer["error"]
            throw ServiceException(
                Problem.SIGNED_OUT,
                if (reason == null || reason == "access_denied") "${plan.name} was not connected, because access was not allowed." else "${plan.name} did not finish the sign-in: ${caller.clean(reason)}",
            )
        }
        read(caller.call("POST", plan.token, "the sign-in", headers(), form("grant_type" to "authorization_code", "code" to code, "redirect_uri" to redirect, "code_verifier" to verifier, *identity())))
    }

    fun pageAddress(redirect: String, state: String, verifier: String): String = address(
        plan.authorize, plan.clientKey to app.id, "response_type" to "code", "redirect_uri" to redirect,
        "scope" to plan.scopes.joinToString(plan.separator), "state" to state,
        "code_challenge" to challenge(verifier, plan.hexChallenge), "code_challenge_method" to "S256", *plan.extra.toTypedArray(),
    )

    suspend fun renew(refresh: String): Tokens =
        read(caller.call("POST", plan.token, "the renewal of the sign-in", headers(), form("grant_type" to "refresh_token", "refresh_token" to refresh, *identity())))

    /** Takes the access back at the service. The app forgets it either way. */
    suspend fun revoke(token: String) {
        val address = plan.revoke ?: return
        caller.call("POST", address, "the sign-out", headers(), form("token" to token, *identity()))
    }

    private fun identity(): Array<Pair<String, String?>> =
        arrayOf(plan.clientKey to app.id, "client_secret" to app.secret.takeIf { it.isNotBlank() && !plan.basic })

    private fun headers(): Map<String, String> =
        if (plan.basic && app.secret.isNotBlank()) mapOf("Authorization" to "Basic " + Base64.getEncoder().encodeToString("${app.id}:${app.secret}".encodeToByteArray())) else emptyMap()

    private fun read(reply: Reply): Tokens {
        val body = reply.json()
        val access = body.string("access_token")
        // TikTok answers 200 also when it refuses.
        if (access.isNullOrBlank()) throw ServiceException(Problem.SIGNED_OUT, caller.refusal(reply, "the sign-in").message)
        return Tokens(access, body.string("refresh_token"), body.long("expires_in")?.let { clock() + it * 1000 }, body.string("scope"), body)
    }

    companion object {
        const val FIXED_PORT = 41417
        const val REDIRECT_PATH = "/callback"
        const val FIXED_REDIRECT = "http://127.0.0.1:41417/callback"
        private const val PATIENCE = 10 * 60_000L

        internal fun random(bytes: Int): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(bytes).also { SecureRandom().nextBytes(it) })

        internal fun challenge(verifier: String, hex: Boolean): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(verifier.encodeToByteArray())
            return if (hex) hexOf(digest) else Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }

        val DRIVE = OAuthPlan(
            "Google", "https://accounts.google.com/o/oauth2/v2/auth", "https://oauth2.googleapis.com/token", "https://oauth2.googleapis.com/revoke",
            listOf("https://www.googleapis.com/auth/drive.readonly", "https://www.googleapis.com/auth/drive.file"),
            extra = listOf("access_type" to "offline", "prompt" to "consent"),
        )
        val YOUTUBE = OAuthPlan(
            "Google", DRIVE.authorize, DRIVE.token, DRIVE.revoke,
            listOf("https://www.googleapis.com/auth/youtube.upload", "https://www.googleapis.com/auth/youtube.readonly"), extra = DRIVE.extra,
        )
        val X = OAuthPlan(
            "X", "https://x.com/i/oauth2/authorize", "https://api.x.com/2/oauth2/token", "https://api.x.com/2/oauth2/revoke",
            listOf("tweet.read", "tweet.write", "users.read", "media.write", "offline.access"), basic = true, fixedPort = true,
        )
        val TIKTOK = OAuthPlan(
            "TikTok", "https://www.tiktok.com/v2/auth/authorize/", "https://open.tiktokapis.com/v2/oauth/token/", "https://open.tiktokapis.com/v2/oauth/revoke/",
            listOf("user.info.basic", "video.upload", "video.publish"), separator = ",", clientKey = "client_key", hexChallenge = true, fixedPort = true,
        )

        fun mastodon(server: String) = OAuthPlan(
            "Mastodon", "$server/oauth/authorize", "$server/oauth/token", "$server/oauth/revoke", listOf("read:accounts", "write:media", "write:statuses"),
            fixedPort = true,
        )
    }
}

internal fun hexOf(bytes: ByteArray): String = bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
