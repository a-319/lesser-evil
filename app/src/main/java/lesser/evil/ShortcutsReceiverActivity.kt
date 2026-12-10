package lesser.evil

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.compose.material3.ExperimentalMaterial3Api
import lesser.evil.dpm.UserOperationType
import lesser.evil.dpm.doUserOperationWithContext

class ShortcutsReceiverActivity : Activity() {
    /**
     * Who a shortcut acts as: the profile that pinned it. A child profile needs no password to
     * enter, so a shortcut acting as one grants nothing that opening the app would not, and it
     * does the same thing the same button does inside the app. A shortcut the admin pinned is a
     * different matter - it sits on the launcher with no password in front of it, so while a
     * password is set it is not trusted with admin rights and acts as a plain shortcut instead.
     */
    private fun shortcutActor(): Actor {
        if (SP.lockPasswordHash.isNullOrEmpty()) return Actor.Admin
        val profile = intent.getIntExtra("profile", ShortcutUtils.ADMIN_PROFILE)
        // A profile's shortcut acts as that profile only while it is the active one; otherwise
        // its blocks would be left on with nobody's profile to take them off again
        return if (profile >= 0 && ProfileManager.active()?.id == profile) Actor.Child(profile)
        else Actor.Automation.Shortcut
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val action = intent.action?.removePrefix("lesser.evil.action.")
            val key = SP.shortcutKey
            val requestKey = intent?.getStringExtra("key")
            if (action != null && key != null && requestKey == key) {
                var success = true
                when (action) {
                    "LOCK" -> Privilege.DPM.lockNow()
                    // The camera and the volume are owned like any other block, so a tap here is
                    // the same operation as the switch in the app and is turned down the same way
                    "DISABLE_CAMERA" -> {
                        val state = Privilege.DPM.getCameraDisabled(null)
                        success = PolicyGateway.setBlock(
                            shortcutActor(), BlockKind.DeviceState, DeviceState.Camera.key, !state
                        ) == null
                        if (success) {
                            ShortcutUtils.setShortcut(this, MyShortcut.DisableCamera, state)
                        }
                    }
                    "MUTE" -> {
                        val state = Privilege.DPM.isMasterVolumeMuted(Privilege.DAR)
                        success = PolicyGateway.setBlock(
                            shortcutActor(), BlockKind.DeviceState,
                            DeviceState.MasterVolume.key, !state
                        ) == null
                        if (success) ShortcutUtils.setShortcut(this, MyShortcut.Mute, state)
                    }
                    "USER_RESTRICTION" -> {
                        val state = intent?.getBooleanExtra("state", false)
                        val id = intent?.getStringExtra("restriction")
                        if (state == null || id == null) return
                        success = PolicyGateway.setBlock(
                            shortcutActor(), BlockKind.UserRestriction, id, state
                        ) == null
                        if (success) {
                            ShortcutUtils.updateUserRestrictionShortcut(this, id, !state, false)
                        }
                    }
                    "USER_OPERATION" -> {
                        val typeName = intent.getStringExtra("operation") ?: return
                        val type = UserOperationType.valueOf(typeName)
                        val serial = intent.getIntExtra("serial", -1)
                        if (serial == -1) return
                        doUserOperationWithContext(this, type, serial, false)
                    }
                    "POLICY_TOGGLE" -> {
                        val id = intent.getIntExtra("id", -1)
                        val repo = (applicationContext as MyApplication).myRepo
                        val toggle = if (id == -1) null else repo.getPolicyToggle(id)
                        // The same rule the app applies to this actor: a profile other than the
                        // admin may only flip a switch marked available to it. A switch targeting
                        // an app lock task mode has lifted is refused either way, since the
                        // restoration at the end of the session would undo the flip anyway
                        val actor = shortcutActor()
                        success = if (toggle == null ||
                            (actor !is Actor.Admin && !toggle.userAllowed) ||
                            PolicyToggleManager.touchesLockTaskLift(toggle.policies)) {
                            false
                        } else {
                            var persisted = toggle.enabled
                            val applied = if (!toggle.enabled) {
                                // Store the snapshot before applying, so even a partly applied
                                // switch can be undone
                                repo.setPolicyToggleEnabled(
                                    id, true, PolicyToggleManager.captureBackup(toggle.policies)
                                )
                                persisted = true
                                PolicyToggleManager.apply(this, toggle.policies, true, id = id)
                            } else {
                                // Give up the snapshot only once everything was restored
                                val restored = PolicyToggleManager.apply(
                                    this, toggle.policies, false, toggle.backup, id
                                )
                                if (restored) {
                                    repo.setPolicyToggleEnabled(id, false, "")
                                    persisted = false
                                }
                                restored
                            }
                            ShortcutUtils.updatePolicyToggleShortcut(this, id, toggle.name, persisted)
                            applied
                        }
                    }
                    // Turning a profile on only adds restrictions, so a shortcut may always do
                    // it. If another profile is on, switching is ending that one, which its own
                    // rule decides; if this one is already on, the app opens on it instead, where
                    // time can be added or the profile ended
                    "PROFILE" -> {
                        val id = intent.getIntExtra("profile", -1)
                        val minutes = intent.getIntExtra("minutes", 0).takeIf { it > 0 }
                        val endAction = EndAction.entries.find {
                            it.name == intent.getStringExtra("end_action")
                        } ?: EndAction.NoProfile
                        val name = ProfileManager.profile(id)?.name
                        if (ProfileManager.active()?.id == id) {
                            startActivity(Intent(this, MainActivity::class.java)
                                .putExtra(ProfileNotifications.EXTRA_SHOW_STATUS, true)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            Log.d(TAG, "Received intent: $action")
                            return
                        }
                        val result = ProfileManager.activate(
                            this, id, minutes, endAction, ActivationSource.Shortcut, Proof.None
                        )
                        success = result == ProfileManager.Result.Done
                        if (success && name != null) {
                            popToast(
                                if (minutes == null) getString(R.string.profile_turned_on, name)
                                else getString(R.string.profile_turned_on_for, name, minutes)
                            )
                            Log.d(TAG, "Received intent: $action")
                            return
                        }
                        if (result is ProfileManager.Result.NotAllowed) {
                            popToast(R.string.profile_switch_not_allowed)
                            Log.d(TAG, "Received intent: $action")
                            return
                        }
                    }
                    "LOCK_TASK_PROFILE" -> {
                        success = if (Build.VERSION.SDK_INT >= 28) {
                            val id = intent.getIntExtra("profile", -1)
                            val profile = LockTaskUtils.getProfiles().find { it.id == id }
                            profile != null && LockTaskUtils.startProfile(this, profile)
                        } else false
                    }
                }
                Log.d(TAG, "Received intent: $action")
                showOperationResultToast(success)
            } else {
                showOperationResultToast(false)
            }
        } catch(e: Exception) {
            e.printStackTrace()
        } finally {
            finish()
        }
    }
    companion object {
        private const val TAG = "ShortcutsReceiver"
    }
}
