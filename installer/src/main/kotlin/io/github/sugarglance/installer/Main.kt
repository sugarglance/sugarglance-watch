package io.github.sugarglance.installer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.res.loadImageBitmap
import androidx.compose.ui.res.useResource
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The SugarGlance palette (matches the logo and the website).
internal val Night = Color(0xFF14191F)   // Deep Slate: background
internal val Panel = Color(0xFF1A2026)   // Deep Slate: cards
internal val Coral = Color(0xFFF26457)   // Coral Pulse: primary accent, buttons
internal val Mint = Color(0xFF6EE7B7)    // Mint In-Range: success
internal val Sky = Color(0xFF4CC9F0)     // Sky: info, the "Glance" in the name
internal val Amber = Color(0xFFFFB703)   // Warm Amber: warnings
internal val Rose = Color(0xFFFF6B80)    // Soft Rose: errors
internal val Ink = Color(0xFFF4F7FA)    // Crisp Off-White: text
internal val Muted = Color(0xFF8D99AE)   // Muted Slate: hints

private enum class Screen { CONNECT, SETTINGS, INSTALL }

internal val logo by lazy { BitmapPainter(useResource("icon.png", ::loadImageBitmap)) }

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "SugarGlance Installer",
        icon = logo,
        state = rememberWindowState(size = DpSize(760.dp, 860.dp)),
    ) {
        InstallerTheme {
            Box(Modifier.fillMaxSize().background(Night)) { InstallerApp() }
        }
    }
}

@Composable
internal fun InstallerTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Coral, onPrimary = Night, secondary = Sky, background = Night, surface = Panel,
        error = Rose, onSurface = Ink, onBackground = Ink,
    ),
    content = content,
)

@Composable
internal fun Header() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Image(logo, contentDescription = "SugarGlance", modifier = Modifier.size(64.dp))
        Spacer(Modifier.width(16.dp))
        Column {
            Row {
                Text("Sugar", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Ink)
                Text("Glance", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Sky)
            }
            Text("For Kids & Parents · glucose on the wrist, setup for Wear OS", color = Muted)
        }
    }
    Spacer(Modifier.height(20.dp))
}

@Composable
private fun InstallerApp() {
    val scope = rememberCoroutineScope()
    val log = remember { mutableStateListOf<String>() }
    val setup = remember { Setup(Adb(findAdb())) { line -> log.add(line) } }

    var screen by remember { mutableStateOf(Screen.CONNECT) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var watch by remember { mutableStateOf<WatchState?>(null) }
    var form by remember { mutableStateOf(Form()) }
    var vibrateOnly by remember { mutableStateOf(true) }
    var result by remember { mutableStateOf<CheckResult?>(null) }

    fun work(block: suspend () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try {
                block()
            } catch (e: SetupException) {
                error = e.message
            } catch (e: Exception) {
                error = "Something went wrong: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp)) {
        Header()

        when (screen) {
            Screen.CONNECT -> ConnectScreen(busy) { address, pairAddress, pairCode ->
                work {
                    log.clear()
                    val w = withContext(Dispatchers.IO) { setup.connect(address, pairAddress, pairCode) }
                    watch = w
                    form = w.settings?.let(Form::fromWatch) ?: Form()
                    screen = Screen.SETTINGS
                }
            }
            Screen.SETTINGS -> SettingsScreen(
                watch = watch!!,
                form = form,
                onForm = { form = it },
                vibrateOnly = vibrateOnly,
                onVibrateOnly = { vibrateOnly = it },
                busy = busy,
                onInstall = {
                    val problems = form.problems()
                    if (problems.isNotEmpty()) {
                        error = problems.joinToString("\n")
                    } else {
                        screen = Screen.INSTALL
                        work {
                            result = null
                            result = withContext(Dispatchers.IO) {
                                setup.install(watch!!, form, BundledApps.find(), vibrateOnly)
                            }
                        }
                    }
                },
            )
            Screen.INSTALL -> InstallScreen(
                log = log,
                busy = busy,
                result = result,
                firstInstall = watch?.installed == false,
                failed = error != null,
                onBack = { screen = Screen.SETTINGS; error = null },
            )
        }

        error?.let {
            Spacer(Modifier.height(16.dp))
            Card(colors = CardDefaults.cardColors(containerColor = Rose.copy(alpha = 0.15f))) {
                Text(it, color = Rose, modifier = Modifier.padding(16.dp))
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 8.dp), colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            content()
        }
    }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, secret: Boolean = false, hint: String = "", digits: Boolean = false, modifier: Modifier = Modifier.fillMaxWidth()) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = { if (hint.isNotEmpty()) Text(hint, color = Muted) },
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = if (digits) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
        modifier = modifier,
    )
}

@Composable
internal fun ConnectScreen(
    busy: Boolean,
    initialAddress: String = "",
    initialPairAddress: String = "",
    initialPairCode: String = "",
    onConnect: (String, String?, String?) -> Unit,
) {
    var address by remember { mutableStateOf(initialAddress) }
    var pairAddress by remember { mutableStateOf(initialPairAddress) }
    var pairCode by remember { mutableStateOf(initialPairCode) }

    Section("1. On the watch") {
        Text("• Settings → System → About → Versions: tap Build number 7 times.", color = Muted)
        Text("• Settings → Developer options: turn on ADB debugging, then Wireless debugging.", color = Muted)
        Text("• The watch and this computer must be on the same Wi-Fi.", color = Muted)
    }
    Section("2. First time only: pair") {
        Text("In Wireless debugging, tap \"Pair new device\" and enter what it shows:", color = Muted)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Field("Pairing address", pairAddress, { pairAddress = it }, hint = "192.168.1.50:37123", modifier = Modifier.weight(2f))
            Field("6-digit code", pairCode, { pairCode = it.filter(Char::isDigit).take(6) }, digits = true, modifier = Modifier.weight(1f))
        }
    }
    Section("3. Connect") {
        Text("Back on the Wireless debugging screen, \"IP address & port\" (a different port from pairing):", color = Muted)
        Field("Watch address", address, { address = it.trim() }, hint = "192.168.1.50:41235")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { onConnect(address, pairAddress, pairCode) }, enabled = !busy && address.contains(':')) {
                Text("Connect to watch")
            }
            if (busy) {
                Spacer(Modifier.width(16.dp))
                CircularProgressIndicator(Modifier.height(28.dp).width(28.dp))
            }
        }
        Text("SugarGlance checks it's talking to a watch before changing anything. It never installs on a phone.", color = Muted, fontSize = 12.sp)
    }
}

@Composable
internal fun SettingsScreen(
    watch: WatchState,
    form: Form,
    onForm: (Form) -> Unit,
    vibrateOnly: Boolean,
    onVibrateOnly: (Boolean) -> Unit,
    busy: Boolean,
    onInstall: () -> Unit,
    initiallyAgreed: Boolean = false,
) {
    // Asked on every run, reconfigure included: the installer keeps nothing between runs.
    var agreed by remember { mutableStateOf(initiallyAgreed) }
    Text(
        if (form.existing) "SugarGlance is already set up on this ${watch.model}. Change anything below; leave passwords and the PIN blank to keep them."
        else "Connected to ${watch.model}. Fill this in, then install.",
        color = Sky,
    )

    Section("Glucose source") {
        Source.entries.forEach { s ->
            Row(
                Modifier.fillMaxWidth().selectable(selected = form.source == s, onClick = { onForm(form.copy(source = s)) }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = form.source == s, onClick = { onForm(form.copy(source = s)) })
                Text(s.label)
            }
        }
        val keep = if (form.existing) "leave blank to keep" else ""
        when (form.source) {
            Source.LIBRE -> {
                Text("The LibreLinkUp follower account (the parent's login that follows the child's sensor).", color = Muted, fontSize = 12.sp)
                Field("LibreLinkUp email", form.username, { onForm(form.copy(username = it)) })
                Field("Password", form.password, { onForm(form.copy(password = it)) }, secret = true, hint = keep)
                Field("Patient ID (only if the account follows more than one person)", form.patientId, { onForm(form.copy(patientId = it)) })
            }
            Source.DEXCOM -> {
                Text("The Dexcom account of the sensor wearer, with Share turned on in their Dexcom app.", color = Muted, fontSize = 12.sp)
                Field("Dexcom username", form.username, { onForm(form.copy(username = it)) })
                Field("Password", form.password, { onForm(form.copy(password = it)) }, secret = true, hint = keep)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Region:")
                    listOf("us" to "USA", "ous" to "Outside USA", "jp" to "Japan").forEach { (id, name) ->
                        RadioButton(selected = form.region == id, onClick = { onForm(form.copy(region = id)) })
                        Text(name)
                    }
                }
            }
            Source.NIGHTSCOUT -> {
                Field("Nightscout address", form.url, { onForm(form.copy(url = it)) }, hint = "https://my-site.example.com")
                Field("Access token or API secret (blank if the site is public)", form.token, { onForm(form.copy(token = it)) }, secret = true, hint = keep)
            }
            Source.SERVER -> {
                Field("Server address", form.url, { onForm(form.copy(url = it)) }, hint = "https://my-worker.example.workers.dev")
                Field("Watch token", form.token, { onForm(form.copy(token = it)) }, secret = true, hint = keep)
            }
        }
    }

    Section("People the child can call and text") {
        Text("Up to four. \"Saved as\" is how they're named in the child's phone contacts (comma-separate several). Texts from anyone else are hidden on the watch.", color = Muted, fontSize = 12.sp)
        form.people.forEachIndexed { i, p ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                fun set(np: PersonRow) = onForm(form.copy(people = form.people.toMutableList().also { it[i] = np }))
                Field("Button", p.label, { set(p.copy(label = it.take(10))) }, hint = listOf("Mom", "Dad", "Grandma", "Grandpa")[i], modifier = Modifier.weight(1f))
                Field("Phone number", p.number, { set(p.copy(number = it)) }, modifier = Modifier.weight(1.3f))
                Field("Saved as", p.names, { set(p.copy(names = it)) }, hint = "Mom, Mommy", modifier = Modifier.weight(1.5f))
            }
        }
    }

    Section("Parent PIN") {
        Text("Everything except the face, calls, texts and SOS needs this PIN. Long-press the glucose number to enter it.", color = Muted, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val hint = if (form.existing) "leave blank to keep" else "4-8 digits"
            Field("PIN", form.pin, { onForm(form.copy(pin = it.filter(Char::isDigit).take(8))) }, secret = true, hint = hint, digits = true, modifier = Modifier.weight(1f))
            Field("PIN again", form.pinAgain, { onForm(form.copy(pinAgain = it.filter(Char::isDigit).take(8))) }, secret = true, digits = true, modifier = Modifier.weight(1f))
        }
    }

    Section("Watch alarms") {
        Text("Separate from the CGM app's own alarms, which stay the main ones. Vibrate: buzz only. Chime: a short sound. Alarm: loud, even in Do Not Disturb.", color = Muted, fontSize = 12.sp)
        AlarmEditor("Low: below", form.low) { onForm(form.copy(low = it)) }
        AlarmEditor("High: above", form.high) { onForm(form.copy(high = it)) }
        Field("Snooze (minutes)", form.snoozeMinutes, { onForm(form.copy(snoozeMinutes = it.filter(Char::isDigit).take(3))) }, digits = true, modifier = Modifier.width(180.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(vibrateOnly, onVibrateOnly)
            Text("Set the watch to vibrate only (no notification sounds; calls vibrate too)")
        }
    }

    Spacer(Modifier.height(8.dp))
    Agreement(agreed) { agreed = it }
    Spacer(Modifier.height(4.dp))
    Button(onClick = onInstall, enabled = !busy && agreed, modifier = Modifier.fillMaxWidth().height(52.dp)) {
        Text(if (form.existing) "Save to watch" else "Install SugarGlance", fontSize = 17.sp)
    }
}

const val TERMS_URL = "https://sugarglance.com/terms"

@Composable
private fun Agreement(agreed: Boolean, onChange: (Boolean) -> Unit) {
    val uri = LocalUriHandler.current
    Card(colors = CardDefaults.cardColors(containerColor = Panel), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
            Checkbox(agreed, onChange)
            Column(Modifier.padding(top = 12.dp)) {
                Text(
                    "I'm 18 or older, I own this watch or am the wearer's parent or guardian, and I agree to the " +
                        "SugarGlance Terms of Use. I understand SugarGlance is not a medical device: readings and alarms " +
                        "can be late, wrong or missing, it must never be used to dose insulin or decide how to treat a low, " +
                        "and the CGM's own app and alarms stay the main ones.",
                    modifier = Modifier.clickable { onChange(!agreed) },
                )
                TextButton(onClick = { runCatching { uri.openUri(TERMS_URL) } }) { Text("Read the Terms of Use") }
            }
        }
    }
}

@Composable
private fun AlarmEditor(label: String, alarm: AlarmRow, onChange: (AlarmRow) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Checkbox(alarm.on, { onChange(alarm.copy(on = it)) })
        Text(label, Modifier.width(100.dp))
        Field("mg/dL", alarm.value, { onChange(alarm.copy(value = it.filter(Char::isDigit).take(3))) }, digits = true, modifier = Modifier.width(110.dp))
        AlertStyle.entries.forEach { st ->
            RadioButton(selected = alarm.style == st, onClick = { onChange(alarm.copy(style = st)) }, enabled = alarm.on)
            Text(st.short, fontSize = 13.sp)
        }
    }
}

@Composable
internal fun InstallScreen(log: List<String>, busy: Boolean, result: CheckResult?, firstInstall: Boolean, failed: Boolean, onBack: () -> Unit) {
    Section(if (busy) "Setting up the watch…" else if (failed) "Setup stopped" else "Done") {
        log.forEach { Text("✓  $it", color = Muted) }
        if (busy) CircularProgressIndicator()
    }
    result?.let { r ->
        Section(if (r.ok) "The watch shows ${r.shows}" else "The watch is set up, but no reading yet") {
            Text(
                if (r.ok) "A reading came through, so the login works."
                else "It says: \"${r.detail}\". Check the login details, or wait a few minutes if the sensor just started.",
                color = if (r.ok) Mint else Rose,
            )
            if (firstInstall) {
                Text("Last step, on the watch: long-press the watch face, swipe to the end, tap + Add, and choose SugarGlance.", fontWeight = FontWeight.SemiBold)
            }
            Text("Then turn Wireless debugging off on the watch (it uses battery). Run this installer again any time to change settings.", color = Muted)
        }
    }
    if (!busy && (failed || result?.ok == false)) {
        OutlinedButton(onClick = onBack) { Text("Back to settings") }
    }
}
