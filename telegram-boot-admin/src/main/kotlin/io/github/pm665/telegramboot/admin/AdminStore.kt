package io.github.pm665.telegramboot.admin

import io.github.pm665.telegramboot.domain.AccessType
import io.github.pm665.telegramboot.domain.UserPreference
import io.github.pm665.telegramboot.domain.annotations.BotCommand
import io.github.pm665.telegramboot.ports.BotsService
import io.github.pm665.telegramboot.ports.PermissionsService
import io.github.pm665.telegramboot.ports.UserPreferencesService
import io.github.pm665.telegramboot.ports.UsersService
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.sql.DriverManager
import java.util.Base64
import java.util.UUID

internal data class FleetBot(
    val id: String = UUID.randomUUID().toString(),
    val username: String,
    val token: String,
    val enabled: Boolean,
    val commands: Map<String, Boolean> = emptyMap(),
) {
    fun definition() = BotsService.Bot(token, username)
}

internal data class FleetUser(
    val user: UsersService.User,
    val active: Boolean = true,
    val role: AccessType = AccessType.USER,
)

internal data class AdminGroup(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val members: Set<Long> = emptySet(),
    val commands: Map<String, Boolean> = emptyMap(),
)

internal data class RoleRequest(
    val id: String = UUID.randomUUID().toString(),
    val userId: Long,
    val username: String?,
    val botUserId: Long? = null,
)

internal data class AdminState(
    val seeded: Boolean = false,
    val nextUserId: Long = 1,
    val bots: List<FleetBot> = emptyList(),
    val users: List<FleetUser> = emptyList(),
    val chats: List<UsersService.Chat> = emptyList(),
    val groups: List<AdminGroup> = emptyList(),
    val requests: List<RoleRequest> = emptyList(),
    val superAdmins: Map<Long, String> = emptyMap(),
    val serviceRoles: Map<Long, AccessType> = emptyMap(),
    val preferences: List<StoredPreference> = emptyList(),
) {
    fun bot(id: String) = bots.firstOrNull { it.id == id } ?: throw AdminInput("Bot was removed")
    fun user(id: Long) = users.firstOrNull { it.user.botUserId == id } ?: throw AdminInput("User was removed")
    fun group(id: String) = groups.firstOrNull { it.id == id } ?: throw AdminInput("Group was removed")
}

internal data class StoredPreference(val botUsername: String, val userId: Long, val preferenceName: String, val value: String?) {
    fun preference() = UserPreference(botUsername, userId, preferenceName, value)
}

internal class AdminInput(message: String) : RuntimeException(message)

internal fun normalizeBotName(value: String) = value.trim().removePrefix("@").lowercase()

internal fun validBotName(value: String): String =
    normalizeBotName(value).also {
        if (!it.matches(Regex("[a-z0-9_]{3,32}"))) throw AdminInput("Enter a valid bot username")
    }

internal fun validBotToken(value: String): String =
    value.trim().also {
        if (!it.matches(Regex("[0-9]+:[a-zA-Z0-9_-]+"))) throw AdminInput("Enter a valid Telegram token")
    }

internal class AdminStore(properties: AdminProperties) :
    BotsService,
    UsersService,
    PermissionsService,
    UserPreferencesService,
    AutoCloseable {
    private val mapper = jacksonObjectMapper()
    private val connection = openDatabase(properties)
    private var state: AdminState

    init {
        try {
            connection.createStatement().use {
                it.executeUpdate("CREATE TABLE IF NOT EXISTS admin_state_v1 (id INTEGER PRIMARY KEY, payload CLOB NOT NULL)")
            }
            state = connection.createStatement().use { statement ->
                statement.executeQuery("SELECT payload FROM admin_state_v1 WHERE id = 1").use { rows ->
                    if (rows.next()) mapper.readValue(rows.getString(1), AdminState::class.java) else AdminState()
                }
            }
            val reservedName = validBotName(properties.botUsername)
            val reservedToken = validBotToken(properties.botToken)
            fun checkIdentity(bots: List<FleetBot>) {
                require(bots.map { it.username }.distinct().size == bots.size) { "Duplicate fleet bot username" }
                require(bots.map { it.token.substringBefore(':') }.distinct().size == bots.size) { "Duplicate fleet bot identity" }
                require(bots.none { it.username == reservedName || it.token.substringBefore(':') == reservedToken.substringBefore(':') }) {
                    "Admin bot identity conflicts with a fleet bot"
                }
            }
            checkIdentity(state.bots)
            if (!state.seeded) {
                val bots = properties.bots.map { FleetBot(username = validBotName(it.username), token = validBotToken(it.token), enabled = it.enabled) }
                checkIdentity(bots)
                update { it.copy(bots = bots, seeded = true) }
            }
            // A nonempty grant set is durable and cannot be emptied by normal admin operations.
            properties.initialSuperAdminId?.let { id ->
                require(id > 0) { "Initial super admin ID must be positive" }
                if (state.superAdmins.isEmpty()) update { it.copy(superAdmins = mapOf(id to UUID.randomUUID().toString())) }
            }
        } catch (failure: Exception) {
            connection.close()
            throw failure
        }
    }

    @Synchronized
    fun snapshot(): AdminState = state

    @Synchronized
    fun update(change: (AdminState) -> AdminState): AdminState {
        val next = change(state)
        if (next == state) return state
        // ponytail: one immutable snapshot per update for a single service instance. Use normalized rows if write volume grows.
        connection.prepareStatement("MERGE INTO admin_state_v1 (id, payload) KEY (id) VALUES (1, ?)").use {
            it.setString(1, mapper.writeValueAsString(next))
            it.executeUpdate()
        }
        state = next
        return next
    }

    override fun close() = connection.close()

    override fun findAllBots() = snapshot().bots.map(FleetBot::definition)

    override fun findAllActiveBots() = snapshot().bots.filter { it.enabled }.map(FleetBot::definition)

    override fun findBotByBotUsername(botUsername: String) =
        snapshot().bots.firstOrNull { it.username == normalizeBotName(botUsername) }?.definition()

    override fun getUser(botUsername: String, userId: Long) =
        snapshot().users.firstOrNull { it.user.botUsername == botUsername && it.user.userId == userId }?.user

    override fun getUserByBotUserId(botUserId: Long) = snapshot().users.firstOrNull { it.user.botUserId == botUserId }?.user

    override fun getUsers(botUsername: String, userIds: Collection<Long>) =
        snapshot().users.map { it.user }.filter { it.botUsername == botUsername && it.userId in userIds }

    override fun findUserByUsername(botUsername: String, username: String) =
        snapshot().users.firstOrNull { it.user.botUsername == botUsername && it.user.username.equals(username, ignoreCase = true) }?.user

    @Synchronized
    override fun createNewUser(botUsername: String, userId: Long, username: String?, locale: String): UsersService.User {
        getUser(botUsername, userId)?.let { return it }
        if (state.bots.none { it.username == botUsername && it.enabled }) throw AdminInput("Bot is stopped")
        val user = UsersService.User(userId, username, locale, state.nextUserId, botUsername)
        update { it.copy(users = it.users + FleetUser(user), nextUserId = it.nextUserId + 1) }
        return user
    }

    override fun getChat(botUsername: String, chatId: Long) =
        snapshot().chats.firstOrNull { it.botUsername == botUsername && it.chatId == chatId }

    override fun getChats(botUsername: String, userIds: Collection<Long>) =
        snapshot().chats.filter { it.botUsername == botUsername && it.userId in userIds }

    override fun getChatsByBotUserIds(botUsername: String, botUserIds: Collection<Long>) =
        snapshot().chats.filter { it.botUsername == botUsername && it.botUserId in botUserIds }

    override fun getChats(botUsername: String, accessType: AccessType) = when (accessType) {
        AccessType.BOT_ADMIN -> findBotAdmins(botUsername)
        AccessType.SERVICE_ADMIN -> findServiceAdmins(botUsername)
        AccessType.CREATOR -> findCreators(botUsername)
        else -> snapshot().chats.filter { it.botUsername == botUsername }
    }

    @Synchronized
    override fun createNewChat(userId: Long, botUsername: String, chatId: Long): UsersService.Chat {
        getChat(botUsername, chatId)?.let { return it }
        val user = getUser(botUsername, userId) ?: throw AdminInput("User was removed")
        val chat = UsersService.Chat(userId, botUsername, chatId, true, user.botUserId)
        update { it.copy(chats = it.chats + chat) }
        return chat
    }

    override fun setChatEnabled(botUsername: String, chatId: Long, enabled: Boolean) {
        update { state ->
            state.copy(chats = state.chats.map { if (it.botUsername == botUsername && it.chatId == chatId) it.copy(enabled = enabled) else it })
        }
    }

    override fun hasUserAccessToCommand(botUsername: String, userChat: UsersService.UserChat?, command: BotCommand): Boolean {
        val state = snapshot()
        val bot = state.bots.firstOrNull { it.username == botUsername } ?: return false
        val name = command.name.lowercase()
        if (!bot.enabled || bot.commands[name] == false) return false
        val fleetUser = userChat?.let { chat -> state.users.firstOrNull { it.user.botUserId == chat.user.botUserId } }
        if (userChat != null && fleetUser?.active != true) return false
        val memberships = state.groups.filter { fleetUser?.user?.botUserId in it.members }
        return (memberships.isEmpty() || memberships.any { it.commands[name] != false }) &&
            super<PermissionsService>.hasUserAccessToCommand(botUsername, userChat, command)
    }

    override fun checkUserAccessToCommand(botUsername: String, userChat: UsersService.UserChat, command: BotCommand): Boolean =
        command.accessType == AccessType.ANONYMOUS || getUserAccess(botUsername, userChat.user) != AccessType.ANONYMOUS

    override fun getUserAccess(botUsername: String, user: UsersService.User) =
        snapshot().users.firstOrNull { it.user.botUsername == botUsername && it.user.userId == user.userId }?.role ?: AccessType.ANONYMOUS

    override fun isUserBotAdmin(user: UsersService.User, botUsername: String) = getUserAccess(botUsername, user) == AccessType.BOT_ADMIN

    override fun isUserServiceAdmin(user: UsersService.User): Boolean {
        val state = snapshot()
        return user.userId in state.superAdmins || state.serviceRoles[user.userId] == AccessType.SERVICE_ADMIN
    }

    override fun isUserCreator(user: UsersService.User) = snapshot().serviceRoles[user.userId] == AccessType.CREATOR

    override fun findUsers(botUsername: String) = getChats(botUsername, AccessType.USER)

    override fun findBotAdmins(botUsername: String) = getChats(botUsername, findBotAdminUserIds(botUsername))

    override fun findServiceAdmins(botUsername: String) = getChats(botUsername, findServiceAdminUserIds())

    override fun findCreators(botUsername: String) = getChats(botUsername, serviceUsers(AccessType.CREATOR))

    override fun findServiceAdminUserIds() = snapshot().superAdmins.keys + serviceUsers(AccessType.SERVICE_ADMIN)

    override fun findBotAdminUserIds(botUsername: String) =
        snapshot().users.filter { it.user.botUsername == botUsername && it.active && it.role == AccessType.BOT_ADMIN }.map { it.user.userId }

    private fun serviceUsers(role: AccessType) = snapshot().serviceRoles.filterValues { it == role }.keys

    override fun setUserAccess(user: UsersService.User, accessType: AccessType) {
        canBeAppliedToServiceLevel(accessType)
        update { it.copy(serviceRoles = it.serviceRoles + (user.userId to accessType)) }
    }

    override fun setUserAccess(user: UsersService.User, botUsername: String, accessType: AccessType) {
        canBeAppliedToBotLevel(accessType)
        update { state ->
            state.copy(users = state.users.map {
                if (it.user.botUsername == botUsername && it.user.userId == user.userId) it.copy(role = accessType) else it
            })
        }
    }

    override fun removeServiceAdmin(userId: Long) {
        update { if (it.serviceRoles[userId] == AccessType.SERVICE_ADMIN) it.copy(serviceRoles = it.serviceRoles - userId) else it }
    }

    override fun removeBotAdmin(user: UsersService.User, botUsername: String) = setUserAccess(user, botUsername, AccessType.USER)

    // Managed approval uses authenticated decisions on durable requests.
    override fun validateApproveCodeForUser(user: UsersService.User, botUsername: String, accessType: AccessType, inputCode: String) = false

    override fun validateApproveCodeForUser(user: UsersService.User, accessType: AccessType, inputCode: String) = false

    override fun saveApproveCodeForUser(user: UsersService.User, accessType: AccessType, approveCode: String) = Unit

    override fun saveApproveCodeForUser(user: UsersService.User, botUsername: String, accessType: AccessType, approveCode: String) = Unit

    override fun getUserPreferences(botUsername: String, userId: Long) =
        snapshot().preferences.filter { it.botUsername == botUsername && it.userId == userId }.map(StoredPreference::preference)

    override fun getUserPreference(botUsername: String, userId: Long, preferenceName: String) =
        getUserPreferences(botUsername, userId).firstOrNull { it.preferenceName == preferenceName }

    override fun getPreferencesByName(botUsername: String, preferenceName: String) =
        snapshot().preferences.filter { it.botUsername == botUsername && it.preferenceName == preferenceName }.map(StoredPreference::preference)

    override fun saveUserPreference(preference: UserPreference): UserPreference {
        val entry = StoredPreference(preference.botUsername, preference.userId, preference.preferenceName, preference.value)
        update { state -> state.copy(preferences = state.preferences.filterNot { it.sameKey(entry) } + entry) }
        return preference.copy()
    }

    override fun deleteUserPreference(botUsername: String, userId: Long, preferenceName: String) {
        val entry = StoredPreference(botUsername, userId, preferenceName, null)
        update { state -> state.copy(preferences = state.preferences.filterNot { it.sameKey(entry) }) }
    }

    private fun StoredPreference.sameKey(other: StoredPreference) =
        botUsername == other.botUsername && userId == other.userId && preferenceName == other.preferenceName

    private companion object {
        fun openDatabase(properties: AdminProperties): java.sql.Connection {
            val directory = properties.dataDirectory.toAbsolutePath().normalize()
            require(';' !in directory.toString()) { "Invalid admin data directory" }
            val ownerOnly = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
            if (!Files.isDirectory(directory)) {
                if ("posix" in directory.fileSystem.supportedFileAttributeViews()) {
                    Files.createDirectories(directory, ownerOnly)
                } else {
                    Files.createDirectories(directory)
                }
            }
            val keyFile = directory.resolve("database.key")
            if (!Files.exists(keyFile)) {
                require(!Files.exists(directory.resolve("state.mv.db"))) { "Admin database key is missing" }
                val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
                val temporary = if ("posix" in directory.fileSystem.supportedFileAttributeViews()) {
                    Files.createTempFile(directory, "database-", ".key", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
                } else {
                    Files.createTempFile(directory, "database-", ".key")
                }
                try {
                    Files.writeString(temporary, Base64.getUrlEncoder().withoutPadding().encodeToString(bytes))
                    Files.move(temporary, keyFile, StandardCopyOption.ATOMIC_MOVE)
                } finally {
                    Files.deleteIfExists(temporary)
                }
            }
            val key = Files.readString(keyFile).trim()
            require(key.matches(Regex("[a-zA-Z0-9_-]{43}"))) { "Invalid admin database key" }
            return DriverManager.getConnection("jdbc:h2:file:${directory.resolve("state")};CIPHER=AES", "sa", "$key ")
        }
    }
}
