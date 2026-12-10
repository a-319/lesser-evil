package lesser.evil.dpm

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import lesser.evil.EndAction
import lesser.evil.EndRule
import lesser.evil.MyViewModel
import lesser.evil.Profile
import lesser.evil.ProfileTemplate
import lesser.evil.R
import lesser.evil.ScheduleWindow
import lesser.evil.ui.DisabledAlpha
import lesser.evil.ui.MyScaffold
import lesser.evil.ui.Notes
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable object Profiles
@Serializable data class ProfileDetail(val id: Int)
@Serializable object GeneralBlockPermissions

/** "1:05:30" or "5:30", for a countdown */
private fun formatLeft(millis: Long): String {
    val total = (millis.coerceAtLeast(0) + 999) / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.ROOT, "%d:%02d", m, s)
}

private fun formatMinuteOfDay(minute: Int): String =
    String.format(Locale.ROOT, "%02d:%02d", minute / 60, minute % 60)

/** Shows a countdown of the active profile's time that ticks every second while on screen */
@Composable
private fun rememberRemaining(vm: MyViewModel): Long? {
    var left by remember { mutableStateOf(vm.profileRemaining()) }
    val active by vm.activeProfile.collectAsStateWithLifecycle()
    LaunchedEffect(active) {
        while (true) {
            left = vm.profileRemaining()
            delay(1000)
        }
    }
    return left
}

private val endRuleTexts = mapOf(
    EndRule.AdminOnly to (R.string.end_rule_admin to R.string.end_rule_admin_desc),
    EndRule.ProfilePassword to (R.string.end_rule_password to R.string.end_rule_password_desc),
    EndRule.Anyone to (R.string.end_rule_anyone to R.string.end_rule_anyone_desc),
    EndRule.NobodyUntilTimeEnds to (R.string.end_rule_strict to R.string.end_rule_strict_desc)
)

/**
 * The card at the top of the home screen: which profile is on, how long it has left, and - for
 * the admin - a list to switch to another, which is also how a profile is set up.
 */
@Composable
fun ActiveProfileCard(vm: MyViewModel, restricted: Boolean, onNavigate: (Any) -> Unit) {
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val active by vm.activeProfile.collectAsStateWithLifecycle()
    val showStatus by vm.showProfileStatus.collectAsStateWithLifecycle()
    val left = rememberRemaining(vm)
    val current = active?.let { a -> profiles.find { it.id == a.id } }
    var menu by remember { mutableStateOf(false) }
    var activateDialog by remember { mutableStateOf<Int?>(null) }
    var timeDialog by rememberSaveable { mutableStateOf(false) }
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(
            if (current != null) colorScheme.primaryContainer else colorScheme.surfaceContainer
        )
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.active_profile), style = typography.labelLarge)
            Box {
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(enabled = !restricted) { menu = true }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        current?.name ?: stringResource(R.string.no_profile),
                        Modifier.weight(1F), style = typography.headlineSmall
                    )
                    if (!restricted) Icon(Icons.Default.ArrowDropDown, null)
                }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(
                        { Text(stringResource(R.string.no_profile_general)) },
                        {
                            menu = false
                            if (active != null) vm.endProfile()
                        }
                    )
                    profiles.forEach { profile ->
                        DropdownMenuItem(
                            { Text(profile.name) },
                            {
                                menu = false
                                if (active?.id != profile.id) activateDialog = profile.id
                            },
                            leadingIcon = {
                                if (active?.id == profile.id) {
                                    Icon(painterResource(R.drawable.person_fill0), null)
                                }
                            }
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        { Text(stringResource(R.string.manage_profiles)) },
                        {
                            menu = false
                            onNavigate(Profiles)
                        },
                        leadingIcon = { Icon(painterResource(R.drawable.manage_accounts_fill0), null) }
                    )
                }
            }
            if (current != null && left != null) {
                Text(
                    stringResource(R.string.time_left, formatLeft(left)),
                    style = typography.titleMedium
                )
            }
            Text(
                stringResource(
                    when {
                        restricted -> R.string.profile_card_child_hint
                        current != null -> R.string.profile_card_editing_hint
                        else -> R.string.profile_card_general_hint
                    },
                    current?.name ?: ""
                ),
                style = typography.bodyMedium,
                modifier = Modifier.padding(top = 4.dp)
            )
            if (current != null) Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (active?.deadline != null) {
                    FilledTonalButton({ timeDialog = true }) { Text(stringResource(R.string.add_time)) }
                }
                OutlinedButton(
                    { vm.endProfile() },
                    Modifier.alpha(if (vm.canEndProfile()) 1F else DisabledAlpha)
                ) {
                    Text(stringResource(R.string.end_profile))
                }
            }
        }
    }
    activateDialog?.let { id ->
        ActivateProfileDialog(
            profiles.find { it.id == id }?.name ?: "", R.string.activate,
            { activateDialog = null }
        ) { minutes, action ->
            activateDialog = null
            vm.activateProfile(id, minutes, action)
        }
    }
    if (timeDialog || (showStatus && current != null)) {
        AddTimeDialog(vm, current?.name ?: "", left) {
            timeDialog = false
            vm.showProfileStatus.value = false
        }
    } else if (showStatus) {
        LaunchedEffect(Unit) { vm.showProfileStatus.value = false }
    }
}

/** How long, and what happens after - for turning a profile on and for its shortcut */
@Composable
fun ActivateProfileDialog(
    name: String, confirmText: Int, onDismiss: () -> Unit,
    onConfirm: (minutes: Int?, action: EndAction) -> Unit
) {
    val choices = listOf(null, 15, 30, 45, 60, 90, 120, 180)
    var minutes by rememberSaveable { mutableStateOf<Int?>(null) }
    var custom by rememberSaveable { mutableStateOf("") }
    var useCustom by rememberSaveable { mutableStateOf(false) }
    var action by rememberSaveable { mutableStateOf(EndAction.NoProfile) }
    val chosen = if (useCustom) custom.toIntOrNull()?.takeIf { it > 0 } else minutes
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.for_how_long), style = typography.titleSmall)
                choices.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth().clickable { minutes = option; useCustom = false },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(!useCustom && minutes == option, { minutes = option; useCustom = false })
                        Text(
                            if (option == null) stringResource(R.string.until_ended)
                            else LocalContext.current.resources.getQuantityString(
                                R.plurals.minutes_n, option, option
                            )
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(useCustom, { useCustom = true })
                    OutlinedTextField(
                        custom, { custom = it.filter(Char::isDigit).take(4); useCustom = true },
                        Modifier.width(140.dp),
                        label = { Text(stringResource(R.string.minutes)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true
                    )
                }
                if (chosen != null) {
                    Text(
                        stringResource(R.string.when_time_ends), style = typography.titleSmall,
                        modifier = Modifier.padding(top = 12.dp)
                    )
                    listOf(
                        EndAction.NoProfile to R.string.end_action_lift,
                        EndAction.LockScreen to R.string.end_action_lock
                    ).forEach { (value, text) ->
                        Row(
                            Modifier.fillMaxWidth().clickable { action = value },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(action == value, { action = value })
                            Text(stringResource(text))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                { onConfirm(chosen, action) },
                enabled = !useCustom || chosen != null
            ) { Text(stringResource(confirmText)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
private fun AddTimeDialog(vm: MyViewModel, name: String, left: Long?, onDismiss: () -> Unit) {
    val allowed = vm.canAddProfileTime()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(name) },
        text = {
            Column {
                if (left != null) Text(stringResource(R.string.time_left, formatLeft(left)))
                if (!allowed) Text(
                    stringResource(R.string.add_time_not_allowed),
                    Modifier.padding(top = 8.dp), color = colorScheme.error
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    listOf(5, 15, 30, 60).forEach { minutes ->
                        FilledTonalButton(
                            { if (vm.addProfileTime(minutes)) onDismiss() },
                            enabled = allowed
                        ) { Text("+$minutes") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.close)) } }
    )
}

/** Choosing a profile to turn on, for someone entering without a password */
@Composable
fun ProfilePickerDialog(profiles: List<Profile>, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.choose_profile)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.choose_profile_desc), style = typography.bodyMedium)
                profiles.forEach { profile ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onPick(profile.id) }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(painterResource(R.drawable.person_fill0), null, Modifier.padding(end = 12.dp))
                        Text(profile.name, style = typography.titleMedium)
                        if (profile.passwordHash != null) {
                            Spacer(Modifier.weight(1F))
                            Icon(painterResource(R.drawable.lock_fill0), null)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfilesScreen(vm: MyViewModel, onNavigateUp: () -> Unit, onNavigate: (Any) -> Unit) {
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val active by vm.activeProfile.collectAsStateWithLifecycle()
    var createDialog by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { if (it != null) vm.exportProfiles(it) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) vm.importProfiles(it)
    }
    LaunchedEffect(Unit) { vm.refreshProfiles() }
    MyScaffold(R.string.profiles, onNavigateUp, 0.dp) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.profiles_intro), Modifier.weight(1F),
                style = typography.bodyMedium
            )
            Box {
                IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, null) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(
                        { Text(stringResource(R.string.general_block_permissions)) },
                        { menu = false; onNavigate(GeneralBlockPermissions) }
                    )
                    DropdownMenuItem(
                        { Text(stringResource(R.string.backup_profiles)) },
                        {
                            menu = false
                            val time = SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date())
                            exportLauncher.launch("profiles_$time.json")
                        },
                        leadingIcon = { Icon(painterResource(R.drawable.backup_fill0), null) }
                    )
                    DropdownMenuItem(
                        { Text(stringResource(R.string.restore_profiles)) },
                        { menu = false; importLauncher.launch(arrayOf("application/json", "*/*")) }
                    )
                }
            }
        }
        profiles.forEach { profile ->
            val isActive = active?.id == profile.id
            Card(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                    .clickable { onNavigate(ProfileDetail(profile.id)) },
                colors = CardDefaults.cardColors(
                    if (isActive) colorScheme.primaryContainer else colorScheme.surfaceContainer
                )
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.person_fill0), null, Modifier.padding(end = 16.dp))
                    Column(Modifier.weight(1F)) {
                        Text(profile.name, style = typography.titleLarge)
                        val details = listOfNotNull(
                            if (isActive) stringResource(R.string.active_now) else null,
                            if (profile.passwordHash != null) stringResource(R.string.has_password) else null,
                            if (profile.schedule.isNotEmpty()) stringResource(R.string.has_schedule) else null,
                            if (profile.appLimits.isNotEmpty()) stringResource(R.string.has_app_limits) else null
                        )
                        if (details.isNotEmpty()) Text(details.joinToString(" · "), style = typography.bodyMedium)
                    }
                }
            }
        }
        Button(
            { createDialog = true },
            Modifier.fillMaxWidth().padding(16.dp)
        ) {
            Icon(Icons.Default.Add, null, Modifier.padding(end = 8.dp))
            Text(stringResource(R.string.new_profile))
        }
    }
    if (createDialog) CreateProfileDialog(profiles, { createDialog = false }) { name, template, copyOf ->
        createDialog = false
        vm.createProfile(name, template, copyOf)?.let { onNavigate(ProfileDetail(it)) }
    }
}

@Composable
private fun CreateProfileDialog(
    profiles: List<Profile>, onDismiss: () -> Unit,
    onCreate: (String, ProfileTemplate, Int?) -> Unit
) {
    var name by rememberSaveable { mutableStateOf("") }
    var template by rememberSaveable { mutableStateOf(ProfileTemplate.Empty) }
    var copyOf by rememberSaveable { mutableStateOf<Int?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.new_profile)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    name, { name = it }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.profile_name)) }, singleLine = true
                )
                Text(
                    stringResource(R.string.start_from), style = typography.titleSmall,
                    modifier = Modifier.padding(top = 12.dp)
                )
                ProfileTemplate.entries.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth().clickable { template = option; copyOf = null }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(copyOf == null && template == option, { template = option; copyOf = null })
                        Column {
                            Text(stringResource(option.title))
                            Text(stringResource(option.description), style = typography.bodySmall)
                        }
                    }
                }
                profiles.forEach { profile ->
                    Row(
                        Modifier.fillMaxWidth().clickable { copyOf = profile.id }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(copyOf == profile.id, { copyOf = profile.id })
                        Text(stringResource(R.string.copy_of_profile, profile.name))
                    }
                }
            }
        },
        confirmButton = {
            TextButton({ onCreate(name.trim(), template, copyOf) }, enabled = name.isNotBlank()) {
                Text(stringResource(R.string.create))
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

/**
 * Everything about one profile. The admin sees all of it; a profile's own session sees its own
 * profile, and may set its password and add to its schedule and limits but not take from them.
 */
@Composable
fun ProfileDetailScreen(
    params: ProfileDetail, vm: MyViewModel, restricted: Boolean,
    chosenPackage: Channel<String>, onChoosePackage: () -> Unit,
    onNavigateUp: () -> Unit
) {
    val context = LocalContext.current
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val active by vm.activeProfile.collectAsStateWithLifecycle()
    val profile = profiles.find { it.id == params.id }
    var dialog by rememberSaveable { mutableIntStateOf(0) } // see the when below
    var pendingPackage by rememberSaveable { mutableStateOf<String?>(null) }
    var blocks by remember { mutableStateOf(vm.profileBlocks(params.id)) }
    var usage by remember { mutableStateOf(vm.usageToday(params.id)) }
    LaunchedEffect(Unit) {
        while (true) {
            pendingPackage = chosenPackage.receive()
            dialog = 6
        }
    }
    LaunchedEffect(active) {
        blocks = vm.profileBlocks(params.id)
        usage = vm.usageToday(params.id)
    }
    if (profile == null) {
        LaunchedEffect(Unit) { onNavigateUp() }
        return
    }
    val isActive = active?.id == profile.id
    MyScaffold(R.string.profile, onNavigateUp, 0.dp) {
        // Name and state
        Column(Modifier.padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(profile.name, Modifier.weight(1F), style = typography.headlineMedium)
                if (!restricted) IconButton({ dialog = 1 }) {
                    Icon(painterResource(R.drawable.edit_fill0), null)
                }
            }
            Text(
                stringResource(if (isActive) R.string.profile_is_active else R.string.profile_is_not_active),
                style = typography.bodyMedium
            )
            if (!restricted && !isActive) Button(
                { dialog = 2 }, Modifier.fillMaxWidth().padding(top = 8.dp)
            ) { Text(stringResource(R.string.activate_now)) }
            if (!restricted && isActive) Notes(R.string.profile_edit_how)
        }
        SectionTitle(R.string.password)
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(
                stringResource(if (profile.passwordHash != null) R.string.profile_has_password else R.string.profile_no_password),
                style = typography.bodyMedium
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                FilledTonalButton({ dialog = 3 }) {
                    Text(stringResource(if (profile.passwordHash != null) R.string.change else R.string.set))
                }
                if (profile.passwordHash != null) OutlinedButton({ vm.setProfilePassword(profile.id, null) }) {
                    Text(stringResource(R.string.remove))
                }
            }
        }
        SectionTitle(R.string.who_can_end)
        EndRule.entries.forEach { rule ->
            val (title, desc) = endRuleTexts.getValue(rule)
            Row(
                Modifier.fillMaxWidth()
                    .clickable(enabled = !restricted) { vm.setProfileEndRule(profile.id, rule) }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .alpha(if (restricted && profile.endRule != rule) DisabledAlpha else 1F),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(profile.endRule == rule, { vm.setProfileEndRule(profile.id, rule) },
                    enabled = !restricted)
                Column {
                    Text(stringResource(title))
                    Text(stringResource(desc), style = typography.bodySmall)
                }
            }
        }
        if (!restricted) {
            SectionTitle(R.string.shortcut)
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text(stringResource(R.string.profile_shortcut_desc), style = typography.bodyMedium)
                FilledTonalButton({ dialog = 4 }, Modifier.padding(top = 4.dp)) {
                    Text(stringResource(R.string.create_shortcut))
                }
            }
        }
        SectionTitle(R.string.schedule)
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(stringResource(R.string.schedule_desc), style = typography.bodyMedium)
            profile.schedule.forEachIndexed { index, window ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1F)) {
                        Text("${formatMinuteOfDay(window.start)} – ${formatMinuteOfDay(window.end)}",
                            style = typography.titleMedium)
                        Text(daysText(window.days), style = typography.bodySmall)
                    }
                    if (!restricted) IconButton({ vm.removeScheduleWindow(profile.id, index) }) {
                        Icon(painterResource(R.drawable.delete_fill0), null)
                    }
                }
            }
            FilledTonalButton({ dialog = 5 }, Modifier.padding(top = 4.dp)) {
                Text(stringResource(R.string.add_time_window))
            }
        }
        SectionTitle(R.string.daily_app_limits)
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(stringResource(R.string.daily_app_limits_desc), style = typography.bodyMedium)
            if (profile.appLimits.isNotEmpty() && !vm.hasUsageAccess()) {
                Text(
                    stringResource(R.string.usage_access_needed), color = colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp)
                )
                if (!restricted) FilledTonalButton({
                    context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }) { Text(stringResource(R.string.grant_usage_access)) }
            }
            profile.appLimits.forEach { (pkg, minutes) ->
                val label = remember(pkg) {
                    try { vm.getAppInfo(pkg).label } catch (_: Exception) { pkg }
                }
                val used = usage?.get(pkg)?.let { it / 60_000 }
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1F).clickable {
                        pendingPackage = pkg
                        dialog = 6
                    }) {
                        Text(label, style = typography.titleMedium)
                        Text(
                            if (used != null) stringResource(R.string.limit_used_of, used, minutes)
                            else context.resources.getQuantityString(R.plurals.minutes_a_day, minutes, minutes),
                            style = typography.bodySmall
                        )
                    }
                    if (!restricted) IconButton({ vm.setAppLimit(profile.id, pkg, null) }) {
                        Icon(painterResource(R.drawable.delete_fill0), null)
                    }
                }
            }
            FilledTonalButton(onChoosePackage, Modifier.padding(top = 4.dp)) {
                Text(stringResource(R.string.add_app_limit))
            }
        }
        if (!restricted) {
            SectionTitle(R.string.profile_restrictions)
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text(
                    stringResource(if (blocks.isEmpty()) R.string.profile_restrictions_empty else R.string.profile_restrictions_desc),
                    style = typography.bodyMedium
                )
                blocks.forEach { block ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(block.label, Modifier.weight(1F))
                        Text(stringResource(R.string.may_lift), style = typography.bodySmall,
                            modifier = Modifier.padding(end = 4.dp))
                        Switch(block.liftable, {
                            vm.setProfileBlockLiftable(profile.id, block.kind, block.key, it)
                            blocks = vm.profileBlocks(profile.id)
                        })
                    }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton({ vm.createProfile(
                    context.getString(R.string.copy_of_profile, profile.name), ProfileTemplate.Empty, profile.id
                ) }) { Text(stringResource(R.string.duplicate)) }
                OutlinedButton({ dialog = 7 }) {
                    Text(stringResource(R.string.delete), color = colorScheme.error)
                }
            }
        }
    }
    when (dialog) {
        1 -> TextInputDialog(R.string.profile_name, profile.name, { dialog = 0 }) {
            vm.renameProfile(profile.id, it)
            dialog = 0
        }
        2 -> ActivateProfileDialog(profile.name, R.string.activate, { dialog = 0 }) { minutes, action ->
            dialog = 0
            vm.activateProfile(profile.id, minutes, action)
        }
        3 -> PasswordDialog({ dialog = 0 }) {
            if (vm.setProfilePassword(profile.id, it)) dialog = 0
        }
        4 -> ActivateProfileDialog(profile.name, R.string.create_shortcut, { dialog = 0 }) { minutes, action ->
            dialog = 0
            vm.createProfileShortcut(profile.id, minutes, action)
        }
        5 -> ScheduleWindowDialog({ dialog = 0 }) {
            vm.addScheduleWindow(profile.id, it)
            dialog = 0
        }
        6 -> pendingPackage?.let { pkg ->
            TextInputDialog(
                R.string.minutes_a_day_label, profile.appLimits[pkg]?.toString() ?: "60",
                { dialog = 0 }, number = true
            ) {
                it.toIntOrNull()?.takeIf { m -> m > 0 }?.let { m -> vm.setAppLimit(profile.id, pkg, m) }
                usage = vm.usageToday(profile.id)
                dialog = 0
            }
        }
        7 -> AlertDialog(
            onDismissRequest = { dialog = 0 },
            title = { Text(profile.name) },
            text = { Text(stringResource(R.string.delete_profile_confirm)) },
            confirmButton = {
                TextButton({
                    dialog = 0
                    vm.deleteProfile(profile.id)
                    onNavigateUp()
                }) { Text(stringResource(R.string.delete), color = colorScheme.error) }
            },
            dismissButton = { TextButton({ dialog = 0 }) { Text(stringResource(R.string.cancel)) } }
        )
    }
}

@Composable
private fun SectionTitle(text: Int) {
    Text(
        stringResource(text), style = typography.titleLarge, fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp)
    )
}

@Composable
private fun TextInputDialog(
    label: Int, initial: String, onDismiss: () -> Unit, number: Boolean = false,
    onConfirm: (String) -> Unit
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        text = {
            OutlinedTextField(
                text, { text = if (number) it.filter(Char::isDigit).take(4) else it },
                Modifier.fillMaxWidth(), label = { Text(stringResource(label)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (number) KeyboardType.Number else KeyboardType.Text
                )
            )
        },
        confirmButton = {
            TextButton({ onConfirm(text.trim()) }, enabled = text.isNotBlank()) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
private fun PasswordDialog(onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var password by rememberSaveable { mutableStateOf("") }
    var again by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.profile_password)) },
        text = {
            Column {
                OutlinedTextField(
                    password, { password = it }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.password)) },
                    supportingText = { Text(stringResource(R.string.minimum_length_4)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true
                )
                OutlinedTextField(
                    again, { again = it }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.confirm_password)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton({ onConfirm(password) }, enabled = password.length >= 4 && password == again) {
                Text(stringResource(R.string.set))
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

/** Weekday names in the device's language, Sunday first, as the bits of [ScheduleWindow.days] */
private fun shortDayNames(): List<String> =
    DateFormatSymbols.getInstance().shortWeekdays.drop(1).take(7)

@Composable
private fun daysText(days: Int): String {
    if (days == ScheduleWindow.ALL_DAYS) return stringResource(R.string.every_day)
    val names = shortDayNames()
    return (0..6).filter { (days shr it) and 1 == 1 }.joinToString(", ") { names[it] }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleWindowDialog(onDismiss: () -> Unit, onConfirm: (ScheduleWindow) -> Unit) {
    var days by rememberSaveable { mutableIntStateOf(ScheduleWindow.ALL_DAYS) }
    var step by rememberSaveable { mutableIntStateOf(0) } // 0: days, 1: start, 2: end
    var start by rememberSaveable { mutableIntStateOf(8 * 60) }
    val startState = rememberTimePickerState(8, 0, true)
    val endState = rememberTimePickerState(13, 0, true)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(when (step) {
                0 -> R.string.on_which_days
                1 -> R.string.from_time
                else -> R.string.until_time
            }))
        },
        text = {
            when (step) {
                0 -> {
                    val names = shortDayNames()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        (0..6).forEach { day ->
                            val on = (days shr day) and 1 == 1
                            Box(
                                Modifier.size(36.dp)
                                    .background(
                                        if (on) colorScheme.primary else colorScheme.surfaceContainerHighest,
                                        CircleShape
                                    )
                                    .clickable { days = days xor (1 shl day) },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    names[day].take(2), textAlign = TextAlign.Center,
                                    color = if (on) colorScheme.onPrimary else colorScheme.onSurface,
                                    style = typography.labelMedium
                                )
                            }
                        }
                    }
                }
                1 -> TimePicker(startState)
                else -> TimePicker(endState)
            }
        },
        confirmButton = {
            TextButton(
                {
                    when (step) {
                        0 -> step = 1
                        1 -> {
                            start = startState.hour * 60 + startState.minute
                            step = 2
                        }
                        else -> onConfirm(ScheduleWindow(days, start, endState.hour * 60 + endState.minute))
                    }
                },
                enabled = days != 0
            ) { Text(stringResource(if (step < 2) R.string.next else R.string.confirm)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

/**
 * The general restrictions - the admin's, which apply whichever profile is active - and which
 * profiles may lift each one. A profile lifts one only while it is active; it comes back on when
 * that profile stops.
 */
@Composable
fun GeneralBlockPermissionsScreen(vm: MyViewModel, onNavigateUp: () -> Unit) {
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    var blocks by remember { mutableStateOf(vm.generalBlocks()) }
    MyScaffold(R.string.general_block_permissions, onNavigateUp, 0.dp) {
        Text(
            stringResource(if (blocks.isEmpty()) R.string.general_blocks_empty else R.string.general_blocks_desc),
            Modifier.padding(horizontal = 16.dp), style = typography.bodyMedium
        )
        if (profiles.any { it.passwordHash == null }) {
            Text(
                stringResource(R.string.general_blocks_password_hint),
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = typography.bodySmall, color = colorScheme.onSurfaceVariant
            )
        }
        blocks.forEach { block ->
            var expanded by remember { mutableStateOf(false) }
            Column(
                Modifier.fillMaxWidth().clickable { expanded = !expanded }
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Text(block.label, style = typography.titleMedium)
                val names = profiles.filter { it.id in block.allowed }.joinToString(", ") { it.name }
                Text(
                    if (names.isEmpty()) stringResource(R.string.nobody_may_lift)
                    else stringResource(R.string.may_lift_list, names),
                    style = typography.bodySmall
                )
                if (expanded) profiles.forEach { profile ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            vm.setGeneralBlockAllowed(block.kind, block.key, profile.id, profile.id !in block.allowed)
                            blocks = vm.generalBlocks()
                        },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(profile.id in block.allowed, {
                            vm.setGeneralBlockAllowed(block.kind, block.key, profile.id, it)
                            blocks = vm.generalBlocks()
                        })
                        Text(profile.name)
                    }
                }
            }
            HorizontalDivider()
        }
    }
}
