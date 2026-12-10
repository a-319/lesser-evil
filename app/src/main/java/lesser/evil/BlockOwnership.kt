package lesser.evil

import android.os.Build.VERSION
import kotlinx.serialization.json.Json

/**
 * Where the owner of every tracked block is kept. Written only by [PolicyGateway], so a record
 * cannot fall out of step with a change that was made without one.
 */
object BlockOwnership {
    private val json = Json { ignoreUnknownKeys = true }
    private var cache: MutableMap<String, MutableMap<String, BlockRecord>>? = null

    private fun records(): MutableMap<String, MutableMap<String, BlockRecord>> {
        cache?.let { return it }
        val stored = SP.blockRecords
        val loaded: MutableMap<String, MutableMap<String, BlockRecord>> = if (stored == null) {
            migrateFromUserOwnedSets()
        } else try {
            json.decodeFromString<Map<String, Map<String, BlockRecord>>>(stored)
                .mapValues { it.value.toMutableMap() }.toMutableMap()
        } catch (e: Exception) {
            e.printStackTrace()
            mutableMapOf()
        }
        cache = loaded
        return loaded
    }

    /**
     * Carries over the flat "owned by the user profile" sets an earlier version kept, so blocks a
     * child already created stay theirs across the upgrade instead of silently becoming the
     * admin's. Those entries were all removable by whoever made them, hence [ReleaseRule.ByOwner].
     */
    private fun migrateFromUserOwnedSets(): MutableMap<String, MutableMap<String, BlockRecord>> {
        val legacy = mapOf(
            BlockKind.Hidden to SP.userOwnedHidden,
            BlockKind.Suspended to SP.userOwnedSuspended,
            BlockKind.UninstallBlocked to SP.userOwnedUninstallBlocked,
            BlockKind.Ucd to SP.userOwnedUcd,
            BlockKind.Mdd to SP.userOwnedMdd,
            BlockKind.UserRestriction to SP.userOwnedRestrictions
        )
        val migrated = mutableMapOf<String, MutableMap<String, BlockRecord>>()
        legacy.forEach { (kind, text) ->
            val keys = text?.split('\n')?.filter { it.isNotEmpty() } ?: emptyList()
            if (keys.isNotEmpty()) {
                migrated[kind.name] = keys.associateWith {
                    BlockRecord(Actor.Child(), ReleaseRule.ByOwner)
                }.toMutableMap()
            }
        }
        SP.userOwnedHidden = null
        SP.userOwnedSuspended = null
        SP.userOwnedUninstallBlocked = null
        SP.userOwnedUcd = null
        SP.userOwnedMdd = null
        SP.userOwnedRestrictions = null
        if (migrated.isNotEmpty()) save(migrated)
        return migrated
    }

    private fun save(value: Map<String, Map<String, BlockRecord>>) {
        SP.blockRecords = json.encodeToString(value)
    }

    fun recordFor(kind: BlockKind, key: String): BlockRecord? = records()[kind.name]?.get(key)

    /** Every key of [kind] that [actor] owns, for showing a profile what is its own. */
    fun ownedBy(actor: Actor, kind: BlockKind): Set<String> =
        records()[kind.name].orEmpty().filterValues { it.owner == actor }.keys

    /** Every record, as kind, key and record, for the screens that list blocks by owner */
    fun all(): List<Triple<BlockKind, String, BlockRecord>> =
        records().flatMap { (kindName, forKind) ->
            val kind = BlockKind.entries.find { it.name == kindName } ?: return@flatMap emptyList()
            forKind.map { (key, record) -> Triple(kind, key, record) }
        }

    /** Every block [owner] holds, with its record */
    fun ownedRecords(owner: Actor): List<Triple<BlockKind, String, BlockRecord>> =
        all().filter { it.third.owner == owner }

    /** Every block [profile] has lifted by permission */
    fun liftedFor(profile: Int): List<Triple<BlockKind, String, BlockRecord>> =
        all().filter { it.third.liftedFor == profile }

    /**
     * Changes who besides the owner may lift a block, or whether its owner may. Only the admin's
     * screens call this; it changes no device state, so it is not a gateway operation.
     */
    fun updateRecord(kind: BlockKind, key: String, change: (BlockRecord) -> BlockRecord) {
        val record = recordFor(kind, key) ?: return
        put(kind, key, change(record))
    }

    /** Drops every mention of [profile], for a profile that is deleted */
    fun forgetProfile(profile: Int) {
        val all = records()
        // Not replaceAll, which is missing before Android 7
        all.values.forEach { forKind ->
            forKind.keys.toList().forEach { key ->
                val record = forKind.getValue(key)
                if (profile in record.allowed) {
                    forKind[key] = record.copy(allowed = record.allowed - profile)
                }
            }
        }
        save(all)
    }

    internal fun put(kind: BlockKind, key: String, record: BlockRecord) {
        val all = records()
        all.getOrPut(kind.name) { mutableMapOf() }[key] = record
        save(all)
    }

    internal fun remove(kind: BlockKind, key: String) {
        val all = records()
        val forKind = all[kind.name] ?: return
        if (forKind.remove(key) == null) return
        if (forKind.isEmpty()) all.remove(kind.name)
        save(all)
    }

    /** Drops every record an automation owns, used when that automation is taken away. */
    fun releaseAutomation(source: String) {
        val all = records()
        var changed = false
        all.values.forEach { forKind ->
            val owner = Actor.Automation(source)
            val gone = forKind.filterValues { it.owner == owner }.keys
            if (gone.isNotEmpty()) {
                gone.forEach { forKind.remove(it) }
                changed = true
            }
        }
        if (changed) {
            all.entries.removeAll { it.value.isEmpty() }
            save(all)
        }
    }

    /**
     * Whether any mode switch carries a blanket metered data policy. Such a policy owns the whole
     * disabled list rather than single entries, which the gateway has to know before it lets a
     * profile edit any of it. Read from storage rather than injected, so a broadcast receiver or
     * a shortcut gets the same answer as the app.
     */
    fun blanketMeteredDataInUse(): Boolean = SP.blanketMeteredDataPolicy

    /** Whether [key] is blocked right now, used to confirm a change really took */
    fun isBlocked(kind: BlockKind, key: String): Boolean = try {
        val dpm = Privilege.DPM
        val dar = Privilege.DAR
        when (kind) {
            BlockKind.Hidden -> dpm.isApplicationHidden(dar, key)
            BlockKind.Suspended -> VERSION.SDK_INT >= 24 && dpm.isPackageSuspended(dar, key)
            BlockKind.UninstallBlocked -> dpm.isUninstallBlocked(dar, key)
            BlockKind.Ucd -> VERSION.SDK_INT >= 30 && key in dpm.getUserControlDisabledPackages(dar)
            BlockKind.Mdd -> VERSION.SDK_INT >= 28 && key in dpm.getMeteredDataDisabledPackages(dar)
            BlockKind.UserRestriction ->
                VERSION.SDK_INT >= 24 && dpm.getUserRestrictions(dar).getBoolean(key)
            // Read the same way the screens read it: whether the state is in force at all, by
            // whichever admin, not only whether this app is the one asking for it
            BlockKind.DeviceState -> when (DeviceState.of(key)) {
                DeviceState.Camera -> dpm.getCameraDisabled(null)
                DeviceState.ScreenCapture -> dpm.getScreenCaptureDisabled(null)
                // Only readable from 34 on, which is why only from there is it owned
                DeviceState.StatusBar -> VERSION.SDK_INT >= 34 && dpm.isStatusBarDisabled
                DeviceState.MasterVolume -> dpm.isMasterVolumeMuted(dar)
                null -> false
            }
        }
    } catch (e: Exception) {
        e.printStackTrace()
        false
    }
}
