package dev.flak.ai.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import dev.flak.ai.R
import dev.flak.ai.data.ConversationType
import dev.flak.ai.ui.theme.Tokens
import java.io.File

/**
 * Compact pill shown between the drawer button and the actions cluster in [ChatTopBar].
 *
 * In its primary form, used for character chats, the pill is just an avatar and the
 * character name, with a long name ellipsised. For an agent chat it adds a small SmartToy
 * glyph; for a project chat it adds a Folder glyph; for a temporary chat the whole pill
 * uses the visibility-off glyph and "Тимчасовий чат" label.
 *
 * Hidden on Main chat with no attached files and no project — the chat top bar is the
 * loudest row in the screen, the pill must never be dead weight.
 *
 * The pill sits between the menu and the actions so it can grow into the middle of the
 * bar without pushing the icons off-screen; the bar uses a single Row with three slots
 * (menu · pill · actions) and the pill takes the flexible middle.
 */
@Composable
fun ActiveContextPill(
    state: ChatUiState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // A conversation switch may precede its asynchronously resolved owner. Hide stale context.
    if (state.conversation == null && !state.incognito) return
    if (state.conversation != null && state.conversation.kind != state.ownerType) return
    val ownerLabel = when (state.ownerType) {
        ConversationType.CHARACTER -> state.conversation?.title?.takeIf { it.isNotBlank() }
        ConversationType.AGENT -> state.agentName?.takeIf { it.isNotBlank() }
        ConversationType.PROJECT -> null
        ConversationType.MAIN -> null
        ConversationType.ROOM -> state.conversation?.title?.takeIf { it.isNotBlank() }
    }
    val projectLabel = state.projectName?.takeIf { it.isNotBlank() }
    val fileCount = state.attachments.size
    val hasContext = (projectLabel != null && state.ownerType == ConversationType.PROJECT) ||
        (state.ownerType == ConversationType.CHARACTER && ownerLabel != null) ||
        (state.ownerType == ConversationType.AGENT && ownerLabel != null) ||
        (state.ownerType == ConversationType.ROOM && ownerLabel != null) ||
        state.incognito ||
        fileCount > 0
    if (!hasContext) return

    val (leadingIcon, primary) = when {
        state.incognito -> Icons.Outlined.VisibilityOff to stringResource(R.string.chat_temporary_chat)
        state.ownerType == ConversationType.CHARACTER -> null to (ownerLabel ?: stringResource(R.string.chat_character))
        state.ownerType == ConversationType.AGENT -> null to (ownerLabel ?: stringResource(R.string.chat_agent))
        state.ownerType == ConversationType.ROOM -> Icons.Outlined.Groups to (ownerLabel ?: stringResource(R.string.room_title_default))
        projectLabel != null -> Icons.Outlined.Folder to projectLabel
        else -> null to stringResource(R.string.chat_context_label)
    }

    Surface(
        modifier = modifier
            .padding(horizontal = 2.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClickLabel = stringResource(R.string.chat_open_context), onClick = onClick)
            .testTag("active-context-pill"),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            Modifier
                .heightIn(min = 38.dp)
                .padding(start = 6.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.ownerType != ConversationType.ROOM) ActiveContextAvatar(state)
            if (leadingIcon != null) {
                if (state.ownerType != ConversationType.ROOM) Spacer(Modifier.width(4.dp))
                Icon(
                    leadingIcon,
                    null,
                    Modifier.size(Tokens.Sizes.iconSm),
                    tint = if (state.incognito) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                primary,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (fileCount > 0) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    Icons.Outlined.AttachFile,
                    stringResource(R.string.chat_context_file_count, fileCount),
                    Modifier.size(Tokens.Sizes.iconSm),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ActiveContextAvatar(state: ChatUiState) {
    val avatar = state.ownerAvatar
    Box(
        Modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        // A character's photo avatar is stored as "avatar:<path>" (CharacterAvatarStore); the pill
        // used to test the prefixed value as a file and always fell back to the initial.
        val photoPath = androidx.compose.runtime.produceState<String?>(dev.flak.ai.domain.character.CharacterAvatarStore.path(avatar), avatar) {
            value = dev.flak.ai.domain.character.CharacterAvatarStore.path(avatar)
                ?: avatar.takeIf { it.isNotBlank() }?.let { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { it.takeIf { java.io.File(it).isFile } } }
        }.value
        if (photoPath != null) {
            AsyncImage(
                model = File(photoPath),
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.size(22.dp).clip(CircleShape),
            )
        } else if (avatar.isNotBlank() && !avatar.startsWith("avatar:") && avatar.length <= 4) {
            // An emoji avatar (a character's, or the icon chosen for a project), as the lists show it.
            Text(avatar, style = MaterialTheme.typography.labelSmall)
        } else {
            val initial = when (state.ownerType) {
                ConversationType.CHARACTER -> state.conversation?.title?.firstOrNull()?.toString()
                ConversationType.AGENT -> state.agentName?.firstOrNull()?.toString()
                else -> state.projectName?.firstOrNull()?.toString()
            }?.uppercase() ?: "•"
            Text(initial, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
