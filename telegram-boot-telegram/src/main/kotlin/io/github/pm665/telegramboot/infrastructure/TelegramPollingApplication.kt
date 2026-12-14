package io.github.pm665.telegramboot.infrastructure

import com.fasterxml.jackson.databind.ObjectMapper
import org.telegram.telegrambots.longpolling.BotSession
import org.telegram.telegrambots.longpolling.TelegramBotsLongPollingApplication
import org.telegram.telegrambots.longpolling.interfaces.LongPollingUpdateConsumer
import org.telegram.telegrambots.longpolling.util.TelegramOkHttpClientFactory
import org.telegram.telegrambots.meta.TelegramUrl
import org.telegram.telegrambots.meta.api.methods.updates.GetUpdates
import org.telegram.telegrambots.meta.exceptions.TelegramApiException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.function.Function
import java.util.function.Supplier

/** Owns the scheduler, since closing a Telegram SDK session cancels its task without closing the scheduler. */
class TelegramPollingApplication private constructor(
    private val executor: ScheduledThreadPoolExecutor,
) : TelegramBotsLongPollingApplication(::ObjectMapper, TelegramOkHttpClientFactory.DefaultOkHttpClientCreator(), { executor }) {
    constructor() : this(ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true })

    private val registeredTokens = mutableSetOf<String>()

    @Synchronized
    override fun registerBot(
        botToken: String,
        telegramUrlSupplier: Supplier<TelegramUrl>,
        getUpdatesGenerator: Function<Int, GetUpdates>,
        updatesConsumer: LongPollingUpdateConsumer,
    ): BotSession {
        if (!registeredTokens.add(botToken)) {
            throw TelegramApiException("Bot is already registered")
        }
        executor.corePoolSize = registeredTokens.size
        try {
            return super.registerBot(botToken, telegramUrlSupplier, getUpdatesGenerator, updatesConsumer)
        } catch (failure: Exception) {
            // The SDK can insert the session before a failed startup handshake.
            runCatching { unregisterBot(botToken) }
            throw failure
        }
    }

    @Synchronized
    override fun unregisterBot(botToken: String) {
        try {
            super.unregisterBot(botToken)
        } finally {
            registeredTokens.remove(botToken)
            executor.corePoolSize = registeredTokens.size.coerceAtLeast(1)
        }
    }

    @Synchronized
    override fun close() {
        try {
            super.close()
        } finally {
            executor.shutdownNow()
        }
    }
}
