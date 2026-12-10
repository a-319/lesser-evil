package lesser.evil

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build.VERSION
import org.lsposed.hiddenapibypass.HiddenApiBypass

class MyApplication : Application() {
    lateinit var myRepo: MyRepository
    override fun onCreate() {
        super.onCreate()
        // An exemption that does not take is otherwise silent, and everything reached by plain
        // reflection over a non-SDK member then fails for no visible reason. "L" begins every
        // class signature, so it is the same request written the other way
        if (VERSION.SDK_INT >= 28 && !HiddenApiBypass.setHiddenApiExemptions("")) {
            HiddenApiBypass.setHiddenApiExemptions("L")
        }
        SP = SharedPrefs(applicationContext)
        val dbHelper = MyDbHelper(this)
        myRepo = MyRepository(dbHelper)
        Privilege.initialize(applicationContext)
        NotificationUtils.createChannels(this)
        ProfileManager.migrate(this)
        // While the process is alive, the screen coming on is the moment a timer that ran out
        // in the dark is noticed - before the device is used, rather than whenever the alarm
        // gets through
        registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                ProfileManager.refresh(context)
            }
        }, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        })
        ProfileManager.refresh(this)
    }
}

lateinit var SP: SharedPrefs
    private set
