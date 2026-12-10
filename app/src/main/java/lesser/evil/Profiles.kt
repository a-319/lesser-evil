package lesser.evil

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build.VERSION
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Calendar

/** Who may end a profile early, switch away from it, or loosen its timer. */
@Serializable
enum class EndRule {
    /** Only with the admin password */
    AdminOnly,
    /** With the admin password or the profile's own */
    ProfilePassword,
    /** Anyone holding the device */
    Anyone,
    /**
     * Nobody, the admin included, until its time is up. This is what makes a self-imposed limit
     * binding on the person who set it. Without a timer it is the same as [AdminOnly].
     */
    NobodyUntilTimeEnds
}

/** What the device does when a timed profile runs out. */
@Serializable
enum class EndAction {
    /** The profile's restrictions come off, and only the general ones remain */
    NoProfile,
    /** The restrictions come off and the screen locks, so the device goes back to its owner */
    LockScreen
}

@Serializable
enum class ActivationSource { Manual, Shortcut, Schedule }

/**
 * A weekly window in which a profile switches itself on. [days] has bit n set for the n-th day of
 * the week counting Sunday as 0; [start] and [end] are minutes after midnight. A window whose end
 * is not after its start runs past midnight into the next day.
 */
@Serializable
data class ScheduleWindow(val days: Int = ALL_DAYS, val start: Int, val end: Int) {
    companion object {
        const val ALL_DAYS = 0b1111111
    }
}

@Serializable
data class Profile(
    val id: Int,
    val name: String,
    val passwordHash: String? = null,
    val endRule: EndRule = EndRule.AdminOnly,
    /** The profile's blocks while it is not active; while it is, the live records are */
    val blocks: List<StoredBlock> = emptyList(),
    val schedule: List<ScheduleWindow> = emptyList(),
    /** Minutes a day each package may be used while this profile is active */
    val appLimits: Map<String, Int> = emptyMap()
)

/**
 * When a timed profile ends, kept three ways. Within one boot the time since boot is used, which
 * no clock change can move; after a reboot the wall clock is all there is, and the deadline is
 * then anchored afresh so the rest of the countdown is immune again.
 */
@Serializable
data class Deadline(val wall: Long, val elapsed: Long, val boot: Int) {
    fun remaining(context: Context): Long =
        if (boot != -1 && boot == bootCount(context)) elapsed - SystemClock.elapsedRealtime()
        else wall - System.currentTimeMillis()

    fun reanchored(context: Context): Deadline = after(context, remaining(context))

    companion object {
        fun after(context: Context, millis: Long) = Deadline(
            System.currentTimeMillis() + millis, SystemClock.elapsedRealtime() + millis,
            bootCount(context)
        )

        fun bootCount(context: Context): Int = if (VERSION.SDK_INT >= 24) {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        } else -1
    }
}

@Serializable
data class ActiveProfile(
    val id: Int,
    val deadline: Deadline? = null,
    val endAction: EndAction = EndAction.NoProfile,
    val source: ActivationSource = ActivationSource.Manual,
    /** The smallest number of minutes left that a warning was already shown for */
    val warnedAt: Int = Int.MAX_VALUE
)

/** What a person proved before asking for a change to the active profile. */
sealed interface Proof {
    /** The admin password */
    object Admin : Proof
    /** The password of profile [profile] */
    data class Password(val profile: Int) : Proof
    /** Nothing: a shortcut, or someone who opened the app without a password */
    object None : Proof
    /** The app itself, ending a profile whose time is up or whose schedule says so */
    object System : Proof
}

/** A ready-made set of restrictions to start a new profile from. */
enum class ProfileTemplate(val title: Int, val description: Int) {
    Empty(R.string.template_empty, R.string.template_empty_desc),
    YoungChild(R.string.template_young_child, R.string.template_young_child_desc),
    Teen(R.string.template_teen, R.string.template_teen_desc),
    Guest(R.string.template_guest, R.string.template_guest_desc);

    val blocks: List<StoredBlock> get() {
        val restrictions = when (this) {
            Empty -> emptyList()
            YoungChild -> listOf(
                UserManager.DISALLOW_INSTALL_APPS, UserManager.DISALLOW_UNINSTALL_APPS,
                UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES, UserManager.DISALLOW_FACTORY_RESET,
                UserManager.DISALLOW_ADD_USER, UserManager.DISALLOW_DEBUGGING_FEATURES,
                UserManager.DISALLOW_SAFE_BOOT, UserManager.DISALLOW_MODIFY_ACCOUNTS,
                UserManager.DISALLOW_CONFIG_VPN, UserManager.DISALLOW_CONFIG_CREDENTIALS,
                UserManager.DISALLOW_CONFIG_TETHERING, UserManager.DISALLOW_USB_FILE_TRANSFER
            )
            Teen -> listOf(
                UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES, UserManager.DISALLOW_FACTORY_RESET,
                UserManager.DISALLOW_ADD_USER, UserManager.DISALLOW_DEBUGGING_FEATURES,
                UserManager.DISALLOW_SAFE_BOOT, UserManager.DISALLOW_CONFIG_VPN
            )
            Guest -> listOf(
                UserManager.DISALLOW_INSTALL_APPS, UserManager.DISALLOW_UNINSTALL_APPS,
                UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES, UserManager.DISALLOW_FACTORY_RESET,
                UserManager.DISALLOW_ADD_USER, UserManager.DISALLOW_DEBUGGING_FEATURES,
                UserManager.DISALLOW_SAFE_BOOT, UserManager.DISALLOW_MODIFY_ACCOUNTS,
                UserManager.DISALLOW_CONFIG_WIFI, UserManager.DISALLOW_CONFIG_BLUETOOTH,
                UserManager.DISALLOW_CONFIG_TETHERING, UserManager.DISALLOW_USB_FILE_TRANSFER,
                UserManager.DISALLOW_CONFIG_CREDENTIALS, UserManager.DISALLOW_CONFIG_VPN
            )
        }.map { StoredBlock(BlockKind.UserRestriction, it) }
        // The store is where a young child finds new apps; hiding it is the first thing asked for
        val apps = if (this == YoungChild) {
            listOf(StoredBlock(BlockKind.Hidden, "com.android.vending"))
        } else emptyList()
        return restrictions + apps
    }
}

/** Everything about the profiles that is worth keeping, without any password */
@Serializable
data class ProfilesBackup(
    val version: Int = 1,
    val profiles: List<Profile>,
    val general: List<GeneralBlock>
)

@Serializable
data class GeneralBlock(val kind: BlockKind, val key: String, val allowed: Set<Int> = emptySet())

/**
 * The child profiles: named sets of restrictions, one of which at most is active at a time, on
 * top of the general restrictions that apply whoever holds the device.
 *
 * A profile's blocks are owned by [Actor.Child] with its id, through the gateway like every other
 * block. While it is active they are live records; when it stops they are lifted and kept on the
 * profile, to be put back the next time. So whatever a profile can or cannot do to a block is the
 * same question the gateway answers everywhere else.
 */
object ProfileManager {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    /** Ends with this, so a profile's timer can never be dodged by changing the clock */
    private val clockGuard = Actor.Automation("profile-clock")

    private fun limitActor(profile: Int) = Actor.Automation("limit:$profile")

    sealed interface Result {
        object Done : Result
        /** The active profile's rule does not let this proof end it */
        data class NotAllowed(val rule: EndRule) : Result
        /** Lock task mode has apps lifted; changing profiles now would fight its restoration */
        object Busy : Result
        object NoSuchProfile : Result
    }

    // Storage

    fun profiles(): List<Profile> = try {
        SP.profiles?.let { json.decodeFromString<List<Profile>>(it) } ?: emptyList()
    } catch (e: Exception) {
        e.printStackTrace()
        emptyList()
    }

    private fun saveProfiles(list: List<Profile>) {
        SP.profiles = json.encodeToString(list)
    }

    fun profile(id: Int): Profile? = profiles().find { it.id == id }

    fun update(id: Int, change: (Profile) -> Profile) {
        saveProfiles(profiles().map { if (it.id == id) change(it) else it })
    }

    fun active(): ActiveProfile? = try {
        SP.activeProfile?.let { json.decodeFromString<ActiveProfile>(it) }
    } catch (e: Exception) {
        e.printStackTrace()
        null
    }

    private fun setActive(value: ActiveProfile?) {
        SP.activeProfile = value?.let { json.encodeToString(it) }
    }

    private fun skips(): Map<Int, Long> = try {
        SP.profileScheduleSkips?.let { json.decodeFromString<Map<Int, Long>>(it) } ?: emptyMap()
    } catch (e: Exception) {
        emptyMap()
    }

    private fun setSkips(value: Map<Int, Long>) {
        SP.profileScheduleSkips = json.encodeToString(value)
    }

    /**
     * Turns the single user profile of earlier versions into the first named profile. Whatever
     * that profile had blocked is still live, so it starts out active and keeps it.
     */
    fun migrate(context: Context) {
        if (SP.profiles != null) return
        val first = Profile(0, context.getString(R.string.profile_default_name))
        saveProfiles(listOf(first))
        if (BlockOwnership.ownedRecords(Actor.Child(0)).isNotEmpty()) setActive(ActiveProfile(0))
    }

    fun create(name: String, template: ProfileTemplate, copyOf: Int? = null): Profile {
        val list = profiles()
        val id = (list.maxOfOrNull { it.id } ?: -1) + 1
        val source = copyOf?.let { profile(it) }
        val profile = if (source != null) {
            source.copy(id = id, name = name, passwordHash = null, blocks = blocksOf(source.id))
        } else {
            Profile(id, name, blocks = template.blocks)
        }
        saveProfiles(list + profile)
        return profile
    }

    /** A profile's blocks as they stand, live if it is active and stored if not */
    fun blocksOf(id: Int): List<StoredBlock> =
        if (active()?.id == id) {
            BlockOwnership.ownedRecords(Actor.Child(id))
                .map { (kind, key, record) -> StoredBlock(kind, key, record.release) }
        } else profile(id)?.blocks ?: emptyList()

    /**
     * Lets a profile lift a block of its own, or not. The admin makes this choice per block; a
     * block a profile made for itself starts out its own to lift.
     */
    fun setOwnBlockLiftable(id: Int, kind: BlockKind, key: String, liftable: Boolean) {
        val release = if (liftable) ReleaseRule.ByOwner else ReleaseRule.AdminOnly
        if (active()?.id == id) {
            BlockOwnership.updateRecord(kind, key) { it.copy(release = release) }
        } else update(id) { profile ->
            profile.copy(blocks = profile.blocks.map {
                if (it.kind == kind && it.key == key) it.copy(release = release) else it
            })
        }
    }

    fun delete(context: Context, id: Int) {
        if (active()?.id == id) end(context, Proof.System, expired = false)
        saveProfiles(profiles().filter { it.id != id })
        BlockOwnership.forgetProfile(id)
        setSkips(skips() - id)
        refresh(context)
    }

    fun setPassword(id: Int, password: String?) = update(id) {
        it.copy(passwordHash = password?.takeIf { p -> p.isNotEmpty() }?.hash())
    }

    /** The profile whose password this is, if any */
    fun profileForPassword(password: String): Profile? {
        val hash = password.hash()
        return profiles().find { it.passwordHash != null && it.passwordHash == hash }
    }

    // Rules

    fun remaining(context: Context): Long? = active()?.deadline?.remaining(context)

    /** Whether [proof] may end the active profile, switch away from it or shorten its time */
    fun canEnd(context: Context, proof: Proof): Boolean {
        val active = active() ?: return true
        if (proof is Proof.System) return true
        val rule = profile(active.id)?.endRule ?: EndRule.AdminOnly
        return when (rule) {
            EndRule.Anyone -> true
            EndRule.ProfilePassword ->
                proof is Proof.Admin || (proof is Proof.Password && proof.profile == active.id)
            EndRule.AdminOnly -> proof is Proof.Admin
            EndRule.NobodyUntilTimeEnds -> {
                val left = active.deadline?.remaining(context)
                if (left != null && left > 0) false else proof is Proof.Admin
            }
        }
    }

    /**
     * Whether [proof] may add time to the active profile. When the profile ends by lifting its
     * restrictions, more time keeps them on longer, which anyone may ask for. When it ends by
     * locking the screen, more time is more time with the device, so the end rule decides.
     */
    fun canAddTime(context: Context, proof: Proof): Boolean {
        val active = active() ?: return false
        if (active.deadline == null) return false
        return active.endAction == EndAction.NoProfile || canEnd(context, proof)
    }

    // Changes

    /**
     * Makes [id] the active profile. Turning a profile on only adds restrictions, so it needs no
     * proof; switching away from another one is ending that one, which does.
     */
    fun activate(
        context: Context, id: Int, minutes: Int?, endAction: EndAction,
        source: ActivationSource, proof: Proof
    ): Result {
        val profile = profile(id) ?: return Result.NoSuchProfile
        if (LockTaskUtils.hasTemporaryAppStates()) return Result.Busy
        val current = active()
        if (current != null && current.id != id) {
            if (!canEnd(context, proof)) {
                return Result.NotAllowed(profile(current.id)?.endRule ?: EndRule.AdminOnly)
            }
            stop(context, current, expired = false, skipSchedule = true)
        }
        // Already on: its timer is left alone, since a new one could end it sooner. Adding time
        // has its own rule
        if (current?.id == id) return Result.Done
        val deadline = minutes?.takeIf { it > 0 }?.let { Deadline.after(context, it * 60_000L) }
        PolicyGateway.applyStored(Actor.Child(id), profile.blocks)
        setActive(ActiveProfile(id, deadline, endAction, source))
        refresh(context)
        return Result.Done
    }

    /** Ends the active profile, if [proof] allows it */
    fun end(context: Context, proof: Proof, expired: Boolean = false): Result {
        val current = active() ?: return Result.Done
        if (!expired && !canEnd(context, proof)) {
            return Result.NotAllowed(profile(current.id)?.endRule ?: EndRule.AdminOnly)
        }
        if (LockTaskUtils.hasTemporaryAppStates()) return Result.Busy
        stop(context, current, expired, skipSchedule = !expired)
        refresh(context)
        if (expired && current.endAction == EndAction.LockScreen) {
            try {
                Privilege.DPM.lockNow()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        return Result.Done
    }

    private fun stop(context: Context, current: ActiveProfile, expired: Boolean, skipSchedule: Boolean) {
        val stored = PolicyGateway.releaseOwner(Actor.Child(current.id))
        update(current.id) { it.copy(blocks = stored) }
        PolicyGateway.restoreLifted(current.id)
        PolicyGateway.releaseOwner(limitActor(current.id))
        setActive(null)
        // A scheduled profile someone ended early stays off until its window is over, or it
        // would come straight back on
        if (current.source == ActivationSource.Schedule && skipSchedule && !expired) {
            val until = profile(current.id)?.let { currentWindowEnd(it, System.currentTimeMillis()) }
            if (until != null) setSkips(skips() + (current.id to until))
        }
    }

    fun addTime(context: Context, minutes: Int, proof: Proof): Result {
        val current = active() ?: return Result.Done
        if (!canAddTime(context, proof)) {
            return Result.NotAllowed(profile(current.id)?.endRule ?: EndRule.AdminOnly)
        }
        val left = current.deadline?.remaining(context) ?: return Result.Done
        setActive(current.copy(
            deadline = Deadline.after(context, left.coerceAtLeast(0) + minutes * 60_000L),
            warnedAt = Int.MAX_VALUE
        ))
        refresh(context)
        return Result.Done
    }

    /** Restores every profile and the general restrictions from a backup. Admin only. */
    fun restore(context: Context, backup: ProfilesBackup) {
        active()?.let { stop(context, it, expired = false, skipSchedule = false) }
        val kept = profiles().associateBy { it.id }
        // Passwords are not in the file; a profile that already exists keeps the one it has
        saveProfiles(backup.profiles.map { it.copy(passwordHash = kept[it.id]?.passwordHash) })
        backup.general.groupBy { it.kind }.forEach { (kind, group) ->
            PolicyGateway.setBlocks(Actor.Admin, kind, group.map { it.key }, true)
            group.forEach { block ->
                BlockOwnership.updateRecord(kind, block.key) { it.copy(allowed = block.allowed) }
            }
        }
        setSkips(emptyMap())
        refresh(context)
    }

    fun backup(): ProfilesBackup {
        val profiles = profiles().map { it.copy(passwordHash = null, blocks = blocksOf(it.id)) }
        val general = BlockOwnership.ownedRecords(Actor.Admin)
            .map { (kind, key, record) -> GeneralBlock(kind, key, record.allowed) }
        return ProfilesBackup(profiles = profiles, general = general)
    }

    fun encodeBackup(): String = Json { prettyPrint = true }.encodeToString(backup())

    fun decodeBackup(text: String): ProfilesBackup? = try {
        json.decodeFromString<ProfilesBackup>(text)
    } catch (e: Exception) {
        e.printStackTrace()
        null
    }

    // Time

    /**
     * Brings everything time-driven up to date: ends a profile whose time is up, warns before it
     * is, starts or keeps a scheduled profile, enforces app limits, keeps the clock locked while
     * a profile depends on it, updates the notification and sets the next alarm. Every trigger -
     * an alarm, a boot, the screen coming on, the app opening - calls this one function, so none
     * of them can leave the others' work half done.
     */
    fun refresh(context: Context) {
        if (!Privilege.status.value.activated) return
        try {
            var current = active()
            // After a reboot the deadline can only have been kept on the wall clock; anchor it
            // again so the rest of the countdown cannot be moved by changing the clock
            current?.deadline?.let { deadline ->
                if (deadline.boot != Deadline.bootCount(context)) {
                    current = current!!.copy(deadline = deadline.reanchored(context))
                    setActive(current)
                }
            }
            val left = current?.deadline?.remaining(context)
            if (current != null && left != null && left <= 0) {
                if (end(context, Proof.System, expired = true) == Result.Busy) {
                    ProfileAlarms.set(context, 60_000L)
                }
                return
            }
            if (current != null && left != null) warnIfDue(context, current, left)
            reconcileSchedule(context)
            current = active()
            guardClock(current)
            val nextLimitCheck = current?.let { enforceLimits(context, it.id) }
            ProfileNotifications.update(context, current?.let { profile(it.id) }, current)
            ProfileAlarms.set(context, nextAlarm(context, current, nextLimitCheck))
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun warnIfDue(context: Context, current: ActiveProfile, left: Long) {
        val minutes = listOf(1, 5).firstOrNull { left <= it * 60_000L } ?: return
        if (current.warnedAt <= minutes) return
        setActive(current.copy(warnedAt = minutes))
        val name = profile(current.id)?.name ?: return
        ProfileNotifications.warn(context, name, minutes, current.endAction)
    }

    /**
     * While a profile with a rule is active, the date and time cannot be changed: a timer, a
     * schedule and a daily limit all read the clock, and a profile that anyone may end has
     * nothing to protect.
     */
    private fun guardClock(current: ActiveProfile?) {
        val rule = current?.let { profile(it.id)?.endRule }
        val wanted = rule != null && rule != EndRule.Anyone
        val key = UserManager.DISALLOW_CONFIG_DATE_TIME
        val record = BlockOwnership.recordFor(BlockKind.UserRestriction, key)
        if (wanted && record == null) {
            PolicyGateway.setBlock(clockGuard, BlockKind.UserRestriction, key, true,
                ReleaseRule.Automatic)
        } else if (!wanted && record?.owner == clockGuard) {
            PolicyGateway.setBlock(clockGuard, BlockKind.UserRestriction, key, false)
        }
    }

    private fun nextAlarm(context: Context, current: ActiveProfile?, limitCheck: Long?): Long? {
        val now = System.currentTimeMillis()
        val candidates = mutableListOf<Long>()
        current?.deadline?.remaining(context)?.let { left ->
            candidates += left
            if (current.warnedAt > 5) candidates += left - 5 * 60_000L
            if (current.warnedAt > 1) candidates += left - 60_000L
        }
        nextScheduleStart(now)?.let { candidates += it - now }
        limitCheck?.let { candidates += it }
        return candidates.filter { it > 0 }.minOrNull()
    }

    // Schedule

    /** When [profile]'s window that contains [now] ends, or null if none does */
    fun currentWindowEnd(profile: Profile, now: Long): Long? {
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val minute = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val today = cal.get(Calendar.DAY_OF_WEEK) - 1
        val yesterday = (today + 6) % 7
        val midnight = midnightOf(now)
        return profile.schedule.mapNotNull { window ->
            val overnight = window.end <= window.start
            when {
                !overnight && window.days.hasDay(today) && minute in window.start until window.end ->
                    midnight + window.end * 60_000L
                overnight && window.days.hasDay(today) && minute >= window.start ->
                    addDays(midnight, 1) + window.end * 60_000L
                overnight && window.days.hasDay(yesterday) && minute < window.end ->
                    midnight + window.end * 60_000L
                else -> null
            }
        }.maxOrNull()
    }

    /** The next moment after [now] that any profile's window starts */
    fun nextScheduleStart(now: Long): Long? {
        val midnight = midnightOf(now)
        val today = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.DAY_OF_WEEK) - 1
        return profiles().flatMap { it.schedule }.flatMap { window ->
            (0..7).mapNotNull { offset ->
                if (!window.days.hasDay((today + offset) % 7)) null
                else addDays(midnight, offset) + window.start * 60_000L
            }
        }.filter { it > now }.minOrNull()
    }

    private fun Int.hasDay(day: Int) = (this shr day) and 1 == 1

    private fun midnightOf(time: Long): Long = Calendar.getInstance().apply {
        timeInMillis = time
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** Calendar days rather than 24 hours, so a daylight saving change does not shift windows */
    private fun addDays(midnight: Long, days: Int): Long = Calendar.getInstance().apply {
        timeInMillis = midnight
        add(Calendar.DAY_OF_YEAR, days)
    }.timeInMillis

    /**
     * Starts the profile whose window is open, unless something else is active: a profile turned
     * on by hand or by a shortcut was turned on by a person, and a schedule does not overrule one.
     */
    private fun reconcileSchedule(context: Context) {
        val now = System.currentTimeMillis()
        val skips = skips().filterValues { it > now }
        if (skips.size != skips().size) setSkips(skips)
        val due = profiles().firstNotNullOfOrNull { profile ->
            if (profile.id in skips) null
            else currentWindowEnd(profile, now)?.let { profile to it }
        } ?: return
        val (profile, end) = due
        val current = active()
        if (current == null) {
            if (LockTaskUtils.hasTemporaryAppStates()) return
            PolicyGateway.applyStored(Actor.Child(profile.id), profile.blocks)
            setActive(ActiveProfile(profile.id, Deadline.after(context, end - now),
                EndAction.NoProfile, ActivationSource.Schedule))
        }
    }

    // App limits

    /**
     * Suspends the apps of profile [id] that used up today's minutes.
     * @return how long until the next check is due, or null if the profile has no limits.
     */
    private fun enforceLimits(context: Context, id: Int): Long? {
        val limits = profile(id)?.appLimits?.filterValues { it > 0 } ?: return null
        val actor = limitActor(id)
        val now = System.currentTimeMillis()
        val dayStart = midnightOf(now)
        // A new day: whatever was suspended for running out yesterday comes back
        if (SP.profileLimitDay != dayStart) {
            PolicyGateway.releaseOwner(actor)
            SP.profileLimitDay = dayStart
        }
        if (limits.isEmpty()) return null
        val kind = if (VERSION.SDK_INT >= 24) BlockKind.Suspended else BlockKind.Hidden
        // Without usage access nothing can be measured; every limited app is held back until it
        // is given again, so taking the access away is no way around the limits
        val used = if (AppUsage.hasAccess(context)) {
            AppUsage.foregroundSince(context, limits.keys, dayStart, now)
        } else null
        val over = limits.filter { (pkg, minutes) ->
            used == null || (used[pkg] ?: 0L) >= minutes * 60_000L
        }.keys
        if (over.isNotEmpty()) {
            PolicyGateway.setBlocks(actor, kind, over.toList(), true, ReleaseRule.Automatic)
        }
        val untilMidnight = addDays(dayStart, 1) - now
        if (used == null) return untilMidnight
        // The soonest an app can run out is if it is used without a break from now on
        val soonest = limits.filterKeys { it !in over }
            .map { (pkg, minutes) -> minutes * 60_000L - (used[pkg] ?: 0L) }
            .minOrNull()
        return listOfNotNull(soonest?.coerceAtLeast(60_000L), untilMidnight).min()
    }

    /** Today's minutes of every limited app of profile [id], for showing what is left */
    fun usageToday(context: Context, id: Int): Map<String, Long>? {
        val limits = profile(id)?.appLimits ?: return null
        if (!AppUsage.hasAccess(context)) return null
        val now = System.currentTimeMillis()
        return AppUsage.foregroundSince(context, limits.keys, midnightOf(now), now)
    }
}

/** How long apps were in the foreground, from the system's usage events. */
object AppUsage {
    fun hasAccess(context: Context): Boolean {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        @Suppress("DEPRECATION")
        val mode = if (VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName
            )
        } else {
            ops.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /**
     * Foreground time of each of [packages] between [start] and [end]. An app counts as in the
     * foreground while any of its activities is resumed; one that was already in front at
     * [start] shows up first as a pause, and counts from [start].
     */
    fun foregroundSince(
        context: Context, packages: Set<String>, start: Long, end: Long
    ): Map<String, Long> {
        // Its service name has a constant only from Android 5.1, but the service is there from 5.0
        val manager = context.getSystemService("usagestats") as? UsageStatsManager ?: return emptyMap()
        val events = manager.queryEvents(start, end)
        val event = UsageEvents.Event()
        val totals = mutableMapOf<String, Long>()
        val resumed = mutableMapOf<String, MutableSet<String>>()
        val since = mutableMapOf<String, Long>()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val pkg = event.packageName
            if (pkg !in packages) continue
            val activity = event.className ?: ""
            when (event.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND -> {
                    val open = resumed.getOrPut(pkg) { mutableSetOf() }
                    if (open.isEmpty()) since[pkg] = event.timeStamp
                    open += activity
                }
                UsageEvents.Event.MOVE_TO_BACKGROUND, ACTIVITY_STOPPED -> {
                    val open = resumed.getOrPut(pkg) { mutableSetOf() }
                    val alreadyInFront = event.eventType == UsageEvents.Event.MOVE_TO_BACKGROUND &&
                        open.isEmpty() && pkg !in totals
                    val from = since[pkg] ?: if (alreadyInFront) start else null
                    open -= activity
                    if (open.isEmpty() && from != null) {
                        totals[pkg] = (totals[pkg] ?: 0L) + (event.timeStamp - from)
                        since.remove(pkg)
                    }
                }
            }
        }
        since.forEach { (pkg, from) -> totals[pkg] = (totals[pkg] ?: 0L) + (end - from) }
        return totals
    }

    /** UsageEvents.Event.ACTIVITY_STOPPED, which only has a name from Android 10 */
    private const val ACTIVITY_STOPPED = 23
}
