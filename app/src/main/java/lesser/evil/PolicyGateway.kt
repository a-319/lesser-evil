package lesser.evil

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A blocking function whose blocks carry an owner. */
enum class BlockKind { Hidden, Suspended, UninstallBlocked, Ucd, Mdd, UserRestriction, DeviceState }

/**
 * A device-wide state that is a block like any other: it has no package or restriction to key it
 * by, so it is keyed by name instead. Turning one of these on used to be untracked, which made it
 * the one way left to undo what the admin had set - a child could re-enable a camera the parent
 * had disabled, from the app or from the launcher shortcut. Owned like everything else, the same
 * rule applies: whoever turned it on may turn it off, and nobody else.
 *
 * [key] is stored, so it may not change; the name of the entry may.
 */
enum class DeviceState(val key: String) {
    Camera("camera"),
    ScreenCapture("screen_capture"),
    StatusBar("status_bar"),
    MasterVolume("master_volume");

    companion object {
        /** Null for a key this build does not know, which is left alone rather than guessed at. */
        fun of(key: String): DeviceState? = entries.find { it.key == key }
    }
}

/** Who made a change. Every change to a tracked block has to name one. */
@Serializable
sealed interface Actor {
    /** The admin profile. Nothing is withheld from it. */
    @Serializable @SerialName("admin")
    object Admin : Actor

    /** One child profile. Profiles are told apart by [profileId]. */
    @Serializable @SerialName("child")
    data class Child(val profileId: Int = 0) : Actor

    /**
     * Something acting on its own rather than a person: a mode switch, a scheduled limit, the
     * admin API, a launcher shortcut. [source] identifies which, so two of them cannot take each
     * other's blocks.
     */
    @Serializable @SerialName("automation")
    data class Automation(val source: String) : Actor {
        companion object {
            fun modeSwitch(id: Int) = Automation("switch:$id")
            val Api = Automation("api")
            val Shortcut = Automation("shortcut")
        }
    }
}

/** When a block may be lifted, which is not the same question as who created it. */
@Serializable
sealed interface ReleaseRule {
    /** Whoever created it may lift it again. The ordinary case. */
    @Serializable @SerialName("by_owner")
    object ByOwner : ReleaseRule

    /** Only the admin may lift it, whoever created it. */
    @Serializable @SerialName("admin_only")
    object AdminOnly : ReleaseRule

    /**
     * Nobody may lift it before [millis], not even the profile that asked for it. This is what
     * makes a self-imposed lockout binding on the person who set it.
     */
    @Serializable @SerialName("not_before")
    data class NotBefore(val millis: Long) : ReleaseRule

    /** Only the automation that created it may lift it, by doing whatever it does. */
    @Serializable @SerialName("automatic")
    object Automatic : ReleaseRule
}

@Serializable
data class BlockRecord(
    val owner: Actor,
    val release: ReleaseRule = ReleaseRule.ByOwner,
    /**
     * Profiles the admin lets lift this block of its own. A profile lifts it only for as long as
     * it is the active one: the block goes back on when it stops, so letting one child switch
     * something off does not switch it off for the next.
     */
    val allowed: Set<Int> = emptySet(),
    /** The profile that has this block lifted right now, by [allowed]; null while it is on */
    val liftedFor: Int? = null
)

/** A block kept while its profile is not active, to be put back on when it is. */
@Serializable
data class StoredBlock(
    val kind: BlockKind, val key: String, val release: ReleaseRule = ReleaseRule.AdminOnly
)

/**
 * The one place a tracked block changes.
 *
 * Ownership used to be recorded by each caller after it had already changed the policy, which
 * meant every new path had to remember to do it - and each one that forgot became a way for a
 * profile to take over a block that was not its own. Here a change is not possible without
 * naming an [Actor], so the record is written because the change happened rather than alongside
 * it, and the permission question is answered in one place instead of at every call site.
 *
 * The one sanctioned exception is lock task mode, which lifts an app's hidden or suspended state
 * for the length of a session and puts it back on exit. That is a pause in enforcement rather
 * than a change of owner, so it deliberately leaves records alone - and the gateway refuses
 * everyone but the admin while the lift is in place, so nothing can be claimed through the gap.
 */
object PolicyGateway {
    /** Why a change was refused. */
    sealed interface Denial {
        /** The block belongs to someone else, so it cannot be lifted or taken over. */
        data class OwnedBy(val owner: Actor) : Denial
        /** Only the admin may lift this one. */
        object AdminOnly : Denial
        /** Held by an automation, which has to release it itself. */
        object HeldByAutomation : Denial
        /** Asked for until [millis]; not even the profile that asked may end it early. */
        data class LockedUntil(val millis: Long) : Denial
        /** Lock task mode has this app lifted for the current session. */
        object TemporarilyLifted : Denial
        /** The system did not carry the change out. */
        object Failed : Denial
    }

    /** Why [actor] may not set [key] to [blocked], or null if it may. */
    fun denialFor(actor: Actor, kind: BlockKind, key: String, blocked: Boolean): Denial? {
        if (actor is Actor.Admin) return null
        if (LockTaskUtils.isLifted(kind, key)) return Denial.TemporarilyLifted
        if (blanketMeteredDataHeld(kind)) return Denial.HeldByAutomation
        val record = BlockOwnership.recordFor(kind, key)
        val profile = (actor as? Actor.Child)?.profileId
        if (blocked) {
            // A block that already has an owner cannot be taken over by making it again, which
            // is what let a profile claim an admin block that had been lifted for a moment
            if (record == null || record.owner == actor) return null
            // Except for putting back one this profile was allowed to lift, which stays the
            // owner's either way
            if (profile != null && record.liftedFor == profile) return null
            return notMine(record.owner)
        }
        // Nothing recorded means nobody tracked created it, so it predates the record and is the
        // admin's; that is the safe reading, since guessing the other way hands a block away
        if (record == null) return Denial.OwnedBy(Actor.Admin)
        if (record.liftedFor != null) {
            return if (record.liftedFor == profile) null else notMine(record.owner)
        }
        if (record.owner != actor) {
            // The admin may have let this profile lift it. Only the admin's own blocks can be
            // shared this way: another profile's or an automation's are not the admin's to give
            val shared = profile != null && profile in record.allowed && record.owner is Actor.Admin
            return if (shared) null else notMine(record.owner)
        }
        // The owner is asking. Only a rule that binds the owner itself can still refuse
        return when (val rule = record.release) {
            is ReleaseRule.ByOwner, is ReleaseRule.Automatic -> null
            is ReleaseRule.AdminOnly -> Denial.AdminOnly
            is ReleaseRule.NotBefore ->
                if (System.currentTimeMillis() >= rule.millis) null
                else Denial.LockedUntil(rule.millis)
        }
    }

    /**
     * Whether [actor] cannot change [key] away from its current state [blocked]. A screen asks
     * this before it offers the control at all, so a function someone else turned on is visibly
     * not this profile's rather than a refusal after the tap. It asks the very [denialFor] the
     * change itself would go through, so what is greyed out and what is refused cannot drift.
     */
    fun lockedFor(actor: Actor, kind: BlockKind, key: String, blocked: Boolean): Boolean =
        denialFor(actor, kind, key, !blocked) != null

    /**
     * Whether no key of [kind] is [actor]'s to touch, whatever it is. A blanket policy owns the
     * whole list rather than single entries, so there is nothing to add to it either.
     */
    fun kindLockedFor(actor: Actor, kind: BlockKind): Boolean =
        actor !is Actor.Admin && blanketMeteredDataHeld(kind)

    /** Why [owner]'s block is not this actor's to change, worded for whoever holds it */
    private fun notMine(owner: Actor): Denial =
        if (owner is Actor.Automation) Denial.HeldByAutomation else Denial.OwnedBy(owner)

    /**
     * Sets [key] to [blocked] on behalf of [actor], recording who owns the result.
     *
     * [owner] is who the block is recorded as, which is [actor] except when the admin is setting
     * up a profile: the permission is the admin's, the block is the profile's.
     * @return null when the change was made, otherwise why it was not.
     */
    fun setBlock(
        actor: Actor, kind: BlockKind, key: String, blocked: Boolean,
        release: ReleaseRule = ReleaseRule.ByOwner, owner: Actor = actor
    ): Denial? {
        denialFor(actor, kind, key, blocked)?.let { return it }
        val record = BlockOwnership.recordFor(kind, key)
        apply(kind, listOf(key), blocked)
        // Confirm against the device: setPackagesSuspended reports what it could not do in its
        // result rather than throwing, and a change that did not happen must not be recorded
        if (BlockOwnership.isBlocked(kind, key) != blocked) return Denial.Failed
        commit(actor, owner, kind, key, blocked, release, record)
        return null
    }

    /**
     * The list form, which changes the keys [actor] is allowed to change and leaves the rest.
     * @return the keys that were refused, with the reason for each.
     */
    fun setBlocks(
        actor: Actor, kind: BlockKind, keys: List<String>, blocked: Boolean,
        release: ReleaseRule = ReleaseRule.ByOwner, owner: Actor = actor
    ): Map<String, Denial> {
        val refused = mutableMapOf<String, Denial>()
        val allowed = keys.filter { key ->
            val denial = denialFor(actor, kind, key, blocked)
            if (denial != null) refused[key] = denial
            denial == null
        }
        if (allowed.isEmpty()) return refused
        val records = allowed.associateWith { BlockOwnership.recordFor(kind, it) }
        apply(kind, allowed, blocked)
        allowed.forEach { key ->
            if (BlockOwnership.isBlocked(kind, key) != blocked) {
                refused[key] = Denial.Failed
            } else {
                commit(actor, owner, kind, key, blocked, release, records[key])
            }
        }
        return refused
    }

    /** Records a change [actor] made, given the [record] the key had before it. */
    private fun commit(
        actor: Actor, owner: Actor, kind: BlockKind, key: String, blocked: Boolean,
        release: ReleaseRule, record: BlockRecord?
    ) {
        val profile = (actor as? Actor.Child)?.profileId
        when {
            // Putting back a block a profile had lifted by permission: it was never that
            // profile's, so the owner and the permission stay as they were
            blocked && record?.liftedFor != null && actor !is Actor.Admin ->
                BlockOwnership.put(kind, key, record.copy(liftedFor = null))
            // The admin setting up a profile does not move a block somebody already holds into
            // that profile; turning it on again only puts it back on
            blocked && record != null && actor is Actor.Admin && owner != actor ->
                BlockOwnership.put(kind, key, record.copy(liftedFor = null))
            // Whoever already owns it keeps the profiles it was shared with
            blocked -> BlockOwnership.put(
                kind, key,
                BlockRecord(owner, release, if (record?.owner == owner) record.allowed else emptySet())
            )
            // Lifted by a profile the admin allowed: kept, and put back when that profile stops
            record != null && profile != null && record.owner != actor ->
                BlockOwnership.put(kind, key, record.copy(liftedFor = profile))
            else -> BlockOwnership.remove(kind, key)
        }
    }

    /**
     * Puts on every block of [blocks] as [owner]'s, for a profile becoming active. A key someone
     * else already holds is left as it is: it is on already, and it stays theirs.
     * @return the blocks that could not be put on.
     */
    internal fun applyStored(owner: Actor, blocks: List<StoredBlock>): List<StoredBlock> {
        val failed = mutableListOf<StoredBlock>()
        blocks.groupBy { it.kind }.forEach { (kind, group) ->
            val todo = group.filter { block ->
                val record = BlockOwnership.recordFor(kind, block.key)
                record == null || record.owner == owner
            }
            if (todo.isEmpty()) return@forEach
            try {
                apply(kind, todo.map { it.key }, true)
            } catch (e: Exception) {
                e.printStackTrace()
            }
            todo.forEach { block ->
                if (BlockOwnership.isBlocked(kind, block.key)) {
                    BlockOwnership.put(kind, block.key, BlockRecord(owner, block.release))
                } else {
                    failed += block
                }
            }
        }
        return failed
    }

    /**
     * Lifts every block [owner] holds and hands them back to be stored, for a profile that stops
     * being active. A block that does not come off keeps its record, so it is not orphaned as an
     * unowned block - which would read as the admin's - and is lifted on the next try.
     */
    internal fun releaseOwner(owner: Actor): List<StoredBlock> {
        val owned = BlockOwnership.ownedRecords(owner)
        owned.groupBy { it.first }.forEach { (kind, group) ->
            try {
                apply(kind, group.map { it.second }, false)
            } catch (e: Exception) {
                e.printStackTrace()
            }
            group.forEach { (_, key, _) ->
                if (!BlockOwnership.isBlocked(kind, key)) BlockOwnership.remove(kind, key)
            }
        }
        return owned.map { (kind, key, record) -> StoredBlock(kind, key, record.release) }
    }

    /** Puts back on every block [profile] had lifted by permission, when it stops being active */
    internal fun restoreLifted(profile: Int) {
        BlockOwnership.liftedFor(profile).groupBy { it.first }.forEach { (kind, group) ->
            try {
                apply(kind, group.map { it.second }, true)
            } catch (e: Exception) {
                e.printStackTrace()
            }
            group.forEach { (_, key, record) ->
                BlockOwnership.put(kind, key, record.copy(liftedFor = null))
            }
        }
    }

    /**
     * Makes the blocked set of [kind] exactly [keys], for the two kinds the system offers no other
     * way to change - the list is handed over whole, and what that means is a difference.
     *
     * The difference is taken against the device rather than against what the caller believes, so
     * a key that is already blocked by someone else is not in it and is left alone. Each side of
     * it is then an ordinary change that the owner of each key may or may not be allowed to make,
     * which is why this can be offered to a profile at all.
     *
     * @return the keys that were refused, with the reason for each.
     */
    fun setWholeList(
        actor: Actor, kind: BlockKind, keys: List<String>,
        release: ReleaseRule = ReleaseRule.ByOwner, owner: Actor = actor
    ): Map<String, Denial> {
        val current = currentList(kind) ?: return keys.associateWith { Denial.Failed }
        val wanted = keys.distinct()
        val refused = mutableMapOf<String, Denial>()
        refused += setBlocks(actor, kind, wanted - current.toSet(), true, release, owner)
        refused += setBlocks(actor, kind, current - wanted.toSet(), false, release, owner)
        return refused
    }

    /** What [kind] holds right now, for the kinds that are read and written as one list. */
    private fun currentList(kind: BlockKind): List<String>? {
        val dpm = Privilege.DPM
        val dar = Privilege.DAR
        return try {
            when (kind) {
                BlockKind.Ucd ->
                    if (android.os.Build.VERSION.SDK_INT >= 30)
                        dpm.getUserControlDisabledPackages(dar).distinct() else null
                BlockKind.Mdd ->
                    if (android.os.Build.VERSION.SDK_INT >= 28)
                        dpm.getMeteredDataDisabledPackages(dar).distinct() else null
                else -> null
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    /**
     * A blanket metered data policy rewrites the whole disabled list rather than one entry, so
     * while a switch carries one, every package's metered data state is the switch's to decide.
     */
    private fun blanketMeteredDataHeld(kind: BlockKind): Boolean =
        kind == BlockKind.Mdd && BlockOwnership.blanketMeteredDataInUse()

    private fun apply(kind: BlockKind, keys: List<String>, blocked: Boolean) {
        val dpm = Privilege.DPM
        val dar = Privilege.DAR
        when (kind) {
            BlockKind.Hidden -> keys.forEach { dpm.setApplicationHidden(dar, it, blocked) }
            BlockKind.Suspended -> if (android.os.Build.VERSION.SDK_INT >= 24) {
                dpm.setPackagesSuspended(dar, keys.toTypedArray(), blocked)
            }
            BlockKind.UninstallBlocked -> keys.forEach { dpm.setUninstallBlocked(dar, it, blocked) }
            BlockKind.Ucd -> if (android.os.Build.VERSION.SDK_INT >= 30) {
                val current = dpm.getUserControlDisabledPackages(dar)
                dpm.setUserControlDisabledPackages(
                    dar, if (blocked) (current + keys).distinct() else current - keys.toSet()
                )
            }
            BlockKind.Mdd -> if (android.os.Build.VERSION.SDK_INT >= 28) {
                val current = dpm.getMeteredDataDisabledPackages(dar)
                dpm.setMeteredDataDisabledPackages(
                    dar, if (blocked) (current + keys).distinct() else current - keys.toSet()
                )
            }
            BlockKind.UserRestriction -> keys.forEach {
                if (blocked) dpm.addUserRestriction(dar, it) else dpm.clearUserRestriction(dar, it)
            }
            BlockKind.DeviceState -> keys.forEach { key ->
                when (DeviceState.of(key)) {
                    DeviceState.Camera -> dpm.setCameraDisabled(dar, blocked)
                    DeviceState.ScreenCapture -> dpm.setScreenCaptureDisabled(dar, blocked)
                    DeviceState.StatusBar -> dpm.setStatusBarDisabled(dar, blocked)
                    DeviceState.MasterVolume -> dpm.setMasterVolumeMuted(dar, blocked)
                    null -> Unit
                }
            }
        }
    }
}
