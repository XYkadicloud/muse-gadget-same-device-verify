package ai.muse.gadgetverify

import android.app.Application

class VerifyApp : Application() {
    companion object {
        lateinit var app: Application
            private set
    }

    override fun onCreate() {
        super.onCreate()
        app = this
        BluetoothName.giveBack()
    }
}
