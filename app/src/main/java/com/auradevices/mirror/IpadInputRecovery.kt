package com.auradevices.mirror

/** Recovery timing for one AirPlay source. Refresh in place before reopening an incomplete link. */
internal class IpadInputRecovery {
    enum class Action { REOPEN_LINK, REFRESH_SERVICES }
    enum class Search { RESTART_ADVERTISING, REFRESH_ADVERTISING }

    var nextCheck: Long? = null
        private set
    private var address: String? = null
    private var linkRetried = false
    private var servicesRefreshedAt: Long? = null
    private var partialSince: Long? = null
    private var activeRetryAfter = 0L
    private var nextSearch = 0L
    private var searchInterval = 2_000L

    fun reset() {
        nextCheck = null
        address = null
        linkRetried = false
        servicesRefreshedAt = null
        partialSince = null
        activeRetryAfter = 0L
        nextSearch = 0L
        searchInterval = 2_000L
    }

    fun linked(device: String, ready: Boolean, now: Long, hostConnected: Boolean): Action? {
        if (ready || address != device) reset()
        if (ready) return null
        address = device
        nextSearch = 0L
        searchInterval = 2_000L
        val since = partialSince ?: now.also { partialSince = it }
        val deadline = since + if (hostConnected) SUBSCRIPTION_WAIT_MS else HOST_WAIT_MS
        if (now < deadline) {
            nextCheck = deadline
            return null
        }
        val refreshedAt = servicesRefreshedAt
        val afterServiceChange = if (hostConnected) AFTER_SERVICE_CHANGE_MS else AFTER_TRANSPORT_REFRESH_MS
        if (refreshedAt == null) {
            servicesRefreshedAt = now
            nextCheck = now + afterServiceChange
            return Action.REFRESH_SERVICES
        }
        val afterRefresh = refreshedAt + afterServiceChange
        if (now < afterRefresh && !linkRetried) {
            nextCheck = afterRefresh
            return null
        }
        nextCheck = null
        if (!linkRetried) {
            linkRetried = true
            partialSince = null
            activeRetryAfter = now + PASSIVE_HOST_WAIT_MS
            nextCheck = activeRetryAfter
            return Action.REOPEN_LINK
        }
        return null
    }

    fun unlinked(now: Long): Search? {
        partialSince = null
        val nextAttempt = maxOf(nextSearch, activeRetryAfter)
        if (now < nextAttempt) {
            nextCheck = nextAttempt
            return null
        }
        val search = if (nextSearch == 0L) Search.RESTART_ADVERTISING else Search.REFRESH_ADVERTISING
        nextSearch = now + searchInterval
        searchInterval = (searchInterval * 2).coerceAtMost(30_000)
        nextCheck = nextSearch
        return search
    }

    private companion object {
        const val SUBSCRIPTION_WAIT_MS = 3_000L
        const val AFTER_SERVICE_CHANGE_MS = 8_000L
        const val HOST_WAIT_MS = 1_000L
        const val AFTER_TRANSPORT_REFRESH_MS = 3_000L
        const val PASSIVE_HOST_WAIT_MS = 8_000L
    }
}
