package com.opdapk.core.connect

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a sign-in needs from the phone it runs on. */
interface Phone {
    /** Shows a page of a service in the browser; false when there is none. */
    fun open(page: String): Boolean

    fun copy(text: String)

    /** Brings the app back in front of the browser, where the phone allows that. */
    fun comeBack()

    /** Keeps the app running while the person is in the browser. */
    fun stayAwake(on: Boolean)
}

/** Where a sign-in is. */
sealed interface SignInStage {
    data object Working : SignInStage

    /** The person is on the service's [page] in the browser. */
    class InBrowser(val page: String) : SignInStage

    /** The person types [code] on [page]. */
    class Code(val code: String, val page: String) : SignInStage
    class Failed(val message: String) : SignInStage
}

class SignIn(val service: Service, val stage: SignInStage)

/** The one sign-in that can be under way. It belongs to the app, so turning the phone does not end it. */
class SignInDesk(private val connections: Connections, private val scope: CoroutineScope) {
    private val states = MutableStateFlow<SignIn?>(null)
    val state: StateFlow<SignIn?> = states.asStateFlow()
    private var job: Job? = null

    fun start(service: Service, typed: Map<String, String>, phone: Phone) {
        job?.cancel()
        states.value = SignIn(service, SignInStage.Working)
        job = scope.launch {
            var left = false
            val steps = object : SignInSteps {
                override suspend fun open(page: String) {
                    states.value = SignIn(service, SignInStage.InBrowser(page))
                    left = true
                    if (!withContext(Dispatchers.Main) { phone.open(page) }) throw ServiceException(Problem.FAILED, "There is no browser on this phone to sign in with.")
                }

                override suspend fun code(code: String, page: String) {
                    left = true
                    states.value = SignIn(service, SignInStage.Code(code, page))
                }
            }
            phone.stayAwake(true)
            try {
                connections.signIn(service, typed, steps)
                states.update { if (it?.service == service) null else it }
                if (left) phone.comeBack()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ServiceException) {
                states.value = SignIn(service, SignInStage.Failed(e.message))
            } catch (_: IOException) {
                states.value = SignIn(service, SignInStage.Failed("The sign-in could not be saved on this phone. Check that there is free space."))
            } finally {
                phone.stayAwake(false)
            }
        }
    }

    /** Ends the sign-in, or takes the message about its failure away. */
    fun leave() {
        job?.cancel()
        job = null
        states.value = null
    }
}
