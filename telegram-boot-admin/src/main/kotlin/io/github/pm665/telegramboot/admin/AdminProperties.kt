package io.github.pm665.telegramboot.admin

import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.URI
import java.nio.file.Path
import java.time.Duration

@ConfigurationProperties("telegram-boot.admin")
data class AdminProperties(
    val enabled: Boolean = false,
    val botUsername: String = "",
    val botToken: String = "",
    val path: String = "/tg-boot-admin",
    val sessionDuration: Duration = Duration.ofHours(1),
    val initialSuperAdminId: Long? = null,
    val dataDirectory: Path = Path.of(".telegram-boot-admin"),
    val secureCookie: Boolean = true,
    val bots: List<SeedBot> = emptyList(),
    val publicUrl: URI? = null,
) {
    data class SeedBot(val username: String, val token: String, val enabled: Boolean = true)
}
