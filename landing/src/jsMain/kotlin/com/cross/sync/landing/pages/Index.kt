package com.cross.sync.landing.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.varabyte.kobweb.core.Page
import com.varabyte.kobweb.navigation.BasePath
import kotlinx.browser.document
import org.jetbrains.compose.web.attributes.alt
import org.jetbrains.compose.web.attributes.href
import org.jetbrains.compose.web.attributes.src
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Footer
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Header
import org.jetbrains.compose.web.dom.Img
import org.jetbrains.compose.web.dom.Main
import org.jetbrains.compose.web.dom.Nav
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

private const val PROJECT = "https://github.com/MaximDvinov/CrossSync"

@Page
@Composable
fun IndexPage() = LandingPage()

@Composable
fun LandingPage() {
    LaunchedEffect(Unit) {
        document.title = "CrossSync — Android and Mac, connected"
        document.documentElement?.setAttribute("lang", "en")
    }
    Header(attrs = { classes("site-header", "wrap") }) {
        A(href = "#top", attrs = { classes("brand"); attr("aria-label", "CrossSync home") }) {
            Img(src = BasePath.prependTo("/assets/logo.svg"), alt = "")
            Span { Text("CrossSync") }
        }
        Nav(attrs = { classes("navigation"); attr("aria-label", "Main navigation") }) {
            A(href = "#features") { Text("Features") }
            A(href = "#connection") { Text("Getting started") }
            A(href = PROJECT, attrs = { classes("nav-action") }) { Text("View on GitHub") }
        }
    }
    Main(attrs = { attr("id", "top") }) {
        Section(attrs = { classes("hero", "wrap") }) {
            Div(attrs = { classes("hero-copy") }) {
                H1 { Text("Your Android and Mac, connected.") }
                P(attrs = { classes("hero-description") }) { Text("Share your clipboard, files and notifications over your local network.") }
                Div(attrs = { classes("actions") }) {
                    A(href = PROJECT, attrs = { classes("button", "button-primary") }) { Text("Explore on GitHub") }
                    A(href = "#features", attrs = { classes("text-link") }) { Text("Explore features") }
                }
                P(attrs = { classes("hero-note") }) { Text("Open source for Android and macOS") }
            }
            Screenshot("clipboard-dark.png", "Native macOS clipboard history with sample text, a link, an image and a file", "Clipboard history on macOS")
        }
        Section(attrs = { classes("overview", "wrap"); attr("id", "features") }) {
            Div(attrs = { classes("section-heading") }) {
                H2 { Text("What CrossSync does.") }
                P { Text("Keep the things you use across devices close at hand.") }
            }
            Div(attrs = { classes("feature-list") }) {
                FeatureSummary("Clipboard history", "Find and reuse copied text, links, images and files in local history. Organize entries with categories and search.")
                FeatureSummary("Android notifications", "Read notifications on your Mac, dismiss them, and use supported actions or inline replies.")
                FeatureSummary("File transfer", "Send files between your devices and keep track of transfers and received files.")
                FeatureSummary("Screen sharing", "View your Android screen on your Mac. Control is optional and requires Android accessibility permission.")
            }
        }
        Section(attrs = { classes("story", "wrap") }) {
            Div(attrs = { classes("story-copy") }) {
                H2 { Text("Your clipboard has a memory.") }
                P { Text("Copy a link on your phone and pick it up on your Mac. Find earlier copies in history or group them into categories.") }
                P { Text("Keep text, formatted text, images and file entries in local history. Sync options vary by app version.") }
                P(attrs = { classes("detail") }) { Text("Search, categories and Quick Access") }
            }
            Screenshot("settings-dark.png", "Native macOS settings with appearance and category synchronization controls", "Categories and synchronization settings")
        }
        Section(attrs = { classes("story", "story-reverse", "wrap") }) {
            Div(attrs = { classes("story-copy") }) {
                H2 { Text("Read and reply from your Mac.") }
                P { Text("Android notifications appear on your Mac with their app names and previews. Dismiss them or use supported actions and replies.") }
                P { Text("Choose which notifications to sync and whether to show their content. Actions depend on the Android app.") }
                P(attrs = { classes("detail") }) { Text("Previews, dismissal and supported replies") }
            }
            Screenshot("notifications-dark.png", "Native macOS notification history with three sample notifications", "Android notifications on your Mac")
        }
        Section(attrs = { classes("story", "wrap") }) {
            Div(attrs = { classes("story-copy") }) {
                H2 { Text("Send files across devices.") }
                P { Text("Choose files on your Mac or Android device and send them over the local network. CrossSync keeps a history of transfers and received files.") }
                P { Text("Select a connected device before sending. You can cancel a transfer or retry an interrupted one.") }
            }
            Screenshot("file-transfer.png", "Native macOS file transfer window with two sample files selected", "File Transfer on macOS", 1040, 840)
        }
        Section(attrs = { classes("more", "wrap") }) {
            Div(attrs = { classes("section-heading") }) { H2 { Text("Screen sharing and controls.") }; P { Text("View your phone’s screen and choose what gets synced.") } }
            Div(attrs = { classes("more-grid") }) {
                Div { H3 { Text("See your Android screen") }; P { Text("Start screen sharing from your Mac and confirm the request on Android. Stop sharing from either device.") }; P(attrs = { classes("detail") }) { Text("Android confirmation required") } }
                Div { H3 { Text("Choose what to sync") }; P { Text("Manage notification previews, exclude apps, and set history cleanup preferences.") }; P(attrs = { classes("detail") }) { Text("Controls vary by platform") } }
            }
        }
        Section(attrs = { classes("connection", "wrap"); attr("id", "connection") }) {
            Div { H2 { Text("A local connection, in three steps.") }; P { Text("No cloud clipboard service is needed. Your devices connect over the same local network.") } }
            Div(attrs = { classes("steps") }) {
                Div { Span { Text("1") }; P { Text("Open CrossSync on your Mac and Android device.") } }
                Div { Span { Text("2") }; P { Text("Connect both devices to the same network.") } }
                Div { Span { Text("3") }; P { Text("Scan the pairing code and choose the permissions you need.") } }
            }
        }
        Section(attrs = { classes("closing", "wrap") }) {
            Div { H2 { Text("Explore CrossSync on GitHub.") }; P { Text("Browse the source, build the apps locally or follow development.") } }
            A(href = PROJECT, attrs = { classes("button", "button-primary") }) { Text("View the project") }
        }
    }
    Footer(attrs = { classes("footer", "wrap") }) {
        Div(attrs = { classes("footer-brand") }) { Text("CrossSync"); P { Text("Android and macOS, connected locally.") } }
        Div(attrs = { classes("footer-links") }) { A(href = PROJECT) { Text("GitHub") }; A(href = "https://github.com/MaximDvinov") { Text("Made by Maxim Dvinov") } }
    }
}

@Composable
private fun Screenshot(file: String, description: String, caption: String, width: Int = 1200, height: Int = 1516) {
    Div(attrs = { classes("screenshot") }) {
        A(href = BasePath.prependTo("/assets/screenshots/$file"), attrs = { attr("target", "_blank"); attr("rel", "noopener noreferrer"); attr("aria-label", "View $caption full size") }) {
            Img(src = BasePath.prependTo("/assets/screenshots/$file"), alt = description, attrs = { attr("width", width.toString()); attr("height", height.toString()) })
            P(attrs = { classes("screenshot-caption") }) { Text("$caption — view full size") }
        }
    }
}

@Composable
private fun FeatureSummary(title: String, description: String) {
    Div(attrs = { classes("feature-summary") }) { H3 { Text(title) }; P { Text(description) } }
}
