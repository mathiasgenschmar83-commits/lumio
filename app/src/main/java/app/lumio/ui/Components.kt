package app.lumio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lumio.data.Item
import app.lumio.data.Kind
import app.lumio.data.Rail
import coil.compose.AsyncImage

// Zurueckhaltende, moderne Palette: Graphit statt Blau-Schwarz, ein einzelner Smaragd-Akzent -
// bewusst kein Lila/Pink/Hellblau mehr (das Logo behaelt seine eigene, separate Farbgebung).
val Bg = Color(0xFF0D0F12)
val Surf = Color(0xFF17191E)
val Surf2 = Color(0xFF20232A)
val Accent = Color(0xFF1FC98E)
val Cyan = Accent // Alias, damit alte Verweise weiter kompilieren
val Focus = Accent
val Dim = Color(0xFF9BA1AC)
val Gold = Color(0xFFFFD166)
val Err = Color(0xFFFF6B6B)

@Composable
fun Pill(text: String, modifier: Modifier = Modifier, primary: Boolean = false, onClick: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp) // eckig statt oval - keine Pillenform mehr im ganzen Programm
    val bg = when { f -> Accent; primary -> Color(0xFF242830); else -> Color(0x1FFFFFFF) }
    Box(
        modifier
            .shadow(if (f) 10.dp else 0.dp, shape, ambientColor = Accent, spotColor = Accent)
            .clip(shape).background(bg)
            .border(1.dp, if (primary && !f) Accent.copy(alpha = 0.55f) else Color.Transparent, shape)
            .onFocusChanged { f = it.isFocused }.clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (f) Color.Black else Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, letterSpacing = 0.2.sp) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PosterCard(item: Item, wide: Boolean, fav: Boolean, onFocus: () -> Unit, onLong: () -> Unit, onClick: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    val poster = item.kind != Kind.LIVE
    val w = if (poster) (if (wide) 150.dp else 114.dp) else (if (wide) 210.dp else 152.dp)
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.width(w)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(if (poster) 2f / 3f else 16f / 9f)
                .scale(if (f) 1.07f else 1f)
                .shadow(if (f) 22.dp else 3.dp, shape, ambientColor = Accent, spotColor = Focus)
                .clip(shape).background(Surf)
                .border(if (f) 2.5.dp else 0.dp, if (f) Focus else Color.Transparent, shape)
                .onFocusChanged { f = it.isFocused; if (it.isFocused) onFocus() }
                .combinedClickable(onClick = onClick, onLongClick = onLong),
            contentAlignment = Alignment.Center,
        ) {
            Text(item.cleanTitle.take(2).uppercase(), color = Dim, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            if (item.logo != null) AsyncImage(
                item.logo, item.name, Modifier.fillMaxSize().padding(if (poster) 0.dp else 14.dp),
                contentScale = if (poster) ContentScale.Crop else ContentScale.Fit,
            )
            if (poster && item.rating >= 1.0) Text(
                "★ " + String.format("%.1f", item.rating), color = Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).clip(RoundedCornerShape(6.dp))
                    .background(Color(0xB3000000)).padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        Text(
            (if (fav) "♥ " else "") + item.cleanTitle, color = if (f) Color.White else Dim, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = if (f) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.padding(top = 8.dp, start = 2.dp),
        )
    }
}

@Composable
fun RailRow(
    rail: Rail, wide: Boolean, favs: Set<String>, onFocus: (Item) -> Unit, onLong: (Item) -> Unit, onClick: (Item) -> Unit,
    onOpenAll: (() -> Unit)? = null,
) {
    var f by remember { mutableStateOf(false) }
    Row(
        Modifier.padding(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 10.dp)
            .let { if (onOpenAll != null) it.clip(RoundedCornerShape(8.dp)).onFocusChanged { s -> f = s.isFocused }.clickable { onOpenAll() } else it },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(rail.title, color = if (f) Focus else Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp)
        if (onOpenAll != null) Text(
            "Alle anzeigen  ›", color = if (f) Focus else Dim, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 10.dp).padding(top = 2.dp),
        )
    }
    LazyRow(
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val preview = if (onOpenAll != null) rail.items.take(30) else rail.items // Reihen-Vorschau begrenzen, "Alle anzeigen" nutzt die volle Liste
        items(preview, key = { it.key }) { it -> PosterCard(it, wide, it.key in favs, { onFocus(it) }, { onLong(it) }, { onClick(it) }) }
    }
}
