package io.github.pm665.telegramboot.admin

internal data class AdminPage(
    val kind: String = "home",
    val id: String = "",
    val parent: String = "",
    val query: String = "",
    val page: Int = 0,
)

internal data class AdminLink(val label: String, val page: AdminPage)

internal data class AdminField(
    val name: String,
    val label: String,
    val value: String = "",
    val options: Map<String, String> = emptyMap(),
    val secret: Boolean = false,
)

internal data class AdminScreen(
    val title: String,
    val details: List<String> = emptyList(),
    val links: List<AdminLink> = emptyList(),
    val fields: List<AdminField> = emptyList(),
    val searchable: Boolean = false,
    val back: AdminPage = AdminPage(),
)

internal class AdminScreens(private val service: AdminService) {
    fun show(identity: AdminIdentity, page: AdminPage): AdminScreen {
        val state = service.snapshot(identity)
        return when (page.kind) {
            "home" -> AdminScreen(
                "Telegram Bot Administration",
                links = listOf(
                    link("Fleet bots", "bots"),
                    link("User groups", "groups"),
                    link("Fleet commands", "commands"),
                    link("Role requests", "requests"),
                    link("Super admins", "super-admins"),
                ),
            )
            "bots" -> listing(
                page,
                "Fleet bots",
                state.bots.sortedBy { it.username }.map { link("@${it.username} · ${service.status(it)}", "bot", it.id) },
                listOf(link("Add bot", "new-bot")),
            )
            "new-bot" -> AdminScreen(
                "Add bot",
                fields = listOf(
                    AdminField("username", "Bot username"),
                    AdminField("token", "Telegram token", secret = true),
                    flag("enabled", "Enabled", true),
                ),
                back = AdminPage("bots"),
            )
            "bot" -> {
                val bot = state.bot(page.id)
                AdminScreen(
                    "@${bot.username}",
                    details = listOf("Status: ${service.status(bot)}", "Desired state: ${if (bot.enabled) "Enabled" else "Disabled"}"),
                    links = listOf(link("Users", "users", bot.id), link("Command access", "bot-commands", bot.id)),
                    fields = listOf(flag("enabled", "Enabled", bot.enabled), AdminField("token", "Replace token", secret = true)) +
                        flag("remove", "Remove bot", false),
                    back = AdminPage("bots"),
                )
            }
            "users" -> {
                val bot = state.bot(page.id)
                listing(page, "Users of @${bot.username}", state.usersOf(bot).map { user ->
                    link(user.label(), "user", user.user.botUserId.toString())
                }, back = AdminPage("bot", bot.id))
            }
            "user" -> {
                val user = state.user(page.id.toLongOrNull() ?: throw AdminInput("Invalid user"))
                val bot = state.bots.firstOrNull { it.username == user.user.botUsername } ?: throw AdminInput("Bot was removed")
                val prefs = state.preferences.filter { it.botUsername == bot.username && it.userId == user.user.userId }
                AdminScreen(
                    user.label(),
                    details = listOf("@${bot.username}", "Preferences (read-only)") +
                        prefs.map { "${it.preferenceName}: ${it.value.orEmpty()}" }.ifEmpty { listOf("No saved preferences") },
                    fields = listOf(
                        flag("active", "Active", user.active),
                        AdminField("role", "Bot role", user.role.name, AdminService.Permissions.allowedBotRoles.associate { it.name to it.name }),
                        AdminField(
                            "serviceRole",
                            "Service role",
                            state.serviceRoles[user.user.userId]?.name ?: "none",
                            mapOf("none" to "None") + AdminService.Permissions.allowedServiceRoles.associate { it.name to it.name },
                        ),
                    ),
                    back = AdminPage("users", bot.id),
                )
            }
            "groups" -> listing(
                page,
                "User groups",
                state.groups.sortedBy { it.name.lowercase() }.map { link(it.name, "group", it.id) },
                listOf(link("Create group", "new-group")),
            )
            "new-group" -> AdminScreen(
                "Create group", fields = listOf(AdminField("name", "Group name")), back = AdminPage("groups"),
            )
            "group" -> {
                val group = state.group(page.id)
                AdminScreen(
                    group.name,
                    links = listOf(link("Members by bot", "member-bots", group.id), link("Command access", "group-commands", group.id)),
                    fields = listOf(AdminField("name", "Group name", group.name)),
                    back = AdminPage("groups"),
                )
            }
            "member-bots" -> {
                val group = state.group(page.id)
                listing(page, "${group.name} · Fleet bots", state.bots.sortedBy { it.username }.map { bot ->
                    link("@${bot.username}", "members", group.id, bot.id)
                }, back = AdminPage("group", group.id))
            }
            "members" -> {
                val group = state.group(page.id)
                val bot = state.bot(page.parent)
                listing(page, "${group.name} · @${bot.username}", state.usersOf(bot).map {
                    val label = if (it.user.botUserId in group.members) "${it.label()} · Member" else it.label()
                    link(label, "member", group.id, it.user.botUserId.toString())
                }, back = AdminPage("member-bots", group.id))
            }
            "member" -> {
                val group = state.group(page.id)
                val user = state.user(page.parent.toLongOrNull() ?: throw AdminInput("Invalid user"))
                val bot = state.bots.firstOrNull { it.username == user.user.botUsername } ?: throw AdminInput("Bot was removed")
                AdminScreen(
                    "${group.name} · ${user.label()}",
                    details = listOf("@${bot.username}"),
                    fields = listOf(flag("member", "Member", user.user.botUserId in group.members)),
                    back = AdminPage("members", group.id, bot.id),
                )
            }
            "commands" -> listing(
                page,
                "Fleet commands",
                service.commandNames().map { link("/$it", "command", it) },
            )
            "command" -> {
                val name = canonicalCommand(page.id)
                AdminScreen(
                    "/$name",
                    links = listOf(link("Access by bot", "command-bots", name), link("Access by group", "command-groups", name)),
                    back = AdminPage("commands"),
                )
            }
            "command-bots" -> {
                val name = canonicalCommand(page.id)
                listing(page, "/$name · Fleet bots", state.bots.sortedBy { it.username }.map {
                    link("@${it.username} · ${label(it.commands[name.lowercase()] != false)}", "bot-command", it.id, name)
                }, back = AdminPage("command", name))
            }
            "command-groups" -> {
                val name = canonicalCommand(page.id)
                listing(page, "/$name · Groups", state.groups.sortedBy { it.name.lowercase() }.map {
                    link("${it.name} · ${label(it.commands[name.lowercase()] != false)}", "group-command", it.id, name)
                }, back = AdminPage("command", name))
            }
            "bot-commands", "group-commands" -> {
                val bot = if (page.kind == "bot-commands") state.bot(page.id) else null
                val group = if (bot == null) state.group(page.id) else null
                val access = bot?.commands ?: requireNotNull(group).commands
                val kind = if (bot != null) "bot" else "group"
                listing(page, "Commands · ${bot?.let { "@${it.username}" } ?: group?.name}", service.commandNames().map {
                    link("/$it · ${label(access[it.lowercase()] != false)}", "$kind-command", page.id, it)
                }, back = AdminPage(kind, page.id))
            }
            "bot-command", "group-command" -> {
                val name = canonicalCommand(page.parent)
                val bot = if (page.kind == "bot-command") state.bot(page.id) else null
                val group = if (bot == null) state.group(page.id) else null
                val access = bot?.commands ?: requireNotNull(group).commands
                AdminScreen(
                    "/$name · ${bot?.let { "@${it.username}" } ?: group?.name}",
                    fields = listOf(flag("enabled", "Access", access[name.lowercase()] != false)),
                    back = AdminPage(if (bot != null) "bot-commands" else "group-commands", page.id),
                )
            }
            "requests" -> listing(page, "Role requests", state.requests.map {
                link(requestLabel(state, it), "request", it.id)
            })
            "request" -> {
                val request = state.requests.firstOrNull { it.id == page.id } ?: throw AdminInput("Request was already handled")
                AdminScreen(
                    requestLabel(state, request),
                    fields = listOf(AdminField("decision", "Decision", "", mapOf("" to "Choose a decision", "approve" to "Approve", "reject" to "Reject"))),
                    back = AdminPage("requests"),
                )
            }
            "super-admins" -> listing(page, "Super admins", state.superAdmins.keys.sorted().map {
                link("Telegram user $it", "super-admin", it.toString())
            })
            "super-admin" -> {
                val id = page.id.toLongOrNull() ?: throw AdminInput("Invalid user")
                if (id !in state.superAdmins) throw AdminInput("Super admin role was already removed")
                AdminScreen(
                    "Super admin · Telegram user $id",
                    fields = listOf(flag("revoke", "Revoke role", false)),
                    back = AdminPage("super-admins"),
                )
            }
            else -> throw AdminInput("Unknown page")
        }
    }

    private fun listing(
        page: AdminPage,
        title: String,
        entries: List<AdminLink>,
        actions: List<AdminLink> = emptyList(),
        back: AdminPage = AdminPage(),
    ): AdminScreen {
        val filtered = entries.filter { it.label.contains(page.query.trim(), ignoreCase = true) }
        val lastPage = ((filtered.size - 1) / PAGE_SIZE).coerceAtLeast(0)
        val current = page.page.coerceIn(0, lastPage)
        val links = actions + filtered.drop(current * PAGE_SIZE).take(PAGE_SIZE) +
            listOfNotNull(
                AdminLink("Previous page", page.copy(page = current - 1)).takeIf { current > 0 },
                AdminLink("Next page", page.copy(page = current + 1)).takeIf { current < lastPage },
            )
        val details = if (filtered.isEmpty()) listOf("No results") else listOf("Page ${current + 1} of ${lastPage + 1} · ${filtered.size} results")
        return AdminScreen(title, details, links, searchable = true, back = back)
    }

    private fun canonicalCommand(value: String) =
        service.commandNames().firstOrNull { it.equals(value, ignoreCase = true) } ?: throw AdminInput("Command was removed")

    private fun requestLabel(state: AdminState, request: RoleRequest): String {
        val user = request.username?.let { "@$it (${request.userId})" } ?: request.userId.toString()
        val role = request.botUserId?.let { "Bot admin of @${state.user(it).user.botUsername}" } ?: "Super admin"
        return "$role · $user"
    }

    private fun AdminState.usersOf(bot: FleetBot) = users.filter { it.user.botUsername == bot.username }.sortedBy { it.user.userId }

    private fun FleetUser.label() = user.username?.let { "@$it (${user.userId})" } ?: "User ${user.userId}"

    private fun label(enabled: Boolean) = if (enabled) "Enabled" else "Disabled"

    private fun flag(name: String, title: String, enabled: Boolean) =
        AdminField(name, title, enabled.toString(), mapOf("true" to "Yes", "false" to "No"))

    private fun link(label: String, kind: String, id: String = "", parent: String = "") = AdminLink(label, AdminPage(kind, id, parent))

    private companion object {
        const val PAGE_SIZE = 6
    }
}
