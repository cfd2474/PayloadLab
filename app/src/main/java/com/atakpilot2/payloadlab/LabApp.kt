package com.atakpilot2.payloadlab

import android.app.Application
import android.content.Context
import android.util.Log
import dji.v5.common.error.IDJIError
import dji.v5.common.register.DJISDKInitEvent
import dji.v5.manager.SDKManager
import dji.v5.manager.interfaces.SDKManagerCallback

/** Starts the DJI SDK and registers the app; the payload work is in [Lab]. */
class LabApp : Application() {

    override fun attachBaseContext(base: Context?) {
        super.attachBaseContext(base)
        // The DJI SDK's classes ship encrypted: this loads them.
        runCatching { com.cySdkyc.clx.Helper.install(this) }.onFailure { Log.e(TAG, "Helper.install", it) }
    }

    override fun onCreate() {
        super.onCreate()
        // An SDK error with no subscriber left is logged instead of crashing the app.
        io.reactivex.rxjava3.plugins.RxJavaPlugins.setErrorHandler { e -> Log.w(TAG, "rx: $e") }
        if (!BuildConfig.HAS_DJI_KEY) {
            Lab.status("This build has no DJI SDK key: it can't talk to the aircraft.")
            return
        }
        SDKManager.getInstance().init(this, object : SDKManagerCallback {
            override fun onRegisterSuccess() {
                Lab.registered = true
                Lab.note("SDK registered")
                Lab.attachAll()
            }
            override fun onRegisterFailure(error: IDJIError) {
                Lab.note("SDK registration failed: ${error.errorCode()} ${error.description() ?: ""} (needs internet the first time)")
            }
            override fun onProductDisconnect(productId: Int) { Lab.note("aircraft disconnected ($productId)"); Lab.changed() }
            override fun onProductConnect(productId: Int) {
                Lab.note("aircraft connected ($productId)")
                Lab.attachAll()
            }
            override fun onProductChanged(productId: Int) { Lab.note("aircraft changed ($productId)") }
            override fun onInitProcess(event: DJISDKInitEvent, totalProcess: Int) {
                if (event == DJISDKInitEvent.INITIALIZE_COMPLETE) {
                    Lab.note("SDK started; registering")
                    SDKManager.getInstance().registerApp()
                }
            }
            override fun onDatabaseDownloadProgress(current: Long, total: Long) {}
            override fun onRemoteServerStateUpdated(state: dji.open.pilot.client.manager.ServerState) {}
            override fun onRemoteServerCompatibleError(error: IDJIError) {}
        })
    }

    companion object { private const val TAG = "PayloadLab" }
}
