package io.github.pm665.telegramboot.ports

fun interface BotAdminRequests {
    fun request(botUsername: String, user: UsersService.User)
}
