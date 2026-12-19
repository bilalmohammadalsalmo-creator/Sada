package app.sadasync

import android.app.Application
import app.sadasync.data.LicenseManager
import app.sadasync.data.Prefs
import app.sadasync.data.SourceRepository
import app.sadasync.study.AppStudy
import app.sadasync.player.PlayerController
import app.sadasync.sync.AutoSyncEngine

class App : Application() {
    lateinit var prefs: Prefs
        private set
    lateinit var sources: SourceRepository
        private set
    lateinit var player: PlayerController
        private set
    lateinit var autoSync: AutoSyncEngine
        private set
    lateinit var study: AppStudy
        private set
    lateinit var subs: app.sadasync.subs.SubsEngine
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        LicenseManager.init(this, prefs)
        sources = SourceRepository(this, prefs)
        player = PlayerController(this, prefs, sources)
        autoSync = AutoSyncEngine(this, player, prefs)
        study = AppStudy(this)
        subs = app.sadasync.subs.SubsEngine(this)
        app.sadasync.control.ReceiverDelayReport.register(this)
        app.sadasync.data.AutoUpdater.start(this)
        app.sadasync.guide.GuideRepository.start()
        app.sadasync.epg.TvGuide.start(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO))
    }

    companion object {
        lateinit var instance: App
            private set
    }
}
