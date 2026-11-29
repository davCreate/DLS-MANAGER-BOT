package com.dlsautopilot

import android.app.Application
import com.dlsautopilot.data.AppDatabase
import com.dlsautopilot.data.CalibrationRepository
import com.dlsautopilot.data.PolicyRepository
import com.dlsautopilot.data.SettingsRepository
import com.dlsautopilot.update.UpdateManager
import com.dlsautopilot.engine.AutopilotEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Manual service locator: one instance of each repository and of the engine per process. */
class DlsAutopilotApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var db: AppDatabase
        private set
    lateinit var settings: SettingsRepository
        private set
    lateinit var calibrations: CalibrationRepository
        private set
    lateinit var policies: PolicyRepository
        private set
    lateinit var engine: AutopilotEngine
        private set
    lateinit var updates: UpdateManager
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        db = AppDatabase.create(this)
        settings = SettingsRepository(this)
        calibrations = CalibrationRepository(db)
        policies = PolicyRepository(db)
        engine = AutopilotEngine(this)
        appScope.launch(Dispatchers.IO) { policies.ensureBaseline() }
        updates = UpdateManager(this)
        if (settings.settings.value.autoCheckUpdates) appScope.launch { updates.checkIfDue() }
    }

    companion object {
        lateinit var instance: DlsAutopilotApp
            private set
    }
}
