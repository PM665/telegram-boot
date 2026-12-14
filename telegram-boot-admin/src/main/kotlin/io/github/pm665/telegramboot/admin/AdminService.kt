package io.github.pm665.telegramboot.admin

import io.github.pm665.telegramboot.domain.AccessType
import io.github.pm665.telegramboot.infrastructure.BotManager
import io.github.pm665.telegramboot.ports.BotAdminRequests
import io.github.pm665.telegramboot.ports.BotCommandsProvider
import io.github.pm665.telegramboot.ports.BotLifecycleService
import io.github.pm665.telegramboot.ports.UsersService
import org.slf4j.LoggerFactory
import java.util.UUID

internal data class AdminIdentity(val userId: Long, val grant: String)

internal class AdminService(
    private val store: AdminStore,
    private val lifecycle: BotLifecycleService,
    private val manager: BotManager,
    private val commands: BotCommandsProvider,
    private val properties: AdminProperties,
) : BotAdminRequests {
    private val log = LoggerFactory.getLogger(javaClass)
    private val reservedName = normalizeBotName(properties.botUsername)
    private val reservedBotId = properties.botToken.trim().substringBefore(':')

    fun identity(userId: Long): AdminIdentity? =
        store.snapshot().superAdmins[userId]?.let { AdminIdentity(userId, it) }

    fun isAuthorized(identity: AdminIdentity) = identity(identity.userId) == identity

    fun snapshot(identity: AdminIdentity): AdminState = store.snapshot().also { authorize(it, identity) }

    fun commandNames(): List<String> = commands.findAllBotCommands().map { it.name }.distinctBy(String::lowercase).sorted()

    fun status(bot: FleetBot) = manager.status(bot.username).label

    fun requestSuperAdmin(userId: Long, username: String?) {
        store.update { state ->
            if (userId in state.superAdmins || state.requests.any { it.userId == userId && it.botUserId == null }) {
                state
            } else {
                state.copy(requests = state.requests + RoleRequest(userId = userId, username = username))
            }
        }
    }

    override fun request(botUsername: String, user: UsersService.User) {
        store.update { state ->
            val fleetUser = state.user(user.botUserId)
            if (fleetUser.user.botUsername != botUsername || !fleetUser.active || fleetUser.role == AccessType.BOT_ADMIN ||
                state.requests.any { it.botUserId == user.botUserId }
            ) {
                state
            } else {
                state.copy(requests = state.requests + RoleRequest(userId = user.userId, username = user.username, botUserId = user.botUserId))
            }
        }
    }

    @Synchronized
    fun save(identity: AdminIdentity, target: AdminPage, fields: Map<String, String>): String {
        var previousBot: FleetBot? = null
        var nextBot: FleetBot? = null
        store.update { state ->
            authorize(state, identity)
            when (target.kind) {
                "new-bot" -> {
                    val bot = FleetBot(
                        username = validBotName(fields.required("username")),
                        token = validBotToken(fields.required("token")),
                        enabled = fields.flag("enabled") ?: true,
                    )
                    validateBot(state, bot)
                    nextBot = bot
                    state.copy(bots = state.bots + bot, seeded = true)
                }
                "bot" -> {
                    val bot = state.bot(target.id)
                    previousBot = bot
                    if (fields["remove"] == "true") {
                        val userIds = state.users.filter { it.user.botUsername == bot.username }.map { it.user.botUserId }.toSet()
                        state.copy(
                            bots = state.bots - bot,
                            users = state.users.filterNot { it.user.botUserId in userIds },
                            chats = state.chats.filterNot { it.botUsername == bot.username },
                            groups = state.groups.map { it.copy(members = it.members - userIds) },
                            requests = state.requests.filterNot { it.botUserId in userIds },
                            preferences = state.preferences.filterNot { it.botUsername == bot.username },
                        )
                    } else {
                        val changed = bot.copy(
                            token = fields["token"]?.takeIf(String::isNotBlank)?.let(::validBotToken) ?: bot.token,
                            enabled = fields.flag("enabled") ?: bot.enabled,
                        )
                        validateBot(state, changed)
                        nextBot = changed
                        state.copy(bots = state.bots.map { if (it.id == bot.id) changed else it })
                    }
                }
                "user" -> {
                    val user = state.user(target.userId())
                    val role = fields["role"]?.let { role(it, Permissions.allowedBotRoles) } ?: user.role
                    val changed = user.copy(active = fields.flag("active") ?: user.active, role = role)
                    val serviceRoles = fields["serviceRole"]?.let {
                        if (it == "none") {
                            state.serviceRoles - user.user.userId
                        } else {
                            state.serviceRoles + (user.user.userId to role(it, Permissions.allowedServiceRoles))
                        }
                    } ?: state.serviceRoles
                    state.copy(users = state.users.map { if (it == user) changed else it }, serviceRoles = serviceRoles)
                }
                "new-group" -> state.copy(groups = state.groups + AdminGroup(name = groupName(state, "", fields.required("name"))))
                "group" -> {
                    val group = state.group(target.id)
                    val changed = group.copy(name = fields["name"]?.let { groupName(state, group.id, it) } ?: group.name)
                    state.copy(groups = state.groups.map { if (it.id == group.id) changed else it })
                }
                "member" -> {
                    val group = state.group(target.id)
                    val user = state.user(target.parent.toLongOrNull() ?: throw AdminInput("Invalid user"))
                    val included = fields.flag("member") ?: (user.user.botUserId in group.members)
                    val members = if (included) group.members + user.user.botUserId else group.members - user.user.botUserId
                    state.copy(groups = state.groups.map { if (it.id == group.id) it.copy(members = members) else it })
                }
                "bot-command" -> {
                    val bot = state.bot(target.id)
                    val command = commandKey(target.parent)
                    val access = bot.commands.withOverride(command, fields.flag("enabled"))
                    state.copy(bots = state.bots.map { if (it.id == bot.id) it.copy(commands = access) else it })
                }
                "group-command" -> {
                    val group = state.group(target.id)
                    val command = commandKey(target.parent)
                    val access = group.commands.withOverride(command, fields.flag("enabled"))
                    state.copy(groups = state.groups.map { if (it.id == group.id) it.copy(commands = access) else it })
                }
                "request" -> {
                    val request = state.requests.firstOrNull { it.id == target.id } ?: throw AdminInput("Request was already handled")
                    when (fields.required("decision")) {
                        "approve" -> approve(state, identity, request)
                        "reject" -> state.copy(requests = state.requests - request)
                        else -> throw AdminInput("Invalid decision")
                    }
                }
                "super-admin" -> {
                    val userId = target.userId()
                    if (fields.flag("revoke") != true) throw AdminInput("Confirm revocation")
                    if (userId !in state.superAdmins) throw AdminInput("Super admin role was already removed")
                    if (state.superAdmins.size == 1) throw AdminInput("Keep at least one super admin")
                    state.copy(superAdmins = state.superAdmins - userId)
                }
                else -> throw AdminInput("Unknown edit")
            }
        }
        return reconcile(previousBot, nextBot)
    }

    private fun reconcile(previous: FleetBot?, next: FleetBot?): String {
        if (previous == null && next == null) return "Saved"
        val credentialsChanged = previous?.token != next?.token
        try {
            if (previous != null && (next?.enabled != true || credentialsChanged)) lifecycle.stopBot(previous.definition())
        } catch (failure: Exception) {
            log.warn("Unable to stop fleet bot {} ({})", previous?.username, failure.javaClass.simpleName)
            return "Saved. Telegram could not stop the previous session"
        }
        if (next?.enabled == true && (previous?.enabled != true || credentialsChanged || manager.status(next.username) != BotManager.Status.RUNNING)) {
            try {
                lifecycle.startBot(next.definition())
            } catch (failure: Exception) {
                log.warn("Unable to start fleet bot {} ({})", next.username, failure.javaClass.simpleName)
                return "Saved. Failed to start"
            }
        }
        return "Saved"
    }

    private fun approve(state: AdminState, actor: AdminIdentity, request: RoleRequest): AdminState {
        val remaining = state.requests - request
        if (request.botUserId == null) {
            if (actor.userId == request.userId) throw AdminInput("Another super admin must approve this request")
            return state.copy(requests = remaining, superAdmins = state.superAdmins + (request.userId to UUID.randomUUID().toString()))
        }
        val user = state.user(request.botUserId)
        return state.copy(requests = remaining, users = state.users.map { if (it == user) it.copy(role = AccessType.BOT_ADMIN) else it })
    }

    private fun validateBot(state: AdminState, bot: FleetBot) {
        val botId = bot.token.substringBefore(':')
        if (bot.username == reservedName || botId == reservedBotId) throw AdminInput("The admin bot cannot join the fleet")
        if (state.bots.any { it.id != bot.id && (it.username == bot.username || it.token.substringBefore(':') == botId) }) {
            throw AdminInput("That bot identity is already in the fleet")
        }
    }

    private fun commandKey(name: String): String =
        name.lowercase().also { key -> if (commandNames().none { it.lowercase() == key }) throw AdminInput("Command was removed") }

    private fun groupName(state: AdminState, id: String, value: String): String =
        value.trim().also { name ->
            if (name.length !in 1..80) throw AdminInput("Enter a group name of 1 to 80 characters")
            if (state.groups.any { it.id != id && it.name.equals(name, ignoreCase = true) }) throw AdminInput("Group name already exists")
        }

    private fun authorize(state: AdminState, identity: AdminIdentity) {
        if (state.superAdmins[identity.userId] != identity.grant) throw AdminInput("Super admin access required")
    }

    private fun role(value: String, allowed: Set<AccessType>) =
        allowed.firstOrNull { it.name == value } ?: throw AdminInput("Invalid role")

    private fun Map<String, Boolean>.withOverride(key: String, enabled: Boolean?) = when (enabled) {
        true -> this - key
        false -> this + (key to false)
        null -> this
    }

    private fun Map<String, String>.required(key: String) = this[key]?.takeIf(String::isNotBlank) ?: throw AdminInput("Fill in $key")

    private fun Map<String, String>.flag(key: String) =
        this[key]?.let { it.toBooleanStrictOrNull() ?: throw AdminInput("Invalid value for $key") }

    private fun AdminPage.userId() = id.toLongOrNull() ?: throw AdminInput("Invalid user")

    internal object Permissions {
        val allowedBotRoles = setOf(AccessType.USER, AccessType.BOT_ADMIN, AccessType.ANONYMOUS)
        val allowedServiceRoles = setOf(AccessType.SERVICE_ADMIN, AccessType.CREATOR)
    }
}
