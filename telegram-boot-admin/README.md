# Telegram Bot Administration

Add `telegram-boot-admin` alongside `telegram-boot-spring-boot-starter` in a Spring MVC application. The admin module supplies persistent implementations of `BotsService`, `UsersService`, `PermissionsService`, and `UserPreferencesService`. For a managed fleet, remove the application's fixed `BotsService` bean and move its initial bot definitions to `telegram-boot.admin.bots`. Applications that already provide their own user, permission, or preference beans need to migrate those bindings and data to the managed store before enabling the module.

Create a dedicated bot in Telegram and configure its username and token. The admin bot has its own command dispatcher and uses the same Telegram API endpoint as the fleet, including the embedded emulator when enabled.

```yaml
telegram-boot:
  admin:
    enabled: true
    bot-username: my_admin_bot
    bot-token: ${TELEGRAM_ADMIN_BOT_TOKEN}
    initial-super-admin-id: ${TELEGRAM_INITIAL_SUPER_ADMIN_ID}
    path: /tg-boot-admin
    session-duration: 1h
    data-directory: .telegram-boot-admin
    bots:
      - username: example_bot
        token: ${TELEGRAM_EXAMPLE_BOT_TOKEN}
        enabled: true
```

Both admin interfaces require `enabled: true` and nonblank bot credentials. Set the initial super admin ID to the verified **numeric Telegram user ID** of the operator. On an empty grant store, the service adds that user. Subsequent startups respect stored grants, and the last super admin cannot be revoked through either interface. Remove the bootstrap setting from deployment configuration after provisioning.

A user can send `/iAmSuperAdmin` to the admin bot in private chat to request access. A different super admin approves it under **Role requests**. Fleet users request the bot admin role by sending `/iAmAdmin` to the relevant fleet bot. Those requests appear in the same list.

## Sign in

1. Open a private conversation with the admin bot as a super admin. Send `/start` and select **/login · Get web login code**, or send `/login` directly.
2. Open the URL from the bot's reply and paste the one-time code into the sign-in form. The code expires after five minutes.
3. The browser session expires after the configured duration, one hour by default. Revoking the super admin grant invalidates that user's session, unused codes, and admin bot access. After a service restart, request a new code.

For a deployment, set `telegram-boot.admin.public-url` to the full browser-facing URL, such as `https://bots.example.com/tg-boot-admin`. The bot uses a localhost URL with the app's port and admin path by default.

Serve deployment traffic over HTTPS. The session cookie defaults to Secure. Use `secure-cookie: false` for loopback HTTP development, as in the sample. If the host app has a Spring Security filter chain, configure it to pass the admin path through to the admin controller, which checks its own session and form tokens. Keep the host rules for its other routes.

## Manage bots, users, and commands

- Use `/start` in the admin bot, or open the web dashboard. Open **Fleet bots** to add a bot, then open a bot to view its status, enable, stop, or remove it, manage users, and edit command access. The **Enabled** field sets the bot's desired state. An enabled bot whose startup failed displays **Failed to start** and is retried when the service restarts. Save its settings to retry immediately.
- Use the bot's **Search**, **Next page**, **Back**, and **Cancel** buttons to navigate. Edits stay in the current draft until you select **Save**. The web forms also require **Save**. Cancel discards the draft in either interface.
- When the bot prompts for a fleet token on real Telegram, send an `env:VARIABLE_NAME` reference to a variable available to the app, or use the password field on the web form. The local emulator sample accepts synthetic tokens in chat.
- Open **User groups** to create a group, then choose **Members by bot** and select users on that bot. Group command settings apply wherever the group has members. A bot-level disable takes precedence. Otherwise, a user with memberships gets access if any of their groups enables the command. Commands default to enabled and still require their declared role.
- The command inventory comes from registered fleet commands. User preferences are read-only in both management interfaces. Both interfaces use the same saved data. Concurrent saves to the same field follow the last committed edit, changes to different fields are merged, and a save after removal fails.

## Data and restarts

Keep `data-directory` on a persistent, private volume and back up both `state.mv.db` and `database.key` together. The H2 database is encrypted with the companion key. This store is designed for **one running service instance per data directory**. The configured fleet seeds the database once. Thereafter, edit fleet contents through either admin interface.

The dashboard uses Compose HTML server-side rendering. The two Spring MVC adapter sources are from
[spring-compose-html revision 441fda2](https://github.com/sdeleuze/spring-compose-html/tree/441fda27a81b4a7ecd6a8d6af69fb92ffb20778c/spring-compose-html-webmvc)
under Apache 2.0. They are kept in this module so builds can resolve the integration while the upstream Maven repository is unavailable.
