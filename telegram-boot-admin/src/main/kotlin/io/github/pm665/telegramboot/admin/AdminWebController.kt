package io.github.pm665.telegramboot.admin

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseCookie
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.servlet.View
import java.time.Duration

@Controller
@RequestMapping("\${telegram-boot.admin.path:/tg-boot-admin}")
internal class AdminWebController(
    private val service: AdminService,
    private val screens: AdminScreens,
    private val login: AdminLogin,
    private val properties: AdminProperties,
) {
    @GetMapping("", "/")
    fun index(request: HttpServletRequest, response: HttpServletResponse): View? {
        val session = session(request) ?: return redirect(response, base(request) + "/login")
        val page = request.page()
        return try {
            val screen = screens.show(session.identity, page)
            headers(response)
            adminScreenView(base(request), page, screen, session.csrf)
        } catch (error: AdminInput) {
            failure(request, response, error, 404)
        }
    }

    @GetMapping("/login")
    fun loginPage(request: HttpServletRequest, response: HttpServletResponse): View? {
        if (session(request) != null) return redirect(response, base(request))
        return loginForm(request, response)
    }

    @PostMapping("/login")
    fun loginSubmit(request: HttpServletRequest, response: HttpServletResponse): View? {
        if (!AdminLogin.matches(request.cookie(CHALLENGE), request.getParameter("csrf"))) {
            return loginForm(request, response, "Open the sign-in form and try again", 403)
        }
        val result = login.redeem(request.getParameter("code").orEmpty().trim(), request.remoteAddr)
            ?: return loginForm(request, response, "Code is invalid or expired", 401)
        login.end(request.cookie(SESSION))
        cookie(request, response, SESSION, result.token, properties.sessionDuration)
        cookie(request, response, CHALLENGE, "", Duration.ZERO)
        return redirect(response, base(request))
    }

    @PostMapping("/save")
    fun save(request: HttpServletRequest, response: HttpServletResponse): View? {
        val session = session(request) ?: return redirect(response, base(request) + "/login")
        if (!AdminLogin.matches(session.csrf, request.getParameter("csrf"))) {
            return failure(request, response, AdminInput("Invalid form token"), 403)
        }
        val page = request.page()
        return try {
            val screen = screens.show(session.identity, page)
            if (screen.fields.isEmpty()) throw AdminInput("This page has no edit form")
            val fields = screen.fields.mapNotNull { field ->
                val value = request.getParameter(field.name) ?: return@mapNotNull null
                val original = request.getParameter("original_${field.name}").orEmpty()
                if (page.kind == "new-bot" || page.kind == "new-group" || value != original) field.name to value else null
            }.toMap()
            val result = service.save(session.identity, page, fields)
            if (!service.isAuthorized(session.identity)) return redirect(response, base(request) + "/login")
            // A successful POST renders a result page with an explicit return link to avoid resubmission.
            headers(response)
            adminReturnView(result, adminHref(base(request), screen.back), "Return")
        } catch (error: AdminInput) {
            failure(request, response, error, 409)
        }
    }

    @PostMapping("/logout")
    fun logout(request: HttpServletRequest, response: HttpServletResponse): View? {
        val session = session(request) ?: return redirect(response, base(request) + "/login")
        if (!AdminLogin.matches(session.csrf, request.getParameter("csrf"))) {
            return failure(request, response, AdminInput("Invalid form token"), 403)
        }
        login.end(request.cookie(SESSION))
        cookie(request, response, SESSION, "", Duration.ZERO)
        return redirect(response, base(request) + "/login")
    }

    private fun loginForm(
        request: HttpServletRequest, response: HttpServletResponse, message: String = "", status: Int = 200,
    ): View {
        val csrf = AdminLogin.secret()
        cookie(request, response, CHALLENGE, csrf, Duration.ofMinutes(10))
        headers(response)
        response.status = status
        return adminLoginView(base(request), normalizeBotName(properties.botUsername), csrf, message)
    }

    private fun failure(request: HttpServletRequest, response: HttpServletResponse, error: AdminInput, status: Int): View {
        headers(response)
        response.status = status
        return adminReturnView(error.message ?: "Request failed", base(request), "Return to dashboard")
    }

    private fun session(request: HttpServletRequest) = login.session(request.cookie(SESSION))

    private fun HttpServletRequest.cookie(name: String) = cookies?.firstOrNull { it.name == name }?.value

    private fun HttpServletRequest.page() = AdminPage(
        getParameter("view")?.take(40) ?: "home", getParameter("id").orEmpty().take(80),
        getParameter("parent").orEmpty().take(80), getParameter("q").orEmpty().take(100),
        getParameter("page")?.toIntOrNull() ?: 0,
    )

    private fun base(request: HttpServletRequest) = request.contextPath + properties.path

    private fun cookie(request: HttpServletRequest, response: HttpServletResponse, name: String, value: String, age: Duration) {
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(name, value).httpOnly(true).sameSite("Strict")
            .secure(properties.secureCookie).path(base(request)).maxAge(age).build().toString())
    }

    private fun redirect(response: HttpServletResponse, location: String): View? {
        headers(response)
        response.status = 303
        response.setHeader(HttpHeaders.LOCATION, location)
        return null
    }

    private fun headers(response: HttpServletResponse) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store")
        response.setHeader("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")
        response.setHeader("X-Content-Type-Options", "nosniff")
        response.setHeader("Referrer-Policy", "no-referrer")
    }

    private companion object {
        const val SESSION = "TG_BOOT_ADMIN_SESSION"
        const val CHALLENGE = "TG_BOOT_ADMIN_CHALLENGE"
    }
}
