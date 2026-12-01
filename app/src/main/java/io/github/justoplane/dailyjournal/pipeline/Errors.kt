package io.github.justoplane.dailyjournal.pipeline

import io.github.justoplane.dailyjournal.data.BlockedReason

/** Network trouble, timeouts, HTTP 429/5xx: retry later with backoff. */
class TransientException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Something only the owner can fix in settings; the whole queue pauses until they do. */
class BlockedException(val reason: BlockedReason, detail: String? = null) :
    Exception(detail ?: reason.message)

/** A problem with this specific entry (e.g. unreadable audio, a 400 from an API). */
class EntryException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Non-2xx HTTP response, with a trimmed body for diagnostics. */
class HttpException(val code: Int, val body: String, val api: String) :
    Exception("$api HTTP $code: ${body.take(300)}")
