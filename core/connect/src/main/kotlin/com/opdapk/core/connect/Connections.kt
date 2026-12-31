package com.opdapk.core.connect

import com.opdapk.core.connect.publish.Publisher
import com.opdapk.core.model.long
import com.opdapk.core.model.obj
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import java.io.File
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/** What a sign-in needs from the screen while it runs. */
interface SignInSteps {
    /** Opens the service's own page in the browser. */
    suspend fun open(page: String)

    /** Shows a [code] the person types on [page]. */
    suspend fun code(code: String, page: String)
}

/** Every service this app is connected to: signing in and out, tokens that are still good, and what to do with them. */
class Connections(
    /** What the pages and services call this app. */
    val appName: String,
    folder: File,
    sealer: Sealer,
    /** Null on a phone that cannot run GitHub's tool; a pasted token works everywhere. */
    val gh: GhTool? = null,
    /** Registrations that came with this build, which spare the person making their own. */
    private val builtIn: Map<Registration, AppClient> = emptyMap(),
    private val http: OkHttpClient = serviceClient(),
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    private val vault = Vault(File(folder, "connections.sealed"), sealer)
    private val renewing = Mutex()

    /** Null until the sign-ins have been read once. */
    val state: StateFlow<Connected?> = vault.state
    val github = GitHub(http) { fresh(Service.GITHUB).secret("token") }
    val drive = Drive(http) { fresh(Service.DRIVE).secret("token") }
    val publisher = Publisher(File(folder, "posts.sealed"), sealer, http, ::fresh, now)

    suspend fun load(): Connected = vault.load()

    /** The registration a sign-in would use: the person's own before the one that came with the app. */
    fun client(registration: Registration): AppClient? = state.value?.client(registration) ?: builtIn[registration]?.takeIf { it.id.isNotBlank() }

    suspend fun saveClient(registration: Registration, client: AppClient?) = vault.save(registration, client)

    /** Signs in to [service] with what was [typed]. Nothing is kept unless the service accepted it. */
    suspend fun signIn(service: Service, typed: Map<String, String>, steps: SignInSteps): Account {
        load()
        val fields = typed.mapValues { it.value.trim() }
        service.fields.firstOrNull { !it.optional && fields[it.key].isNullOrEmpty() }?.let { throw invalid("Enter “${it.label}”.") }
        val account = when (service) {
            Service.GITHUB -> github(fields["token"].orEmpty(), steps)
            Service.DRIVE -> google(OAuth.DRIVE, steps) { token -> Drive(http) { token }.owner() }
            Service.YOUTUBE -> google(OAuth.YOUTUBE, steps, ::youTubeChannel)
            Service.X -> browser(OAuth.X, need(Registration.X), steps) { token ->
                "@" + caller(service, token).json("GET", "https://api.x.com/2/users/me", "the look at your account", bearer(token)).obj("data")?.string("username").orEmpty()
            }
            Service.TIKTOK -> browser(OAuth.TIKTOK, need(Registration.TIKTOK), steps) { token ->
                val url = "https://open.tiktokapis.com/v2/user/info/?fields=open_id,display_name"
                caller(service, token).json("GET", url, "the look at your account", bearer(token)).obj("data")?.obj("user")?.string("display_name") ?: service.label
            }
            Service.MASTODON -> mastodon(server(fields["target"].orEmpty()), steps)
            Service.VIMEO -> vimeo(fields.getValue("token"))
            Service.LINKEDIN -> linkedIn(fields.getValue("token"), fields["target"].orEmpty())
            Service.BLUESKY -> bluesky(fields.getValue("target").removePrefix("@"), fields.getValue("token"))
            Service.TELEGRAM -> telegram(fields.getValue("token"), fields.getValue("target"))
            Service.DAILYMOTION -> dailymotion(Account(fields.getValue("target"), mapOf("secret" to fields.getValue("secret")), mapOf("key" to fields.getValue("key"), "target" to fields.getValue("target"))))
            Service.PEERTUBE -> peerTube(server(fields.getValue("server")), fields)
            Service.INSTAGRAM, Service.FACEBOOK -> meta(service, fields)
        }
        vault.save(service, account)
        return account
    }

    /** Takes the access back where the service has a way for that, and forgets it here in any case. */
    suspend fun signOut(service: Service) {
        val account = load().account(service) ?: return
        val token = account.secret("refresh").ifEmpty { account.secret("token") }
        // Google takes back everything an app was given at once, so Drive and YouTube only go together.
        val shared = service.registration == Registration.GOOGLE && load().services.any { it != service && it.registration == Registration.GOOGLE }
        if (!shared) withTimeoutOrNull(8_000) {
            try {
                oauth(service, account)?.revoke(token)
            } catch (_: ServiceException) {
                // The service cannot be reached or knows the token no longer; it is deleted here all the same.
            }
        }
        vault.remove(service)
    }

    /** The account with a token that works for at least the next minutes. */
    suspend fun fresh(service: Service): Account {
        val account = load().account(service) ?: throw ServiceException(Problem.SIGNED_OUT, "Connect ${service.label} first, under Connections.")
        if (!runsOut(account)) return account
        // Some services give a new renewal key each time, so one that was handed out is kept even if the screen closes.
        return renewing.withLock {
            withContext(NonCancellable) {
                val current = load().account(service) ?: account
                if (runsOut(current)) renewed(service, current).also { vault.save(service, it) } else current
            }
        }
    }

    private fun runsOut(account: Account) = account.expiresAt != null && account.expiresAt - now() < MARGIN

    private suspend fun renewed(service: Service, account: Account): Account = try {
        when (service) {
            Service.GITHUB -> {
                val login = gh?.renew(account.secret("hosts")) ?: throw ended(service)
                account.with(mapOf("token" to login.token, "hosts" to login.hosts.orEmpty()), expiresAt = login.expiresAt)
            }
            Service.DAILYMOTION -> dailymotion(account)
            Service.PEERTUBE -> peerTubeToken(account, form("client_id" to account.detail("client"), "client_secret" to account.secret("client"), "grant_type" to "refresh_token", "refresh_token" to account.secret("refresh")), emptyMap())
            else -> {
                val refresh = account.secret("refresh")
                val oauth = oauth(service, account)
                if (oauth == null || refresh.isEmpty()) throw ended(service)
                val tokens = oauth.renew(refresh)
                account.with(mapOf("token" to tokens.access, "refresh" to (tokens.refresh ?: refresh)), expiresAt = tokens.expiresAt)
            }
        }
    } catch (e: ServiceException) {
        throw if (e.status == 400 || e.status == 401) ended(service) else e
    }

    private fun ended(service: Service) = ServiceException(Problem.SIGNED_OUT, "The sign-in to ${service.label} has ended. Sign in again, under Connections.")

    private fun oauth(service: Service, account: Account): OAuth? {
        val plan = when (service) {
            Service.DRIVE -> OAuth.DRIVE
            Service.YOUTUBE -> OAuth.YOUTUBE
            Service.X -> OAuth.X
            Service.TIKTOK -> OAuth.TIKTOK
            Service.MASTODON -> OAuth.mastodon(account.detail("server"))
            else -> return null
        }
        // The registration of the sign-in itself: another one typed in later does not fit its tokens.
        val client = AppClient(account.detail("client"), account.secret("client"))
        return OAuth(http, plan, client, now)
    }

    private fun need(registration: Registration): AppClient =
        client(registration) ?: throw invalid("${registration.label} needs an app registration of yours first.")

    private fun caller(service: Service, vararg secrets: String) = Caller(http, service.label) { secrets.toList() }

    private suspend fun browser(plan: OAuthPlan, client: AppClient, steps: SignInSteps, details: Map<String, String> = emptyMap(), who: suspend (String) -> String): Account {
        val tokens = OAuth(http, plan, client, now).signIn(appName, steps::open)
        val given = tokens.scope?.split(' ', ',')?.filter { it.isNotBlank() }
        // Google and TikTok let people untick single permissions.
        if (given != null && plan.scopes.any { it !in given && it != "offline.access" }) {
            throw ServiceException(Problem.SIGNED_OUT, "${plan.name} did not get every permission it needs. Sign in again and leave everything ticked.")
        }
        val account = Account("", mapOf("token" to tokens.access, "refresh" to tokens.refresh.orEmpty(), "client" to client.secret), details + ("client" to client.id), tokens.expiresAt)
        return account.with(label = who(tokens.access))
    }

    private suspend fun google(plan: OAuthPlan, steps: SignInSteps, who: suspend (String) -> String) = browser(plan, need(Registration.GOOGLE), steps, who = who)

    private suspend fun youTubeChannel(token: String): String =
        caller(Service.YOUTUBE, token).json("GET", "https://www.googleapis.com/youtube/v3/channels?part=snippet&mine=true", "the look at your channel", bearer(token))
            .objects("items").firstOrNull()?.obj("snippet")?.string("title")
            ?: throw invalid("This Google account has no YouTube channel. Make one on YouTube, or sign in with another account.")

    private suspend fun github(typed: String, steps: SignInSteps): Account {
        val login = if (typed.isNotEmpty()) {
            GhLogin(typed, null, null)
        } else {
            val tool = gh ?: throw invalid("Enter a token. This phone cannot run GitHub's own tool.")
            tool.signIn(steps::code)
        }
        val name = GitHub(http) { login.token }.login()
        return Account(name, mapOf("token" to login.token, "hosts" to login.hosts.orEmpty()), expiresAt = login.expiresAt)
    }

    private suspend fun mastodon(server: String, steps: SignInSteps): Account {
        val service = Service.MASTODON
        val plan = OAuth.mastodon(server)
        val made = caller(service).json("POST", "$server/api/v1/apps", "the first contact", body = buildJsonObject {
            put("client_name", appName)
            put("redirect_uris", OAuth.FIXED_REDIRECT)
            put("scopes", plan.scopes.joinToString(" "))
        })
        val client = AppClient(made.string("client_id").orEmpty(), made.string("client_secret").orEmpty())
        return browser(plan, client, steps, mapOf("server" to server)) { token ->
            val name = caller(service, token).json("GET", "$server/api/v1/accounts/verify_credentials", "the look at your account", bearer(token)).string("username").orEmpty()
            "@$name@${server.removePrefix("https://")}"
        }
    }

    private suspend fun vimeo(token: String): Account {
        val api = caller(Service.VIMEO, token)
        val auth = mapOf("Authorization" to "bearer $token", "Accept" to "application/vnd.vimeo.*+json;version=3.4")
        val scopes = api.json("GET", "https://api.vimeo.com/oauth/verify", "the check of the token", auth).string("scope")?.split(' ')
        val missing = listOf("upload", "edit").filter { scopes != null && it !in scopes }
        if (missing.isNotEmpty()) throw invalid("The token has no permission to ${missing.joinToString(" and to ")}. Make a new one with the scopes public, private, upload and edit.")
        val name = api.json("GET", "https://api.vimeo.com/me?fields=name", "the look at your account", auth).string("name")
        return Account(name ?: "Vimeo", mapOf("token" to token))
    }

    private suspend fun linkedIn(token: String, typed: String): Account {
        if (typed.isNotEmpty() && !Regex("urn:li:(person|organization):[A-Za-z0-9_-]+").matches(typed)) throw invalid("“Post as” looks like urn:li:organization:12345. Leave it empty to post as yourself.")
        val api = caller(Service.LINKEDIN, token)
        val me = api.json("GET", "https://api.linkedin.com/v2/userinfo", "the look at your account", bearer(token), ok = { it in 200..299 || (typed.isNotEmpty() && it == 403) })
        val target = typed.ifEmpty { "urn:li:person:" + (me.string("sub") ?: throw invalid("The token does not say who you are. Make it with the scopes openid and profile too.")) }
        return Account(if (typed.isEmpty()) me.string("name") ?: "LinkedIn" else typed, mapOf("token" to token), mapOf("target" to target))
    }

    private suspend fun bluesky(handle: String, password: String): Account {
        if (!Regex("did:[a-z]+:[A-Za-z0-9._:%-]+|[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+").matches(handle)) throw invalid("Write your handle in full, such as name.bsky.social.")
        val session = caller(Service.BLUESKY, password).json("POST", "https://bsky.social/xrpc/com.atproto.server.createSession", "the sign-in", body = buildJsonObject {
            put("identifier", handle)
            put("password", password)
        })
        return Account("@" + (session.string("handle") ?: handle), mapOf("token" to password), mapOf("target" to handle))
    }

    private suspend fun telegram(token: String, chat: String): Account {
        if (!Regex("\\d+:[A-Za-z0-9_-]+").matches(token)) throw invalid("A bot token looks like 123456789:ABC…. Copy it from @BotFather.")
        if (!Regex("@[A-Za-z0-9_]{4,}|-?\\d+").matches(chat)) throw invalid("Write the channel as @name, or the chat as its number.")
        val api = caller(Service.TELEGRAM, token)
        api.json("GET", "https://api.telegram.org/bot$token/getMe", "the sign-in")
        val found = api.json("GET", address("https://api.telegram.org/bot$token/getChat", "chat_id" to chat), "the look for the chat").obj("result")
        return Account(found?.string("title") ?: chat, mapOf("token" to token), mapOf("target" to chat))
    }

    /** An API key of Dailymotion's gives tokens that last half an hour. */
    private suspend fun dailymotion(account: Account): Account {
        val body = form("grant_type" to "client_credentials", "client_id" to account.detail("key"), "client_secret" to account.secret("secret"), "scope" to "video.manage")
        val answer = caller(Service.DAILYMOTION, account.secret("secret")).call("POST", "https://oauth2.dailymotion.com/v2/token", "the sign-in", body = body).json()
        val token = answer.string("access_token") ?: throw ServiceException(Problem.SIGNED_OUT, "Dailymotion did not accept the API key.")
        return account.with(mapOf("token" to token), expiresAt = now() + (answer.long("expires_in") ?: 1800) * 1000)
    }

    private suspend fun peerTube(server: String, fields: Map<String, String>): Account {
        val api = caller(Service.PEERTUBE, fields.getValue("password"))
        val client = api.json("GET", "$server/api/v1/oauth-clients/local", "the first contact")
        val id = client.string("client_id").orEmpty()
        val secret = client.string("client_secret").orEmpty()
        val body = form(
            "client_id" to id, "client_secret" to secret, "grant_type" to "password", "response_type" to "code",
            "username" to fields.getValue("user"), "password" to fields.getValue("password"),
        )
        val code = fields["code"].orEmpty()
        val account = peerTubeToken(Account("", mapOf("client" to secret), mapOf("server" to server, "client" to id)), body, if (code.isEmpty()) emptyMap() else mapOf("x-peertube-otp" to code))
        val token = account.secret("token")
        val channels = caller(Service.PEERTUBE, token).json("GET", "$server/api/v1/users/me", "the look at your account", bearer(token)).objects("videoChannels")
        val wanted = fields["target"].orEmpty()
        val channel = channels.firstOrNull { wanted.isEmpty() || wanted.equals(it.string("name"), true) || wanted.equals(it.string("displayName"), true) }
            ?: throw invalid(if (channels.isEmpty()) "This account has no channel on that server." else "There is no channel called $wanted. Yours are: ${channels.joinToString(", ") { it.string("name").orEmpty() }}.")
        return account.with(details = mapOf("channel" to "${channel.long("id")}"), label = "${channel.string("displayName")} on ${server.removePrefix("https://")}")
    }

    private suspend fun peerTubeToken(account: Account, body: okhttp3.RequestBody, headers: Map<String, String>): Account {
        val api = caller(Service.PEERTUBE, account.secret("client"), account.secret("refresh"))
        val answer = api.call("POST", "${account.detail("server")}/api/v1/users/token", "the sign-in", headers, body).json()
        val token = answer.string("access_token") ?: throw ServiceException(Problem.SIGNED_OUT, "PeerTube did not accept the sign-in.")
        return account.with(mapOf("token" to token, "refresh" to answer.string("refresh_token").orEmpty()), expiresAt = now() + (answer.long("expires_in") ?: 3600) * 1000)
    }

    /**
     * Meta hands out a token of the person, which soon runs out. With the app's ID and secret it lasts, and
     * the tokens of the person's Pages that come from such a one last until they are withdrawn.
     */
    private suspend fun meta(service: Service, fields: Map<String, String>): Account {
        val graph = "https://graph.facebook.com/v27.0"
        val typed = fields.getValue("token")
        val secret = fields["app_secret"].orEmpty()
        val api = caller(service, typed, secret)
        val token = if (fields["app_id"].isNullOrEmpty() || secret.isEmpty()) typed else api.json(
            "GET", address("$graph/oauth/access_token", "grant_type" to "fb_exchange_token", "client_id" to fields["app_id"], "client_secret" to secret, "fb_exchange_token" to typed), "the longer sign-in",
        ).string("access_token") ?: typed
        val pages = Caller(http, service.label) { listOf(typed, secret, token) }
            .json("GET", address("$graph/me/accounts", "fields" to "id,name,access_token,instagram_business_account{id,username}", "limit" to "100"), "the look at your Pages", bearer(token)).objects("data")
        val wanted = fields["target"].orEmpty()
        if (service == Service.FACEBOOK) {
            val page = pages.firstOrNull { wanted.isEmpty() || it.string("id") == wanted } ?: throw invalid(if (pages.isEmpty()) "This token reaches no Facebook Page. Choose your Page when you make the token." else "You manage no Page with the ID $wanted.")
            return Account(page.string("name") ?: "Facebook Page", mapOf("token" to (page.string("access_token") ?: token)), mapOf("target" to page.string("id").orEmpty()))
        }
        val page = pages.firstOrNull { val id = it.obj("instagram_business_account")?.string("id"); id != null && (wanted.isEmpty() || id == wanted) }
            ?: throw invalid("No Instagram professional account belongs to the Pages this token reaches. Connect the account to a Page in Instagram, and choose that Page when you make the token.")
        val instagram = page.obj("instagram_business_account")
        return Account(instagram?.string("username")?.let { "@$it" } ?: "Instagram", mapOf("token" to (page.string("access_token") ?: token)), mapOf("target" to instagram?.string("id").orEmpty()))
    }

    private companion object {
        const val MARGIN = 5 * 60_000L

        /** `https://name` of a server typed with or without the scheme. */
        fun server(typed: String): String {
            val url = (if ("://" in typed) typed else "https://$typed").toHttpUrlOrNull()
            if (url == null || !url.isHttps || '.' !in url.host || url.encodedPath != "/") throw invalid("Write your server's address like mastodon.social, without anything after it.")
            return "https://${url.host}" + if (url.port == 443) "" else ":${url.port}"
        }
    }
}
