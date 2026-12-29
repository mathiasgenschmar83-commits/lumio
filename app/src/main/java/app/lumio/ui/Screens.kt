package app.lumio.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.ui.PlayerView
import app.lumio.data.Item
import app.lumio.data.Kind
import app.lumio.data.Rail
import coil.compose.AsyncImage

@Composable
fun LumioApp(vm: AppVM) {
    val scheme = darkColorScheme(primary = Accent, background = Bg, surface = Surf)
    val ctx = LocalContext.current
    BackHandler { if (!vm.back()) (ctx as? Activity)?.finish() }
    MaterialTheme(colorScheme = scheme) {
        Surface(Modifier.fillMaxSize(), color = Bg) {
            val playing by vm.playing.collectAsStateWithLifecycle()
            val settings by vm.settings.collectAsStateWithLifecycle()
            val detail by vm.detail.collectAsStateWithLifecycle()
            val category by vm.category.collectAsStateWithLifecycle()
            when {
                playing != null -> PlayerScreen(vm)
                settings -> SetupScreen(vm)
                detail != null -> DetailScreen(vm, detail!!)
                category != null -> CategoryScreen(vm, category!!)
                else -> MainScreen(vm)
            }
        }
    }
}

// ---------------------------------------------------------------- Setup

@Composable
fun SetupScreen(vm: AppVM) {
    // Vor dem ersten Login nur das Login-Formular (nichts zu kategorisieren).
    // Danach, wenn man ueber "Optionen" reinkommt: richtiges Einstellungsmenue mit Kategorien zum
    // Reinklicken, wie bei TiviMate - nicht alles auf einer langen Seite durcheinander.
    if (!vm.prefs.configured) LoginScreen(vm) else SettingsMenu(vm)
}

@Composable
private fun LoginScreen(vm: AppVM) {
    val p = vm.prefs
    var xt by remember { mutableStateOf(p.mode != "m3u") }
    var server by remember { mutableStateOf(p.server) }
    var user by remember { mutableStateOf(p.user) }
    var pass by remember { mutableStateOf(p.pass) }
    var m3u by remember { mutableStateOf(p.m3u) }
    val err by vm.error.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    var phoneUrl by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) {
        val ps = PhoneSetup { d ->
            val s = d["server"].orEmpty().ifBlank { p.server }; val m = d["m3u"].orEmpty()
            if (s.isNotBlank() || m.isNotBlank()) vm.save(if (s.isNotBlank()) "xtream" else "m3u", s, d["user"].orEmpty(), d["pass"].orEmpty(), m,
                d["omdb"].orEmpty().ifBlank { p.omdbKey }, d["tmdb"].orEmpty().ifBlank { p.tmdbKey })
        }
        phoneUrl = ps.start()
        onDispose { ps.stop() }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(24.dp)) {
            Spacer(Modifier.height(16.dp))
            phoneUrl?.let { u ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Surf).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Qr(u, Modifier.size(120.dp))
                    Column(Modifier.padding(start = 16.dp)) {
                        Text("Einfacher am Handy", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        Text("QR-Code scannen (gleiches WLAN) oder $u im Handy-Browser oeffnen - dort tippen statt mit der Fernbedienung.",
                            color = Dim, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                Spacer(Modifier.height(18.dp))
            }
            Wordmark(fontSize = 44.sp)
            Text("Mit deinem IPTV-Zugang anmelden", color = Dim, modifier = Modifier.padding(top = 4.dp, bottom = 22.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("Xtream-Login", primary = xt) { xt = true }
                Pill("M3U-Link", primary = !xt) { xt = false }
            }
            Spacer(Modifier.height(12.dp))
            if (xt) {
                if (app.lumio.BuildConfig.DEFAULT_SERVER.isBlank()) Field(server, { server = it }, "Server (z.B. http://example.com:8080)")
                Field(user, { user = it }, "Benutzername")
                Field(pass, { pass = it }, "Passwort", secret = true)
            } else {
                Field(m3u, { m3u = it }, "M3U-URL")
            }
            err?.let { Text(it, color = Err, modifier = Modifier.padding(top = 8.dp)) }
            Spacer(Modifier.height(20.dp))
            Pill(if (loading) "Verbinde ..." else "Anmelden", primary = true) {
                if (!loading) vm.save(if (xt) "xtream" else "m3u", server, user, pass, m3u, p.omdbKey, p.tmdbKey)
            }
        }
    }
}

// ---------------------------------------------------------------- Einstellungen (Kategorien)

private enum class SettingsSection(val title: String, val subtitle: String) {
    ACCOUNT("Zugang", "Server, Benutzername, Passwort"),
    VIDEO("Bild", "Bildverbesserung"),
    AUDIO("Ton", "Lautstaerke- und Bass-Verstaerker"),
    META("Startseite & Bewertungen", "TMDB- und OMDb-Keys"),
    HELP("Hilfe & Info", "Einfachmodus, Erklaer-Hinweise, Version"),
}

@Composable
private fun SettingsMenu(vm: AppVM) {
    var section by remember { mutableStateOf<SettingsSection?>(null) }
    // Zurueck in der Fernbedienung geht erst einen Schritt im Menue zurueck (zur Kategorieliste),
    // statt gleich die kompletten Einstellungen zu verlassen - wie bei einem echten TV-Menue.
    BackHandler(enabled = section != null) { section = null }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(24.dp)) {
            Spacer(Modifier.height(16.dp))
            Wordmark(fontSize = 32.sp)
            Spacer(Modifier.height(18.dp))
            section?.let { s ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 14.dp)) {
                    Pill("‹ Zurueck") { section = null }
                    Text(s.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 14.dp))
                }
                when (s) {
                    SettingsSection.ACCOUNT -> AccountSection(vm)
                    SettingsSection.VIDEO -> VideoSection(vm)
                    SettingsSection.AUDIO -> AudioSection(vm)
                    SettingsSection.META -> MetaSection(vm)
                    SettingsSection.HELP -> HelpSection(vm)
                }
            } ?: run {
                Text("Einstellungen", color = Dim, fontSize = 13.sp, modifier = Modifier.padding(bottom = 10.dp))
                SettingsSection.values().forEach { s -> CategoryRow(s.title, s.subtitle) { section = s } }
                Spacer(Modifier.height(18.dp))
                Pill("‹ Zurueck zur App") { vm.settings.value = false }
            }
        }
    }
}

@Composable
private fun CategoryRow(title: String, subtitle: String, onClick: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(shape).background(if (f) Surf2 else Color.Transparent)
            .onFocusChanged { f = it.isFocused }.clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = Dim, fontSize = 12.5.sp, modifier = Modifier.padding(top = 2.dp))
        }
        Text("›", color = if (f) Accent else Dim, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun AccountSection(vm: AppVM) {
    val p = vm.prefs
    var xt by remember { mutableStateOf(p.mode != "m3u") }
    var server by remember { mutableStateOf(p.server) }
    var user by remember { mutableStateOf(p.user) }
    var pass by remember { mutableStateOf(p.pass) }
    var m3u by remember { mutableStateOf(p.m3u) }
    val loading by vm.loading.collectAsStateWithLifecycle()
    val err by vm.error.collectAsStateWithLifecycle()
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Pill("Xtream-Login", primary = xt) { xt = true }
        Pill("M3U-Link", primary = !xt) { xt = false }
    }
    Spacer(Modifier.height(12.dp))
    if (xt) {
        if (app.lumio.BuildConfig.DEFAULT_SERVER.isBlank()) Field(server, { server = it }, "Server (z.B. http://example.com:8080)")
        Field(user, { user = it }, "Benutzername")
        Field(pass, { pass = it }, "Passwort", secret = true)
    } else {
        Field(m3u, { m3u = it }, "M3U-URL")
    }
    err?.let { Text(it, color = Err, modifier = Modifier.padding(top = 8.dp)) }
    Spacer(Modifier.height(14.dp))
    Pill(if (loading) "Verbinde ..." else "Speichern & neu laden", primary = true) {
        if (!loading) vm.saveAccount(if (xt) "xtream" else "m3u", server, user, pass, m3u)
    }
}

@Composable
private fun VideoSection(vm: AppVM) {
    val p = vm.prefs
    Text(
        "Verbessert Kontrast, Helligkeit und Farben beim Abspielen. 'Auto' schaltet sich nur auf " +
            "Geraeten ein, die genug Leistung dafuer haben, damit nichts ruckelt.",
        color = Dim, fontSize = 12.5.sp, lineHeight = 17.sp, modifier = Modifier.padding(bottom = 14.dp),
    )
    var enh by remember { mutableStateOf(p.enhance) }
    EnhanceRow(enh) { v -> enh = v; p.enhance = v; if (vm.playing.value != null) vm.engine.setEnhanceNow(v == "on") }
    Spacer(Modifier.height(4.dp))
    var bright by remember { mutableStateOf(p.brightness) }
    SignedSlider("Helligkeit", bright, -30, 30) { bright = it; p.brightness = it; vm.engine.refreshEnhance() }
    var sat by remember { mutableStateOf(p.saturation) }
    SignedSlider("Farbsaettigung", sat, -40, 60) { sat = it; p.saturation = it; vm.engine.refreshEnhance() }
}

@Composable
private fun AudioSection(vm: AppVM) {
    val p = vm.prefs
    var boost by remember { mutableStateOf(p.boost) }
    LevelSlider("Lautstaerke-Verstaerker", boost, { "+${it / 5}dB" }) {
        boost = it; p.boost = it; if (vm.playing.value != null) vm.engine.refreshAudioFx()
    }
    var bass by remember { mutableStateOf(p.bass) }
    LevelSlider("Bass-Verstaerker", bass, { "+$it%" }) {
        bass = it; p.bass = it; if (vm.playing.value != null) vm.engine.refreshAudioFx()
    }
    Spacer(Modifier.height(10.dp))
    Text(
        "Daempft ploetzliche Lautstaerke-Spitzen automatisch ab - z.B. wenn Werbung lauter ist als " +
            "der Film. Normale Dialoge bleiben unveraendert.",
        color = Dim, fontSize = 12.5.sp, lineHeight = 17.sp, modifier = Modifier.padding(bottom = 10.dp),
    )
    var autoLevel by remember { mutableStateOf(p.autoLevel) }
    Pill("Auto-Lautstaerke: " + if (autoLevel) "An" else "Aus") {
        autoLevel = !autoLevel; p.autoLevel = autoLevel; if (vm.playing.value != null) vm.engine.refreshAudioFx()
    }
}

@Composable
private fun MetaSection(vm: AppVM) {
    val p = vm.prefs
    var tmdb by remember { mutableStateOf(p.tmdbKey) }
    var omdb by remember { mutableStateOf(p.omdbKey) }
    Field(tmdb, { tmdb = it }, "TMDB-Key (aktuelle Trends)")
    Field(omdb, { omdb = it }, "OMDb-Key (IMDb-Wertung)")
    Spacer(Modifier.height(10.dp))
    Pill("Speichern", primary = true) { vm.saveMeta(tmdb, omdb) }
}

@Composable
private fun HelpSection(vm: AppVM) {
    val p = vm.prefs
    var simple by remember { mutableStateOf(p.simpleMode) }
    Pill("Einfachmodus: " + if (simple) "An" else "Aus") { simple = !simple; p.simpleMode = simple }
    Spacer(Modifier.height(8.dp))
    var hints by remember { mutableStateOf(p.showHints) }
    Pill("Erklaer-Hinweise: " + if (hints) "An" else "Aus") { hints = !hints; p.showHints = hints }
    Spacer(Modifier.height(16.dp))
    Text("LOOMiX " + app.lumio.BuildConfig.VERSION_NAME, color = Dim, fontSize = 13.sp)
}

/**
 * TV-taugliches Eingabefeld: zeigt nur eine Zeile, die man mit der Fernbedienung ueberspringen kann,
 * ohne dass dabei die Tastatur aufspringt. Erst ein Klick/OK oeffnet einen Dialog mit Tastatur.
 */
/** Regler fuer Werte, die auch negativ sein duerfen (Helligkeit, Saettigung) - Mitte ist neutral. */
@Composable
private fun SignedSlider(label: String, value: Int, min: Int, max: Int, onChange: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(if (value == 0) "Neutral" else (if (value > 0) "+$value" else "$value"), color = Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        androidx.compose.material3.Slider(
            value = value.toFloat(), onValueChange = { onChange(it.toInt()) },
            valueRange = min.toFloat()..max.toFloat(),
            colors = androidx.compose.material3.SliderDefaults.colors(
                thumbColor = Accent, activeTrackColor = Accent, inactiveTrackColor = Color(0x26FFFFFF),
            ),
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/** Echter Stufenregler mit Prozentanzeige statt eines Buttons, der nur Textfetzen durchklickt. */
@Composable
private fun LevelSlider(label: String, percent: Int, suffix: (Int) -> String, onChange: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(if (percent == 0) "Aus" else suffix(percent), color = Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        androidx.compose.material3.Slider(
            value = percent.toFloat(), onValueChange = { onChange((it / 25f).toInt() * 25) },
            valueRange = 0f..100f, steps = 3,
            colors = androidx.compose.material3.SliderDefaults.colors(
                thumbColor = Accent, activeTrackColor = Accent, inactiveTrackColor = Color(0x26FFFFFF),
            ),
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/** Drei echte, klar beschriftete Optionen statt einem einzelnen Durchklick-Button. */
@Composable
private fun EnhanceRow(value: String, onChange: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text("Bildverbesserung", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(bottom = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Aus", primary = value == "off") { onChange("off") }
            Pill("Auto", primary = value == "auto") { onChange("auto") }
            Pill("An", primary = value == "on") { onChange("on") }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text.uppercase(), color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp,
        modifier = Modifier.padding(top = 22.dp, bottom = 8.dp),
    )
}

@Composable
private fun Field(v: String, set: (String) -> Unit, label: String, secret: Boolean = false) {
    var f by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var reveal by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp).clip(shape)
            .background(Surf).border(1.dp, if (f) Accent else Color(0x33FFFFFF), shape)
            .onFocusChanged { f = it.isFocused }
            .clickable { editing = true }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Dim, fontSize = 12.sp)
            Text(
                if (v.isEmpty()) "-" else if (secret && !reveal) "•".repeat(v.length) else v,
                color = Color.White, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (secret && v.isNotEmpty()) Text(
            if (reveal) "Verbergen" else "Anzeigen", color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clickable { reveal = !reveal }.padding(8.dp),
        )
    }
    if (editing) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { editing = false }) {
            var tmp by remember { mutableStateOf(v) }
            var showTmp by remember { mutableStateOf(!secret) }
            val fr = remember { androidx.compose.ui.focus.FocusRequester() }
            val kb = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
            LaunchedEffect(Unit) { fr.requestFocus(); kb?.show() }
            Column(Modifier.clip(RoundedCornerShape(16.dp)).background(Surf2).padding(20.dp).widthIn(min = 300.dp)) {
                Text(label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.padding(bottom = 10.dp))
                OutlinedTextField(
                    tmp, { tmp = it }, Modifier.fillMaxWidth().focusRequester(fr), singleLine = true,
                    visualTransformation = if (secret && !showTmp) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                        // Password-Typ UND autoCorrect=false, sonst fuegt die TV-Tastatur bei "Autokorrektur" gern
                        // heimlich ein Leerzeichen ein (genau das hat den Login vorhin zerschossen).
                        keyboardType = if (secret) androidx.compose.ui.text.input.KeyboardType.Password else androidx.compose.ui.text.input.KeyboardType.Text,
                        autoCorrect = false,
                    ),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { set(tmp); editing = false }),
                    trailingIcon = if (secret) ({
                        Text(if (showTmp) "Verbergen" else "Anzeigen", color = Accent, fontSize = 12.sp,
                            modifier = Modifier.clickable { showTmp = !showTmp }.padding(8.dp))
                    }) else null,
                )
                Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Pill("Fertig", primary = true) { set(tmp); editing = false }
                    Pill("Abbrechen") { editing = false }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Main (Tabs)

@Composable
fun MainScreen(vm: AppVM) {
    val all by vm.items.collectAsStateWithLifecycle()
    val tab by vm.tab.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val err by vm.error.collectAsStateWithLifecycle()
    val homeRails by vm.homeRails.collectAsStateWithLifecycle()
    val visibleRails by vm.visibleRails.collectAsStateWithLifecycle()
    val q by vm.query.collectAsStateWithLifecycle()
    val favs by vm.favs.collectAsStateWithLifecycle()
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    // Berechnung passiert komplett im Hintergrund in der VM (vm.visibleRails) - hier nur noch anzeigen,
    // sonst blockiert die Auswertung tausender Eintraege den UI-Thread beim Tab-Wechsel (ANR).
    val rails = if (tab == Tab.HOME) homeRails else visibleRails

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
        if (tab == Tab.HOME) item(key = "hero") { Hero(vm, wide) } else item(key = "bar") { TopBar(vm) }
        if (tab == Tab.SEARCH) item(key = "q") {
            OutlinedTextField(q, { vm.setQuery(it) }, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                placeholder = { Text("Titel oder Sender suchen") }, singleLine = true)
        }
        if (loading && all.isEmpty()) item(key = "ld") { Text("Lade Mediathek ...", color = Dim, modifier = Modifier.padding(24.dp)) }
        err?.let { e -> item(key = "err") { Text(e, color = Err, modifier = Modifier.padding(24.dp)) } }
        if (tab == Tab.HOME && rails.isEmpty() && !loading && all.isNotEmpty()) item(key = "hint") {
            Text("Tipp: Lange auf einen Titel druecken = Favorit. Mit einem TMDB-Key in den Einstellungen erscheinen hier aktuelle Trends aus deiner Mediathek.",
                color = Dim, modifier = Modifier.padding(24.dp))
        }
        rails.forEachIndexed { idx, r ->
            item(key = "r$idx${r.title}") {
                val canOpenAll = tab != Tab.HOME && tab != Tab.SEARCH
                RailRow(r, wide, favs, { vm.onFocus(it) }, { vm.toggleFav(it) }, { vm.open(it) },
                    onOpenAll = if (canOpenAll) ({ vm.category.value = r }) else null)
            }
        }
    }
}

@Composable
private fun TopBar(vm: AppVM) {
    val tab by vm.tab.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Wordmark(fontSize = 20.sp, modifier = Modifier.padding(end = 28.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(26.dp), modifier = Modifier.weight(1f)) {
            items(Tab.values().toList()) { t -> TabChip(t.label, selected = t == tab) { vm.setTab(t) } }
        }
        Pill("Optionen", Modifier.padding(start = 8.dp)) { vm.settings.value = true }
    }
}

// Logo-Farben: bewusst nicht das uebliche Pink/Cyan - gedecktes Petrol/Smaragd zu warmem Bernstein.
val LogoTeal = Color(0xFF17E0A8)
val LogoViolet = Color(0xFF6E6BFF)
val LogoAmber = Color(0xFFFFB84D)

/** Der Markenname selbst ist das Logo: die beiden mittleren "O" werden zu verschlungenen Ringen,
 *  auf einer eigenen dunklen Plakette mit duennem Verlaufsrahmen statt reinem Text ohne Hintergrund. */
@Composable
fun Wordmark(fontSize: androidx.compose.ui.unit.TextUnit = 38.sp, modifier: Modifier = Modifier, plate: Boolean = true) {
    // Serioes statt bunt: Schrift einfarbig hell, nur die Ringe/das X in einem einzigen Akzent -
    // kein Regenbogen-Verlauf mehr ueber den ganzen Namen (sah nach "Streamer-Studio-Deko" aus).
    val style = androidx.compose.ui.text.TextStyle(
        fontSize = fontSize, color = Color(0xFFEDEFF3), fontFamily = androidx.compose.ui.text.font.FontFamily.SansSerif,
    )
    val ringBox = (fontSize.value * 1.0f).dp
    val content: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("L", fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp, style = style)
            Spacer(Modifier.width((fontSize.value * 0.015f).dp))
            LinkedRings(ringBox, Brush.linearGradient(listOf(LogoTeal, LogoTeal)))
            Spacer(Modifier.width((fontSize.value * 0.015f).dp))
            Text("Mi", fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp, style = style)
            Text("X", fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp,
                style = style.copy(color = LogoTeal))
        }
    }
    if (!plate) { Box(modifier) { content() }; return }
    val padH = (fontSize.value * 0.38f).dp; val padV = (fontSize.value * 0.2f).dp
    val shape = RoundedCornerShape((fontSize.value * 0.16f).dp) // dezent statt stark abgerundet - wirkt ernster
    Box(
        modifier
            .background(Color(0xFF101216), shape)
            .border(1.dp, Color(0xFF2A2E36), shape)
            .padding(horizontal = padH, vertical = padV),
    ) { content() }
}

@Composable
private fun LinkedRings(height: androidx.compose.ui.unit.Dp, brush: Brush) {
    androidx.compose.foundation.Canvas(Modifier.height(height).width(height * 1.5f)) {
        val r = size.height * 0.46f
        val stroke = size.height * 0.2f
        val cy = size.height / 2f
        val c1 = androidx.compose.ui.geometry.Offset(size.width * 0.34f, cy)
        val c2 = androidx.compose.ui.geometry.Offset(size.width * 0.66f, cy)
        val st = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        drawCircle(brush, radius = r, center = c1, style = st)
        drawCircle(brush, radius = r, center = c2, style = st)
    }
}

/** Unterstrichener Tab statt Pille - wirkt wie ein echtes Menue, nicht wie ein Chat-Button. */
@Composable
private fun TabChip(text: String, selected: Boolean, onClick: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    Column(
        Modifier.onFocusChanged { f = it.isFocused }.clickable(onClick = onClick).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text, fontSize = 15.sp, letterSpacing = 0.3.sp,
            fontWeight = if (selected || f) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) Color.White else if (f) Focus else Dim,
        )
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier.height(2.5.dp).width(if (selected) 22.dp else if (f) 14.dp else 0.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(if (selected) Brush.linearGradient(listOf(Focus, Accent)) else Brush.linearGradient(listOf(Focus, Focus))),
        )
    }
}

@Composable
private fun Hero(vm: AppVM, wide: Boolean) {
    val focus by vm.focus.collectAsStateWithLifecycle()
    val featured by vm.featured.collectAsStateWithLifecycle()
    val tmMap by vm.tmMap.collectAsStateWithLifecycle()
    val meta by vm.meta.collectAsStateWithLifecycle()
    val item = focus ?: featured.firstOrNull()
    val tm = item?.let { tmMap[it.key] }
    val h = if (wide) 400.dp else 340.dp
    Box(Modifier.fillMaxWidth().height(h).background(Surf)) {
        val img = tm?.backdrop ?: (if (focus == item) meta?.poster else null) ?: item?.logo
        if (img != null) AsyncImage(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.7f)
        // Kein horizontaler Verlauf mehr - auf manchen TVs sorgte der nahe-schwarze Mehrfarbverlauf
        // fuer sichtbare Streifenbildung (Color-Banding) quer ueber den Bildschirm.
        Box(Modifier.fillMaxSize().background(Color(0x4D000000)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.4f to Color.Transparent, 1f to Bg)))
        Box(Modifier.align(Alignment.TopStart)) { TopBar(vm) }
        if (item != null) Column(Modifier.align(Alignment.BottomStart).padding(start = 24.dp, end = 24.dp, bottom = 16.dp).widthIn(max = 600.dp)) {
            Text(tm?.title ?: item.cleanTitle, color = Color.White, fontSize = if (wide) 38.sp else 28.sp, fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.8).sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val m = if (focus == item) meta else null
            val line = listOfNotNull(
                m?.rating?.let { "IMDb $it" } ?: item.rating.takeIf { it >= 1.0 }?.let { "★ " + String.format("%.1f", it) },
                item.yearGuess ?: tm?.year, m?.genre,
            ).joinToString("   •   ")
            if (line.isNotEmpty()) Text(line, color = Gold, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
            (tm?.overview ?: m?.plot ?: item.plot)?.let {
                Text(it, color = Color(0xFFD5D9E3), fontSize = 14.sp, lineHeight = 20.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 8.dp))
            }
            val ctx = LocalContext.current
            Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("▶  Abspielen", primary = true) { if (item.kind == Kind.MOVIE || item.isLive) vm.play(item) else vm.open(item) }
                Pill("Details") { vm.open(item) }
                if (item.trailer != null) Pill("Trailer") { openTrailer(ctx, item.trailer) }
            }
        }
    }
}

private fun openTrailer(ctx: android.content.Context, idOrUrl: String) {
    val url = if (idOrUrl.startsWith("http")) idOrUrl else "https://www.youtube.com/watch?v=$idOrUrl"
    try { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) } catch (_: Exception) {}
}

// ---------------------------------------------------------------- Kategorie (volle Seite)

private enum class SortBy(val label: String) { DEFAULT("Standard"), NEW("Neu zuerst"), RATING("Beste Bewertung"), AZ("A-Z") }

@Composable
fun CategoryScreen(vm: AppVM, rail: Rail) {
    val favs by vm.favs.collectAsStateWithLifecycle()
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    val isLive = rail.items.firstOrNull()?.kind == Kind.LIVE
    val minCell = if (isLive) 160.dp else 110.dp
    var sort by remember(rail.title) { mutableStateOf(SortBy.DEFAULT) }
    val sorted = remember(rail.items, sort) {
        when (sort) {
            SortBy.DEFAULT -> rail.items
            SortBy.NEW -> rail.items.sortedByDescending { it.added }
            SortBy.RATING -> rail.items.sortedByDescending { it.rating }
            SortBy.AZ -> rail.items.sortedBy { it.cleanTitle.lowercase() }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill("‹ Zurueck") { vm.category.value = null }
            Text(rail.title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 16.dp))
            Text("  ${rail.items.size}", color = Dim, fontSize = 15.sp)
        }
        if (!isLive) LazyRow(
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) { items(SortBy.values().toList()) { s -> Pill(s.label, primary = s == sort) { sort = s } } }
        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
            columns = androidx.compose.foundation.lazy.grid.GridCells.Adaptive(minCell),
            contentPadding = PaddingValues(20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier.weight(1f),
        ) {
            gridItems(sorted, key = { it.key }) { it ->
                PosterCard(it, wide, it.key in favs, { vm.onFocus(it) }, { vm.toggleFav(it) }, { vm.open(it) })
            }
        }
    }
}

// ---------------------------------------------------------------- Detail

@Composable
fun DetailScreen(vm: AppVM, item: Item) {
    val meta by vm.meta.collectAsStateWithLifecycle()
    val tmMap by vm.tmMap.collectAsStateWithLifecycle()
    val eps by vm.episodes.collectAsStateWithLifecycle()
    val tm = tmMap[item.key]
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    val seasons = remember(eps) { eps.map { it.season }.distinct() }
    var season by remember(seasons) { mutableStateOf(seasons.firstOrNull() ?: 1) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
        item {
            Box(Modifier.fillMaxWidth().height(if (wide) 420.dp else 360.dp).background(Surf)) {
                val img = tm?.backdrop ?: meta?.poster ?: item.logo
                if (img != null) AsyncImage(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.6f)
                Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Bg, Color(0xAA0B0D12), Color.Transparent))))
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to Bg)))
                Column(Modifier.align(Alignment.BottomStart).padding(24.dp).widthIn(max = 640.dp)) {
                    Text(tm?.title ?: item.cleanTitle, color = Color.White, fontSize = if (wide) 40.sp else 30.sp,
                        fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.8).sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val line = listOfNotNull(
                        meta?.rating?.let { "IMDb $it" } ?: item.rating.takeIf { it >= 1.0 }?.let { "★ " + String.format("%.1f", it) },
                        meta?.year ?: item.yearGuess, meta?.genre,
                    ).joinToString("   •   ")
                    if (line.isNotEmpty()) Text(line, color = Gold, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
                    (tm?.overview ?: meta?.plot ?: item.plot)?.let {
                        Text(it, color = Color(0xFFD5D9E3), fontSize = 15.sp, lineHeight = 22.sp, maxLines = 5, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 10.dp))
                    }
                    val ctx = LocalContext.current
                    Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (item.kind == Kind.MOVIE) Pill("▶  Abspielen", primary = true) { vm.play(item) }
                        if (item.trailer != null) Pill("Trailer") { openTrailer(ctx, item.trailer) }
                        Pill("Zurueck") { vm.detail.value = null }
                    }
                }
            }
        }
        if (item.kind == Kind.SERIES) {
            if (eps.isEmpty()) item { Text("Lade Folgen ...", color = Dim, modifier = Modifier.padding(24.dp)) }
            else {
                item {
                    LazyRow(Modifier.padding(vertical = 14.dp), contentPadding = PaddingValues(horizontal = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(seasons) { s -> Pill("Staffel $s", primary = s == season) { season = s } }
                    }
                }
                items(eps.filter { it.season == season }, key = { it.id }) { e ->
                    var f by remember { mutableStateOf(false) }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp))
                            .background(if (f) Surf2 else Color.Transparent)
                            .onFocusChanged { f = it.isFocused }.clickable { vm.playEpisode(item, e) }.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(128.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(Surf)) {
                            if (e.img != null) AsyncImage(e.img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        }
                        Column(Modifier.padding(start = 14.dp)) {
                            Text("${e.num}. ${e.title}", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            e.dur?.let { Text(it, color = Dim, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp)) }
                            e.plot?.let { Text(it, color = Dim, fontSize = 12.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp)) }
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Player

@Composable
fun PlayerScreen(vm: AppVM) {
    val status by vm.engine.status.collectAsStateWithLifecycle()
    val epg by vm.epgInfo.collectAsStateWithLifecycle()
    Box(
        Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown || vm.playing.value?.isLive != true) false
            else when (e.key) {
                Key.ChannelUp, Key.DirectionUp -> { vm.zap(-1); true }
                Key.ChannelDown, Key.DirectionDown -> { vm.zap(1); true }
                else -> false
            }
        },
    ) {
        // Eigene Bedienelemente (Anpassen-Knopf etc.) blenden sich zusammen mit den normalen
        // Player-Controls aus und ein - vorher stand "Anpassen" die ganze Zeit sichtbar da.
        var controlsVisible by remember { mutableStateOf(true) }
        AndroidView(
            factory = { c ->
                // Aus XML aufblasen statt in Code zu bauen: nur so laesst sich TextureView statt SurfaceView
                // erzwingen - SurfaceView haengt sich auf diesem Chipsatz beim Verlassen manchmal auf
                // ("Detaching surface timed out"), TextureView hat dieses Problem nicht.
                val v = android.view.LayoutInflater.from(c).inflate(app.lumio.R.layout.player_view, null) as PlayerView
                v.apply {
                    player = vm.engine.player; keepScreenOn = true; controllerShowTimeoutMs = 4000
                    setControllerVisibilityListener(
                        PlayerView.ControllerVisibilityListener { vis -> controlsVisible = vis == android.view.View.VISIBLE },
                    )
                }
            },
            onRelease = { it.player = null },
            modifier = Modifier.fillMaxSize(),
        )
        if (epg.isNotEmpty()) {
            Text(epg, color = Color.White, fontSize = 15.sp, lineHeight = 22.sp,
                modifier = Modifier.align(Alignment.BottomStart).padding(28.dp)
                    .clip(RoundedCornerShape(14.dp)).background(Color(0xCC000000)).padding(horizontal = 18.dp, vertical = 12.dp))
        }
        // Statusmeldungen (z.B. "Verbindung wackelt") bleiben immer sichtbar - das ist wichtige
        // Rueckmeldung, kein Bedienelement. Nur das Anpassen-Menue blendet sich mit aus/ein.
        if (status.isNotEmpty()) {
            Text(status, color = Color.White, fontSize = 14.sp,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 24.dp)
                    .clip(RoundedCornerShape(20.dp)).background(Color(0xCC000000)).padding(horizontal = 16.dp, vertical = 8.dp))
        }
        var adjust by remember { mutableStateOf(false) }
        androidx.compose.animation.AnimatedVisibility(
            visible = controlsVisible, modifier = Modifier.align(Alignment.TopEnd),
            enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut(),
        ) {
            Pill("Anpassen", Modifier.padding(top = 20.dp, end = 20.dp)) { adjust = true }
        }
        if (adjust) PlaybackAdjustDialog(vm) { adjust = false }
    }
}

/** Bild/Ton waehrend der Wiedergabe schnell anpassen, ohne den Player zu verlassen. */
@Composable
private fun PlaybackAdjustDialog(vm: AppVM, onClose: () -> Unit) {
    val p = vm.prefs
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose) {
        Column(Modifier.clip(RoundedCornerShape(16.dp)).background(Surf2).padding(22.dp).widthIn(min = 320.dp)) {
            Text("Wiedergabe anpassen", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.padding(bottom = 10.dp))
            var enh by remember { mutableStateOf(p.enhance) }
            EnhanceRow(enh) { v -> enh = v; p.enhance = v; vm.engine.setEnhanceNow(v == "on") }
            var boost by remember { mutableStateOf(p.boost) }
            LevelSlider("Lautstaerke-Verstaerker", boost, { "+${it / 5}dB" }) { boost = it; p.boost = it; vm.engine.refreshAudioFx() }
            var bass by remember { mutableStateOf(p.bass) }
            LevelSlider("Bass-Verstaerker", bass, { "+$it%" }) { bass = it; p.bass = it; vm.engine.refreshAudioFx() }
            Spacer(Modifier.height(10.dp))
            Pill("Schliessen", primary = true, onClick = onClose)
        }
    }
}

@Composable
private fun Qr(text: String, modifier: Modifier) {
    val m = remember(text) {
        com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, 0, 0)
    }
    androidx.compose.foundation.Canvas(modifier.background(Color.White)) {
        val n = m.width
        val cell = size.width / (n + 2)
        for (y in 0 until n) for (x in 0 until n) if (m.get(x, y))
            drawRect(Color.Black, androidx.compose.ui.geometry.Offset((x + 1) * cell, (y + 1) * cell), androidx.compose.ui.geometry.Size(cell + 0.5f, cell + 0.5f))
    }
}
