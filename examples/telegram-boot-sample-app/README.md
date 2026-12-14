# Telegram Boot sample

From the checkout root with JDK 21 and Gradle 8.14.3, run:

```sh
gradle :examples:telegram-boot-sample-app:bootRun
```

The sample defaults to the embedded emulator. Open <http://localhost:18790/> to chat with `sample_bot`, `second_sample_bot`, and `sample_admin_bot`. The fleet bots offer `/start` for the command menu, `/hello` for a greeting, and `/whoami` for the user's details. The [admin dashboard](http://localhost:8080/tg-boot-admin) serves the same management actions as the dedicated admin bot. Set `SERVER_PORT` if port 8080 is occupied.

## Sign in locally

In the emulator, select Telegram user ID **9001** and open a private chat with `sample_admin_bot`. This is the sample's provisioned super admin. Send `/start` and select **/login · Get web login code**. Open the URL from the reply and submit the code.

Use any other emulator user to try the approval flow. Send `/iAmSuperAdmin` as that user, switch back to user 9001, and approve the request under **Role requests** in either admin interface.

## Verify persistence

1. As emulator user **123**, use `/start` and execute `/hello` on both fleet bots.
2. Sign in as user 9001. Open **User groups**, create a group, disable **hello** under **Command access**, and add user 123 to that group under **Members by bot → sample_bot**.
3. Open **Fleet bots → second_sample_bot**, set **Enabled** to **No**, and save. Its status changes to **Stopped**. As user 123, verify that `sample_bot` omits `/hello` from `/start` and denies a direct `/hello`. The second bot sends no new replies.
4. Stop and restart the app with the same command. Sign in again using a fresh code and verify that the group restriction and stopped status still apply. The emulator's chat history resets, so start a new chat with the first bot to repeat the command check.

The sample stores data in `.telegram-boot-admin` under the sample project directory. Configure a separate `telegram-boot.admin.data-directory` for repeatable clean runs. See the [admin module guide](../../telegram-boot-admin/README.md) for real Telegram setup. Use an explicit non-emulator Spring profile with your deployment configuration for that setup.
