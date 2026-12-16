package io.github.sugarglance.installer

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.renderComposeScene
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/**
 * Renders the installer's setup steps to PNGs for the README and the
 * download page: the real screens, filled with sample data (no real family).
 *
 *   ./gradlew -p installer screenshots
 */
fun main(args: Array<String>) {
    val out = File(args.firstOrNull() ?: "screenshots").apply { mkdirs() }

    val sample = Form(
        source = Source.LIBRE,
        username = "parent@example.com",
        password = "secret-password",
        people = listOf(
            PersonRow("Mom", "(555) 010-0001", "Mom"),
            PersonRow("Dad", "(555) 010-0002", "Dad"),
            PersonRow("Grandma", "(555) 010-0003", "Grandma, Nana"),
            PersonRow("Grandpa", "(555) 010-0004", "Grandpa"),
        ),
        pin = "2468",
        pinAgain = "2468",
        low = AlarmRow(true, "70", AlertStyle.ALARM),
        high = AlarmRow(true, "250", AlertStyle.VIBRATE),
    )
    val watch = WatchState("192.168.1.50:41235", "Pixel Watch 2", null, null, null)

    shot(out, "1-connect.png", 880) {
        ConnectScreen(
            busy = false,
            initialAddress = "192.168.1.50:41235",
            initialPairAddress = "192.168.1.50:37123",
            initialPairCode = "482913",
        ) { _, _, _ -> }
    }
    shot(out, "2-settings.png", 2060) {
        SettingsScreen(watch, sample, {}, vibrateOnly = true, onVibrateOnly = {}, busy = false, onInstall = {}, initiallyAgreed = true)
    }
    shot(out, "3-done.png", 800) {
        InstallScreen(
            log = listOf(
                "Connected to Pixel Watch 2.",
                "Installing the SugarGlance app…",
                "Installing the SugarGlance watch face…",
                "Granting permissions (calls, call history, alarms)…",
                "Sending settings to the watch…",
                "Turning on the parental lock…",
                "Setting the watch to vibrate only…",
                "Checking a glucose reading comes through…",
            ),
            busy = false,
            result = CheckResult(true, "112→", "+3 · 2m ago"),
            firstInstall = true,
            failed = false,
            onBack = {},
        )
    }
    println("Screenshots written to ${out.absolutePath}")
}

private const val WIDTH = 760
private const val SCALE = 2f

/** Renders [content] inside the installer's window frame, [height] dp tall. */
private fun shot(dir: File, name: String, height: Int, content: @Composable () -> Unit) {
    val image = renderComposeScene((WIDTH * SCALE).toInt(), (height * SCALE).toInt(), density = androidx.compose.ui.unit.Density(SCALE)) {
        InstallerTheme { WindowFrame { content() } }
    }
    val png = image.encodeToData(EncodedImageFormat.PNG) ?: error("couldn't encode $name")
    File(dir, name).writeBytes(png.bytes)
    println("  $name")
}

@Composable
private fun WindowFrame(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color(0xFF0E1216)).padding(14.dp)) {
        Column(
            Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp))
                .border(1.dp, Color(0xFF2A3440), RoundedCornerShape(12.dp)).background(Night),
        ) {
            // Title bar
            Row(
                Modifier.fillMaxWidth().background(Color(0xFF1A2026)).padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(Color(0xFFFF5F57), Color(0xFFFEBC2E), Color(0xFF28C840)).forEach {
                    Box(Modifier.size(11.dp).clip(CircleShape).background(it))
                    Spacer(Modifier.width(7.dp))
                }
                Spacer(Modifier.width(10.dp))
                Image(logo, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text("SugarGlance Installer", color = Muted, fontSize = 13.sp)
            }
            Column(Modifier.padding(28.dp)) {
                Header()
                content()
            }
        }
    }
}
