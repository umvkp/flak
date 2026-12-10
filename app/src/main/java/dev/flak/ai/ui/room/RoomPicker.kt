package dev.flak.ai.ui.room

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import dev.flak.ai.R
import dev.flak.ai.data.Character
import dev.flak.ai.ui.components.FlakBottomSheet
import dev.flak.ai.ui.components.FlakSheetRow
import dev.flak.ai.ui.components.FlakSheetTitle
import dev.flak.ai.ui.components.SettingsFooter

/** Who is in a new shared chat (ROOM-02): two to four characters, in the order they are chosen. */
const val ROOM_MIN_MEMBERS = 2
const val ROOM_MAX_MEMBERS = 4

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun RoomPicker(all: List<Character>, onCreate: (List<String>) -> Unit, dismiss: () -> Unit, initial: List<String> = emptyList(), save: Boolean = false) {
    // CVM-15: a member deleted since is not chosen: it could not be unticked and still counted against the four.
    var chosen by remember(initial, all) { mutableStateOf(initial.filter { id -> all.any { it.id == id } }) }
    FlakBottomSheet(onDismissRequest = dismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(bottom = 16.dp).testTag("room-picker")) {
            FlakSheetTitle(stringResource(R.string.room_pick_title))
            if (all.size < ROOM_MIN_MEMBERS) SettingsFooter(stringResource(R.string.room_pick_too_few))
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(all, key = { it.id }) { c ->
                    val selected = c.id in chosen
                    fun toggle() { chosen = if (selected) chosen - c.id else if (chosen.size < ROOM_MAX_MEMBERS) chosen + c.id else chosen }
                    FlakSheetRow(c.name, onClick = { toggle() }, selected = selected, modifier = Modifier.testTag("room-member-${c.id}"),
                        trailing = {
                            Checkbox(
                                checked = selected,
                                onCheckedChange = null,
                                modifier = Modifier.semantics {
                                    toggleableState = ToggleableState(selected)
                                },
                            )
                        })
                }
            }
            SettingsFooter(stringResource(R.string.room_pick_hint, ROOM_MIN_MEMBERS, ROOM_MAX_MEMBERS))
            Button({ onCreate(chosen) }, enabled = chosen.size in ROOM_MIN_MEMBERS..ROOM_MAX_MEMBERS,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("room-create")) {
                Text(stringResource(if (save) R.string.room_members_save else R.string.room_create))
            }
        }
    }
}
