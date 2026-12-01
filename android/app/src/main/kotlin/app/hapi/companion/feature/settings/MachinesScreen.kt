package app.hapi.companion.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import app.hapi.companion.ui.components.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hapi.companion.R
import app.hapi.companion.ui.theme.HapiPalette
import app.hapi.companion.ui.theme.hapi
import app.hapi.companion.ui.theme.hapiTokens
import app.hapi.protocol.wire.MACHINE_DISPLAY_NAME_MAX_LENGTH
import app.hapi.protocol.wire.Machine
import kotlinx.coroutines.launch

/**
 * Machines settings screen (web `/settings/machines` twin): online runners
 * from the live machine store, tap-a-name inline rename with the web save
 * semantics (unchanged draft = no request, empty name = back to hostname,
 * failure keeps the editor open with an inline error).
 */
@Composable
fun MachinesScreen(
    viewModel: MachinesViewModel,
    onBack: () -> Unit,
) {
    val machines by viewModel.machines.collectAsState()

    SettingsPage(
        title = stringResource(R.string.settings_machines),
        onBack = onBack,
        description = stringResource(R.string.settings_machines_summary),
    ) {
        MachineListContent(
            machines = machines,
            onRename = viewModel::rename,
        )
    }
}

/** The web's page: a titled card with a row per machine, hairlines between — or one line saying none is online. Also the preview body. */
@Composable
internal fun MachineListContent(
    machines: List<Machine>,
    onRename: suspend (machineId: String, draft: String) -> RenameOutcome,
) {
    SettingsSection(title = stringResource(R.string.machines_your)) {
        if (machines.isEmpty()) {
            // web: `px-3 py-3 text-sm` in the hint color
            Text(
                text = stringResource(R.string.machines_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.hapi.hint,
                modifier = Modifier.padding(12.dp),
            )
        } else {
            machines.forEachIndexed { index, machine ->
                if (index > 0) SettingsDivider()
                key(machine.id) {
                    MachineRow(machine = machine, onRename = onRename)
                }
            }
        }
    }
}

/**
 * One machine row (web `MachineRow`): 12px of padding around at least 36px —
 * the name at 14/20 medium (tap it to rename) over the host and the platform
 * at 12px in the hint color, 2px below. While the name is edited it is the
 * web's input: an 8px-cornered box with a hairline that takes the link color
 * while it has the focus. Done on the keyboard saves, as Enter does on the
 * web; back or Escape leaves the name as it was, as Escape does there. A save
 * the hub refuses keeps the editor and says so 4px under the row.
 */
@Composable
internal fun MachineRow(
    machine: Machine,
    onRename: suspend (machineId: String, draft: String) -> RenameOutcome,
) {
    var editing by rememberSaveable(machine.id) { mutableStateOf(false) }
    var draft by rememberSaveable(machine.id) { mutableStateOf("") }
    var error by rememberSaveable(machine.id) { mutableStateOf(false) }
    var saving by remember(machine.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun startEditing() {
        draft = machine.metadata?.displayName ?: ""
        error = false
        editing = true
    }

    fun save() {
        // Guard against a double submit while the request is in flight (the
        // web twin's savingRef): the field is disabled under `saving`, but IME
        // events can still race the recomposition.
        if (saving) return
        scope.launch {
            saving = true
            try {
                when (onRename(machine.id, draft)) {
                    RenameOutcome.Saved, RenameOutcome.Unchanged -> {
                        editing = false
                        error = false
                    }
                    RenameOutcome.Failed -> error = true
                }
            } finally {
                saving = false
            }
        }
    }

    fun cancelEditing() {
        editing = false
        error = false
    }

    // The web's Escape: while a name is being edited, back gives it up instead of leaving the page.
    BackHandler(enabled = editing) { cancelEditing() }

    val title = MachinesUi.title(machine)
    val renameLabel = stringResource(R.string.machines_rename, title)
    Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 36.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                if (editing) {
                    SettingsTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        enabled = !saving,
                        placeholder = machine.metadata?.host ?: stringResource(R.string.machines_name_hint),
                        label = renameLabel,
                        tag = "machine-name-field",
                        onDone = ::save,
                        onEscape = ::cancelEditing,
                        modifier = Modifier.fillMaxWidth(),
                        maxLength = MACHINE_DISPLAY_NAME_MAX_LENGTH,
                        autoFocus = true,
                    )
                } else {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.hapiTokens.fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !saving, role = Role.Button, onClick = ::startEditing)
                            .semantics { contentDescription = renameLabel },
                    )
                }
                MachinesUi.subtitle(machine)?.let { subtitle ->
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 16.5.sp),
                        color = MaterialTheme.hapi.hint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
        if (editing && error) {
            // web: `mt-1 text-xs text-red-600 dark:text-red-400`
            val red = if (MaterialTheme.hapiTokens.isDark) HapiPalette.red400 else HapiPalette.red600
            Text(
                text = stringResource(R.string.machines_rename_error),
                style = MaterialTheme.typography.bodySmall,
                color = red,
                modifier = Modifier.padding(top = 4.dp).testTag("machine-rename-error"),
            )
        }
    }
}
