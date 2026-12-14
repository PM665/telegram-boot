package io.github.pm665.telegramboot.infrastructure

import io.github.pm665.telegramboot.domain.bot.BotPlatform
import io.github.pm665.telegramboot.drivers.telegram.BotsFactory
import io.github.pm665.telegramboot.drivers.telegram.OperatorBot
import io.github.pm665.telegramboot.features.messaging.TelegramMessageSender
import io.github.pm665.telegramboot.ports.BotLifecycleDriver
import io.github.pm665.telegramboot.ports.BotsService.Bot
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.telegram.telegrambots.longpolling.BotSession
import org.telegram.telegrambots.longpolling.TelegramBotsLongPollingApplication
import org.telegram.telegrambots.longpolling.util.DefaultGetUpdatesGenerator
import org.telegram.telegrambots.meta.TelegramUrl
import org.telegram.telegrambots.meta.api.methods.GetMe
import org.telegram.telegrambots.meta.api.objects.User
import java.util.concurrent.ConcurrentHashMap

@Service
class BotManager(
    private val application: TelegramBotsLongPollingApplication,
    private val botsFactory: BotsFactory,
    private val messageSender: TelegramMessageSender,
    private val telegramApiUrl: TelegramUrl,
) : BotLifecycleDriver {
    private val log = LoggerFactory.getLogger(BotManager::class.java)
    override val platform = BotPlatform.TELEGRAM
    private val sessions = ConcurrentHashMap<String, BotSession>()
    private val failed = ConcurrentHashMap.newKeySet<String>()

    enum class Status(val label: String) {
        RUNNING("Running"),
        STOPPED("Stopped"),
        FAILED("Failed to start"),
    }

    fun status(botUsername: String): Status = when {
        sessions[botUsername]?.isRunning == true -> Status.RUNNING
        botUsername in failed -> Status.FAILED
        else -> Status.STOPPED
    }

    @Synchronized
    override fun startBot(bot: Bot) {
        require(bot.platform == platform) { "Cannot start ${bot.platform} bot with Telegram manager" }
        log.info("Starting bot {}", bot.botUsername)
        if (sessions[bot.botUsername]?.isRunning == true) return
        var registered = false
        try {
            val botBean = botsFactory.getClient(bot.botUsername)
            verifyIdentity(botBean, bot)
            val botSession = application.registerBot(bot.token, { telegramApiUrl }, DefaultGetUpdatesGenerator(), botBean.updatesConsumer)
            registered = true
            botBean.afterRegistration(botSession)
            messageSender.sendCommands(bot.botUsername, mapOf("start" to "start.command"))
            sessions[bot.botUsername] = botSession
            failed.remove(bot.botUsername)
        } catch (failure: Exception) {
            if (registered) runCatching { application.unregisterBot(bot.token) }
            sessions.remove(bot.botUsername)
            botsFactory.evictClient(bot.botUsername)
            failed.add(bot.botUsername)
            throw failure
        }
    }

    private fun verifyIdentity(
        botBean: OperatorBot,
        bot: Bot,
    ) {
        val me: User? = botBean.execute(GetMe())
        val actualUsername = me?.userName
        if (!actualUsername.equals(bot.botUsername.removePrefix("@"), ignoreCase = true)) {
            log.warn("Telegram reports username {} for the token of bot {}", actualUsername, bot.botUsername)
        }
    }

    @Synchronized
    override fun stopBot(bot: Bot) {
        require(bot.platform == platform) { "Cannot stop ${bot.platform} bot with Telegram manager" }
        if (sessions.containsKey(bot.botUsername)) {
            log.info("Stopping bot {}", bot.botUsername)
            application.unregisterBot(bot.token)
            sessions.remove(bot.botUsername)
        }
        failed.remove(bot.botUsername)
        botsFactory.evictClient(bot.botUsername)
    }
}
