package lesser.evil

import android.accounts.Account
import android.annotation.SuppressLint
import android.app.Application
import android.app.KeyguardManager
import android.app.PendingIntent
import android.app.admin.DeviceAdminInfo
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.app.admin.DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT
import android.app.admin.DevicePolicyManager.InstallSystemUpdateCallback
import android.app.admin.FactoryResetProtectionPolicy
import android.app.admin.IDevicePolicyManager
import android.app.admin.PackagePolicy
import android.app.admin.PreferentialNetworkServiceConfig
import android.app.admin.SecurityLog
import android.app.admin.SystemUpdateInfo
import android.app.admin.SystemUpdatePolicy
import android.app.admin.WifiSsidPolicy
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.RestrictionEntry
import android.content.RestrictionsManager
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.IpConfiguration
import android.net.LinkAddress
import android.net.ProxyInfo
import android.net.StaticIpConfiguration
import android.net.Uri
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiSsid
import android.os.Binder
import android.os.Build.VERSION
import android.os.Bundle
import android.os.HardwarePropertiesManager
import android.os.Parcelable
import android.os.UserHandle
import android.os.UserManager
import android.telephony.data.ApnSetting
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toDrawable
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.application
import androidx.lifecycle.viewModelScope
import lesser.evil.Privilege.DAR
import lesser.evil.Privilege.DPM
import lesser.evil.dpm.ACTIVATE_DEVICE_OWNER_COMMAND
import lesser.evil.dpm.ApnAuthType
import lesser.evil.dpm.ApnConfig
import lesser.evil.dpm.ApnMvnoType
import lesser.evil.dpm.ApnProtocol
import lesser.evil.dpm.AppGroup
import lesser.evil.dpm.AppRestriction
import lesser.evil.dpm.AppStatus
import lesser.evil.dpm.AutoAppGroup
import lesser.evil.dpm.BasicAppGroup
import lesser.evil.dpm.CaCertInfo
import lesser.evil.dpm.CreateUserResult
import lesser.evil.dpm.CreateWorkProfileOptions
import lesser.evil.dpm.DelegatedAdmin
import lesser.evil.dpm.DeviceAdmin
import lesser.evil.dpm.FrpPolicyInfo
import lesser.evil.dpm.HardwareProperties
import lesser.evil.dpm.IntentFilterDirection
import lesser.evil.dpm.IntentFilterOptions
import lesser.evil.dpm.IpMode
import lesser.evil.dpm.KeyguardDisableConfig
import lesser.evil.dpm.KeyguardDisableMode
import lesser.evil.dpm.ManualRestriction
import lesser.evil.dpm.NetworkStatsData
import lesser.evil.dpm.NetworkStatsTarget
import lesser.evil.dpm.PasswordComplexity
import lesser.evil.dpm.PendingSystemUpdateInfo
import lesser.evil.dpm.PreferentialNetworkServiceInfo
import lesser.evil.dpm.PrivateDnsConfiguration
import lesser.evil.dpm.PrivateDnsMode
import lesser.evil.dpm.ProxyMode
import lesser.evil.dpm.ProxyType
import lesser.evil.dpm.QueryNetworkStatsParams
import lesser.evil.dpm.RecommendedProxyConf
import lesser.evil.dpm.RpTokenState
import lesser.evil.dpm.SsidPolicy
import lesser.evil.dpm.SsidPolicyType
import lesser.evil.dpm.SystemOptionsStatus
import lesser.evil.dpm.SystemUpdatePolicyInfo
import lesser.evil.dpm.UserIdentifier
import lesser.evil.dpm.UserInformation
import lesser.evil.dpm.UserOperationType
import lesser.evil.dpm.WifiInfo
import lesser.evil.dpm.WifiSecurity
import lesser.evil.dpm.WifiStatus
import lesser.evil.dpm.activateOrgProfileCommand
import lesser.evil.dpm.delegatedScopesList
import lesser.evil.dpm.doUserOperationWithContext
import lesser.evil.dpm.getPackageInstaller
import lesser.evil.dpm.handlePrivilegeChange
import lesser.evil.dpm.isValidPackageName
import lesser.evil.dpm.parsePackageInstallerMessage
import lesser.evil.dpm.runtimePermissions
import lesser.evil.dpm.temperatureTypes
import com.rosan.dhizuku.api.Dhizuku
import com.rosan.dhizuku.api.DhizukuRequestPermissionListener
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import java.net.InetAddress
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.reflect.jvm.jvmErasure

private const val DHIZUKU_PERMISSION = "com.rosan.dhizuku.permission.API"

class MyViewModel(application: Application): AndroidViewModel(application) {
    val myRepo = getApplication<MyApplication>().myRepo
    val PM = application.packageManager

    /** True when the app was entered as a child profile rather than with the admin password */
    val restrictedMode = MutableStateFlow(false)
    /** Which child profile the session belongs to */
    val sessionProfile = MutableStateFlow(0)
    /** Whether the session was opened with that profile's password, which some rules ask for */
    private var sessionVerified = false

    /** Who this session acts as. Every policy change is made in this name */
    val actor: Actor get() = if (restrictedMode.value) Actor.Child(sessionProfile.value) else Actor.Admin

    /** What this session proved, for the rules of the active profile */
    val proof: Proof get() = when {
        !restrictedMode.value -> Proof.Admin
        sessionVerified -> Proof.Password(sessionProfile.value)
        else -> Proof.None
    }

    /** The same identity as a shortcut carries, so a pinned shortcut acts as whoever made it */
    private val actorProfile: Int
        get() = (actor as? Actor.Child)?.profileId ?: ShortcutUtils.ADMIN_PROFILE

    fun enterRestrictedMode(profile: Int, verified: Boolean) {
        sessionProfile.value = profile
        sessionVerified = verified
        restrictedMode.value = true
    }
    fun exitRestrictedMode() {
        restrictedMode.value = false
        sessionVerified = false
    }

    /**
     * Whether this is a profile session whose profile is no longer the active one - its time ran
     * out or someone switched. Acting on would create blocks for a profile that is not on, so the
     * app asks for a password again instead.
     */
    fun sessionStale(): Boolean =
        restrictedMode.value && ProfileManager.active()?.id != sessionProfile.value

    /**
     * Who a block made by this session belongs to. The admin, while a profile is active, is
     * setting that profile up: the block is the profile's, and comes off when it stops.
     */
    private val owner: Actor get() {
        val current = actor
        if (current !is Actor.Admin) return current
        return ProfileManager.active()?.let { Actor.Child(it.id) } ?: Actor.Admin
    }
    /** A block the admin makes for a profile is not the profile's to lift, unless it is allowed */
    private val release: ReleaseRule get() =
        if (actor is Actor.Admin && owner != actor) ReleaseRule.AdminOnly else ReleaseRule.ByOwner
    /** Says out loud why the gateway turned a change down */
    private fun report(denial: PolicyGateway.Denial?) {
        application.popToast(
            when (denial) {
                null -> return
                is PolicyGateway.Denial.TemporarilyLifted -> R.string.controlled_by_lock_task
                is PolicyGateway.Denial.HeldByAutomation -> R.string.controlled_by_mode_switch
                is PolicyGateway.Denial.LockedUntil -> R.string.locked_until_time
                is PolicyGateway.Denial.Failed -> R.string.failed
                else -> R.string.cannot_modify_admin_block
            }
        )
    }
    /** Sets one block as this session, saying why if it was refused */
    private fun setBlock(kind: BlockKind, key: String, blocked: Boolean): Boolean {
        if (sessionStale()) {
            application.popToast(R.string.profile_session_ended)
            return false
        }
        val denial = PolicyGateway.setBlock(actor, kind, key, blocked, release, owner)
        report(denial)
        return denial == null
    }
    /** Sets several blocks as this session, saying once why any were refused */
    private fun setBlocks(kind: BlockKind, keys: List<String>, blocked: Boolean) {
        if (sessionStale()) {
            application.popToast(R.string.profile_session_ended)
            return
        }
        val refused = PolicyGateway.setBlocks(actor, kind, keys, blocked, release, owner)
        report(refused.values.firstOrNull())
    }
    /**
     * Whether this session may not change [key] away from [blocked]. Screens ask before drawing a
     * control, so a function the admin turned on reaches the user profile greyed out and inert
     * instead of looking available and failing. The admin is never told no, so nothing is greyed
     * out for it.
     */
    fun blockLocked(kind: BlockKind, key: String, blocked: Boolean): Boolean =
        PolicyGateway.lockedFor(actor, kind, key, blocked)
    /** The same question about a user restriction, as a reference a screen can hold */
    fun restrictionLocked(id: String, state: Boolean): Boolean =
        blockLocked(BlockKind.UserRestriction, id, state)
    /** Whether nothing of [kind] may be added to by this session */
    fun blockKindLocked(kind: BlockKind): Boolean = PolicyGateway.kindLockedFor(actor, kind)
    /** Sets a device-wide state as this session, saying why if it was refused */
    private fun setDeviceState(state: DeviceState, blocked: Boolean): Boolean =
        setBlock(BlockKind.DeviceState, state.key, blocked)
    /** Whether this session may not change [state] away from [blocked] */
    fun deviceStateLocked(state: DeviceState, blocked: Boolean): Boolean =
        blockLocked(BlockKind.DeviceState, state.key, blocked)
    /** True (and toasts) if the current session may not perform an admin-only operation */
    private fun adminOnly(): Boolean {
        if (restrictedMode.value) {
            application.popToast(R.string.permission_denied)
            return true
        }
        return false
    }

    // Profiles

    val profiles = MutableStateFlow(ProfileManager.profiles())
    val activeProfile = MutableStateFlow(ProfileManager.active())
    /** Set when a notification asked for the active profile's status, cleared once shown */
    val showProfileStatus = MutableStateFlow(false)

    fun refreshProfiles() {
        ProfileManager.refresh(application)
        profiles.value = ProfileManager.profiles()
        activeProfile.value = ProfileManager.active()
    }
    /** Says why a profile change was turned down, in the words of the rule that did it */
    private fun report(result: ProfileManager.Result): Boolean {
        when (result) {
            ProfileManager.Result.Done -> {}
            ProfileManager.Result.Busy -> application.popToast(R.string.profile_busy_lock_task)
            ProfileManager.Result.NoSuchProfile -> application.popToast(R.string.failed)
            is ProfileManager.Result.NotAllowed -> application.popToast(when (result.rule) {
                EndRule.AdminOnly -> R.string.profile_end_needs_admin
                EndRule.ProfilePassword -> R.string.profile_end_needs_password
                EndRule.NobodyUntilTimeEnds -> R.string.profile_end_needs_time
                EndRule.Anyone -> R.string.failed
            })
        }
        refreshProfiles()
        return result == ProfileManager.Result.Done
    }
    /** Keeps what the screens show of the active profile current; cheap unless time is up */
    fun tickProfiles() {
        val left = ProfileManager.remaining(application)
        if (left != null && left <= 0) ProfileManager.refresh(application)
        activeProfile.value = ProfileManager.active()
    }
    /**
     * Opens a session as profile [id], whose password was just entered. With nothing active it
     * turns the profile on; with another profile active, that one is ended only if its rule lets
     * this password do so.
     */
    fun enterProfileWithPassword(id: Int): Boolean {
        val current = ProfileManager.active()
        if (current?.id != id) {
            val result = ProfileManager.activate(
                application, id, null, EndAction.NoProfile, ActivationSource.Manual,
                Proof.Password(id)
            )
            if (!report(result)) return false
        }
        enterRestrictedMode(id, true)
        refreshProfiles()
        return true
    }
    fun activateProfile(id: Int, minutes: Int?, endAction: EndAction): Boolean = report(
        ProfileManager.activate(application, id, minutes, endAction, ActivationSource.Manual, proof)
    )
    fun endProfile(): Boolean = report(ProfileManager.end(application, proof))
    fun addProfileTime(minutes: Int): Boolean =
        report(ProfileManager.addTime(application, minutes, proof))
    fun canEndProfile(): Boolean = ProfileManager.canEnd(application, proof)
    fun canAddProfileTime(): Boolean = ProfileManager.canAddTime(application, proof)
    fun profileRemaining(): Long? = ProfileManager.remaining(application)

    fun createProfile(name: String, template: ProfileTemplate, copyOf: Int?): Int? {
        if (adminOnly()) return null
        val id = ProfileManager.create(name, template, copyOf).id
        refreshProfiles()
        return id
    }
    fun deleteProfile(id: Int) {
        if (adminOnly()) return
        ProfileManager.delete(application, id)
        refreshProfiles()
    }
    fun renameProfile(id: Int, name: String) {
        if (adminOnly() || name.isBlank()) return
        ProfileManager.update(id) { it.copy(name = name.trim()) }
        refreshProfiles()
    }
    /** The admin sets any profile's password; a profile session only its own */
    fun setProfilePassword(id: Int, password: String?): Boolean {
        if (restrictedMode.value && (id != sessionProfile.value || sessionStale())) {
            application.popToast(R.string.permission_denied)
            return false
        }
        // Two profiles with one password could not be told apart at the lock screen
        if (!password.isNullOrEmpty()) {
            val taken = ProfileManager.profileForPassword(password)
            if ((taken != null && taken.id != id) || password.hash() == SP.lockPasswordHash) {
                application.popToast(R.string.password_in_use)
                return false
            }
        }
        ProfileManager.setPassword(id, password)
        if (restrictedMode.value) sessionVerified = !password.isNullOrEmpty()
        refreshProfiles()
        return true
    }
    fun setProfileEndRule(id: Int, rule: EndRule) {
        if (adminOnly()) return
        ProfileManager.update(id) { it.copy(endRule = rule) }
        refreshProfiles()
    }

    /**
     * Whether this session may change profile [id]'s schedule and limits in the loosening
     * direction. The admin may; the profile itself may only tighten them, which is what makes
     * them useful for limiting oneself.
     */
    private fun mayLoosen(id: Int): Boolean = !restrictedMode.value
    private fun mayTighten(id: Int): Boolean =
        !restrictedMode.value || (id == sessionProfile.value && !sessionStale())

    fun addScheduleWindow(id: Int, window: ScheduleWindow) {
        if (!mayTighten(id)) return application.popToast(R.string.permission_denied)
        ProfileManager.update(id) { it.copy(schedule = it.schedule + window) }
        refreshProfiles()
    }
    fun removeScheduleWindow(id: Int, index: Int) {
        if (!mayLoosen(id)) return application.popToast(R.string.permission_denied)
        ProfileManager.update(id) {
            it.copy(schedule = it.schedule.filterIndexed { i, _ -> i != index })
        }
        refreshProfiles()
    }
    /** Sets a daily limit in minutes, or removes it with null */
    fun setAppLimit(id: Int, pkg: String, minutes: Int?) {
        val old = ProfileManager.profile(id)?.appLimits?.get(pkg)
        val loosens = minutes == null || (old != null && minutes > old)
        if (if (loosens) !mayLoosen(id) else !mayTighten(id)) {
            return application.popToast(R.string.permission_denied)
        }
        ProfileManager.update(id) {
            it.copy(appLimits = if (minutes == null) it.appLimits - pkg else it.appLimits + (pkg to minutes))
        }
        // Lifting a limit lifts its suspension; the refresh puts back only what is still over
        if (loosens && ProfileManager.active()?.id == id) {
            PolicyGateway.releaseOwner(Actor.Automation("limit:$id"))
        }
        refreshProfiles()
    }
    fun usageToday(id: Int): Map<String, Long>? = ProfileManager.usageToday(application, id)
    fun hasUsageAccess(): Boolean = AppUsage.hasAccess(application)

    /** A tracked block with what a screen shows of it */
    data class BlockEntry(
        val kind: BlockKind, val key: String, val label: String,
        /** For a general block: the profiles allowed to lift it. For a profile's: whether it may */
        val allowed: Set<Int>, val liftable: Boolean
    )

    private fun blockLabel(kind: BlockKind, key: String): String {
        val app = { try { getAppInfo(key).label } catch (_: Exception) { key } }
        fun of(res: Int) = application.getString(res, app())
        return when (kind) {
            BlockKind.Hidden -> of(R.string.block_label_hidden)
            BlockKind.Suspended -> of(R.string.block_label_suspended)
            BlockKind.UninstallBlocked -> of(R.string.block_label_uninstall)
            BlockKind.Ucd -> of(R.string.block_label_ucd)
            BlockKind.Mdd -> of(R.string.block_label_mdd)
            BlockKind.UserRestriction -> try {
                application.getString(UserRestrictionsRepository.findRestrictionById(key).name)
            } catch (_: Exception) { key }
            BlockKind.DeviceState -> application.getString(when (DeviceState.of(key)) {
                DeviceState.Camera -> R.string.disable_cam
                DeviceState.ScreenCapture -> R.string.disable_screen_capture
                DeviceState.StatusBar -> R.string.disable_status_bar
                DeviceState.MasterVolume -> R.string.master_mute
                null -> R.string.unknown
            })
        }
    }
    /** The admin's general blocks, which apply in every profile */
    fun generalBlocks(): List<BlockEntry> = BlockOwnership.ownedRecords(Actor.Admin)
        .map { (kind, key, record) ->
            BlockEntry(kind, key, blockLabel(kind, key), record.allowed, false)
        }.sortedBy { it.label }
    fun profileBlocks(id: Int): List<BlockEntry> = ProfileManager.blocksOf(id).map {
        BlockEntry(it.kind, it.key, blockLabel(it.kind, it.key), emptySet(),
            it.release == ReleaseRule.ByOwner)
    }.sortedBy { it.label }
    fun setGeneralBlockAllowed(kind: BlockKind, key: String, profile: Int, allowed: Boolean) {
        if (adminOnly()) return
        BlockOwnership.updateRecord(kind, key) {
            it.copy(allowed = if (allowed) it.allowed + profile else it.allowed - profile)
        }
    }
    fun setProfileBlockLiftable(id: Int, kind: BlockKind, key: String, liftable: Boolean) {
        if (adminOnly()) return
        ProfileManager.setOwnBlockLiftable(id, kind, key, liftable)
    }

    fun exportProfiles(uri: Uri) {
        if (adminOnly()) return
        try {
            application.contentResolver.openOutputStream(uri)?.use {
                it.write(ProfileManager.encodeBackup().toByteArray())
            }
            application.showOperationResultToast(true)
        } catch (e: Exception) {
            e.printStackTrace()
            application.showOperationResultToast(false)
        }
    }
    fun importProfiles(uri: Uri) {
        if (adminOnly()) return
        val backup = try {
            application.contentResolver.openInputStream(uri)?.use {
                ProfileManager.decodeBackup(it.readBytes().decodeToString())
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
        if (backup == null) {
            application.popToast(R.string.backup_unreadable)
            return
        }
        ProfileManager.restore(application, backup)
        refreshProfiles()
        application.showOperationResultToast(true)
    }

    /** Pins a shortcut that turns profile [id] on, for [minutes] or until ended */
    fun createProfileShortcut(id: Int, minutes: Int?, endAction: EndAction): Boolean {
        if (adminOnly()) return false
        val profile = ProfileManager.profile(id) ?: return false
        return ShortcutUtils.setProfileShortcut(application, profile, minutes, endAction)
    }

    val theme = MutableStateFlow(ThemeSettings(SP.materialYou, SP.darkTheme, SP.blackTheme))
    fun changeTheme(newTheme: ThemeSettings) {
        theme.value = newTheme
        SP.materialYou = newTheme.materialYou
        SP.darkTheme = newTheme.darkTheme
        SP.blackTheme = newTheme.blackTheme
    }
    fun getDisplayDangerousFeatures(): Boolean {
        return SP.displayDangerousFeatures
    }
    fun getShortcutsEnabled(): Boolean {
        return SP.shortcuts
    }
    fun setDisplayDangerousFeatures(state: Boolean) {
        SP.displayDangerousFeatures = state
    }
    fun setShortcutsEnabled(enabled: Boolean) {
        SP.shortcuts = enabled
        ShortcutUtils.setAllShortcuts(application, enabled)
    }
    fun getAppLockConfig(): AppLockConfig {
        val passwordHash = SP.lockPasswordHash
        return AppLockConfig(passwordHash?.ifEmpty { null }, SP.biometricsUnlock, SP.lockWhenLeaving)
    }
    fun setAppLockConfig(config: AppLockConfig) {
        if (adminOnly()) return
        if (config.password == null) {
            SP.lockPasswordHash = ""
        } else if (!config.password.isEmpty()) {
            SP.lockPasswordHash = config.password.hash()
        }
        SP.biometricsUnlock = config.biometrics
        SP.lockWhenLeaving = config.whenLeaving
    }
    fun getApiEnabled(): Boolean {
        return SP.apiKeyHash?.isNotEmpty() ?: false
    }
    fun setApiKey(key: String) {
        if (adminOnly()) return
        SP.apiKeyHash = if (key.isEmpty()) "" else key.hash()
    }
    val enabledNotifications = MutableStateFlow(emptyList<Int>())
    fun getEnabledNotifications() {
        val list = SP.notifications?.split(',')?.mapNotNull { it.toIntOrNull() }
        enabledNotifications.value = list ?: NotificationType.entries.map { it.id }
    }
    fun setNotificationEnabled(type: NotificationType, enabled: Boolean) {
        enabledNotifications.update { list ->
            if (enabled) list.plus(type.id) else list.minus(type.id)
        }
        SP.notifications = enabledNotifications.value.joinToString(",") { it.toString() }
    }

    val chosenPackage = Channel<String>(1, BufferOverflow.DROP_LATEST)

    /** Packages with a launcher entry, i.e. the apps the user actually sees */
    private var launcherPackages: Set<String>? = null
    fun getLauncherPackages(refresh: Boolean = false): Set<String> {
        launcherPackages?.let { if (!refresh) return it }
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val result: Set<String> = try {
            PM.queryIntentActivities(intent, getInstalledAppsFlags).mapNotNullTo(mutableSetOf()) {
                it.activityInfo?.packageName
            }
        } catch (_: Exception) {
            emptySet()
        }
        launcherPackages = result
        return result
    }

    val installedPackages = MutableStateFlow(emptyList<AppInfo>())
    val refreshPackagesProgress = MutableStateFlow(0F)
    fun refreshPackageList() {
        viewModelScope.launch(Dispatchers.IO) {
            installedPackages.value = emptyList()
            getLauncherPackages(true)
            val apps = PM.getInstalledApplications(getInstalledAppsFlags)
            apps.forEachIndexed { index, info ->
                installedPackages.update {
                    it + getAppInfo(info)
                }
                refreshPackagesProgress.value = (index + 1).toFloat() / apps.size
            }
        }
    }
    fun onPackageRemoved(name: String) {
        installedPackages.update { list ->
            list.filter { it.name != name }
        }
    }
    fun getAppInfo(info: ApplicationInfo) = AppInfo(
        info.packageName, info.loadLabel(PM).toString(), info.loadIcon(PM), info.flags,
        info.packageName in getLauncherPackages()
    )
    fun getAppInfo(name: String): AppInfo {
        return try {
            getAppInfo(PM.getApplicationInfo(name, getInstalledAppsFlags))
        } catch (_: PackageManager.NameNotFoundException) {
            AppInfo(name, "???", Color.Transparent.toArgb().toDrawable(), 0)
        }
    }

    val suspendedPackages = MutableStateFlow(emptyList<AppInfo>())
    @RequiresApi(24)
    fun getSuspendedPackaged() {
        val packages = PM.getInstalledApplications(getInstalledAppsFlags).filter {
            DPM.isPackageSuspended(DAR, it.packageName)
        }
        suspendedPackages.value = packages.map { getAppInfo(it) }
    }
    @RequiresApi(24)
    fun setPackageSuspended(packages: List<String>, status: Boolean) {
        setBlocks(BlockKind.Suspended, packages, status)
        getSuspendedPackaged()
    }

    val hiddenPackages = MutableStateFlow(emptyList<AppInfo>())
    fun getHiddenPackages() {
        hiddenPackages.value = PM.getInstalledApplications(getInstalledAppsFlags).filter {
            DPM.isApplicationHidden(DAR, it.packageName)
        }.map { getAppInfo(it) }
    }
    fun setPackageHidden(packages: List<String>, status: Boolean) {
        setBlocks(BlockKind.Hidden, packages, status)
        getHiddenPackages()
    }

    // Uninstall blocked packages
    val ubPackages = MutableStateFlow(emptyList<AppInfo>())
    fun getUbPackages() {
        ubPackages.value = PM.getInstalledApplications(getInstalledAppsFlags).filter {
            DPM.isUninstallBlocked(DAR, it.packageName)
        }.map { getAppInfo(it) }
    }
    fun setPackageUb(packages: List<String>, status: Boolean) {
        setBlocks(BlockKind.UninstallBlocked, packages, status)
        getUbPackages()
    }

    // User control disabled packages
    val ucdPackages = MutableStateFlow(emptyList<AppInfo>())
    @RequiresApi(30)
    fun getUcdPackages() {
        ucdPackages.value = DPM.getUserControlDisabledPackages(DAR).distinct().map {
            getAppInfo(it)
        }
    }
    @RequiresApi(30)
    fun setPackageUcd(packages: List<String>, status: Boolean) {
        setBlocks(BlockKind.Ucd, packages, status)
        getUcdPackages()
    }

    val packagePermissions = MutableStateFlow(emptyMap<String, Int>())
    /** The grant state [packages] share, or none for a permission they don't agree on */
    fun getPackagePermissions(packages: List<String>) {
        val names = packages.filter { it.isValidPackageName }
        if (names.isEmpty()) {
            packagePermissions.value = emptyMap()
            return
        }
        packagePermissions.value = runtimePermissions.mapNotNull { permission ->
            val states = names.map {
                try {
                    DPM.getPermissionGrantState(DAR, it, permission.id)
                } catch (_: Exception) {
                    null
                }
            }.distinct()
            val shared = states.singleOrNull()
            if (shared == null) null else permission.id to shared
        }.toMap()
    }
    /** Grants or denies [permission] on every app of [packages], reporting whether all took it */
    fun setPackagePermission(packages: List<String>, permission: String, status: Int): Boolean {
        var result = packages.isNotEmpty()
        for (name in packages) {
            result = try {
                DPM.setPermissionGrantState(DAR, name, permission, status) && result
            } catch (e: Exception) {
                e.printStackTrace()
                false
            }
        }
        getPackagePermissions(packages)
        recordPermissions(packages, status != PERMISSION_GRANT_STATE_DEFAULT)
        return result
    }

    // Metered data disabled packages
    val mddPackages = MutableStateFlow(emptyList<AppInfo>())
    @RequiresApi(28)
    fun getMddPackages() {
        mddPackages.value = DPM.getMeteredDataDisabledPackages(DAR).distinct().map { getAppInfo(it) }
    }
    @RequiresApi(28)
    fun setPackageMdd(packages: List<String>, status: Boolean) {
        setBlocks(BlockKind.Mdd, packages, status)
        getMddPackages()
    }

    // Keep uninstalled packages
    val kuPackages = MutableStateFlow(emptyList<AppInfo>())
    @RequiresApi(28)
    fun getKuPackages() {
        kuPackages.value = DPM.getKeepUninstalledPackages(DAR)?.distinct()?.map { getAppInfo(it) } ?: emptyList()
    }
    @RequiresApi(28)
    fun setPackageKu(packages: List<String>, status: Boolean) {
        DPM.setKeepUninstalledPackages(
            DAR, kuPackages.value.map { it.name }.run {
                if (status) plus(packages) else minus(packages)
            }
        )
        getKuPackages()
    }

    // Cross profile packages
    val cpPackages = MutableStateFlow(emptyList<AppInfo>())
    @RequiresApi(30)
    fun getCpPackages() {
        cpPackages.value = DPM.getCrossProfilePackages(DAR).map { getAppInfo(it) }
    }
    @RequiresApi(30)
    fun setPackageCp(packages: List<String>, status: Boolean) {
        DPM.setCrossProfilePackages(
            DAR,
            cpPackages.value.map { it.name }.toSet().run {
                if (status) plus(packages) else minus(packages)
            }
        )
        getCpPackages()
    }

    // Cross-profile widget providers
    val cpwProviders = MutableStateFlow(emptyList<AppInfo>())
    fun getCpwProviders() {
        cpwProviders.value = DPM.getCrossProfileWidgetProviders(DAR).distinct().map { getAppInfo(it) }
    }
    fun setCpwProvider(packages: List<String>, status: Boolean) {
        for (name in packages) {
            if (status) {
                DPM.addCrossProfileWidgetProvider(DAR, name)
            } else {
                DPM.removeCrossProfileWidgetProvider(DAR, name)
            }
        }
        getCpwProviders()
    }

    @RequiresApi(28)
    fun clearAppData(name: String, callback: (Boolean) -> Unit) {
        DPM.clearApplicationUserData(DAR, name, Executors.newSingleThreadExecutor()) { _, result ->
            callback(result)
        }
    }
    @RequiresApi(28)
    private suspend fun clearAppDataAwait(name: String): Boolean = suspendCoroutine { continuation ->
        try {
            clearAppData(name) { continuation.resume(it) }
        } catch (e: Exception) {
            e.printStackTrace()
            continuation.resume(false)
        }
    }
    /** Clears the data of every app of [packages] one after the other, reporting the failures */
    @RequiresApi(28)
    fun clearAppsData(packages: List<String>, callback: (Int) -> Unit) {
        viewModelScope.launch {
            var failed = 0
            for (name in packages) if (!clearAppDataAwait(name)) failed++
            callback(failed)
        }
    }

    fun uninstallPackage(packageName: String, onComplete: (String?) -> Unit) {
        val action = "lesser.evil.action.PACKAGE_UNINSTALLED"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val statusExtra = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, 999)
                if(statusExtra == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    @SuppressWarnings("UnsafeIntentLaunch")
                    context.startActivity(intent.getParcelableExtra(Intent.EXTRA_INTENT) as Intent?)
                } else {
                    context.unregisterReceiver(this)
                    if (statusExtra == PackageInstaller.STATUS_SUCCESS) {
                        onComplete(null)
                    } else {
                        onComplete(parsePackageInstallerMessage(context, intent))
                    }
                }
            }
        }
        ContextCompat.registerReceiver(
            application, receiver, IntentFilter(action), null,
            null, ContextCompat.RECEIVER_NOT_EXPORTED
        )
        val intent = Intent(action).setPackage(application.packageName)
        val pi = if(VERSION.SDK_INT >= 34) {
            PendingIntent.getBroadcast(
                application, 0, intent,
                PendingIntent.FLAG_ALLOW_UNSAFE_IMPLICIT_INTENT or PendingIntent.FLAG_MUTABLE
            ).intentSender
        } else {
            PendingIntent.getBroadcast(application, 0, intent, PendingIntent.FLAG_MUTABLE).intentSender
        }
        application.getPackageInstaller().uninstall(packageName, pi)
    }

    /** Uninstalls every app of [packages] one after the other, reporting the failures */
    fun uninstallPackages(packages: List<String>, callback: (Int) -> Unit) {
        viewModelScope.launch {
            var failed = 0
            for (name in packages) {
                val error: String? = suspendCoroutine { continuation ->
                    try {
                        uninstallPackage(name) { continuation.resume(it) }
                    } catch (e: Exception) {
                        e.printStackTrace()
                        continuation.resume(e.message ?: name)
                    }
                }
                if (error != null) failed++
            }
            callback(failed)
        }
    }

    @RequiresApi(28)
    fun installExistingApp(name: String): Boolean {
        return DPM.installExistingPackage(DAR, name)
    }

    // Credential manager policy
    val cmPackages = MutableStateFlow(emptyList<AppInfo>())
    @RequiresApi(34)
    fun getCmPolicy(): Int {
        return DPM.credentialManagerPolicy?.let { policy ->
            cmPackages.value = policy.packageNames.distinct().map { getAppInfo(it) }
            policy.policyType
        } ?: -1
    }
    fun setCmPackage(packages: List<String>, status: Boolean) {
        cmPackages.update {
            updateAppInfoList(it, packages, status)
        }
    }
    @RequiresApi(34)
    fun setCmPolicy(type: Int) {
        DPM.credentialManagerPolicy = if (type != -1 && cmPackages.value.isNotEmpty()) {
            PackagePolicy(type, cmPackages.value.map { it.name }.toSet())
        } else null
        getCmPolicy()
    }

    fun updateAppInfoList(
        origin: List<AppInfo>, input: List<String>, status: Boolean
    ): List<AppInfo> {
        return if (status) {
            origin + input.map { getAppInfo(it) }
        } else {
            origin.filter { it.name !in input }
        }
    }

    // Permitted input method
    val pimPackages = MutableStateFlow(emptyList<AppInfo>())
    fun getPimPackages(): Boolean {
        return DPM.getPermittedInputMethods(DAR).let { packages ->
            pimPackages.value = packages?.distinct()?.map { getAppInfo(it) } ?: emptyList()
            packages == null
        }
    }
    fun setPimPackage(packages: List<String>, status: Boolean) {
        pimPackages.update {
            updateAppInfoList(it, packages, status)
        }
    }
    fun setPimPolicy(allowAll: Boolean): Boolean {
        val result = DPM.setPermittedInputMethods(
            DAR, if (allowAll) null else pimPackages.value.map { it.name })
        getPimPackages()
        return result
    }

    // Permitted accessibility services
    val pasPackages = MutableStateFlow(emptyList<AppInfo>())
    fun getPasPackages(): Boolean {
        return DPM.getPermittedAccessibilityServices(DAR).let { packages ->
            pasPackages.value = packages?.distinct()?.map { getAppInfo(it) } ?: emptyList()
            packages == null
        }
    }
    fun setPasPackage(packages: List<String>, status: Boolean) {
        pasPackages.update {
            updateAppInfoList(it, packages, status)
        }
    }
    fun setPasPolicy(allowAll: Boolean): Boolean {
        val result = DPM.setPermittedAccessibilityServices(
            DAR, if (allowAll) null else pasPackages.value.map { it.name })
        getPasPackages()
        return result
    }

    fun enableSystemApp(name: String) {
        DPM.enableSystemApp(DAR, name)
    }

    val appStatus = MutableStateFlow(AppStatus(false, false, false, false, false, false))
    fun getAppStatus(name: String) {
        appStatus.value = AppStatus(
            if (VERSION.SDK_INT >= 24) DPM.isPackageSuspended(DAR, name) else false,
            DPM.isApplicationHidden(DAR, name),
            DPM.isUninstallBlocked(DAR, name),
            if (VERSION.SDK_INT >= 30) name in DPM.getUserControlDisabledPackages(DAR) else false,
            if (VERSION.SDK_INT >= 28) name in DPM.getMeteredDataDisabledPackages(DAR) else false,
            if (VERSION.SDK_INT >= 28 && Privilege.status.value.device)
                DPM.getKeepUninstalledPackages(DAR)?.contains(name) == true
            else false
        )
    }
    // Application details
    @RequiresApi(24)
    fun adSetPackageSuspended(name: String, status: Boolean) {
        setBlock(BlockKind.Suspended, name, status)
        appStatus.update { it.copy(suspend = DPM.isPackageSuspended(DAR, name)) }
    }
    fun adSetPackageHidden(name: String, status: Boolean) {
        setBlock(BlockKind.Hidden, name, status)
        appStatus.update { it.copy(hide = DPM.isApplicationHidden(DAR, name)) }
    }
    fun adSetPackageUb(name: String, status: Boolean) {
        setBlock(BlockKind.UninstallBlocked, name, status)
        appStatus.update { it.copy(uninstallBlocked = DPM.isUninstallBlocked(DAR, name)) }
    }
    @RequiresApi(30)
    fun adSetPackageUcd(name: String, status: Boolean) {
        setBlock(BlockKind.Ucd, name, status)
        appStatus.update {
            it.copy(userControlDisabled = name in DPM.getUserControlDisabledPackages(DAR))
        }
    }
    @RequiresApi(28)
    fun adSetPackageMdd(name: String, status: Boolean) {
        setBlock(BlockKind.Mdd, name, status)
        appStatus.update {
            it.copy(meteredDataDisabled = name in DPM.getMeteredDataDisabledPackages(DAR))
        }
    }
    @RequiresApi(28)
    fun adSetPackageKu(name: String, status: Boolean) {
        DPM.setKeepUninstalledPackages(DAR,
            DPM.getKeepUninstalledPackages(DAR)?.run { if (status) plus(name) else minus(name) } ?: emptyList())
        appStatus.update {
            it.copy(keepUninstalled = DPM.getKeepUninstalledPackages(DAR)?.contains(name) == true )
        }
    }

    /** Status of several apps at once: a policy counts as applied only when it covers all of them */
    val appsStatus = MutableStateFlow(AppStatus(false, false, false, false, false, false))
    @SuppressLint("NewApi")
    fun getAppsStatus(packages: List<String>) {
        val ucd = policyPackages {
            if (VERSION.SDK_INT >= 30) DPM.getUserControlDisabledPackages(DAR) else null
        }
        val mdd = policyPackages {
            if (VERSION.SDK_INT >= 28) DPM.getMeteredDataDisabledPackages(DAR) else null
        }
        val ku = policyPackages {
            if (VERSION.SDK_INT >= 28 && Privilege.status.value.device) DPM.getKeepUninstalledPackages(DAR)
            else null
        }
        appsStatus.value = AppStatus(
            VERSION.SDK_INT >= 24 && allPackages(packages) { DPM.isPackageSuspended(DAR, it) },
            allPackages(packages) { DPM.isApplicationHidden(DAR, it) },
            allPackages(packages) { DPM.isUninstallBlocked(DAR, it) },
            allPackages(packages) { it in ucd },
            allPackages(packages) { it in mdd },
            allPackages(packages) { it in ku }
        )
    }
    /** True when [applied] holds for every one of [packages], which must not be empty */
    private fun allPackages(packages: List<String>, applied: (String) -> Boolean) =
        packages.isNotEmpty() && filterPackages(packages, applied).size == packages.size
    // Details of several applications
    @RequiresApi(24)
    fun adSetPackagesSuspended(packages: List<String>, status: Boolean) {
        setBlocks(BlockKind.Suspended, packages, status)
        getAppsStatus(packages)
    }
    fun adSetPackagesHidden(packages: List<String>, status: Boolean) {
        setBlocks(BlockKind.Hidden, packages, status)
        getAppsStatus(packages)
    }
    fun adSetPackagesUb(packages: List<String>, status: Boolean) {
        setBlocks(BlockKind.UninstallBlocked, packages, status)
        getAppsStatus(packages)
    }
    @RequiresApi(30)
    fun adSetPackagesUcd(packages: List<String>, status: Boolean) {
        setBlocks(BlockKind.Ucd, packages, status)
        getAppsStatus(packages)
    }
    @RequiresApi(28)
    fun adSetPackagesMdd(packages: List<String>, status: Boolean) {
        setBlocks(BlockKind.Mdd, packages, status)
        getAppsStatus(packages)
    }
    @RequiresApi(28)
    fun adSetPackagesKu(packages: List<String>, status: Boolean) {
        DPM.setKeepUninstalledPackages(DAR, (DPM.getKeepUninstalledPackages(DAR) ?: emptyList()).run {
            if (status) plus(packages).distinct() else minus(packages.toSet())
        })
        getAppsStatus(packages)
    }

    @RequiresApi(34)
    fun setDefaultDialer(name: String): Boolean {
        return try {
            DPM.setDefaultDialerApplication(name)
            true
        } catch (e: IllegalArgumentException) {
            e.printStackTrace()
            false
        }
    }

    val appRestrictions = MutableStateFlow(emptyList<AppRestriction>())

    fun getAppRestrictions(name: String) {
        val rm = application.getSystemService(RestrictionsManager::class.java)
        try {
            val bundle = DPM.getApplicationRestrictions(DAR, name)
            appRestrictions.value = rm.getManifestRestrictions(name)?.mapNotNull {
                transformRestrictionEntry(it)
            }?.map {
                if (bundle.containsKey(it.key)) {
                    when (it) {
                        is AppRestriction.BooleanItem -> it.value = bundle.getBoolean(it.key)
                        is AppRestriction.StringItem -> it.value = bundle.getString(it.key)
                        is AppRestriction.IntItem -> it.value = bundle.getInt(it.key)
                        is AppRestriction.ChoiceItem -> it.value = bundle.getString(it.key)
                        is AppRestriction.MultiSelectItem -> it.value = bundle.getStringArray(it.key)
                    }
                }
                it
            } ?: emptyList()
        } catch (e: Exception) {
            e.printStackTrace()
            appRestrictions.value = emptyList()
        }
    }

    // Guards every read-modify-write of a package's restrictions bundle, declared or manual,
    // so concurrent edits can't race on a stale read and silently undo each other.
    private val restrictionsMutex = Mutex()

    fun setAppRestrictions(name: String, item: AppRestriction) {
        viewModelScope.launch(Dispatchers.IO) {
            restrictionsMutex.withLock {
                val declared = appRestrictions.value.filter { it.key != item.key }.plus(item)
                // Start from what is currently applied so manually added keys are kept
                val bundle = DPM.getApplicationRestrictions(DAR, name)
                declared.forEach { bundle.remove(it.key) }
                bundle.putAll(transformAppRestriction(declared))
                DPM.setApplicationRestrictions(DAR, name, bundle)
                getAppRestrictions(name)
            }
            recordRestrictions(listOf(name))
        }
    }

    fun clearAppRestrictions(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            restrictionsMutex.withLock {
                DPM.setApplicationRestrictions(DAR, name, Bundle())
                getAppRestrictions(name)
            }
            recordRestrictions(listOf(name))
        }
    }

    fun transformRestrictionEntry(e: RestrictionEntry): AppRestriction? {
        return when (e.type) {
            RestrictionEntry.TYPE_INTEGER ->
                AppRestriction.IntItem(e.key, e.title, e.description, null)
            RestrictionEntry.TYPE_STRING ->
                AppRestriction.StringItem(e.key, e.title, e.description, null)
            RestrictionEntry.TYPE_BOOLEAN ->
                AppRestriction.BooleanItem(e.key, e.title, e.description, null)
            RestrictionEntry.TYPE_CHOICE -> AppRestriction.ChoiceItem(e.key, e.title,
                e.description, e.choiceEntries, e.choiceValues, null)
            RestrictionEntry.TYPE_MULTI_SELECT -> AppRestriction.MultiSelectItem(e.key, e.title,
                e.description, e.choiceEntries, e.choiceValues, null)
            else -> null
        }
    }

    fun transformAppRestriction(list: List<AppRestriction>): Bundle {
        val b = Bundle()
        for (r in list) {
            when (r) {
                is AppRestriction.IntItem -> r.value?.let { b.putInt(r.key, it) }
                is AppRestriction.StringItem -> r.value?.let { b.putString(r.key, it) }
                is AppRestriction.BooleanItem -> r.value?.let { b.putBoolean(r.key, it) }
                is AppRestriction.ChoiceItem -> r.value?.let { b.putString(r.key, it) }
                is AppRestriction.MultiSelectItem -> r.value?.let { b.putStringArray(r.key, r.value) }
            }
        }
        return b
    }

    /**
     * The apps a setting of ours reached. Kept as it is applied instead of scanned for, since
     * there is no way to ask the system which apps hold a permission state.
     */
    val appsWithPermissions = MutableStateFlow(emptyList<AppInfo>())
    val appsWithRestrictions = MutableStateFlow(emptyList<AppInfo>())
    private fun storedPackages(value: String?) =
        value?.let { parsePackageNames(it) } ?: emptyList()
    private fun storePackages(list: List<String>) =
        list.distinct().takeIf { it.isNotEmpty() }?.joinToString("\n")

    fun getAppsWithPermissions() {
        appsWithPermissions.value = storedPackages(SP.appliedPermissions).map { getAppInfo(it) }
    }
    /** Notes that [packages] now hold a permission state, or drops the ones left with none */
    private fun recordPermissions(packages: List<String>, applied: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val kept = if (applied) storedPackages(SP.appliedPermissions) + packages
            else storedPackages(SP.appliedPermissions).filter {
                it !in packages || holdsAnyPermission(it)
            }
            SP.appliedPermissions = storePackages(kept)
            getAppsWithPermissions()
        }
    }
    /** True when any runtime permission of [name] is not at its default */
    private fun holdsAnyPermission(name: String) =
        runtimePermissions.filter { VERSION.SDK_INT >= it.requiresApi }.any {
            try {
                DPM.getPermissionGrantState(DAR, name, it.id) != PERMISSION_GRANT_STATE_DEFAULT
            } catch (_: Exception) {
                false
            }
        }
    /** Puts every runtime permission of [name] back to the default, taking it off the list */
    fun clearPackagePermissions(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runtimePermissions.filter { VERSION.SDK_INT >= it.requiresApi }.forEach {
                try {
                    DPM.setPermissionGrantState(DAR, name, it.id, PERMISSION_GRANT_STATE_DEFAULT)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
            SP.appliedPermissions = storePackages(
                storedPackages(SP.appliedPermissions).filter { it != name }
            )
            getAppsWithPermissions()
        }
    }

    fun getAppsWithRestrictions() {
        // A configuration can be read back cheaply, so the list is seeded once from the device
        if (SP.appliedConfigurations == null) {
            viewModelScope.launch(Dispatchers.IO) {
                SP.appliedConfigurations = storePackages(
                    installedPackageNames().filter { holdsRestrictions(it) }
                )
                appsWithRestrictions.value =
                    storedPackages(SP.appliedConfigurations).map { getAppInfo(it) }
            }
            return
        }
        appsWithRestrictions.value = storedPackages(SP.appliedConfigurations).map { getAppInfo(it) }
    }
    private fun holdsRestrictions(name: String) = try {
        !DPM.getApplicationRestrictions(DAR, name).isEmpty
    } catch (_: Exception) {
        false
    }
    /** Notes which of [packages] still hold a configuration after a write */
    private fun recordRestrictions(packages: List<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            val stored = storedPackages(SP.appliedConfigurations)
            val kept = stored.filter { it !in packages || holdsRestrictions(it) } +
                    packages.filter { it !in stored && holdsRestrictions(it) }
            SP.appliedConfigurations = storePackages(kept)
            appsWithRestrictions.value = storedPackages(SP.appliedConfigurations).map { getAppInfo(it) }
        }
    }
    /** Drops the whole configuration of [name], taking it off the list */
    fun clearAppRestrictionsOf(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            restrictionsMutex.withLock {
                try {
                    DPM.setApplicationRestrictions(DAR, name, Bundle())
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
            recordRestrictions(listOf(name))
        }
    }
    private fun installedPackageNames() = policyPackages {
        PM.getInstalledApplications(getInstalledAppsFlags).map { it.packageName }
    }

    val manualRestrictions = MutableStateFlow(emptyList<ManualRestriction>())

    /** The configuration [packages] have in common: an entry every one of them holds alike */
    fun getManualRestrictions(packages: List<String>) {
        val lists = packages.map { name ->
            try {
                parseRestrictions(DPM.getApplicationRestrictions(DAR, name))
            } catch (e: Exception) {
                e.printStackTrace()
                emptyList()
            }
        }
        manualRestrictions.value =
            lists.firstOrNull()?.filter { entry -> lists.all { entry in it } } ?: emptyList()
    }

    private fun parseRestrictions(bundle: Bundle): List<ManualRestriction> =
        bundle.keySet().mapNotNull { key ->
            when (val value = bundle.get(key)) {
                is Boolean -> ManualRestriction.BooleanItem(key, value)
                is Int -> ManualRestriction.IntItem(key, value)
                is String -> ManualRestriction.StringItem(key, value)
                is Bundle -> ManualRestriction.BundleItem(key, parseRestrictions(value))
                is Array<*> -> {
                    // A bundle array comes back as Parcelable[] once it has been through a
                    // parcel, so trust the elements and only fall back to the component type
                    // when the array is empty and there's nothing to look at.
                    val component: Class<*>? = value.javaClass.componentType
                    when {
                        value.any { it is Bundle } -> ManualRestriction.BundleArrayItem(
                            key, value.map { parseRestrictions(it as? Bundle ?: Bundle()) }
                        )
                        value.any { it is String } ->
                            ManualRestriction.StringArrayItem(key, value.filterIsInstance<String>())
                        component != null && Parcelable::class.java.isAssignableFrom(component) ->
                            ManualRestriction.BundleArrayItem(key, emptyList())
                        else -> ManualRestriction.StringArrayItem(key, emptyList())
                    }
                }
                else -> null
            }
        }.sortedBy { it.key }

    /** Writes [item] to every app of [packages], leaving the rest of their configuration alone */
    fun setManualRestriction(packages: List<String>, oldKey: String?, item: ManualRestriction) {
        viewModelScope.launch(Dispatchers.IO) {
            restrictionsMutex.withLock {
                for (name in packages) try {
                    // Mutate the live bundle in place so keys of unsupported types (e.g. Bundle,
                    // Bundle[]) that getManualRestrictions can't represent are left untouched
                    // instead of being dropped when the bundle is rebuilt.
                    val bundle = DPM.getApplicationRestrictions(DAR, name)
                    if (oldKey != null) bundle.remove(oldKey)
                    bundle.remove(item.key)
                    putManualRestriction(bundle, item)
                    DPM.setApplicationRestrictions(DAR, name, bundle)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                getManualRestrictions(packages)
                recordRestrictions(packages)
            }
        }
    }

    fun removeManualRestriction(packages: List<String>, key: String) {
        viewModelScope.launch(Dispatchers.IO) {
            restrictionsMutex.withLock {
                for (name in packages) try {
                    val bundle = DPM.getApplicationRestrictions(DAR, name)
                    bundle.remove(key)
                    DPM.setApplicationRestrictions(DAR, name, bundle)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                getManualRestrictions(packages)
                recordRestrictions(packages)
            }
        }
    }

    private fun putManualRestriction(bundle: Bundle, r: ManualRestriction) {
        when (r) {
            is ManualRestriction.StringItem -> bundle.putString(r.key, r.value)
            is ManualRestriction.IntItem -> bundle.putInt(r.key, r.value)
            is ManualRestriction.BooleanItem -> bundle.putBoolean(r.key, r.value)
            is ManualRestriction.StringArrayItem ->
                bundle.putStringArray(r.key, r.value.toTypedArray())
            is ManualRestriction.BundleItem -> bundle.putBundle(r.key, buildBundle(r.value))
            is ManualRestriction.BundleArrayItem ->
                bundle.putParcelableArray(r.key, r.value.map { buildBundle(it) }.toTypedArray())
        }
    }

    private fun buildBundle(list: List<ManualRestriction>): Bundle {
        val b = Bundle()
        list.forEach { putManualRestriction(b, it) }
        return b
    }

    val appGroups = MutableStateFlow(emptyList<AppGroup>())
    init {
        getAppGroups()
    }
    fun getAppGroups() {
        appGroups.value = myRepo.getAppGroups()
    }
    fun setAppGroup(id: Int?, name: String, apps: List<String>) {
        myRepo.setAppGroup(id, name, apps)
        getAppGroups()
    }
    fun deleteAppGroup(id: Int) {
        myRepo.deleteAppGroup(id)
        appGroups.update { group ->
            group.filter { it.id != id }
        }
    }
    fun exportAppGroups(uri: Uri) {
        application.contentResolver.openOutputStream(uri)!!.use {
            val list: List<BasicAppGroup> = appGroups.value
            it.write(Json.encodeToString(list).encodeToByteArray())
        }
    }
    fun importAppGroups(uri: Uri) {
        application.contentResolver.openInputStream(uri)!!.use {
            Json.decodeFromString<List<BasicAppGroup>>(it.readBytes().decodeToString())
        }.forEach {
            myRepo.setAppGroup(null, it.name, it.apps)
        }
        getAppGroups()
    }

    /**
     * Groups built from the apps a policy was applied to (hidden, suspended, data disabled...).
     * They are never stored: every refresh mirrors what is currently applied.
     */
    val autoAppGroups = MutableStateFlow(emptyList<AutoAppGroup>())
    /** A policy list, or an empty one when the policy is unavailable for the current privilege */
    private fun policyPackages(block: () -> List<String>?): List<String> =
        try { block()?.distinct() ?: emptyList() } catch (_: Exception) { emptyList() }
    /** The packages of [packages] the policy [applied] to, skipping the ones it cannot answer for */
    private fun filterPackages(packages: List<String>, applied: (String) -> Boolean) =
        packages.filter { try { applied(it) } catch (_: Exception) { false } }
    @SuppressLint("NewApi")
    fun refreshAutoAppGroups() {
        viewModelScope.launch(Dispatchers.IO) {
            val installed = policyPackages {
                PM.getInstalledApplications(getInstalledAppsFlags).map { it.packageName }
            }
            autoAppGroups.value = listOf(
                AutoAppGroup(R.string.auto_group_hidden, filterPackages(installed) {
                    DPM.isApplicationHidden(DAR, it)
                }),
                AutoAppGroup(R.string.auto_group_suspended, if (VERSION.SDK_INT < 24) emptyList()
                else filterPackages(installed) { DPM.isPackageSuspended(DAR, it) }),
                AutoAppGroup(R.string.auto_group_uninstall_blocked, filterPackages(installed) {
                    DPM.isUninstallBlocked(DAR, it)
                }),
                AutoAppGroup(R.string.auto_group_user_control_disabled, policyPackages {
                    if (VERSION.SDK_INT >= 30) DPM.getUserControlDisabledPackages(DAR) else null
                }),
                AutoAppGroup(R.string.auto_group_metered_data_disabled, policyPackages {
                    if (VERSION.SDK_INT >= 28) DPM.getMeteredDataDisabledPackages(DAR) else null
                }),
                AutoAppGroup(R.string.auto_group_keep_uninstalled, policyPackages {
                    if (VERSION.SDK_INT >= 28) DPM.getKeepUninstalledPackages(DAR) else null
                }),
                // Kept as they are applied, so they cost nothing to read here
                AutoAppGroup(R.string.auto_group_permissions, storedPackages(SP.appliedPermissions)),
                AutoAppGroup(
                    R.string.auto_group_configuration, storedPackages(SP.appliedConfigurations)
                )
            ).filter { it.apps.isNotEmpty() }
        }
    }

    val policyToggles = MutableStateFlow(emptyList<PolicyToggle>())
    // Must stay below the property: initializers run in declaration order, so loading from an
    // init block placed higher up would write to a field that is still null
    init {
        getPolicyToggles()
    }
    fun getPolicyToggles() {
        policyToggles.value = myRepo.getPolicyToggles()
    }
    fun switchPolicyToggle(id: Int, state: Boolean): Boolean {
        // Read the stored row rather than the cached list: a launcher shortcut can flip a switch
        // while this ViewModel stays alive, and taking a snapshot over an already enforced state
        // would record that enforced state as the one to go back to
        val toggle = myRepo.getPolicyToggle(id) ?: return false
        if (restrictedMode.value && !toggle.userAllowed) return false
        if (toggle.enabled == state) {
            // Already where it was asked to be; refresh so a stale screen catches up
            getPolicyToggles()
            return true
        }
        // Lock task mode restores the apps it lifted when the session ends, without consulting the
        // switches. Flipping one that targets a lifted app now would be undone by that restoration
        if (PolicyToggleManager.touchesLockTaskLift(toggle.policies)) {
            application.popToast(R.string.controlled_by_lock_task)
            return false
        }
        var persisted = toggle.enabled
        val result = if (state) {
            // Store the snapshot before applying, so even a partly applied switch can be undone
            myRepo.setPolicyToggleEnabled(id, true, PolicyToggleManager.captureBackup(toggle.policies))
            persisted = true
            PolicyToggleManager.apply(application, toggle.policies, true, id = id)
        } else {
            // Give up the snapshot only once everything was restored, so a failure can be retried
            val restored =
                PolicyToggleManager.apply(application, toggle.policies, false, toggle.backup, id)
            if (restored) {
                myRepo.setPolicyToggleEnabled(id, false, "")
                persisted = false
            }
            restored
        }
        ShortcutUtils.updatePolicyToggleShortcut(application, id, toggle.name, persisted)
        getPolicyToggles()
        return result
    }
    fun setPolicyToggle(id: Int?, name: String, policies: List<TogglePolicy>, userAllowed: Boolean): Boolean {
        if (restrictedMode.value) return false
        // From the stored row, for the same reason as switchPolicyToggle
        val existing = if (id == null) null else myRepo.getPolicyToggle(id)
        if (id != null && existing != null && existing.enabled) {
            // Put the old policy set back before saving the new one: policies dropped in this edit
            // would otherwise stay enforced forever, and the new snapshot has to be taken from the
            // app's own configuration rather than from the state the old policies left behind.
            // If that fails, keep the stored policies and snapshot so the edit can be retried
            // instead of stranding an enforced policy with no way back.
            if (!PolicyToggleManager.apply(application, existing.policies, false, existing.backup, id)) {
                getPolicyToggles()
                return false
            }
            myRepo.setPolicyToggle(id, name, true, userAllowed, policies)
            ShortcutUtils.updatePolicyToggleShortcut(application, id, name, true)
            myRepo.setPolicyToggleEnabled(id, true, PolicyToggleManager.captureBackup(policies))
            val result = PolicyToggleManager.apply(application, policies, true, id = id)
            getPolicyToggles()
            return result
        }
        val enabled = existing?.enabled == true
        myRepo.setPolicyToggle(id, name, enabled, userAllowed, policies)
        if (id != null) ShortcutUtils.updatePolicyToggleShortcut(application, id, name, enabled)
        getPolicyToggles()
        return true
    }
    fun deletePolicyToggle(id: Int) {
        if (restrictedMode.value) return
        val toggle = myRepo.getPolicyToggle(id)
        if (toggle?.enabled == true) {
            PolicyToggleManager.apply(application, toggle.policies, false, toggle.backup, id)
        }
        myRepo.deletePolicyToggle(id)
        // The switch is gone, so nothing holds the blocks it owned any more
        BlockOwnership.releaseAutomation("switch:$id")
        ShortcutUtils.disablePolicyToggleShortcut(application, id)
        getPolicyToggles()
    }
    fun createPolicyToggleShortcut(id: Int): Boolean {
        val toggle = myRepo.getPolicyToggle(id) ?: return false
        // A profile may pin whatever it may flip here, and the shortcut then does the same thing
        if (restrictedMode.value && !toggle.userAllowed) return false
        return ShortcutUtils.setPolicyToggleShortcut(
            application, id, toggle.name, toggle.enabled, actorProfile
        )
    }

    @RequiresApi(24)
    fun reboot() {
        DPM.reboot(DAR)
    }
    @RequiresApi(24)
    fun requestBugReport(): Boolean {
        return try {
            DPM.requestBugreport(DAR)
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }
    @SuppressLint("PrivateApi")
    @RequiresApi(24)
    fun getOrgName(): String {
        return try {
            DPM.getOrganizationName(DAR)?.toString() ?: ""
        } catch (_: Exception) {
            try {
                val method = DevicePolicyManager::class.java.getDeclaredMethod(
                    "getDeviceOwnerOrganizationName"
                )
                method.isAccessible = true
                (method.invoke(DPM) as CharSequence).toString()
            } catch (_: Exception) {
                ""
            }
        }
    }
    @RequiresApi(24)
    fun setOrgName(name: String) {
        DPM.setOrganizationName(DAR, name)
    }
    @RequiresApi(31)
    fun setOrgId(id: String): Boolean {
        return try {
            DPM.setOrganizationId(id)
            true
        } catch (_: IllegalStateException) {
            false
        }
    }
    @RequiresApi(31)
    fun getEnrollmentSpecificId(): String {
        return DPM.enrollmentSpecificId
    }
    val systemOptionsStatus = MutableStateFlow(SystemOptionsStatus())
    fun getSystemOptionsStatus() {
        val privilege = Privilege.status.value
        systemOptionsStatus.value = SystemOptionsStatus(
            cameraDisabled = DPM.getCameraDisabled(null),
            screenCaptureDisabled = DPM.getScreenCaptureDisabled(null),
            statusBarDisabled = if (VERSION.SDK_INT >= 34 &&
                privilege.run { device || (profile && affiliated) })
                DPM.isStatusBarDisabled else false,
            autoTimeEnabled = if (VERSION.SDK_INT >= 30 && (privilege.device || privilege.org))
                DPM.getAutoTimeEnabled(DAR) else false,
            autoTimeZoneEnabled = if (VERSION.SDK_INT >= 30 && (privilege.device || privilege.org))
                DPM.getAutoTimeZoneEnabled(DAR) else false,
            autoTimeRequired = if (VERSION.SDK_INT < 30) DPM.autoTimeRequired else false,
            masterVolumeMuted = DPM.isMasterVolumeMuted(DAR),
            backupServiceEnabled = if (VERSION.SDK_INT >= 26) DPM.isBackupServiceEnabled(DAR) else false,
            btContactSharingDisabled = if (privilege.work)
                DPM.getBluetoothContactSharingDisabled(DAR) else false,
            commonCriteriaMode = if (VERSION.SDK_INT >= 30 && (privilege.device || privilege.org))
                DPM.isCommonCriteriaModeEnabled(DAR) else false,
            usbSignalEnabled = if (VERSION.SDK_INT >= 31) DPM.isUsbDataSignalingEnabled else false,
            canDisableUsbSignal = if (VERSION.SDK_INT >= 31) DPM.canUsbDataSignalingBeDisabled() else false
        )
    }
    fun setCameraDisabled(disabled: Boolean) {
        setDeviceState(DeviceState.Camera, disabled)
        val state = DPM.getCameraDisabled(null)
        ShortcutUtils.setShortcut(application, MyShortcut.DisableCamera, !state)
        systemOptionsStatus.update { it.copy(cameraDisabled = state) }
    }
    fun setScreenCaptureDisabled(disabled: Boolean) {
        setDeviceState(DeviceState.ScreenCapture, disabled)
        systemOptionsStatus.update {
            it.copy(screenCaptureDisabled = DPM.getScreenCaptureDisabled(null))
        }
    }
    fun setStatusBarDisabled(disabled: Boolean) {
        // The state is only readable from 34 on, and a block that cannot be read cannot be owned
        // either - the gateway confirms every change against the device. Below that it stays the
        // admin's, which is the same answer ownership would give for a block nobody recorded
        if (VERSION.SDK_INT >= 34) {
            if (!setDeviceState(DeviceState.StatusBar, disabled)) return
            systemOptionsStatus.update { it.copy(statusBarDisabled = DPM.isStatusBarDisabled) }
            return
        }
        if (adminOnly()) return
        val result = DPM.setStatusBarDisabled(DAR, disabled)
        if (result) systemOptionsStatus.update { it.copy(statusBarDisabled = disabled) }
    }
    // How the device is administered is the admin's, not a block anyone can own a piece of: there
    // is nothing here a profile could have set and be entitled to unset. The clock especially -
    // a profile that can move it, or stop it being set for it, can sit out any limit that ends at
    // a time. Refused here as well as greyed out on the screen, so no other caller slips past
    @RequiresApi(30)
    fun setAutoTimeEnabled(enabled: Boolean) {
        if (adminOnly()) return
        DPM.setAutoTimeEnabled(DAR, enabled)
        systemOptionsStatus.update { it.copy(autoTimeEnabled = DPM.getAutoTimeEnabled(DAR)) }
    }
    @RequiresApi(30)
    fun setAutoTimeZoneEnabled(enabled: Boolean) {
        if (adminOnly()) return
        DPM.setAutoTimeZoneEnabled(DAR, enabled)
        systemOptionsStatus.update {
            it.copy(autoTimeZoneEnabled = DPM.getAutoTimeZoneEnabled(DAR))
        }
    }
    @Suppress("DEPRECATION")
    fun setAutoTimeRequired(required: Boolean) {
        if (adminOnly()) return
        DPM.setAutoTimeRequired(DAR, required)
        systemOptionsStatus.update { it.copy(autoTimeRequired = DPM.autoTimeRequired) }
    }
    fun setMasterVolumeMuted(muted: Boolean) {
        setDeviceState(DeviceState.MasterVolume, muted)
        val state = DPM.isMasterVolumeMuted(DAR)
        ShortcutUtils.setShortcut(application, MyShortcut.Mute, !state)
        systemOptionsStatus.update { it.copy(masterVolumeMuted = state) }
    }
    @RequiresApi(26)
    fun setBackupServiceEnabled(enabled: Boolean) {
        if (adminOnly()) return
        DPM.setBackupServiceEnabled(DAR, enabled)
        systemOptionsStatus.update {
            it.copy(backupServiceEnabled = DPM.isBackupServiceEnabled(DAR))
        }
    }
    fun setBtContactSharingDisabled(disabled: Boolean) {
        if (adminOnly()) return
        DPM.setBluetoothContactSharingDisabled(DAR, disabled)
        systemOptionsStatus.update {
            it.copy(btContactSharingDisabled = DPM.getBluetoothContactSharingDisabled(DAR))
        }
    }
    @RequiresApi(30)
    fun setCommonCriteriaModeEnabled(enabled: Boolean) {
        if (adminOnly()) return
        DPM.setCommonCriteriaModeEnabled(DAR, enabled)
        systemOptionsStatus.update {
            it.copy(commonCriteriaMode = DPM.isCommonCriteriaModeEnabled(DAR))
        }
    }
    @RequiresApi(31)
    fun setUsbSignalEnabled(enabled: Boolean) {
        if (adminOnly()) return
        DPM.isUsbDataSignalingEnabled = enabled
        systemOptionsStatus.update { it.copy(usbSignalEnabled = DPM.isUsbDataSignalingEnabled) }
    }
    fun setKeyguardDisabled(disabled: Boolean): Boolean {
        if (adminOnly()) return false
        return DPM.setKeyguardDisabled(DAR, disabled)
    }
    fun lockScreen(evictKey: Boolean) {
        if (VERSION.SDK_INT >= 26 && Privilege.status.value.work) {
            DPM.lockNow(if (evictKey) DevicePolicyManager.FLAG_EVICT_CREDENTIAL_ENCRYPTION_KEY else 0)
        } else {
            DPM.lockNow()
        }
    }
    val hardwareProperties = MutableStateFlow(HardwareProperties())
    var hpRefreshInterval = 1000L
    fun setHpRefreshInterval(interval: Float) {
        hpRefreshInterval = (interval * 1000).toLong()
    }
    @RequiresApi(24)
    suspend fun getHardwareProperties() {
        val hpm = application.getSystemService(HardwarePropertiesManager::class.java)
        while (true) {
            val properties =  HardwareProperties(
                temperatureTypes.map { (type, _) ->
                    type to hpm.getDeviceTemperatures(type, HardwarePropertiesManager.TEMPERATURE_CURRENT).toList()
                }.toMap(),
                hpm.cpuUsages.map { it.active to it.total },
                hpm.fanSpeeds.toList()
            )
            if (properties.cpuUsages.isEmpty() && properties.fanSpeeds.isEmpty() &&
                properties.temperatures.isEmpty()) {
                break
            }
            hardwareProperties.value = properties
            delay(hpRefreshInterval)
        }
    }
    @RequiresApi(28)
    fun setTime(time: Long, useCurrentTz: Boolean): Boolean {
        if (adminOnly()) return false
        val offset = if (useCurrentTz) {
            ZonedDateTime.now(ZoneId.systemDefault()).offset.totalSeconds * 1000L
        } else 0L
        return DPM.setTime(DAR, time - offset)
    }
    @RequiresApi(28)
    fun setTimeZone(tz: String): Boolean {
        if (adminOnly()) return false
        return DPM.setTimeZone(DAR, tz)
    }
    @RequiresApi(36)
    fun getAutoTimePolicy(): Int {
        return DPM.autoTimePolicy
    }
    @RequiresApi(36)
    fun setAutoTimePolicy(policy: Int) {
        if (adminOnly()) return
        DPM.autoTimePolicy = policy
    }
    @RequiresApi(36)
    fun getAutoTimeZonePolicy(): Int {
        return DPM.autoTimeZonePolicy
    }
    @RequiresApi(36)
    fun setAutoTimeZonePolicy(policy: Int) {
        if (adminOnly()) return
        DPM.autoTimeZonePolicy = policy
    }
    @RequiresApi(35)
    fun getContentProtectionPolicy(): Int {
        return DPM.getContentProtectionPolicy(DAR)
    }
    @RequiresApi(35)
    fun setContentProtectionPolicy(policy: Int) {
        DPM.setContentProtectionPolicy(DAR, policy)
    }
    fun getPermissionPolicy(): Int {
        return DPM.getPermissionPolicy(DAR)
    }
    fun setPermissionPolicy(policy: Int) {
        DPM.setPermissionPolicy(DAR, policy)
    }
    @RequiresApi(34)
    fun getMtePolicy(): Int {
        return DPM.mtePolicy
    }
    @RequiresApi(34)
    fun setMtePolicy(policy: Int): Boolean {
        if (adminOnly()) return false
        return try {
            DPM.mtePolicy = policy
            true
        } catch (_: UnsupportedOperationException) {
            false
        }
    }
    @RequiresApi(31)
    fun getNsAppPolicy(): Int {
        return DPM.nearbyAppStreamingPolicy
    }
    @RequiresApi(31)
    fun setNsAppPolicy(policy: Int) {
        DPM.nearbyAppStreamingPolicy = policy
    }
    @RequiresApi(31)
    fun getNsNotificationPolicy(): Int {
        return DPM.nearbyNotificationStreamingPolicy
    }
    @RequiresApi(31)
    fun setNsNotificationPolicy(policy: Int) {
        DPM.nearbyNotificationStreamingPolicy = policy
    }
    val lockTaskPackages = MutableStateFlow(emptyList<AppInfo>())
    @RequiresApi(26)
    fun getLockTaskPackages() {
        lockTaskPackages.value = DPM.getLockTaskPackages(DAR).map { getAppInfo(it) }
    }
    @RequiresApi(26)
    fun setLockTaskPackage(name: String, status: Boolean) {
        if (adminOnly()) return
        DPM.setLockTaskPackages(DAR,
            lockTaskPackages.value.map { it.name }
                .run { if (status) plus(name) else minus(name) }
                .toTypedArray()
        )
        getLockTaskPackages()
    }
    @RequiresApi(28)
    fun startLockTaskMode(
        packageName: String, activity: String, clearTask: Boolean, showNotification: Boolean,
        showNavigationButtons: Boolean
    ): Boolean {
        if (adminOnly()) return false
        val result = LockTaskUtils.start(
            application, packageName, activity, clearTask, showNotification, showNavigationButtons
        )
        getLockTaskPackages()
        return result
    }
    val lockTaskProfiles = MutableStateFlow(emptyList<LockTaskProfile>())
    fun getLockTaskProfiles() {
        lockTaskProfiles.value = LockTaskUtils.getProfiles()
    }
    @RequiresApi(28)
    fun buildLockTaskProfile(
        name: String, packageName: String, activity: String, clearTask: Boolean,
        showNotification: Boolean, showNavigationButtons: Boolean
    ) = LockTaskProfile(
        0, name, packageName, activity, clearTask, showNotification,
        DPM.getLockTaskPackages(DAR).toList(), DPM.getLockTaskFeatures(DAR), showNavigationButtons
    )
    fun addLockTaskProfile(profile: LockTaskProfile): LockTaskProfile {
        // Profiles decide which apps get lifted, so only the admin may define them; the user
        // profile may start a saved one, the same way it may flip a switch the admin created
        if (restrictedMode.value) {
            application.popToast(R.string.permission_denied)
            return profile
        }
        val added = LockTaskUtils.addProfile(profile)
        getLockTaskProfiles()
        return added
    }
    fun deleteLockTaskProfile(id: Int) {
        if (adminOnly()) return
        LockTaskUtils.deleteProfile(id)
        getLockTaskProfiles()
    }
    @RequiresApi(28)
    fun startLockTaskProfile(profile: LockTaskProfile): Boolean {
        val result = LockTaskUtils.startProfile(application, profile)
        getLockTaskPackages()
        return result
    }
    @RequiresApi(28)
    fun getLockTaskFeatures(): Int {
        return DPM.getLockTaskFeatures(DAR)
    }
    @RequiresApi(28)
    fun setLockTaskFeatures(flags: Int): String? {
        if (adminOnly()) return application.getString(R.string.permission_denied)
        try {
            DPM.setLockTaskFeatures(DAR, flags)
            return null
        } catch (e: IllegalArgumentException) {
            return e.message
        }
    }
    val installedCaCerts = MutableStateFlow(emptyList<CaCertInfo>())
    val selectedCaCert = MutableStateFlow<CaCertInfo?>(null)
    fun getCaCerts() {
        installedCaCerts.value = DPM.getInstalledCaCerts(DAR).mapNotNull { parseCaCert(it) }
    }
    fun selectCaCert(cert: CaCertInfo) {
        selectedCaCert.value = cert
    }
    fun parseCaCert(uri: Uri) {
        try {
            application.contentResolver.openInputStream(uri)?.use {
                selectedCaCert.value = parseCaCert(it.readBytes())
            }
        } catch(e: Exception) {
            e.printStackTrace()
        }
    }
    fun parseCaCert(bytes: ByteArray): CaCertInfo? {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
        return try {
            val factory = CertificateFactory.getInstance("X.509")
            val cert = factory.generateCertificate(bytes.inputStream()) as X509Certificate
            CaCertInfo(
                hash, cert.serialNumber.toString(16),
                cert.issuerX500Principal.name, cert.subjectX500Principal.name,
                cert.notBefore.time, cert.notAfter.time, bytes
            )
        } catch (e: CertificateException) {
            e.printStackTrace()
            null
        }
    }
    fun installCaCert(): Boolean {
        val result =  DPM.installCaCert(DAR, selectedCaCert.value!!.bytes)
        if (result) getCaCerts()
        return result
    }
    fun uninstallCaCert() {
        DPM.uninstallCaCert(DAR, selectedCaCert.value!!.bytes)
        getCaCerts()
    }
    fun uninstallAllCaCerts() {
        DPM.uninstallAllUserCaCerts(DAR)
        getCaCerts()
    }
    fun exportCaCert(uri: Uri) {
        application.contentResolver.openOutputStream(uri)?.use {
            it.write(selectedCaCert.value!!.bytes)
        }
    }
    val mdAccountTypes = MutableStateFlow(emptyList<String>())
    fun getMdAccountTypes() {
        mdAccountTypes.value = DPM.accountTypesWithManagementDisabled?.toList() ?: emptyList()
    }
    fun setMdAccountType(type: String, disabled: Boolean) {
        DPM.setAccountManagementDisabled(DAR, type, disabled)
        getMdAccountTypes()
    }
    @RequiresApi(30)
    fun getFrpPolicy(): FrpPolicyInfo {
        return try {
            val policy = DPM.getFactoryResetProtectionPolicy(DAR)
            FrpPolicyInfo(
                true, policy != null, policy?.isFactoryResetProtectionEnabled ?: false,
                policy?.factoryResetProtectionAccounts ?: emptyList()
            )
        } catch (_: UnsupportedOperationException) {
            FrpPolicyInfo(false, false, false, emptyList())
        }
    }
    @RequiresApi(30)
    fun setFrpPolicy(info: FrpPolicyInfo) {
        val policy = if (info.usePolicy) {
            FactoryResetProtectionPolicy.Builder()
                .setFactoryResetProtectionEnabled(info.enabled)
                .setFactoryResetProtectionAccounts(info.accounts)
                .build()
        } else null
        DPM.setFactoryResetProtectionPolicy(DAR, policy)
    }
    fun wipeData(wipeDevice: Boolean, flags: Int, reason: String) {
        if (adminOnly()) return
        if (wipeDevice && VERSION.SDK_INT >= 34) {
            DPM.wipeDevice(flags)
        } else {
            if(VERSION.SDK_INT >= 28 && reason.isNotEmpty()) {
                DPM.wipeData(flags, reason)
            } else {
                DPM.wipeData(flags)
            }
        }
    }
    fun getSystemUpdatePolicy(): SystemUpdatePolicyInfo {
        val policy = DPM.systemUpdatePolicy
        return SystemUpdatePolicyInfo(
            policy?.policyType ?: -1, policy?.installWindowStart ?: 0, policy?.installWindowEnd ?: 0
        )
    }
    fun setSystemUpdatePolicy(info: SystemUpdatePolicyInfo) {
        val policy = when (info.type) {
            SystemUpdatePolicy.TYPE_INSTALL_AUTOMATIC -> SystemUpdatePolicy.createAutomaticInstallPolicy()
            SystemUpdatePolicy.TYPE_INSTALL_WINDOWED ->
                SystemUpdatePolicy.createWindowedInstallPolicy(info.start, info.end)
            SystemUpdatePolicy.TYPE_POSTPONE -> SystemUpdatePolicy.createPostponeInstallPolicy()
            else -> null
        }
        DPM.setSystemUpdatePolicy(DAR, policy)
    }
    @RequiresApi(26)
    fun getPendingSystemUpdate(): PendingSystemUpdateInfo {
        val update = DPM.getPendingSystemUpdate(DAR)
        return PendingSystemUpdateInfo(update != null, update?.receivedTime ?: 0,
            update?.securityPatchState == SystemUpdateInfo.SECURITY_PATCH_STATE_TRUE)
    }
    @RequiresApi(29)
    fun installSystemUpdate(uri: Uri, callback: (String) -> Unit) {
        val callback = object: InstallSystemUpdateCallback() {
            override fun onInstallUpdateError(errorCode: Int, errorMessage: String) {
                super.onInstallUpdateError(errorCode, errorMessage)
                val errDetail = when(errorCode) {
                    UPDATE_ERROR_BATTERY_LOW -> R.string.battery_low
                    UPDATE_ERROR_UPDATE_FILE_INVALID -> R.string.update_file_invalid
                    UPDATE_ERROR_INCORRECT_OS_VERSION -> R.string.incorrect_os_ver
                    UPDATE_ERROR_FILE_NOT_FOUND -> R.string.file_not_exist
                    else -> R.string.unknown_error
                }
                callback(application.getString(errDetail) + "\n$errorMessage")
            }
        }
        DPM.installSystemUpdate(DAR, uri, application.mainExecutor, callback)
    }
    @RequiresApi(24)
    fun getSecurityLoggingEnabled(): Boolean {
        return DPM.isSecurityLoggingEnabled(DAR)
    }
    @RequiresApi(24)
    fun setSecurityLoggingEnabled(enabled: Boolean) {
        if (adminOnly()) return
        DPM.setSecurityLoggingEnabled(DAR, enabled)
    }
    fun exportSecurityLogs(uri: Uri, callback: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            application.contentResolver.openOutputStream(uri)?.use {
                myRepo.exportSecurityLogs(it)
            }
            withContext(Dispatchers.Main) {
                callback()
            }
        }
    }
    fun getSecurityLogsCount(): Int {
        return myRepo.getSecurityLogsCount().toInt()
    }
    fun deleteSecurityLogs() {
        if (adminOnly()) return
        myRepo.deleteSecurityLogs()
    }
    var preRebootSecurityLogs = emptyList<SecurityLog.SecurityEvent>()
    @RequiresApi(24)
    fun getPreRebootSecurityLogs(): Boolean {
        if (preRebootSecurityLogs.isNotEmpty()) return true
        return try {
            val logs = DPM.retrievePreRebootSecurityLogs(DAR)
            if (logs != null && logs.isNotEmpty()) {
                preRebootSecurityLogs = logs
                true
            } else false
        } catch (_: SecurityException) {
            false
        }
    }
    @RequiresApi(24)
    fun exportPreRebootSecurityLogs(uri: Uri, callback: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val stream = application.contentResolver.openOutputStream(uri) ?: return@launch
            myRepo.exportPRSecurityLogs(preRebootSecurityLogs, stream)
            stream.close()
            withContext(Dispatchers.Main) { callback() }
        }
    }

    @RequiresApi(24)
    fun isCreatingWorkProfileAllowed(): Boolean {
        return DPM.isProvisioningAllowed(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE)
    }
    fun activateDoByShizuku(callback: (Boolean, String?) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            useShizuku(application) { service ->
                try {
                    val result = IUserService.Stub.asInterface(service)
                        .execute(ACTIVATE_DEVICE_OWNER_COMMAND)
                    if (result == null || result.getInt("code", -1) != 0) {
                        callback(false, null)
                    } else {
                        Privilege.updateStatus()
                        handlePrivilegeChange(application)
                        callback(
                            true, result.getString("output") + "\n" + result.getString("error")
                        )
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                    callback(false, null)
                }
            }
        }
    }
    fun activateDoByRoot(callback: (Boolean, String?) -> Unit) {
        Shell.getShell { shell ->
            if(shell.isRoot) {
                val result = Shell.cmd(ACTIVATE_DEVICE_OWNER_COMMAND).exec()
                val output = result.out.joinToString("\n") + "\n" + result.err.joinToString("\n")
                if (result.isSuccess) {
                    Privilege.updateStatus()
                    handlePrivilegeChange(application)
                }
                callback(result.isSuccess, output)
            } else {
                callback(false, application.getString(R.string.permission_denied))
            }
        }
    }
    @RequiresApi(28)
    /**
     * Which mode the app works in decides what every other screen is able to do at all, and this
     * one hands the ownership itself over, so it is the admin's. The callback is still answered,
     * or the screen is left waiting on a result that never comes.
     */
    fun activateDoByDhizuku(callback: (Boolean, String?) -> Unit) {
        if (adminOnly()) {
            callback(false, null)
            return
        }
        DPM.transferOwnership(DAR, MyAdminComponent, null)
        SP.dhizuku = false
        Privilege.initialize(application)
        handlePrivilegeChange(application)
        callback(true, null)
    }
    fun activateDhizukuMode(callback: (Boolean, String?) -> Unit) {
        if (adminOnly()) {
            callback(false, null)
            return
        }
        fun onSucceed() {
            SP.dhizuku = true
            Privilege.initialize(application)
            handlePrivilegeChange(application)
            callback(true, null)
        }
        if (Dhizuku.init(application)) {
            if (Dhizuku.isPermissionGranted()) {
                onSucceed()
            } else {
                Dhizuku.requestPermission(object : DhizukuRequestPermissionListener() {
                    override fun onRequestPermission(grantResult: Int) {
                        if (grantResult == PackageManager.PERMISSION_GRANTED) onSucceed()
                        else callback(false, application.getString(R.string.dhizuku_permission_not_granted))
                    }
                })
            }
        } else {
            callback(false, application.getString(R.string.failed_to_init_dhizuku))
        }
    }
    fun clearDeviceOwner() {
        if (adminOnly()) return
        DPM.clearDeviceOwnerApp(application.packageName)
    }
    @RequiresApi(24)
    fun clearProfileOwner() {
        if (adminOnly()) return
        DPM.clearProfileOwner(MyAdminComponent)
    }
    fun deactivateDhizukuMode() {
        if (adminOnly()) return
        SP.dhizuku = false
        Privilege.initialize(application)
    }
    val dhizukuClients = MutableStateFlow(emptyList<Pair<DhizukuClientInfo, AppInfo>>())
    fun getDhizukuClients() {
        viewModelScope.launch(Dispatchers.IO) {
            val storedClients = myRepo.getDhizukuClients()
            val storedByPackage = storedClients.mapNotNull { client ->
                val packageName = PM.getNameForUid(client.uid)
                if (packageName == null) {
                    myRepo.deleteDhizukuClient(client)
                    null
                } else {
                    packageName to client
                }
            }.toMap()
            val dhizukuPackages = PM.getInstalledPackages(
                PackageManager.GET_PERMISSIONS or getInstalledAppsFlags
            ).filter { info ->
                info.requestedPermissions?.contains(DHIZUKU_PERMISSION) == true
            }
            val signatureFlags = if (VERSION.SDK_INT >= 28) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            }
            val packageInfoFlags = signatureFlags or getInstalledAppsFlags
            val dhizukuPackageNames = dhizukuPackages.map { it.packageName }.toSet()
            val supportedClients = dhizukuPackages.mapNotNull { info ->
                val packageName = info.packageName
                val uid = info.applicationInfo?.uid ?: return@mapNotNull null
                val packageInfo = try {
                    PM.getPackageInfo(packageName, packageInfoFlags)
                } catch (_: PackageManager.NameNotFoundException) {
                    return@mapNotNull null
                }
                val clientInfo = storedByPackage[packageName] ?: DhizukuClientInfo(
                    uid,
                    getPackageSignature(packageInfo),
                    emptyList()
                )
                clientInfo to getAppInfo(packageName)
            }
            val storedExtras = storedByPackage.filterKeys { it !in dhizukuPackageNames }
                .mapNotNull { (packageName, clientInfo) ->
                    clientInfo to getAppInfo(packageName)
                }
            dhizukuClients.value = (supportedClients + storedExtras).sortedBy { it.second.label.lowercase() }
        }
    }
    fun getDhizukuServerEnabled(): Boolean {
        return SP.dhizukuServer
    }
    fun setDhizukuServerEnabled(status: Boolean) {
        if (adminOnly()) return
        SP.dhizukuServer = status
    }
    /**
     * A grant is a block like any other: a profile may make one of its own and take it back, and
     * an admin's is not its to touch. Checked here as well as greyed on the screen, so a caller
     * arriving another way is turned down too.
     */
    fun updateDhizukuClient(info: DhizukuClientInfo) {
        if (restrictedMode.value) {
            val existing = myRepo.getDhizukuClient(info.uid, info.signature)
            if (existing != null && existing.actor is Actor.Admin &&
                existing.permissions.isNotEmpty()) {
                application.popToast(R.string.cannot_modify_admin_grant)
                return
            }
            // And it can only pass on what it has itself: never the admin's name, and never the
            // permissions that hand over the identity rather than ask for a function
            if (info.actor is Actor.Admin ||
                info.permissions.any { it !in DhizukuUserPermissions }) {
                application.popToast(R.string.permission_denied)
                return
            }
        }
        myRepo.setDhizukuClient(info)
        dhizukuClients.update { list ->
            val ml = list.toMutableList()
            val index = ml.indexOfFirst { it.first.uid == info.uid }
            if (index == -1) {
                val packageName = PM.getNameForUid(info.uid)
                if (packageName != null) {
                    ml.add(info to getAppInfo(packageName))
                }
            } else {
                ml[index] = info to ml[index].second
            }
            ml
        }
    }
    @RequiresApi(24)
    fun getLockScreenInfo(): String {
        return DPM.deviceOwnerLockScreenInfo?.toString() ?: ""
    }
    @RequiresApi(24)
    fun setLockScreenInfo(text: String) {
        DPM.setDeviceOwnerLockScreenInfo(DAR, text)
    }
    val delegatedAdmins = MutableStateFlow(emptyList<DelegatedAdmin>())
    @RequiresApi(26)
    fun getDelegatedAdmins() {
        val list = mutableListOf<DelegatedAdmin>()
        delegatedScopesList.forEach { scope ->
            DPM.getDelegatePackages(DAR, scope.id)?.forEach { pkg ->
                val index = list.indexOfFirst { it.app.name == pkg }
                if (index == -1) {
                    list += DelegatedAdmin(getAppInfo(pkg), listOf(scope.id))
                } else {
                    list[index] = DelegatedAdmin(list[index].app, list[index].scopes + scope.id)
                }
            }
        }
        delegatedAdmins.value = list
    }
    @RequiresApi(26)
    fun setDelegatedAdmin(name: String, scopes: List<String>) {
        DPM.setDelegatedScopes(DAR, name, scopes)
        getDelegatedAdmins()
    }
    @RequiresApi(34)
    fun getDeviceFinanced(): Boolean {
        return DPM.isDeviceFinanced
    }
    @RequiresApi(33)
    fun getDpmRh(): String? {
        return DPM.devicePolicyManagementRoleHolderPackage
    }
    fun getStorageEncryptionStatus(): Int {
        return DPM.storageEncryptionStatus
    }
    @RequiresApi(28)
    fun getDeviceIdAttestationSupported(): Boolean {
        return DPM.isDeviceIdAttestationSupported
    }
    @RequiresApi(30)
    fun getUniqueDeviceAttestationSupported(): Boolean {
        return DPM.isUniqueDeviceAttestationSupported
    }
    fun getActiveAdmins(): String {
        return DPM.activeAdmins?.joinToString("\n") {
            it.flattenToShortString()
        } ?: application.getString(R.string.none)
    }
    @RequiresApi(24)
    fun getShortSupportMessage(): String {
        return DPM.getShortSupportMessage(DAR)?.toString() ?: ""
    }
    @RequiresApi(24)
    fun getLongSupportMessage(): String {
        return DPM.getLongSupportMessage(DAR)?.toString() ?: ""
    }
    @RequiresApi(24)
    fun setShortSupportMessage(text: String?) {
        DPM.setShortSupportMessage(DAR, text)
    }
    @RequiresApi(24)
    fun setLongSupportMessage(text: String?) {
        DPM.setLongSupportMessage(DAR, text)
    }
    val deviceAdminReceivers = MutableStateFlow(emptyList<DeviceAdmin>())
    fun getDeviceAdminReceivers() {
        viewModelScope.launch(Dispatchers.IO) {
            deviceAdminReceivers.value = PM.queryBroadcastReceivers(
                Intent(DeviceAdminReceiver.ACTION_DEVICE_ADMIN_ENABLED),
                PackageManager.GET_META_DATA
            ).mapNotNull {
                try {
                    DeviceAdminInfo(application, it)
                } catch(_: Exception) {
                    null
                }
            }.filter {
                it.isVisible && it.packageName != "lesser.evil" &&
                        it.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM == 0
            }.map {
                DeviceAdmin(getAppInfo(it.packageName), it.component)
            }
        }
    }
    @RequiresApi(28)
    fun transferOwnership(component: ComponentName) {
        if (adminOnly()) return
        DPM.transferOwnership(DAR, component, null)
        Privilege.updateStatus()
    }
    val userRestrictions = MutableStateFlow(emptyMap<String, Boolean>())
    @RequiresApi(24)
    fun getUserRestrictions() {
        val bundle = DPM.getUserRestrictions(DAR)
        userRestrictions.value = bundle.keySet().associateWith { bundle.getBoolean(it) }
    }
    fun setUserRestriction(name: String, state: Boolean): Boolean {
        if (!setBlock(BlockKind.UserRestriction, name, state)) return false
        userRestrictions.update { it.plus(name to state) }
        ShortcutUtils.updateUserRestrictionShortcut(application, name, !state, true)
        return true
    }
    fun createUserRestrictionShortcut(id: String): Boolean {
        return ShortcutUtils.setUserRestrictionShortcut(
            application, id, userRestrictions.value[id] ?: true, actorProfile
        )
    }
    fun createWorkProfile(options: CreateWorkProfileOptions): Intent {
        val intent = Intent(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE)
        intent.putExtra(
            DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME,
            MyAdminComponent
        )
        if (options.migrateAccount) {
            intent.putExtra(
                DevicePolicyManager.EXTRA_PROVISIONING_ACCOUNT_TO_MIGRATE,
                Account(options.accountName, options.accountType)
            )
            if (VERSION.SDK_INT >= 26) {
                intent.putExtra(
                    DevicePolicyManager.EXTRA_PROVISIONING_KEEP_ACCOUNT_ON_MIGRATION,
                    options.keepAccount
                )
            }
        }
        if (VERSION.SDK_INT >= 24) {
            intent.putExtra(
                DevicePolicyManager.EXTRA_PROVISIONING_SKIP_ENCRYPTION,
                options.skipEncrypt
            )
        }
        if (VERSION.SDK_INT >= 33) {
            intent.putExtra(DevicePolicyManager.EXTRA_PROVISIONING_ALLOW_OFFLINE, options.offline)
        }
        return intent
    }
    fun activateOrgProfileByShizuku(callback: (Boolean) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            var succeed = false
            useShizuku(application) { service ->
                val result = IUserService.Stub.asInterface(service).execute(activateOrgProfileCommand)
                succeed = result?.getInt("code", -1) == 0
                callback(succeed)
            }
            if (succeed) Privilege.updateStatus()
        }
    }
    @RequiresApi(30)
    fun getPersonalAppsSuspendedReason(): Int {
        return DPM.getPersonalAppsSuspendedReasons(DAR)
    }
    @RequiresApi(30)
    fun setPersonalAppsSuspended(suspended: Boolean) {
        DPM.setPersonalAppsSuspended(DAR, suspended)
    }
    @RequiresApi(30)
    fun getProfileMaxTimeOff(): Long {
        return DPM.getManagedProfileMaximumTimeOff(DAR)
    }
    @RequiresApi(30)
    fun setProfileMaxTimeOff(time: Long) {
        DPM.setManagedProfileMaximumTimeOff(DAR, time)
    }
    fun addCrossProfileIntentFilter(options: IntentFilterOptions) {
        val filter = IntentFilter(options.action)
        if (options.category.isNotEmpty()) filter.addCategory(options.category)
        if (options.mimeType.isNotEmpty()) filter.addDataType(options.mimeType)
        val flags = when(options.direction) {
            IntentFilterDirection.ToManaged -> DevicePolicyManager.FLAG_PARENT_CAN_ACCESS_MANAGED
            IntentFilterDirection.ToParent -> DevicePolicyManager.FLAG_MANAGED_CAN_ACCESS_PARENT
            IntentFilterDirection.Both -> DevicePolicyManager.FLAG_PARENT_CAN_ACCESS_MANAGED or
                    DevicePolicyManager.FLAG_MANAGED_CAN_ACCESS_PARENT
        }
        DPM.addCrossProfileIntentFilter(DAR, filter, flags)
    }

    val UM = application.getSystemService(Context.USER_SERVICE) as UserManager
    @RequiresApi(28)
    fun getLogoutEnabled(): Boolean {
        return DPM.isLogoutEnabled
    }
    @RequiresApi(28)
    fun setLogoutEnabled(enabled: Boolean) {
        DPM.setLogoutEnabled(DAR, enabled)
    }
    fun getUserInformation(): UserInformation {
        val uh = Binder.getCallingUserHandle()
        return UserInformation(
            if (VERSION.SDK_INT >= 24) UserManager.supportsMultipleUsers() else false,
            if (VERSION.SDK_INT >= 31) UserManager.isHeadlessSystemUserMode() else false,
            UM.isSystemUser,
            if (VERSION.SDK_INT >= 34) UM.isAdminUser else false,
            if (VERSION.SDK_INT >= 25) UM.isDemoUser else false,
            UM.getUserCreationTime(uh),
            if (VERSION.SDK_INT >= 28) DPM.isLogoutEnabled else false,
            if (VERSION.SDK_INT >= 28) DPM.isEphemeralUser(DAR) else false,
            if (VERSION.SDK_INT >= 28) DPM.isAffiliatedUser else false,
            UM.getSerialNumberForUser(uh)
        )
    }
    @Suppress("PrivateApi")
    @RequiresApi(28)
    fun getUserIdentifiers(): List<UserIdentifier> {
        return DPM.getSecondaryUsers(DAR)?.mapNotNull {
            try {
                val field = UserHandle::class.java.getDeclaredField("mHandle")
                field.isAccessible = true
                UserIdentifier(field.get(it) as Int, UM.getSerialNumberForUser(it))
            } catch (e: Exception) {
                e.printStackTrace()
                null
            }
        } ?: emptyList()
    }
    fun doUserOperation(type: UserOperationType, id: Int, isUserId: Boolean): Boolean {
        return doUserOperationWithContext(application, type, id, isUserId)
    }
    fun createUserOperationShortcut(type: UserOperationType, id: Int, isUserId: Boolean): Boolean {
        val serial = if (isUserId && VERSION.SDK_INT >= 24) {
            UM.getSerialNumberForUser(UserHandle.getUserHandleForUid(id * 100000))
        } else id
        return ShortcutUtils.setUserOperationShortcut(application, type, serial.toInt())
    }
    fun getUserOperationResultText(code: Int): Int {
        return when (code) {
            UserManager.USER_OPERATION_SUCCESS -> R.string.success
            UserManager.USER_OPERATION_ERROR_UNKNOWN -> R.string.unknown_error
            UserManager.USER_OPERATION_ERROR_MANAGED_PROFILE-> R.string.fail_managed_profile
            UserManager.USER_OPERATION_ERROR_MAX_RUNNING_USERS -> R.string.limit_reached
            UserManager.USER_OPERATION_ERROR_MAX_USERS -> R.string.limit_reached
            UserManager.USER_OPERATION_ERROR_CURRENT_USER -> R.string.fail_current_user
            else -> R.string.unknown
        }
    }
    @RequiresApi(24)
    fun createUser(name: String, flags: Int, callback: (CreateUserResult) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val uh = DPM.createAndManageUser(DAR, name, DAR, null, flags)
                if (uh == null) {
                    callback(CreateUserResult(R.string.failed))
                } else {
                    callback(CreateUserResult(R.string.succeeded, UM.getSerialNumberForUser(uh)))
                }
            } catch (e: Exception) {
                e.printStackTrace()
                if (VERSION.SDK_INT >= 28 && e is UserManager.UserOperationException) {
                    callback(CreateUserResult(getUserOperationResultText(e.userOperationResult)))
                } else {
                    callback(CreateUserResult(R.string.error))
                }
            }
        }
    }
    val affiliationIds = MutableStateFlow(emptyList<String>())
    @RequiresApi(26)
    fun getAffiliationIds() {
        affiliationIds.value = DPM.getAffiliationIds(DAR).toList()
    }
    @RequiresApi(26)
    fun setAffiliationId(id: String, state: Boolean) {
        val newList = affiliationIds.value.run { if (state) plus(id) else minus(id) }
        DPM.setAffiliationIds(DAR, newList.toSet())
        affiliationIds.value = newList
    }
    fun setProfileName(name: String) {
        DPM.setProfileName(DAR, name)
    }
    fun setUserIcon(bitmap: Bitmap) {
        DPM.setUserIcon(DAR, bitmap)
    }
    @RequiresApi(28)
    fun getUserSessionMessages(): Pair<String, String> {
        return (DPM.getStartUserSessionMessage(DAR)?.toString() ?: "") to
                (DPM.getEndUserSessionMessage(DAR)?.toString() ?: "")
    }
    @RequiresApi(28)
    fun setStartUserSessionMessage(message: String?) {
        DPM.setStartUserSessionMessage(DAR, message)
    }
    @RequiresApi(28)
    fun setEndUserSessionMessage(message: String?) {
        DPM.setEndUserSessionMessage(DAR, message)
    }
    @RequiresApi(28)
    fun logoutUser(): Int {
        return getUserOperationResultText(DPM.logoutUser(DAR))
    }

    val WM = application.getSystemService(Context.WIFI_SERVICE) as WifiManager
    // Lockdown admin configured networks
    @RequiresApi(30)
    fun getLanEnabled(): Boolean {
        return DPM.hasLockdownAdminConfiguredNetworks(DAR)
    }
    @RequiresApi(30)
    fun setLanEnabled(state: Boolean) {
        DPM.setConfiguredNetworksLockdownState(DAR, state)
    }
    fun setWifiEnabled(enabled: Boolean): Boolean {
        return WM.setWifiEnabled(enabled)
    }
    fun disconnectWifi(): Boolean {
        return WM.disconnect()
    }
    fun reconnectWifi(): Boolean {
        return WM.reconnect()
    }
    @RequiresApi(24)
    fun getWifiMac(): String? {
        return DPM.getWifiMacAddress(DAR)
    }
    val configuredNetworks = MutableStateFlow(emptyList<WifiInfo>())
    fun getConfiguredNetworks() {
        configuredNetworks.value = WM.configuredNetworks.distinctBy { it.networkId }.map { conf ->
            WifiInfo(
                conf.networkId, conf.SSID.removeSurrounding("\""), null, conf.BSSID ?: "", null,
                WifiStatus.entries.find { it.id == conf.status }!!, null, "", null, null, null, null
            )
        }
    }
    fun enableNetwork(id: Int): Boolean {
        return WM.enableNetwork(id, false)
    }
    fun disableNetwork(id: Int): Boolean {
        return WM.disableNetwork(id)
    }
    fun removeNetwork(id: Int): Boolean{
        return WM.removeNetwork(id)
    }
    fun setWifi(info: WifiInfo): Boolean {
        val conf = WifiConfiguration()
        conf.SSID = "\"" + info.ssid + "\""
        info.hiddenSsid?.let { conf.hiddenSSID = it }
        if (VERSION.SDK_INT >= 30) info.security?.let { conf.setSecurityParams(it.id) }
        if (info.security == WifiSecurity.Psk && info.password.isNotEmpty()) {
            conf.preSharedKey = '"' + info.password + '"'
        }
        if (VERSION.SDK_INT >= 33) info.macRandomization?.let { conf.macRandomizationSetting = it.id }
        if (VERSION.SDK_INT >= 33 && info.ipMode != null) {
            val ipConf = if (info.ipMode == IpMode.Static && info.ipConf != null) {
                val constructor = LinkAddress::class.constructors.find {
                    it.parameters.size == 1 && it.parameters[0].type.jvmErasure == String::class
                }
                val address = constructor!!.call(info.ipConf.address)
                val staticIpConf = StaticIpConfiguration.Builder()
                    .setIpAddress(address)
                    .setGateway(InetAddress.getByName(info.ipConf.gateway))
                    .setDnsServers(info.ipConf.dns.map { InetAddress.getByName(it) })
                    .build()
                IpConfiguration.Builder().setStaticIpConfiguration(staticIpConf).build()
            } else null
            conf.setIpConfiguration(ipConf)
        }
        if (VERSION.SDK_INT >= 26 && info.proxyMode != null) {
            val proxy = if (info.proxyMode == ProxyMode.Http) {
                info.proxyConf?.let {
                    ProxyInfo.buildDirectProxy(it.host, it.port, it.exclude)
                }
            } else null
            conf.httpProxy = proxy
        }
        val result = if (info.id != -1) {
            conf.networkId = info.id
            WM.updateNetwork(conf)
        } else {
            WM.addNetwork(conf)
        }
        if (result != -1) {
            when (info.status) {
                WifiStatus.Current -> WM.enableNetwork(result, true)
                WifiStatus.Enabled -> WM.enableNetwork(result, false)
                WifiStatus.Disabled -> WM.disableNetwork(result)
            }
        }
        return result != -1
    }
    @RequiresApi(33)
    fun getMinimumWifiSecurityLevel(): Int {
        return DPM.minimumRequiredWifiSecurityLevel
    }
    @RequiresApi(33)
    fun setMinimumWifiSecurityLevel(level: Int) {
        DPM.minimumRequiredWifiSecurityLevel = level
    }
    @RequiresApi(33)
    fun getSsidPolicy(): SsidPolicy {
        val policy = DPM.wifiSsidPolicy
        return SsidPolicy(
            SsidPolicyType.entries.find { it.id == policy?.policyType } ?: SsidPolicyType.None,
            policy?.ssids?.map { it.bytes.decodeToString() } ?: emptyList()
        )
    }
    @RequiresApi(33)
    fun setSsidPolicy(policy: SsidPolicy) {
        val newPolicy = if (policy.type != SsidPolicyType.None) {
            WifiSsidPolicy(
                policy.type.id, policy.list.map { WifiSsid.fromBytes(it.encodeToByteArray()) }.toSet()
            )
        } else null
        DPM.wifiSsidPolicy = newPolicy
    }
    @RequiresApi(24)
    fun getPackageUid(name: String): Int {
        return PM.getPackageUid(name, 0)
    }
    var networkStatsData = emptyList<NetworkStatsData>()
    fun readNetworkStats(stats: NetworkStats): List<NetworkStatsData> {
        val list = mutableListOf<NetworkStatsData>()
        while (stats.hasNextBucket()) {
            val bucket = NetworkStats.Bucket()
            stats.getNextBucket(bucket)
            list += readNetworkStatsBucket(bucket)
        }
        stats.close()
        return list
    }
    fun readNetworkStatsBucket(bucket: NetworkStats.Bucket): NetworkStatsData {
        return NetworkStatsData(
            bucket.rxBytes, bucket.rxPackets, bucket.txBytes, bucket.txPackets,
            bucket.uid, bucket.state, bucket.startTimeStamp, bucket.endTimeStamp,
            if (VERSION.SDK_INT >= 24) bucket.tag else null,
            if (VERSION.SDK_INT >= 24) bucket.roaming else null,
            if (VERSION.SDK_INT >= 26) bucket.metered else null
        )
    }
    @Suppress("NewApi")
    fun queryNetworkStats(params: QueryNetworkStatsParams, callback: (String?) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val nsm = application.getSystemService(NetworkStatsManager::class.java)
            try {
                val data = when (params.target) {
                    NetworkStatsTarget.Device -> listOf(readNetworkStatsBucket(
                        nsm.querySummaryForDevice(
                            params.networkType.type, null, params.startTime, params.endTime
                        )
                    ))
                    NetworkStatsTarget.User -> listOf(readNetworkStatsBucket(
                        nsm.querySummaryForUser(
                            params.networkType.type, null, params.startTime, params.endTime
                        )
                    ))
                    NetworkStatsTarget.Uid -> readNetworkStats(nsm.queryDetailsForUid(
                        params.networkType.type, null, params.startTime, params.endTime, params.uid
                    ))
                    NetworkStatsTarget.UidTag -> readNetworkStats(nsm.queryDetailsForUidTag(
                        params.networkType.type, null, params.startTime, params.endTime,
                        params.uid, params.tag
                    ))
                    NetworkStatsTarget.UidTagState -> readNetworkStats(
                        nsm.queryDetailsForUidTagState(
                            params.networkType.type, null, params.startTime, params.endTime,
                            params.uid, params.tag, params.state.id
                        )
                    )
                }
                networkStatsData = data
                withContext(Dispatchers.Main) {
                    if (data.isEmpty()) {
                        callback(application.getString(R.string.no_data))
                    } else {
                        callback(null)
                    }
                }
            } catch(e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    callback(e.message ?: "")
                }
            }
        }
    }
    fun clearNetworkStats() {
        networkStatsData = emptyList()
    }
    @RequiresApi(29)
    fun getPrivateDns(): PrivateDnsConfiguration {
        val mode = DPM.getGlobalPrivateDnsMode(DAR)
        return PrivateDnsConfiguration(
            PrivateDnsMode.entries.find { it.id == mode }, DPM.getGlobalPrivateDnsHost(DAR) ?: ""
        )
    }
    @Suppress("PrivateApi")
    @RequiresApi(29)
    fun setPrivateDns(conf: PrivateDnsConfiguration): Boolean {
        return try {
            val field = DevicePolicyManager::class.java.getDeclaredField("mService")
            field.isAccessible = true
            val dpm = field.get(DPM) as IDevicePolicyManager
            val host = if (conf.mode == PrivateDnsMode.Host) conf.host else null
            val result = dpm.setGlobalPrivateDns(DAR, conf.mode!!.id, host)
            result == DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }
    @RequiresApi(24)
    fun getAlwaysOnVpnPackage(): String {
        return DPM.getAlwaysOnVpnPackage(DAR) ?: ""
    }
    @RequiresApi(29)
    fun getAlwaysOnVpnLockdown(): Boolean {
        return DPM.isAlwaysOnVpnLockdownEnabled(DAR)
    }
    @RequiresApi(24)
    fun setAlwaysOnVpn(name: String?, lockdown: Boolean): Int {
        return try {
            DPM.setAlwaysOnVpnPackage(DAR, name, lockdown)
            R.string.succeeded
        } catch (_: UnsupportedOperationException) {
            R.string.unsupported
        } catch (_: PackageManager.NameNotFoundException) {
            R.string.not_installed
        }
    }
    fun setRecommendedGlobalProxy(conf: RecommendedProxyConf) {
        val info = when (conf.type) {
            ProxyType.Off -> null
            ProxyType.Pac -> {
                if (VERSION.SDK_INT >= 30 && conf.specifyPort) {
                    ProxyInfo.buildPacProxy(conf.url.toUri(), conf.port)
                } else {
                    ProxyInfo.buildPacProxy(conf.url.toUri())
                }
            }
            ProxyType.Direct -> {
                ProxyInfo.buildDirectProxy(conf.host, conf.port, conf.exclude)
            }
        }
        DPM.setRecommendedGlobalProxy(DAR, info)
    }
    // PNS: preferential network service
    @RequiresApi(31)
    fun getPnsEnabled(): Boolean {
        return DPM.isPreferentialNetworkServiceEnabled
    }
    @RequiresApi(31)
    fun setPnsEnabled(enabled: Boolean) {
        DPM.isPreferentialNetworkServiceEnabled = enabled
    }
    val pnsConfigs = MutableStateFlow(emptyList<PreferentialNetworkServiceInfo>())
    @RequiresApi(33)
    fun getPnsConfigs() {
        pnsConfigs.value = DPM.preferentialNetworkServiceConfigs.map {
            PreferentialNetworkServiceInfo(
                it.isEnabled, it.networkId, it.isFallbackToDefaultConnectionAllowed,
                if (VERSION.SDK_INT >= 34) it.shouldBlockNonMatchingNetworks() else false,
                it.excludedUids.toList(), it.includedUids.toList()
            )
        }
    }
    @RequiresApi(33)
    fun buildPnsConfig(
        info: PreferentialNetworkServiceInfo
    ): PreferentialNetworkServiceConfig {
        return PreferentialNetworkServiceConfig.Builder().apply {
            setEnabled(info.enabled)
            @Suppress("WrongConstant")
            setNetworkId(info.id)
            setFallbackToDefaultConnectionAllowed(info.allowFallback)
            if (VERSION.SDK_INT >= 34) setShouldBlockNonMatchingNetworks(info.blockNonMatching)
            setIncludedUids(info.includedUids.toIntArray())
            setExcludedUids(info.excludedUids.toIntArray())
        }.build()
    }
    @RequiresApi(33)
    fun setPnsConfig(info: PreferentialNetworkServiceInfo, state: Boolean) {
        val configs = pnsConfigs.value.run {
            if (state) plus(info) else minus(info)
        }.map { buildPnsConfig(it) }
        try {
            DPM.preferentialNetworkServiceConfigs = configs
        } catch (e: IllegalArgumentException) {
            e.printStackTrace()
            getApplication<MyApplication>().showOperationResultToast(false)
        }
    }
    val apnConfigs = MutableStateFlow(listOf<ApnConfig>())
    @RequiresApi(28)
    fun getApnEnabled(): Boolean {
        return DPM.isOverrideApnEnabled(DAR)
    }
    @RequiresApi(28)
    fun setApnEnabled(enabled: Boolean) {
        DPM.setOverrideApnsEnabled(DAR, enabled)
    }
    @RequiresApi(28)
    fun getApnConfigs() {
        apnConfigs.value = DPM.getOverrideApns(DAR).map {
            val proxy = if (VERSION.SDK_INT >= 29) it.proxyAddressAsString else it.proxyAddress.hostName
            val mmsProxy = if (VERSION.SDK_INT >= 29) it.mmsProxyAddressAsString else it.mmsProxyAddress.hostName
            ApnConfig(
                it.isEnabled, it.entryName, it.apnName, proxy, it.proxyPort,
                it.user, it.password, it.apnTypeBitmask, it.mmsc.toString(),
                mmsProxy, it.mmsProxyPort,
                ApnAuthType.entries.find { type -> type.id == it.authType }!!,
                ApnProtocol.entries.find { protocol -> protocol.id == it.protocol }!!,
                ApnProtocol.entries.find { protocol -> protocol.id == it.roamingProtocol }!!,
                it.networkTypeBitmask,
                if (VERSION.SDK_INT >= 33) it.profileId else 0,
                if (VERSION.SDK_INT >= 29) it.carrierId else 0,
                if (VERSION.SDK_INT >= 33) it.mtuV4 else 0,
                if (VERSION.SDK_INT >= 33) it.mtuV6 else 0,
                ApnMvnoType.entries.find { type ->  type.id == it.mvnoType }!!,
                it.operatorNumeric,
                if (VERSION.SDK_INT >= 33) it.isPersistent else true,
                if (VERSION.SDK_INT >= 35) it.isAlwaysOn else true,
                it.id
            )
        }
    }
    @RequiresApi(28)
    fun buildApnSetting(config: ApnConfig): ApnSetting? {
        val builder = ApnSetting.Builder()
        builder.setCarrierEnabled(config.enabled)
        builder.setEntryName(config.name)
        builder.setApnName(config.apn)
        if (VERSION.SDK_INT >= 29) builder.setProxyAddress(config.proxy)
        else builder.setProxyAddress(InetAddress.getByName(config.proxy))
        config.port?.let { builder.setProxyPort(it) }
        builder.setUser(config.username)
        builder.setPassword(config.password)
        builder.setApnTypeBitmask(config.apnType)
        builder.setMmsc(config.mmsc.toUri())
        if (VERSION.SDK_INT >= 29) builder.setMmsProxyAddress(config.mmsProxy)
        else builder.setMmsProxyAddress(InetAddress.getByName(config.mmsProxy))
        builder.setAuthType(config.authType.id)
        builder.setProtocol(config.protocol.id)
        builder.setRoamingProtocol(config.roamingProtocol.id)
        builder.setNetworkTypeBitmask(config.networkType)
        if (VERSION.SDK_INT >= 33) config.profileId?.let { builder.setProfileId(it) }
        if (VERSION.SDK_INT >= 29) config.carrierId?.let { builder.setCarrierId(it) }
        if (VERSION.SDK_INT >= 33) {
            config.mtuV4?.let { builder.setMtuV4(it) }
            config.mtuV6?.let { builder.setMtuV6(it) }
        }
        builder.setMvnoType(config.mvno.id)
        builder.setOperatorNumeric(config.operatorNumeric)
        if (VERSION.SDK_INT >= 33) builder.setPersistent(config.persistent)
        if (VERSION.SDK_INT >= 35) builder.setAlwaysOn(config.alwaysOn)
        return builder.build()
    }
    @RequiresApi(28)
    fun setApnConfig(config: ApnConfig): Boolean {
        val settings = buildApnSetting(config)
        if (settings == null) return false
        return if (config.id == -1) {
            DPM.addOverrideApn(DAR, settings) != -1
        } else {
            DPM.updateOverrideApn(DAR, config.id, settings)
        }
    }
    @RequiresApi(28)
    fun removeApnConfig(id: Int): Boolean {
        return DPM.removeOverrideApn(DAR, id)
    }
    @RequiresApi(26)
    fun getNetworkLoggingEnabled(): Boolean {
        return DPM.isNetworkLoggingEnabled(DAR)
    }
    @RequiresApi(26)
    fun setNetworkLoggingEnabled(enabled: Boolean) {
        DPM.setNetworkLoggingEnabled(DAR, enabled)
    }
    fun getNetworkLogsCount(): Int {
        return myRepo.getNetworkLogsCount().toInt()
    }
    fun exportNetworkLogs(uri: Uri, callback: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            application.contentResolver.openOutputStream(uri)?.use {
                myRepo.exportNetworkLogs(it)
            }
            withContext(Dispatchers.Main) { callback() }
        }
    }
    fun deleteNetworkLogs() {
        myRepo.deleteNetworkLogs()
    }

    @RequiresApi(29)
    fun getPasswordComplexity(): PasswordComplexity {
        val complexity = DPM.passwordComplexity
        return PasswordComplexity.entries.find { it.id == complexity }!!
    }
    fun isPasswordComplexitySufficient(): Boolean {
        return DPM.isActivePasswordSufficient
    }
    @RequiresApi(28)
    fun isUsingUnifiedPassword(): Boolean {
        return DPM.isUsingUnifiedPassword(DAR)
    }
    // Reset password token
    @RequiresApi(26)
    fun getRpTokenState(): RpTokenState {
        return try {
            RpTokenState(true, DPM.isResetPasswordTokenActive(DAR))
        } catch (_: IllegalStateException) {
            RpTokenState(false, false)
        }
    }
    @RequiresApi(26)
    fun setRpToken(token: String): Boolean {
        if (adminOnly()) return false
        return try {
            DPM.setResetPasswordToken(DAR, token.encodeToByteArray())
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }
    @RequiresApi(26)
    fun clearRpToken(): Boolean {
        if (adminOnly()) return false
        return DPM.clearResetPasswordToken(DAR)
    }
    @RequiresApi(26)
    fun createActivateRpTokenIntent(): Intent? {
        val km = application.getSystemService(KeyguardManager::class.java)
        val title = application.getString(R.string.activate_reset_password_token)
        return km.createConfirmDeviceCredentialIntent(title, "")
    }
    fun resetPassword(password: String, token: String, flags: Int): Boolean {
        if (adminOnly()) return false
        return if (VERSION.SDK_INT >= 26) {
            DPM.resetPasswordWithToken(DAR, password, token.encodeToByteArray(), flags)
        } else {
            DPM.resetPassword(password, flags)
        }
    }
    @RequiresApi(31)
    fun getRequiredPasswordComplexity(): PasswordComplexity {
        val complexity = DPM.requiredPasswordComplexity
        return PasswordComplexity.entries.find { it.id == complexity }!!
    }
    @RequiresApi(31)
    fun setRequiredPasswordComplexity(complexity: PasswordComplexity) {
        DPM.requiredPasswordComplexity = complexity.id
    }
    fun getKeyguardDisableConfig(): KeyguardDisableConfig {
        val flags = DPM.getKeyguardDisabledFeatures(DAR)
        val mode = when (flags) {
            DevicePolicyManager.KEYGUARD_DISABLE_FEATURES_NONE -> KeyguardDisableMode.None
            DevicePolicyManager.KEYGUARD_DISABLE_FEATURES_ALL -> KeyguardDisableMode.All
            else -> KeyguardDisableMode.Custom
        }
        return KeyguardDisableConfig(mode, flags)
    }
    fun setKeyguardDisableConfig(config: KeyguardDisableConfig) {
        val flags = when (config.mode) {
            KeyguardDisableMode.None -> DevicePolicyManager.KEYGUARD_DISABLE_FEATURES_NONE
            KeyguardDisableMode.All -> DevicePolicyManager.KEYGUARD_DISABLE_FEATURES_ALL
            else -> config.flags
        }
        DPM.setKeyguardDisabledFeatures(DAR, flags)
    }
    fun getMaxTimeToLock(): Long {
        return DPM.getMaximumTimeToLock(DAR)
    }
    @RequiresApi(26)
    fun getRequiredStrongAuthTimeout(): Long {
        return DPM.getRequiredStrongAuthTimeout(DAR)
    }
    fun getPasswordExpirationTimeout(): Long {
        return DPM.getPasswordExpirationTimeout(DAR)
    }
    fun getMaxFailedPasswordsForWipe(): Int {
        return DPM.getMaximumFailedPasswordsForWipe(DAR)
    }
    fun getPasswordHistoryLength(): Int {
        return DPM.getPasswordHistoryLength(DAR)
    }
    fun setMaxTimeToLock(time: Long) {
        DPM.setMaximumTimeToLock(DAR, time)
    }
    @RequiresApi(26)
    fun setRequiredStrongAuthTimeout(time: Long) {
        DPM.setRequiredStrongAuthTimeout(DAR, time)
    }
    fun setPasswordExpirationTimeout(time: Long) {
        DPM.setPasswordExpirationTimeout(DAR, time)
    }
    fun setMaxFailedPasswordsForWipe(times: Int) {
        DPM.setMaximumFailedPasswordsForWipe(DAR, times)
    }
    fun setPasswordHistoryLength(length: Int) {
        DPM.setPasswordHistoryLength(DAR, length)
    }
}

data class ThemeSettings(
    val materialYou: Boolean = false,
    val darkTheme: Int = -1,
    val blackTheme: Boolean = false
)
