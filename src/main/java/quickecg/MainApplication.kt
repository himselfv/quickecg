package quickecg

import android.app.Application
import quickecg.ble.BleManager
import quickecg.data.SettingsRepository

/**
 * Thin Application class. Wires up top-level singletons.
 * No DI framework -- app is small enough to wire manually.
 */
class MainApplication : Application() {

    val settingsRepository: SettingsRepository by lazy { SettingsRepository(this) }
    val bleManager: BleManager by lazy { BleManager(this) }

    override fun onCreate() {
        super.onCreate()
    }
}
