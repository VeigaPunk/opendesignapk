package com.opdapk.core.connect

/** One thing a sign-in form asks for. */
class Field(
    val key: String,
    val label: String,
    val hint: String = "",
    /** Hidden while typing, and never kept in the state Android saves for a screen. */
    val secret: Boolean = false,
    val optional: Boolean = false,
)

/** An app registration of the person's own, which some services want before anybody can sign in. */
enum class Registration(
    val id: String,
    val label: String,
    val clientLabel: String,
    val secretLabel: String?,
    val secretOptional: Boolean,
    val address: String,
    val steps: List<String>,
) {
    GOOGLE(
        "google", "Google", "Client ID", "Client secret", false, "https://console.cloud.google.com/auth/clients",
        listOf(
            "In a Google Cloud project of yours, turn on the Google Drive API and the YouTube Data API.",
            "Under Google Auth Platform, fill in the app's name, choose External, and publish it to production. A sign-in to an app that stays in testing ends after 7 days.",
            "Create a client of the type “Desktop app” and copy its ID and secret here. Google shows the secret only once.",
        ),
    ),
    X(
        "x", "X", "Client ID", "Client secret", true, "https://console.x.com",
        listOf(
            "Create an app in the X developer console and turn on user authentication with Read and write.",
            "Choose “Native App”, and enter ${OAuth.FIXED_REDIRECT} as the callback address.",
            "Copy the OAuth 2.0 client ID here. A native app has no secret. X charges your developer account for every post.",
        ),
    ),
    TIKTOK(
        "tiktok", "TikTok", "Client key", "Client secret", false, "https://developers.tiktok.com/apps",
        listOf(
            "Create an app for developers and add Login Kit for Desktop and the Content Posting API.",
            "Enter ${OAuth.FIXED_REDIRECT} as the redirect address, and ask for the scopes user.info.basic, video.upload and video.publish.",
            "Copy the client key and the secret here. Until TikTok has reviewed your app, posts go to your drafts or stay visible to you alone.",
        ),
    ),
    ;

    companion object {
        fun of(id: String): Registration? = entries.firstOrNull { it.id == id }
    }
}

/** A service this app can be connected to, and what its sign-in needs. */
enum class Service(
    val id: String,
    val label: String,
    /** Takes finished media as a post. */
    val publishes: Boolean,
    /** Signs in on a page of the service in the browser. */
    val browser: Boolean,
    val registration: Registration?,
    val fields: List<Field>,
    val help: String,
    val address: String,
) {
    GITHUB(
        "github", "GitHub", false, true, null, emptyList(),
        "Push projects to your repositories, bring repositories in, and open pull requests.", "https://github.com/settings/tokens",
    ),
    DRIVE(
        "drive", "Google Drive", false, true, Registration.GOOGLE, emptyList(),
        "Save files to your Drive and bring files in. The app can read what is in your Drive and only changes files it made itself.", "https://myaccount.google.com/connections",
    ),
    YOUTUBE(
        "youtube", "YouTube", true, true, Registration.GOOGLE, emptyList(),
        "Uploads to the channel you choose while signing in.", "https://myaccount.google.com/connections",
    ),
    TIKTOK(
        "tiktok", "TikTok", true, true, Registration.TIKTOK, emptyList(),
        "Sends a video to your TikTok drafts, or posts it when TikTok allows your app to.", "https://www.tiktok.com/setting",
    ),
    INSTAGRAM(
        "instagram", "Instagram", true, false, null,
        listOf(
            Field("token", "Access token", "With instagram_basic, instagram_content_publish and pages_read_engagement", secret = true),
            Field("app_id", "App ID", "With the app secret, the token lasts 60 days", optional = true),
            Field("app_secret", "App secret", secret = true, optional = true),
            Field("target", "Instagram account ID", "Found by itself when you leave it empty", optional = true),
        ),
        "Publishes Reels to a professional account that belongs to a Facebook Page. Make the token in Meta's Graph API Explorer with an app of yours.", "https://developers.facebook.com/tools/explorer",
    ),
    FACEBOOK(
        "facebook", "Facebook Page", true, false, null,
        listOf(
            Field("token", "Access token", "With pages_show_list, pages_read_engagement and pages_manage_posts", secret = true),
            Field("app_id", "App ID", "With the app secret, the sign-in does not run out", optional = true),
            Field("app_secret", "App secret", secret = true, optional = true),
            Field("target", "Page ID", "Your first Page when you leave it empty", optional = true),
        ),
        "Publishes Reels to a Page you manage. Facebook offers no way to post to a personal profile. Make the token in Meta's Graph API Explorer with an app of yours.", "https://developers.facebook.com/tools/explorer",
    ),
    X(
        "x", "X", true, true, Registration.X, emptyList(),
        "Posts to your account. X charges your developer account for each post.", "https://x.com/settings/connected_apps",
    ),
    LINKEDIN(
        "linkedin", "LinkedIn", true, false, null,
        listOf(
            Field("token", "Access token", "With openid, profile and w_member_social, or w_organization_social for a company", secret = true),
            Field("target", "Post as", "urn:li:organization:… for a company page; yourself when empty", optional = true),
        ),
        "Posts to your profile or a company page. Make the token with LinkedIn's token generator; it lasts 60 days.", "https://www.linkedin.com/developers/tools/oauth/token-generator",
    ),
    VIMEO(
        "vimeo", "Vimeo", true, false, null,
        listOf(Field("token", "Personal access token", "With the scopes public, private, upload and edit", secret = true)),
        "Uploads to your Vimeo account. Make the token on the page of an app of yours at Vimeo.", "https://developer.vimeo.com/apps",
    ),
    BLUESKY(
        "bluesky", "Bluesky", true, false, null,
        listOf(
            Field("target", "Handle", "name.bsky.social"),
            Field("token", "App password", "Not the password of your account", secret = true),
        ),
        "Posts to your account with an app password.", "https://bsky.app/settings/app-passwords",
    ),
    MASTODON(
        "mastodon", "Mastodon", true, true, null, listOf(Field("target", "Your server", "mastodon.social")),
        "Posts to your account on any Mastodon server.", "https://joinmastodon.org",
    ),
    TELEGRAM(
        "telegram", "Telegram", true, false, null,
        listOf(
            Field("token", "Bot token", "From @BotFather", secret = true),
            Field("target", "Channel or chat", "@yourchannel, or a chat's number"),
        ),
        "A bot of yours posts to a channel or chat, up to 50 MB. Make the bot with @BotFather and let it post in the channel.", "https://t.me/BotFather",
    ),
    DAILYMOTION(
        "dailymotion", "Dailymotion", true, false, null,
        listOf(
            Field("key", "API key"),
            Field("secret", "API secret", secret = true),
            Field("target", "Channel ID", "The profile ID of the channel"),
        ),
        "Uploads to your channel with a private API key from Dailymotion Studio, under Settings, Account, API keys.", "https://www.dailymotion.com/partner",
    ),
    PEERTUBE(
        "peertube", "PeerTube", true, false, null,
        listOf(
            Field("server", "Your server", "peertube.example"),
            Field("user", "User name"),
            Field("password", "Password", "Used once and not kept", secret = true),
            Field("code", "Two-factor code", "Only when your account asks for one", optional = true),
            Field("target", "Channel", "Your first channel when you leave it empty", optional = true),
        ),
        "Uploads to your account on any PeerTube server.", "https://joinpeertube.org",
    ),
    ;

    companion object {
        fun of(id: String): Service? = entries.firstOrNull { it.id == id }

        val platforms: List<Service> = entries.filter { it.publishes }
    }
}
