package io.github.pm665.telegramboot.admin

import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64

internal class AdminLogin(
    private val service: AdminService,
    private val sessionDuration: Duration,
    private val clock: Clock = Clock.systemUTC(),
) {
    private data class Code(val identity: AdminIdentity, val expires: Instant)
    data class Session(val identity: AdminIdentity, val csrf: String, val expires: Instant)
    data class Login(val token: String, val session: Session)

    private val codes = mutableMapOf<String, Code>()
    private val sessions = mutableMapOf<String, Session>()
    private val attempts = mutableMapOf<String, Int>()
    private var resetAttempts = Instant.EPOCH

    init {
        require(!sessionDuration.isNegative && sessionDuration.seconds >= 1) { "Admin session duration must be at least one second" }
    }

    @Synchronized
    fun issue(identity: AdminIdentity): String {
        if (!service.isAuthorized(identity)) throw AdminInput("Super admin access required")
        val now = clock.instant()
        codes.entries.removeIf { !it.value.expires.isAfter(now) || it.value.identity.userId == identity.userId }
        val value = secret()
        codes[digest(value)] = Code(identity, now.plus(Duration.ofMinutes(5)))
        return value
    }

    @Synchronized
    fun redeem(value: String, address: String): Login? {
        val now = clock.instant()
        if (!now.isBefore(resetAttempts)) {
            attempts.clear()
            resetAttempts = now.plusSeconds(60)
        }
        if (attempts.size >= 1024 && address !in attempts) return null
        if (attempts.getOrDefault(address, 0) >= 12) return null
        attempts[address] = attempts.getOrDefault(address, 0) + 1
        if (value.length != SECRET_LENGTH) return null
        val code = codes.remove(digest(value)) ?: return null
        if (!code.expires.isAfter(now) || !service.isAuthorized(code.identity)) return null
        sessions.entries.removeIf { !it.value.expires.isAfter(now) || !service.isAuthorized(it.value.identity) }
        val token = secret()
        val session = Session(code.identity, secret(), now.plus(sessionDuration))
        sessions[digest(token)] = session
        return Login(token, session)
    }

    @Synchronized
    fun session(token: String?): Session? {
        if (token?.length != SECRET_LENGTH) return null
        val key = digest(token)
        val session = sessions[key] ?: return null
        if (!session.expires.isAfter(clock.instant()) || !service.isAuthorized(session.identity)) {
            sessions.remove(key)
            return null
        }
        return session
    }

    @Synchronized
    fun end(token: String?) {
        if (token?.length == SECRET_LENGTH) sessions.remove(digest(token))
    }

    companion object {
        private const val SECRET_LENGTH = 32
        private val random = SecureRandom()
        private val encoding = Base64.getUrlEncoder().withoutPadding()

        fun secret(): String = encoding.encodeToString(ByteArray(24).also(random::nextBytes))

        fun matches(left: String?, right: String?) =
            left?.length == SECRET_LENGTH && right?.length == SECRET_LENGTH &&
                MessageDigest.isEqual(left.toByteArray(), right.toByteArray())

        private fun digest(value: String) = encoding.encodeToString(MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))
    }
}
