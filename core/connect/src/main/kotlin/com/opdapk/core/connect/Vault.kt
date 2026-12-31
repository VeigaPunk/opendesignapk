package com.opdapk.core.connect

import java.io.File
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/** One signed-in service. */
@Serializable
class Account(
    /** Who it is, as the service calls them. */
    val label: String = "",
    val secrets: Map<String, String> = emptyMap(),
    val details: Map<String, String> = emptyMap(),
    /** When the access token stops working, in milliseconds; null when the service does not say. */
    val expiresAt: Long? = null,
) {
    fun secret(name: String): String = secrets[name].orEmpty()
    fun detail(name: String): String = details[name].orEmpty()

    fun with(secrets: Map<String, String> = emptyMap(), details: Map<String, String> = emptyMap(), expiresAt: Long? = this.expiresAt, label: String = this.label) =
        Account(label, this.secrets + secrets, this.details + details, expiresAt)

    /** Never the secrets, so that a log or a crash report cannot hold them. */
    override fun toString(): String = "Account($label)"
}

/** An app registration as the person typed it in. */
@Serializable
class AppClient(val id: String = "", val secret: String = "") {
    override fun toString(): String = "AppClient($id)"
}

/** Everything the app is connected with. */
@Serializable
class Connected(private val accounts: Map<String, Account> = emptyMap(), private val clients: Map<String, AppClient> = emptyMap()) {
    fun account(service: Service): Account? = accounts[service.id]
    fun client(registration: Registration): AppClient? = clients[registration.id]
    val services: Set<Service> get() = accounts.keys.mapNotNull(Service::of).toSet()

    internal fun with(service: Service, account: Account?) = Connected(if (account == null) accounts - service.id else accounts + (service.id to account), clients)
    internal fun with(registration: Registration, client: AppClient?) = Connected(accounts, if (client == null) clients - registration.id else clients + (registration.id to client))
}

/** The sign-ins, encrypted in one file. */
class Vault(file: File, sealer: Sealer) {
    private val store = SealedJson(file, sealer, Connected.serializer()) { Connected() }

    /** Null until the file has been read once. */
    val state: StateFlow<Connected?> = store.state

    suspend fun load(): Connected = store.load()
    suspend fun save(service: Service, account: Account) = store.change { it.with(service, account) }
    suspend fun remove(service: Service) = store.change { it.with(service, null) }
    suspend fun save(registration: Registration, client: AppClient?) = store.change { it.with(registration, client) }
}
