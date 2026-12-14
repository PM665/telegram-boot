import com.sun.net.httpserver.HttpServer
import io.github.pm665.telegramboot.ports.UserPreferencesService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.web.util.HtmlUtils
import org.telegram.telegrambots.meta.TelegramUrl
import sample.SampleApplication
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration

class AdminE2eTest {
    @TempDir
    private lateinit var directory: Path

    @Test
    fun `private code is single use and active sessions expire at the configured duration`() {
        app("path=/operator/control", "session-duration=3s").use { app ->
            val admin = app.user(9001)
            val browser = app.browser("/operator/control")
            assertThat(browser.get().statusCode()).isEqualTo(303)
            assertThat(app.browser().get().statusCode()).isEqualTo(404)
            val code = admin.code("http://localhost:${app.port}/operator/control")
            val signedIn = browser.signIn(code)
            assertThat(signedIn.statusCode()).isEqualTo(303)
            assertThat(signedIn.headers().allValues("set-cookie")).anyMatch { it.contains("Max-Age=3") }
            assertThat(browser.get().body()).contains("Telegram Bot Administration")
            assertThat(app.browser("/operator/control").signIn(code).statusCode()).isEqualTo(401)
            Thread.sleep(3100)
            assertThat(browser.get().statusCode()).isEqualTo(303)
        }
    }

    @Test
    fun `fresh instance requires bootstrap and another super admin can grant and revoke access`() {
        app(bootstrap = false).use { app ->
            val random = app.user(9230)
            val menu = random.command(ADMIN, "/iAmSuperAdmin", "Super admin request submitted")
            assertThat(menu["text"]).isEqualTo("Super admin request submitted")
            random.command(ADMIN, "/start", "Super admin access required")
            random.command(ADMIN, "/login", "Super admin access required")
        }
        app("public-url=https://bots.example.com/operations").use { app ->
            val first = app.user(9001)
            val login = ChatMenu(first).start().press("/login · Get web login code").entry
            val firstBrowser = app.browser()
            val cookie = firstBrowser.signIn(login.loginCode("https://bots.example.com/operations"))
            assertThat(cookie.headers().allValues("set-cookie")).anyMatch { it.contains("Max-Age=3600") }
            val requests = firstBrowser.follow(firstBrowser.get().body(), "Role requests")
            val request = firstBrowser.follow(requests, "Super admin · @user9230 (9230)")
            assertThat(firstBrowser.save(request, "decision" to "approve").body()).contains("Saved")
            val second = app.user(9230)
            second.command(ADMIN, "/admin", "Telegram Bot Administration")
            val secondBrowser = app.browser()
            assertThat(secondBrowser.signIn(second.code()).statusCode()).isEqualTo(303)
            assertThat(secondBrowser.get().body()).contains("Fleet bots")
            val outstanding = second.code()
            val admins = firstBrowser.follow(firstBrowser.get().body(), "Super admins")
            val revoke = firstBrowser.follow(admins, "Telegram user 9230")
            assertThat(firstBrowser.save(revoke, "revoke" to "true").body()).contains("Saved")
            assertThat(secondBrowser.get().statusCode()).isEqualTo(303)
            assertThat(app.browser().signIn(outstanding).statusCode()).isEqualTo(401)
            second.command(ADMIN, "/admin", "Super admin access required")
        }
    }

    @Test
    fun `configuration omits both interfaces when disabled or incomplete`() {
        listOf("enabled=false", "bot-token=", "bot-username=").forEach { override ->
            app(override).use { app ->
                assertThat(app.browser().get().statusCode()).isEqualTo(404)
                assertThat(app.user(9800).bots()).noneMatch { it["username"] == ADMIN }
            }
        }
    }

    @Test
    fun `command precedence user administration and bot web changes survive restart`() {
        app().use { app ->
            val fleetUser = app.user(123)
            fleetUser.assertHelloAccess(FIRST, true)
            fleetUser.assertHelloAccess(SECOND, true)
            fleetUser.command(FIRST, "/iAmSuperAdmin", "Commands")
            fleetUser.command(FIRST, "/iAmAdmin", "Bot admin request submitted")
            app.context.getBean(UserPreferencesService::class.java).saveUserPreference(FIRST, 123, "timezone", "UTC")

            val admin = app.user(9001)
            val browser = app.browser()
            browser.signIn(admin.code())
            val requestList = browser.follow(browser.get().body(), "Role requests")
            assertThat(browser.save(browser.follow(requestList, "Bot admin of @$FIRST · @user123 (123)"), "decision" to "approve").body())
                .contains("Saved")
            val user = browser.page("user", browser.fleetUser(browser.botId(FIRST), 123))
            assertThat(user).contains("Preferences (read-only)", "timezone: UTC", "value=\"BOT_ADMIN\" selected").doesNotContain("name=\"timezone\"")
            val cancel = browser.follow(user, "Cancel")
            assertThat(cancel).contains("user123")
            assertThat(browser.page("user", browser.fleetUser(browser.botId(FIRST), 123))).contains("value=\"true\" selected")
            browser.save(user, "active" to "false")
            val before = fleetUser.lastSeq(FIRST)
            fleetUser.send(FIRST, "/hello")
            Thread.sleep(350)
            assertThat(fleetUser.history(FIRST).filter { it.sequence() > before }).noneMatch { it["from"] == "bot" }
            val bot = ChatMenu(admin)
            bot.start()
            bot.press("Fleet bots")
            bot.press("@$FIRST · Running")
            bot.press("Users")
            bot.press("@user123 (123)").containsText("timezone: UTC")
            bot.choose("Active: No", "Yes")
            bot.press("Save")
            assertThat(browser.page("user", browser.fleetUser(browser.botId(FIRST), 123))).contains("value=\"true\" selected")
            bot.start()
            bot.press("Fleet commands").containsText("/hello").excludesText("/iAmSuperAdmin")
            bot.press("/hello")
            bot.press("Access by bot")
            bot.press("@$FIRST · Enabled")
            bot.press("Access: Yes")
            bot.press("No")
            fleetUser.assertHelloAccess(FIRST, true)
            bot.press("Cancel").containsText("Cancelled")
            fleetUser.assertHelloAccess(FIRST, true)
            bot.start()
            bot.press("Fleet bots")
            bot.press("@$FIRST · Running")
            bot.press("Command access")
            bot.press("/hello · Enabled")
            bot.choose("Access: Yes", "No")
            bot.press("Save")
            assertThat(browser.page("bot-command", browser.botId(FIRST), "hello")).contains("value=\"false\" selected")
            fleetUser.assertHelloAccess(FIRST, false)

            bot.start()
            bot.press("User groups")
            bot.press("Create group")
            bot.press("Group name")
            bot.type("Restricted")
            bot.press("Save")
            val denied = browser.groupId("Restricted")
            bot.press("Restricted")
            bot.press("Members by bot")
            bot.press("@$FIRST")
            bot.press("@user123 (123)")
            bot.choose("Member: No", "Yes")
            bot.press("Save")
            val allowed = browser.createGroup("Allowed")
            val userId = browser.fleetUser(browser.botId(FIRST), 123)
            browser.save(browser.page("group-command", denied, "hello"), "enabled" to "false")
            assertThat(browser.page("member", denied, userId)).contains("value=\"true\" selected")
            browser.save(browser.page("member", allowed, userId), "member" to "true")
            fleetUser.assertHelloAccess(FIRST, false)
            browser.save(browser.page("bot-command", browser.botId(FIRST), "hello"), "enabled" to "true")
            fleetUser.assertHelloAccess(FIRST, true)
            browser.save(browser.page("member", allowed, userId), "member" to "false")
            fleetUser.assertHelloAccess(FIRST, false)
            fleetUser.assertHelloAccess(SECOND, true)
            browser.save(browser.page("bot", browser.botId(SECOND)), "enabled" to "false")
            assertThat(browser.page("bot", browser.botId(SECOND))).contains("Status: Stopped")
        }
        app().use { restarted ->
            val fleetUser = restarted.user(123)
            val admin = restarted.user(9001)
            val browser = restarted.browser()
            assertThat(browser.signIn(admin.code()).statusCode()).isEqualTo(303)
            fleetUser.assertHelloAccess(FIRST, false)
            assertThat(browser.page("bot", browser.botId(SECOND))).contains("Status: Stopped", "Desired state: Disabled")
            assertThat(fleetUser.bots()).anyMatch { it["username"] == SECOND && it["online"] == false }
            assertThat(fleetUser.startChat(SECOND).statusCode()).isEqualTo(201)
            val stoppedHistory = fleetUser.lastSeq(SECOND)
            assertThat(fleetUser.send(SECOND, "/start").statusCode()).isEqualTo(200)
            Thread.sleep(350)
            assertThat(fleetUser.history(SECOND).filter { it.sequence() > stoppedHistory }).noneMatch { it["from"] == "bot" }
            assertThat(browser.page("user", browser.fleetUser(browser.botId(FIRST), 123))).contains("timezone: UTC", "BOT_ADMIN")
        }
    }

    @Test
    fun `Telegram navigation edits one message and stale web forms merge or fail after removal`() {
        app().use { app ->
            val admin = app.user(9001)
            val browser = app.browser()
            browser.signIn(admin.code())
            repeat(7) { index ->
                assertThat(browser.save(browser.page("new-group"), "name" to "Test group ${index + 1}").body()).contains("Saved")
            }

            val bot = ChatMenu(admin)
            val messageId = bot.start().entry["messageId"]
            bot.press("User groups").containsText("Page 1 of 2")
            bot.press("Next page").containsText("Page 2 of 2")
            bot.press("Search")
            bot.type("group 2").containsText("1 results")
            bot.press("Test group 2").containsText("Test group 2")
            assertThat(bot.entry["messageId"]).isEqualTo(messageId)
            bot.press("Back").containsText("1 results")
            bot.press("Cancel").containsText("Cancelled")

            bot.start()
            bot.press("Fleet bots")
            bot.press("Add bot")
            bot.press("Bot username")
            bot.type("third_sample_bot")
            bot.press("Telegram token")
            bot.type("1777:third-sample")
            bot.press("Save")
            val thirdId = browser.botId("third_sample_bot")
            assertThat(browser.page("bot", thirdId)).contains("Status: Running")
            val original = browser.page("bot", thirdId)
            bot.press("@third_sample_bot · Running")
            bot.choose("Enabled: Yes", "No")
            bot.press("Save")
            assertThat(browser.page("bot", thirdId)).contains("Status: Stopped")
            browser.save(original, "token" to "1777:new-token")
            assertThat(browser.page("bot", thirdId)).contains("Status: Stopped", "Desired state: Disabled")

            val stale = browser.page("bot", thirdId)
            bot.press("@third_sample_bot · Stopped")
            bot.press("Replace token")
            bot.type("1777:bot-edit")
            bot.press("Save")
            assertThat(browser.save(stale, "token" to "1777:web-edit", "enabled" to "true").body()).contains("Saved")
            assertThat(browser.page("bot", thirdId)).contains("Status: Running")
            val credentials = app.context.getBean(io.github.pm665.telegramboot.ports.BotsService::class.java)
            assertThat(credentials.findBotByBotUsername("third_sample_bot")?.token).isEqualTo("1777:web-edit")
            val removed = browser.page("bot", thirdId)
            bot.press("@third_sample_bot · Stopped")
            bot.choose("Remove bot: No", "Yes")
            bot.press("Save")
            assertThat(browser.save(removed, "token" to "1777:after-removal").statusCode()).isEqualTo(409)
            assertThat(browser.get("?view=bots").body()).doesNotContain("third_sample_bot")
        }
    }

    @Test
    fun `failed enabled bot is visible in both interfaces and retried on restart`() {
        app(failTelegram = true).use { app ->
            val admin = app.user(9001)
            val browser = app.browser()
            browser.signIn(admin.code())
            assertThat(browser.page("bot", browser.botId(SECOND))).contains("Failed to start", "Desired state: Enabled")
            val menu = ChatMenu(admin)
            menu.start()
            menu.press("Fleet bots").containsText("@$SECOND · Failed to start")
            assertThat(app.context.getBean(RejectingTelegramEndpoint::class.java).attempted).isTrue()
        }
        app().use { app ->
            val admin = app.user(9001)
            val browser = app.browser()
            browser.signIn(admin.code())
            assertThat(browser.page("bot", browser.botId(SECOND))).contains("Status: Running", "Desired state: Enabled")
            app.user(123).assertHelloAccess(SECOND, true)
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    class TelegramFailureConfiguration {
        @Bean
        fun rejectingEndpoint(@Qualifier("telegramEmulatorApiUrl") upstream: TelegramUrl) = RejectingTelegramEndpoint(upstream)

        @Bean
        @Primary
        fun interceptedTelegramUrl(endpoint: RejectingTelegramEndpoint) = endpoint.url
    }

    class RejectingTelegramEndpoint(upstream: TelegramUrl) : AutoCloseable {
        @Volatile var attempted = false
            private set

        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                exchange.use {
                    val path = it.requestURI.rawPath
                    if (path.endsWith("/getMe", ignoreCase = true) && path.startsWith("/bot1002:")) {
                        attempted = true
                        val body = """{"ok":false,"error_code":401,"description":"Unauthorized"}""".toByteArray()
                        it.responseHeaders.set("Content-Type", "application/json")
                        it.sendResponseHeaders(401, body.size.toLong())
                        it.responseBody.write(body)
                    } else {
                        it.responseHeaders.set("Location", "http://127.0.0.1:${upstream.port}${it.requestURI}")
                        it.sendResponseHeaders(307, -1)
                    }
                }
            }
            start()
        }
        val url = TelegramUrl("http", "127.0.0.1", server.address.port, false)
        override fun close() = server.stop(0)
    }

    private fun app(vararg properties: String, bootstrap: Boolean = true, failTelegram: Boolean = false): App {
        val args = properties.filterNot { !bootstrap && it.startsWith("initial-super-admin-id=") }
            .map { "--telegram-boot.admin.$it" }
        val common = listOf(
            "--server.port=0",
            "--telegram-boot.emulator.port=0",
            "--telegram-boot.admin.data-directory=$directory",
            "--spring.main.banner-mode=off",
            "--logging.level.org.telegram.telegrambots.longpolling.BotSession=OFF",
        )
        // A blank optional bootstrap ID overrides the sample's configured identity.
        val provision = if (bootstrap) emptyList() else listOf("--telegram-boot.admin.initial-super-admin-id=")
        val builder = SpringApplicationBuilder(SampleApplication::class.java)
        if (failTelegram) builder.sources(TelegramFailureConfiguration::class.java)
        return App(builder.run(*(common + args + provision).toTypedArray()))
    }

    private class App(val context: ConfigurableApplicationContext) : AutoCloseable {
        val port = context.environment.getRequiredProperty("local.server.port")
        private val emulatorPort = context.environment.getRequiredProperty("local.telegram-boot.emulator.port")
        fun user(id: Long) = EmulatorUser("http://127.0.0.1:$emulatorPort", id, "user$id")
        fun browser(path: String = "/tg-boot-admin") = Browser("http://127.0.0.1:$port", path)
        override fun close() = context.close()
    }

    private class Browser(private val origin: String, private val path: String) {
        private val http = HttpClient.newHttpClient()
        private val cookies = mutableMapOf<String, String>()

        fun get(query: String = "") = call("GET", path + query)
        fun signIn(code: String): HttpResponse<String> {
            val form = get("/login").body()
            return call("POST", "$path/login", mapOf("csrf" to form.inputs().getValue("csrf"), "code" to code))
        }

        fun page(kind: String, id: String = "", parent: String = "") =
            get("?view=${kind.encoded()}&id=${id.encoded()}&parent=${parent.encoded()}").let {
                assertThat(it.statusCode()).isEqualTo(200)
                it.body()
            }

        fun save(form: String, vararg changes: Pair<String, String>): HttpResponse<String> {
            val fields = form.inputs() + form.selects() + changes.toMap()
            return call("POST", "$path/save", fields)
        }

        fun follow(html: String, label: String): String = call("GET", html.link(label)).let {
            assertThat(it.statusCode()).isEqualTo(200)
            it.body()
        }

        fun createGroup(name: String): String {
            assertThat(save(page("new-group"), "name" to name).statusCode()).isEqualTo(200)
            return groupId(name)
        }

        fun groupId(name: String) = queryId(page("groups").link(name))

        fun botId(username: String): String {
            val html = page("bots")
            val label = links.findAll(html).map { HtmlUtils.htmlUnescape(it.groupValues[2]) }.first { it.startsWith("@$username · ") }
            return queryId(html.link(label))
        }

        fun fleetUser(botId: String, id: Long) = queryId(page("users", botId).link("@user$id ($id)"))

        private fun queryId(url: String) = URI.create(url).query.split('&').first { it.startsWith("id=") }.removePrefix("id=")

        private fun call(method: String, target: String, form: Map<String, String> = emptyMap()): HttpResponse<String> {
            val request = HttpRequest.newBuilder(URI.create(origin + target)).timeout(Duration.ofSeconds(8))
            if (cookies.isNotEmpty()) request.header("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
            if (method == "POST") {
                request.header("Content-Type", "application/x-www-form-urlencoded")
                request.POST(HttpRequest.BodyPublishers.ofString(form.entries.joinToString("&") { "${it.key.encoded()}=${it.value.encoded()}" }))
            }
            val response = http.send(request.build(), HttpResponse.BodyHandlers.ofString())
            response.headers().allValues("set-cookie").forEach {
                val entry = it.substringBefore(';')
                cookies[entry.substringBefore('=')] = entry.substringAfter('=')
            }
            return response
        }

        private fun String.link(label: String) = links.findAll(this).first {
            HtmlUtils.htmlUnescape(it.groupValues[2]) == label
        }.groupValues[1].let(HtmlUtils::htmlUnescape)

        private fun String.inputs() = inputs.findAll(this).associate { it.groupValues[1] to HtmlUtils.htmlUnescape(it.groupValues[2]) }

        private fun String.selects() = selects.findAll(this).mapNotNull { select ->
            selected.find(select.groupValues[2])?.let { select.groupValues[1] to HtmlUtils.htmlUnescape(it.groupValues[1]) }
        }.toMap()

        private fun String.encoded() = URLEncoder.encode(this, Charsets.UTF_8)

        private companion object {
            val links = Regex("<a href=\"([^\"]+)\">([^<]+)</a>")
            val inputs = Regex("<input (?:type=\"hidden\" )?name=\"([^\"]+)\" (?:type=\"[^\"]+\" )?value=\"([^\"]*)\"")
            val selects = Regex("<select name=\"([^\"]+)\">(.*?)</select>")
            val selected = Regex("<option value=\"([^\"]*)\" selected>")
        }
    }

    private class ChatMenu(private val user: EmulatorUser) {
        lateinit var entry: Entry
            private set

        fun start(): ChatMenu {
            entry = if (user.historyResponse(ADMIN).statusCode() == 404) {
                assertThat(user.startChat(ADMIN).statusCode()).isEqualTo(201)
                user.awaitEntry(ADMIN) { it["from"] == "bot" && it["text"] == "Telegram Bot Administration" }
            } else {
                user.command(ADMIN, "/start", "Telegram Bot Administration")
            }
            return this
        }

        fun press(label: String): ChatMenu {
            val button = entry.buttons().firstOrNull { it["text"] == label }
                ?: error("No button '$label' in ${entry.buttons()} for ${entry["text"]}")
            val start = user.lastSeq(ADMIN)
            val response = user.press(ADMIN, entry["messageId"] as Int, button.getValue("callbackData").toString())
            assertThat(response.statusCode()).describedAs("Press %s: %s", label, response.body()).isEqualTo(200)
            entry = user.awaitEntry(ADMIN) { it.sequence() > start && it["from"] == "bot" && it["text"] != null && it["action"] in listOf("text", "edit_text") }
            return this
        }

        fun type(text: String): ChatMenu {
            val start = user.lastSeq(ADMIN)
            user.send(ADMIN, text)
            entry = user.awaitEntry(ADMIN) { it.sequence() > start && it["action"] == "edit_text" }
            return this
        }

        fun choose(field: String, choice: String) = press(field).press(choice)
        fun containsText(text: String): ChatMenu {
            assertThat(entry["text"].toString() + " " + entry.buttons().joinToString()).contains(text)
            return this
        }
        fun excludesText(text: String): ChatMenu {
            assertThat(entry["text"].toString() + " " + entry.buttons().joinToString()).doesNotContain(text)
            return this
        }
    }

    private companion object {
        const val ADMIN = "sample_admin_bot"
        const val FIRST = "sample_bot"
        const val SECOND = "second_sample_bot"

        fun Entry.sequence() = this["seq"] as Int

        @Suppress("UNCHECKED_CAST")
        fun Entry.buttons() = (this["buttons"] as? List<List<Entry>>).orEmpty().flatten()

        fun EmulatorUser.lastSeq(bot: String) = if (historyResponse(bot).statusCode() == 200) history(bot).lastOrNull()?.sequence() ?: 0 else 0

        fun EmulatorUser.command(bot: String, text: String, expected: String): Entry {
            if (historyResponse(bot).statusCode() == 404) startChat(bot)
            val start = lastSeq(bot)
            assertThat(send(bot, text).statusCode()).isEqualTo(200)
            return awaitEntry(bot) {
                it.sequence() > start && it["from"] == "bot" && it["text"].toString().contains(expected, ignoreCase = false)
            }
        }

        fun EmulatorUser.code(expectedUrl: String? = null) =
            command(ADMIN, "/login", "Web login code:").loginCode(expectedUrl)

        fun Entry.loginCode(expectedUrl: String?): String {
            val reply = this["text"].toString()
            assertThat(reply).startsWith("Web login code:\n")
            expectedUrl?.let { assertThat(reply).endsWith("Admin web UI: $it") }
            val code = reply.lineSequence().elementAt(1)
            assertThat(code).matches("[A-Za-z0-9_-]{32}")
            return code
        }

        fun EmulatorUser.assertHelloAccess(bot: String, allowed: Boolean) {
            val menu = command(bot, "/start", "Commands")
            assertThat(menu.buttons().any { it["callbackData"] == "/hello" }).isEqualTo(allowed)
            if (allowed) {
                command(bot, "/hello", "Hello @user$id")
            } else {
                val start = lastSeq(bot)
                command(bot, "/hello", "Commands")
                assertThat(history(bot).filter { it.sequence() > start }).noneMatch { it["text"].toString().startsWith("Hello") }
            }
        }
    }
}
