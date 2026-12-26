package io.github.nuke.oss.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.MagnifyingGlass

// The page the home list and every destination page sit on.
@Composable
fun NukeScreenSurface(modifier: Modifier = Modifier, containerColor: Color = Color.Transparent, content: @Composable () -> Unit) {
    Box(modifier.fillMaxSize().background(containerColor)) { content() }
}

// A tinted rounded square holding a icon; the leading mark of a home list row.
@Composable
fun NukeIconBadge(icon: ImageVector, modifier: Modifier = Modifier, color: Color = NukeTheme.colors.accent) {
    Box(
        modifier.size(34.dp).clip(RoundedCornerShape(11.dp)).background(color.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides color) { NukeIcon(icon, null, iconSize = 18.dp) }
    }
}

@Composable
fun NukeVersionText(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp), contentAlignment = Alignment.Center) {
        BasicText(text, style = TextStyle(color = NukeTheme.colors.textSecondary.copy(alpha = 0.74f),
            fontSize = 12.sp, fontWeight = FontWeight.Medium))
    }
}

@Composable
fun NukeEmptyState(title: String, message: String, modifier: Modifier = Modifier) {
    NukeSettingGroup(modifier = modifier) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp)) {
            BasicText(title, style = TextStyle(color = NukeTheme.colors.textPrimary, fontSize = 15.sp,
                lineHeight = 20.sp, fontWeight = FontWeight.SemiBold))
            BasicText(message, Modifier.padding(top = 5.dp), style = TextStyle(color = NukeTheme.colors.textSecondary,
                fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal))
        }
    }
}

@Composable
fun NukeHomeHero(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    NukeTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier,
        placeholder = placeholder,
        leadingIcon = {
            CompositionLocalProvider(LocalContentColor provides NukeTheme.colors.textSecondary) {
                NukeIcon(PhosphorIcons.Regular.MagnifyingGlass, null, iconSize = 18.dp)
            }
        },
    )
}

// The headline state of a screen: a card tinted with the state colour, a solid mark carrying its icon, a title and a
// short explanation. A click opens the details behind it.
@Composable
fun NukeStatusCard(
    title: String,
    subtitle: String?,
    icon: ImageVector,
    color: Color,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    NukeCardSurface(modifier.fillMaxWidth(), color = color.copy(alpha = 0.14f)) {
        Row(
            Modifier.fillMaxWidth()
                .then(if (onClick != null) Modifier.nukeClick(role = Role.Button, onClick = onClick) else Modifier)
                .padding(horizontal = 18.dp, vertical = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
                CompositionLocalProvider(LocalContentColor provides Color.White) { NukeIcon(icon, null, iconSize = 24.dp) }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                BasicText(title, style = TextStyle(color = NukeTheme.colors.textPrimary, fontSize = 20.sp,
                    lineHeight = 26.sp, fontWeight = FontWeight.Bold))
                if (subtitle != null) BasicText(subtitle, Modifier.padding(top = 4.dp), style = TextStyle(
                    color = NukeTheme.colors.textSecondary, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal))
            }
            if (onClick != null) NukeNavChevron()
        }
    }
}
