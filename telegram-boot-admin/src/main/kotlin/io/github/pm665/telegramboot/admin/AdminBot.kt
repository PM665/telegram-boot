package io.github.pm665.telegramboot.admin

import io.github.pm665.telegramboot.domain.bot.BotChatType
import io.github.pm665.telegramboot.domain.bot.BotUpdate
import io.github.pm665.telegramboot.drivers.telegram.TelegramUpdateMapper
import io.github.pm665.telegramboot.infrastructure.TelegramPollingApplication
import org.slf4j.LoggerFactory
import org.springframework.context.SmartLifecycle
import org.telegram.telegrambots.client.okhttp.OkHttpTelegramClient
import org.telegram.telegrambots.longpolling.TelegramBotsLongPollingApplication
import org.telegram.telegrambots.longpolling.util.DefaultGetUpdatesGenerator
import org.telegram.telegrambots.meta.TelegramUrl
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery
import org.telegram.telegrambots.meta.api.methods.GetMe
import org.telegram.telegrambots.meta.api.methods.send.SendMessage
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText
import org.telegram.telegrambots.meta.api.objects.MessageEntity
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow
import java.time.Instant

internal class AdminBot(
    private val properties: AdminProperties,
    private val telegramUrl: TelegramUrl,
    private val service: AdminService,
    private val screens: AdminScreens,
    private val login: AdminLogin,
    private val emulated: Boolean,
    private val webUrl: () -> String,
) : SmartLifecycle {
    private val log = LoggerFactory.getLogger(javaClass)
    private val mapper = TelegramUpdateMapper()
    private val client = OkHttpTelegramClient(properties.botToken.trim(), telegramUrl)
    private val username = normalizeBotName(properties.botUsername)
    private val flows = mutableMapOf<Long, Flow>()
    private var application: TelegramBotsLongPollingApplication? = null

    override fun isRunning() = application != null

    override fun start() {
        if (isRunning) return
        val polling = TelegramPollingApplication()
        try {
            require(client.execute(GetMe()).userName.equals(username, ignoreCase = true)) { "Admin bot username mismatch" }
            polling.registerBot(properties.botToken.trim(), { telegramUrl }, DefaultGetUpdatesGenerator()) { updates ->
                updates.forEach { update ->
                    try {
                        handle(mapper.from(update))
                    } catch (failure: Exception) {
                        log.warn("Unable to process an admin bot update ({})", failure.javaClass.simpleName)
                    }
                }
            }
            application = polling
        } catch (failure: Exception) {
            runCatching { polling.close() }
            log.error("Unable to start admin bot @{} ({})", username, failure.javaClass.simpleName)
        }
    }

    override fun stop() {
        application?.close()
        application = null
        synchronized(this) { flows.clear() }
    }

    @Synchronized
    private fun handle(update: BotUpdate) {
        val callback = update.callbackQuery
        val message = callback?.message ?: update.message ?: return
        val actor = callback?.from ?: update.message?.from ?: return
        val chat = message.chat ?: return
        if (chat.type != BotChatType.PRIVATE || chat.id != actor.id) return
        val chatId = chat.id
        val command = if (callback == null) {
            message.text?.trim()?.takeIf { it.startsWith('/') }
            ?.substringBefore(' ')?.substringBefore('@')?.lowercase()
        } else {
            null
        }
        if (callback == null && command == "/iamsuperadmin") {
            service.requestSuperAdmin(actor.id, actor.username)
            send(chatId, if (service.identity(actor.id) != null) "You are already a super admin" else "Super admin request submitted")
            return
        }
        val identity = service.identity(actor.id)
        if (identity == null) {
            flows.remove(chatId)
            if (callback != null) {
                answer(callback.id, "Super admin access required")
            } else if (command != null) {
                send(chatId, "Super admin access required. Use /iAmSuperAdmin to request access.")
            }
            return
        }
        val now = Instant.now()
        flows.entries.removeIf { !it.value.expires.isAfter(now) }
        val flow = flows[chatId]?.takeIf { it.identity == identity }
        try {
            when {
                callback != null -> {
                    val data = callback.data
                    val action = if (flow?.messageId?.toString() == message.messageId) flow?.actions?.get(data) else null
                    if (flow == null || action == null) return answer(callback.id, "This view expired. Open /start.")
                    answer(callback.id, "")
                    action()
                    if (service.isAuthorized(identity)) render(chatId, flow) else close(chatId, flow, "Super admin access revoked")
                }
                command == "/login" -> sendLoginCode(chatId, identity)
                command == "/start" || command == "/admin" -> {
                    if (flow != null) close(chatId, flow, "Menu closed")
                    val opened = Flow(identity)
                    flows[chatId] = opened
                    render(chatId, opened)
                }
                command == "/cancel" && flow != null -> close(chatId, flow, "Cancelled")
                command != null -> send(chatId, "Use /start for administration or /login for a web login code.")
                flow != null && message.text != null -> {
                    handleText(chatId, flow, message.messageId?.toIntOrNull(), requireNotNull(message.text))
                    render(chatId, flow)
                }
            }
        } catch (error: AdminInput) {
            if (flow != null && service.isAuthorized(identity)) {
                flow.notice = error.message.orEmpty()
                render(chatId, flow)
            } else {
                send(chatId, error.message ?: "Request failed")
            }
        }
    }

    private fun handleText(chatId: Long, flow: Flow, messageId: Int?, text: String) {
        if (flow.searching) {
            flow.page = flow.page.copy(query = text.trim().take(100), page = 0)
            flow.searching = false
            return
        }
        val field = flow.input ?: return
        if (field.secret) {
            messageId?.let { runCatching { client.execute(DeleteMessage(chatId.toString(), it)) } }
            if (!emulated) {
                if (!text.matches(Regex("env:[A-Z][A-Z0-9_]{0,79}"))) {
                    throw AdminInput("Send an env:VARIABLE reference or enter the token in the web UI")
                }
                val token = System.getenv(text.removePrefix("env:")) ?: throw AdminInput("Token reference is unavailable")
                flow.edits[field.name] = validBotToken(token)
                flow.input = null
                return
            }
        }
        if (text.length > 256) throw AdminInput("Input must be 256 characters or fewer")
        flow.edits[field.name] = text.trim()
        flow.input = null
    }

    private fun render(chatId: Long, flow: Flow) {
        val screen = try {
            screens.show(flow.identity, flow.page)
        } catch (error: AdminInput) {
            flow.notice = error.message.orEmpty()
            flow.reset()
            flow.page = flow.history.removeLastOrNull() ?: AdminPage()
            screens.show(flow.identity, flow.page)
        }
        flow.expires = Instant.now().plusSeconds(900)
        flow.actions.clear()
        val rows = mutableListOf<InlineKeyboardRow>()
        val prefix = AdminLogin.secret().take(12)
        fun button(text: String, action: () -> Unit) {
            val data = "admin:$prefix:${flow.actions.size}"
            flow.actions[data] = action
            rows.add(InlineKeyboardRow(InlineKeyboardButton.builder().text(text.take(100)).callbackData(data).build()))
        }

        val text = buildList {
            add(screen.title)
            addAll(screen.details)
            if (flow.notice.isNotBlank()) add(flow.notice)
            if (flow.searching) add("Send search text")
            flow.input?.let {
                val prompt = if (it.secret && !emulated) "Send an env:VARIABLE reference for ${it.label.lowercase()}" else "Send ${it.label.lowercase()}"
                add(prompt)
            }
            if (flow.fieldChoice != null) add("Choose ${flow.fieldChoice?.label?.lowercase()}")
        }.joinToString("\n").take(4000)

        val choice = flow.fieldChoice
        when {
            choice != null -> choice.options.filterKeys { it.isNotEmpty() }.forEach { (value, label) ->
                button(label) {
                    flow.edits[choice.name] = value
                    flow.fieldChoice = null
                }
            }
            flow.input == null && !flow.searching -> {
                if (flow.page.kind == "home") {
                    button("/login · Get web login code") { sendLoginCode(chatId, flow.identity) }
                }
                screen.links.forEach { link ->
                    button(link.label) {
                        if (flow.page.copy(page = 0) != link.page.copy(page = 0)) flow.history.addLast(flow.page)
                        flow.reset()
                        flow.page = link.page
                    }
                }
                if (screen.searchable) button("Search") { flow.searching = true }
                if (screen.searchable && flow.page.query.isNotBlank()) button("Clear search") { flow.page = flow.page.copy(query = "", page = 0) }
                screen.fields.forEach { field ->
                    val current = flow.edits[field.name] ?: field.value
                    val display = if (field.secret) (if (field.name in flow.edits) "Set" else "") else field.options[current] ?: current
                    button(if (display.isBlank()) field.label else "${field.label}: $display") {
                        flow.notice = ""
                        if (field.options.isEmpty()) flow.input = field else flow.fieldChoice = field
                    }
                }
                if (screen.fields.isNotEmpty()) {
                    button("Save") {
                    flow.notice = service.save(flow.identity, flow.page, flow.edits.toMap())
                    flow.page = flow.history.removeLastOrNull() ?: screen.back
                    flow.reset()
                }
                }
            }
        }
        if (flow.input != null || flow.fieldChoice != null || flow.searching || flow.history.isNotEmpty()) {
            button("Back") {
                if (flow.input != null || flow.fieldChoice != null || flow.searching) {
                    flow.input = null
                    flow.fieldChoice = null
                    flow.searching = false
                } else {
                    flow.page = flow.history.removeLastOrNull() ?: AdminPage()
                    flow.reset()
                }
                flow.notice = ""
            }
        }
        button("Cancel") { flows.remove(chatId) }
        if (flows[chatId] !== flow) return close(chatId, flow, "Cancelled")
        updateMessage(chatId, flow, text, rows)
    }

    private fun updateMessage(chatId: Long, flow: Flow, text: String, rows: List<InlineKeyboardRow>) {
        val keyboard = InlineKeyboardMarkup(rows)
        val messageId = flow.messageId
        if (messageId != null) {
            val edit = EditMessageText.builder().chatId(chatId.toString()).messageId(messageId).text(text).replyMarkup(keyboard).build()
            if (runCatching { client.execute(edit) }.isSuccess) return
        }
        flow.messageId = client.execute(SendMessage.builder().chatId(chatId.toString()).text(text).replyMarkup(keyboard).build()).messageId
    }

    private fun close(chatId: Long, flow: Flow, text: String) {
        flows.remove(chatId)
        updateMessage(chatId, flow, text, emptyList())
    }

    private fun send(chatId: Long, text: String) {
        client.execute(SendMessage(chatId.toString(), text))
    }

    private fun sendLoginCode(chatId: Long, identity: AdminIdentity) {
        val code = login.issue(identity)
        val heading = "Web login code:\n"
        val block = MessageEntity.builder().type("pre").offset(heading.length).length(code.length).build()
        client.execute(
            SendMessage.builder()
                .chatId(chatId.toString())
                .text("$heading$code\nExpires in 5 minutes.\n\nAdmin web UI: ${webUrl()}")
                .entities(listOf(block))
                .build(),
        )
    }

    private fun answer(callbackId: String?, text: String) {
        if (callbackId != null) runCatching { client.execute(AnswerCallbackQuery.builder().callbackQueryId(callbackId).text(text).build()) }
    }

    private class Flow(val identity: AdminIdentity) {
        var expires: Instant = Instant.now().plusSeconds(900)
        var page = AdminPage()
        var messageId: Int? = null
        val history = ArrayDeque<AdminPage>()
        val actions = mutableMapOf<String, () -> Unit>()
        val edits = mutableMapOf<String, String>()
        var notice = ""
        var searching = false
        var input: AdminField? = null
        var fieldChoice: AdminField? = null

        fun reset() {
            edits.clear()
            searching = false
            input = null
            fieldChoice = null
        }
    }
}
