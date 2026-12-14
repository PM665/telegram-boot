package io.github.pm665.telegramboot.admin

import androidx.compose.runtime.Composable
import org.jetbrains.compose.web.attributes.AutoComplete
import org.jetbrains.compose.web.attributes.FormMethod
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.autoComplete
import org.jetbrains.compose.web.attributes.maxLength
import org.jetbrains.compose.web.attributes.method
import org.jetbrains.compose.web.attributes.name
import org.jetbrains.compose.web.attributes.required
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Body
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.Head
import org.jetbrains.compose.web.dom.HiddenInput
import org.jetbrains.compose.web.dom.Html
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Main
import org.jetbrains.compose.web.dom.Meta
import org.jetbrains.compose.web.dom.Nav
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Style
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Title
import org.jetbrains.compose.web.dom.Ul
import org.springframework.experimental.compose.servlet.composeDocument
import org.springframework.web.util.UriComponentsBuilder

internal fun adminScreenView(base: String, page: AdminPage, screen: AdminScreen, csrf: String) = adminDocument(screen.title) {
    Nav {
        A(base) { Text("Dashboard") }
        if (page.kind != "home") A(adminHref(base, screen.back)) { Text("Back") }
        Form("$base/logout", attrs = { method(FormMethod.Post) }) {
            hiddenField("csrf", csrf)
            Button { Text("Sign out") }
        }
    }
    screen.details.forEach { P { Text(it) } }
    if (screen.searchable) {
        Form(base, attrs = { method(FormMethod.Get) }) {
            pageFields(page.copy(page = 0), includeQuery = false)
            Label {
                Text("Search ")
                Input(InputType.Text) {
                    name("q")
                    value(page.query)
                    maxLength(100)
                }
            }
            Text(" ")
            Button { Text("Search") }
        }
    }
    if (screen.links.isNotEmpty()) {
        Ul {
            screen.links.forEach { link ->
                Li { A(adminHref(base, link.page)) { Text(link.label) } }
            }
        }
    }
    if (screen.fields.isNotEmpty()) {
        Form("$base/save", attrs = {
            method(FormMethod.Post)
            autoComplete(false)
        }) {
            pageFields(page)
            hiddenField("csrf", csrf)
            screen.fields.forEach { field ->
                hiddenField("original_${field.name}", field.value)
                P {
                    Label {
                        Text("${field.label} ")
                        if (field.options.isEmpty()) {
                            Input(if (field.secret) InputType.Password else InputType.Text) {
                                name(field.name)
                                value(field.value)
                                maxLength(256)
                            }
                        } else {
                            Select(attrs = { name(field.name) }) {
                                field.options.forEach { (value, label) ->
                                    Option(value, attrs = { if (value == field.value) selected() }) { Text(label) }
                                }
                            }
                        }
                    }
                }
            }
            Button { Text("Save") }
            Text(" ")
            A(adminHref(base, screen.back)) { Text("Cancel") }
        }
    }
}

internal fun adminLoginView(base: String, botUsername: String, csrf: String, message: String) = adminDocument("Sign in") {
    P { Text("Request a one-time web login code in your private chat with @$botUsername using /login.") }
    if (message.isNotBlank()) P(attrs = { attr("role", "alert") }) { Text(message) }
    Form("$base/login", attrs = { method(FormMethod.Post) }) {
        hiddenField("csrf", csrf)
        Label {
            Text("One-time code ")
            Input(InputType.Text) {
                name("code")
                autoComplete(AutoComplete.oneTimeCode)
                maxLength(64)
                required()
            }
        }
        Text(" ")
        Button { Text("Sign in") }
    }
}

internal fun adminReturnView(title: String, href: String, label: String) = adminDocument(title) {
    P { A(href) { Text(label) } }
}

internal fun adminHref(base: String, page: AdminPage): String =
    UriComponentsBuilder.fromPath(base).queryParam("view", "{view}").queryParam("id", "{id}")
        .queryParam("parent", "{parent}").queryParam("q", "{query}").queryParam("page", page.page)
        .encode().buildAndExpand(page.kind, page.id, page.parent, page.query).toUriString()

@Composable
private fun pageFields(page: AdminPage, includeQuery: Boolean = true) {
    hiddenField("view", page.kind)
    hiddenField("id", page.id)
    hiddenField("parent", page.parent)
    hiddenField("page", page.page.toString())
    if (includeQuery) hiddenField("q", page.query)
}

@Composable
private fun hiddenField(field: String, text: String) {
    HiddenInput {
        name(field)
        value(text)
    }
}

private fun adminDocument(title: String, body: @Composable () -> Unit) = composeDocument {
    Html(attrs = { lang("en") }) {
        Head {
            Meta(attrs = { attr("charset", "utf-8") })
            Meta(attrs = {
                attr("name", "viewport")
                attr("content", "width=device-width, initial-scale=1")
            })
            Title { Text(title) }
            Style {
                "body" style {
                    property("font", "1rem/1.5 system-ui, sans-serif")
                    property("margin", "2rem auto")
                    property("padding", "0 1rem")
                    property("max-width", "50rem")
                }
                "nav" style {
                    property("display", "flex")
                    property("gap", "1rem")
                    property("align-items", "center")
                    property("border-bottom", "1px solid")
                    property("padding-bottom", ".75rem")
                }
                "nav form" style { property("margin-left", "auto") }
                "input, select, button" style { property("font", "inherit") }
                "ul" style { property("padding-left", "1.25rem") }
            }
        }
        Body {
            Main {
                H1 { Text(title) }
                body()
            }
        }
    }
}
