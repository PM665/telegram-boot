package io.github.pm665.telegramboot.emulator.server

import androidx.compose.runtime.Composable
import kotlinx.browser.dom.Element
import org.jetbrains.compose.web.attributes.AutoComplete
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.autoComplete
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.min
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.required
import org.jetbrains.compose.web.attributes.src
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Body
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.Head
import org.jetbrains.compose.web.dom.Header
import org.jetbrains.compose.web.dom.Html
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Link
import org.jetbrains.compose.web.dom.Main
import org.jetbrains.compose.web.dom.Meta
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.Script
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.TagElement
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Title
import org.jetbrains.compose.web.renderHydratedDocument

internal fun renderEmulatorPage(): String = renderHydratedDocument {
    Html(attrs = { lang("en") }) {
        Head {
            Meta(attrs = { attr("charset", "utf-8") })
            Meta(attrs = {
                attr("name", "viewport")
                attr("content", "width=device-width, initial-scale=1")
            })
            Title { Text("Telegram emulator") }
            Link(attrs = {
                attr("rel", "stylesheet")
                attr("href", "app.css")
            })
        }
        Body {
            Main(attrs = { classes("app") }) {
                Header(attrs = { classes("toolbar") }) {
                    TagElement<Element>("strong", { classes("title") }) { Text("Telegram emulator") }
                    Label {
                        Text("User ID ")
                        Input(InputType.Number) {
                            id("user-id")
                            min("1")
                            placeholder("4242")
                            required()
                        }
                    }
                    Label {
                        Text("Username ")
                        Input(InputType.Text) {
                            id("username")
                            placeholder("optional")
                        }
                    }
                    Label {
                        Text("Bot ")
                        Select(attrs = { id("bot") })
                        Span(attrs = {
                            id("bot-status")
                            classes("status-dot")
                            title("offline")
                        })
                    }
                }
                Section(attrs = {
                    id("chat")
                    classes("chat")
                    attr("aria-live", "polite")
                }) {
                    Div(attrs = {
                        id("placeholder")
                        classes("placeholder")
                    })
                    Div(attrs = {
                        id("history")
                        classes("history")
                    })
                }
                Form(attrs = {
                    id("composer")
                    classes("composer")
                }) {
                    Input(InputType.Text) {
                        id("text")
                        placeholder("Message")
                        autoComplete(AutoComplete.off)
                        disabled()
                    }
                    Button(attrs = {
                        id("send")
                        type(ButtonType.Submit)
                        disabled()
                    }) { Text("Send") }
                }
                Div(attrs = {
                    id("error")
                    classes("error")
                    attr("role", "alert")
                    attr("hidden", "")
                })
            }
            template("chat-div") { Div() }
            template("bot-option") { Option("") }
            template("start-button") {
                Button(attrs = { classes("primary") }) { Text("Start") }
            }
            template("callback-button") { Button(attrs = { type(ButtonType.Button) }) }
            Script(attrs = { src("app.js") })
        }
    }
}

@Composable
private fun template(id: String, content: @Composable () -> Unit) {
    TagElement<Element>("template", { id(id) }) { content() }
}
