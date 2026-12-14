package io.github.pm665.telegramboot.admin

import io.github.pm665.telegramboot.TelegramBootTelegramAutoConfiguration
import io.github.pm665.telegramboot.infrastructure.BotManager
import io.github.pm665.telegramboot.ports.BotCommandsProvider
import io.github.pm665.telegramboot.ports.BotLifecycleService
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Condition
import org.springframework.context.annotation.ConditionContext
import org.springframework.context.annotation.Conditional
import org.springframework.core.env.Environment
import org.springframework.core.type.AnnotatedTypeMetadata
import org.telegram.telegrambots.meta.TelegramUrl

@AutoConfiguration(
    before = [TelegramBootTelegramAutoConfiguration::class],
    beforeName = ["io.github.pm665.telegramboot.core.autoconfigure.TelegramBootCoreAutoConfiguration"],
)
@EnableConfigurationProperties(AdminProperties::class)
@Conditional(AdminConfigured::class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class AdminAutoConfiguration {
    @Bean
    internal fun adminStore(properties: AdminProperties): AdminStore {
        require(properties.path.matches(Regex("/[a-zA-Z0-9_-]+(?:/[a-zA-Z0-9_-]+)*"))) { "Invalid admin web path" }
        return AdminStore(properties)
    }

    @Bean
    internal fun adminService(
        store: AdminStore,
        lifecycle: BotLifecycleService,
        botManager: BotManager,
        commands: BotCommandsProvider,
        properties: AdminProperties,
    ) = AdminService(store, lifecycle, botManager, commands, properties)

    @Bean
    internal fun adminScreens(service: AdminService) = AdminScreens(service)

    @Bean
    internal fun adminLogin(service: AdminService, properties: AdminProperties) = AdminLogin(service, properties.sessionDuration)

    @Bean
    internal fun adminWebController(service: AdminService, screens: AdminScreens, login: AdminLogin, properties: AdminProperties) =
        AdminWebController(service, screens, login, properties)

    @Bean
    internal fun adminBot(
        properties: AdminProperties,
        url: TelegramUrl,
        service: AdminService,
        screens: AdminScreens,
        login: AdminLogin,
        environment: Environment,
    ): AdminBot {
        val publicUrl = properties.publicUrl?.also {
            require(
                it.scheme?.lowercase() in setOf("http", "https") && it.host != null &&
                    it.userInfo == null && it.query == null && it.fragment == null,
            ) { "Admin public URL must be an absolute HTTP(S) URL without credentials, query, or fragment" }
        }
        val emulated = environment.getProperty("telegram-boot.emulator.enabled", Boolean::class.java, false)
        return AdminBot(properties, url, service, screens, login, emulated) {
            publicUrl?.toASCIIString() ?: run {
                val scheme = if (environment.getProperty("server.ssl.enabled", Boolean::class.java, false)) "https" else "http"
                val port = environment.getProperty("local.server.port") ?: environment.getProperty("server.port", "8080")
                val contextPath = environment.getProperty("server.servlet.context-path", "").trimEnd('/')
                "$scheme://localhost:$port$contextPath${properties.path}"
            }
        }
    }
}

internal class AdminConfigured : Condition {
    override fun matches(context: ConditionContext, metadata: AnnotatedTypeMetadata): Boolean {
        val env = context.environment
        return env.getProperty("telegram-boot.admin.enabled", Boolean::class.java, false) &&
            !env.getProperty("telegram-boot.admin.bot-username").isNullOrBlank() &&
            !env.getProperty("telegram-boot.admin.bot-token").isNullOrBlank()
    }
}
