package io.github.taskin26.baskonus.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.taskin26.baskonus.Presence
import io.github.taskin26.baskonus.Repository
import java.util.Locale

private val AvatarColors = listOf(
    Color(0xFF0B5D4E), Color(0xFF6A4C93), Color(0xFFB5562B), Color(0xFF1F6FB2),
    Color(0xFF8A6D00), Color(0xFFA23B72), Color(0xFF3E7D3A), Color(0xFF5D6B75)
)

/** Profil resmi; yoksa adın baş harfi. [presence] verilirse köşede durum noktası görünür. */
@Composable
fun Avatar(
    repository: Repository,
    id: Int,
    photo: Int,
    name: String,
    size: Dp = 44.dp,
    presence: Presence? = null
) {
    val loaded by repository.photos.loaded.collectAsStateWithLifecycle()
    val bitmap = if (photo > 0) loaded["$id-$photo"] ?: repository.photos.get(id, photo) else null
    Box(Modifier.size(size)) {
        if (bitmap != null) {
            Image(
                bitmap.asImageBitmap(), contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clip(CircleShape)
            )
        } else {
            Box(
                Modifier.fillMaxSize().background(AvatarColors[Math.floorMod(id, AvatarColors.size)], CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    name.firstOrNull { it.isLetterOrDigit() }?.toString()?.uppercase(Locale.forLanguageTag("tr")) ?: "?",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = (size.value * 0.42f).sp
                )
            }
        }
        if (presence != null) {
            Box(
                Modifier.align(Alignment.BottomEnd)
                    .size(size * 0.32f)
                    .background(MaterialTheme.colorScheme.surface, CircleShape)
                    .padding(2.dp)
            ) { PresenceDot(presence, Modifier.fillMaxSize()) }
        }
    }
}
