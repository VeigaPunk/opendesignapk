package com.opdapk.core.connect

/** What a failed step means for what can be done next. */
enum class Problem {
    /** The sign-in is missing, expired or withdrawn. */
    SIGNED_OUT,
    FORBIDDEN,
    LIMITED,

    /** What was asked cannot work as it is: a text that is too long, a file the service does not take. */
    INVALID,
    NOT_FOUND,

    /** The other side changed in the meantime. */
    CONFLICT,
    OFFLINE,

    /** Nothing is wrong, it only takes longer; trying again continues. */
    STILL_WORKING,

    /** The service gave up on the uploaded file, so the next try starts over. */
    REJECTED,

    /** The last request may have gone through although no answer came. Doing it again could do it twice. */
    UNCERTAIN,
    FAILED,
}

/** A step with another service that did not work. The message is for the person and never holds a token. */
class ServiceException(
    val problem: Problem,
    override val message: String,
    /** The answer's HTTP status, when there was one. */
    val status: Int? = null,
    /** False when not even a connection existed, so that the request cannot have done anything. */
    val sent: Boolean = true,
) : Exception(message)

internal fun invalid(message: String) = ServiceException(Problem.INVALID, message)
