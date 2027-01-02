package com.opdcode

import android.content.Context
import android.util.Log
import com.opdapk.core.connect.Connections
import com.opdapk.core.connect.Sealer
import com.opdapk.core.connect.SignInDesk
import com.opdapk.core.connect.android.GhCli
import com.opdapk.core.connect.Transfers
import com.opdapk.core.connect.android.TransferService
import com.opdapk.core.connect.android.builtInClients
import com.opdapk.core.connect.serviceClient
import com.opdcode.connect.Cloud
import com.opdcode.data.Covers
import com.opdcode.data.KeyRing
import com.opdcode.data.KeystoreSecretCipher
import com.opdcode.data.ModelLibrary
import com.opdcode.data.ModelRef
import com.opdcode.data.ProjectStore
import com.opdcode.data.SearchKeys
import com.opdcode.data.SecretCipher
import com.opdcode.data.SettingsStore
import com.opdcode.data.SkillStore
import com.opdcode.data.UsageBoard
import com.opdcode.data.UsageLedger
import com.opdcode.engine.agent.PreviewChecker
import com.opdcode.engine.assets.Catalogue
import com.opdcode.engine.net.ProviderClient
import com.opdcode.engine.preview.PreviewServer
import com.opdcode.engine.provider.Effort
import com.opdcode.engine.provider.efforts
import com.opdcode.engine.search.WebSearch
import com.opdcode.engine.skills.SkillShop
import com.opdcode.own.OwnCode
import com.opdcode.run.RunManager
import com.opdcode.run.Threads
import com.opdcode.run.WebViewChecker
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/** Everything that lives as long as the app, built once by [CoderApplication]. */
class AppGraph(
    context: Context,
    cipher: SecretCipher = KeystoreSecretCipher(),
    val client: ProviderClient = ProviderClient(),
    private val checker: (PreviewServer) -> PreviewChecker = { WebViewChecker(context, it) },
    serviceHttp: OkHttpClient = serviceClient(),
    val skillShop: SkillShop = SkillShop(client),
    val scope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, error ->
            // A storage failure in one task must not reach Android's uncaught handler and kill every run.
            Log.w("AppGraph", "Background work failed: ${error.message}")
        },
    ),
) {
    private val root: File = context.filesDir
    val cache: File = context.cacheDir

    val catalogue = Catalogue { path ->
        try {
            context.assets.open("od/$path").use { it.readBytes().decodeToString() }
        } catch (e: IOException) {
            null
        }
    }
    val settings = SettingsStore(root)
    val keys = KeyRing(root, cipher)
    val searchKeys = SearchKeys(root, cipher, keys)
    val search = WebSearch(client) { searchKeys.routes(settings.settings.value.searchWith) }
    val skills = SkillStore(File(root, "skills"))
    val models = ModelLibrary(File(root, "models"), keys, client)
    val ledger = UsageLedger(root)
    val usage = UsageBoard(root, keys, client)
    val projects = ProjectStore(File(root, "projects"))
    val covers = Covers({ context.assets.open("od/covers/$it.webp") }, projects)
    val connections = Connections("OPD Code", File(root, "connections"), cipher.sealer(), GhCli.find(context), builtInClients(), serviceHttp)
    val signIn = SignInDesk(connections, scope)
    val cloud = Cloud(connections, projects, cache, Transfers(scope) { TransferService.show(context, it) })
    val runs = RunManager(context, this)
    val threads = Threads(this)
    val own = OwnCode(context, this)

    init {
        scope.launch(Dispatchers.IO) { projects.removeTrash() }
        scope.launch(Dispatchers.IO) { skills.load() }
    }

    fun previewChecker(server: PreviewServer): PreviewChecker = checker(server)

    fun refreshModels(keyId: String) {
        scope.launch { models.refresh(keyId) }
    }

    /** Asks the provider how much of the key's allowance is used, unless that is known from less than [olderThan] ago. */
    fun refreshUsage(keyId: String, olderThan: Long = 0) {
        scope.launch(Dispatchers.IO) { usage.refresh(keyId, olderThan) }
    }

    /** How long the person can let this model think; empty when its provider takes no such choice. */
    fun efforts(model: ModelRef): List<Effort> =
        keys.keys.value.firstOrNull { it.id == model.keyId && (it.preset.customAddress || it.protocol == it.preset.protocol) }?.preset?.efforts(models.find(model)).orEmpty()

    fun deleteKey(keyId: String) {
        keys.delete(keyId)
        models.forget(keyId)
        settings.forgetKey(keyId)
        usage.forget(keyId)
        ledger.forget(keyId)
    }

    /** Deletes a project with its threads, or one thread. */
    fun deleteProject(projectId: String) {
        projects.threads(projectId).forEach { deleteProject(it.id) }
        // First out of the list: a run that ends from here on sees that, and takes its last files with it.
        val gone = projects.forget(projectId)
        runs.forget(projectId)
        scope.launch(Dispatchers.IO) { gone?.deleteRecursively() }
    }
}

/** The key that seals the provider keys seals the sign-ins too. */
private fun SecretCipher.sealer() = object : Sealer {
    override fun seal(plain: String): String = encrypt(plain)
    override fun open(sealed: String): String? = decrypt(sealed)
}
