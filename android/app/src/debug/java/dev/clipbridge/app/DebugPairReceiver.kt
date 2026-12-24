package dev.clipbridge.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class DebugPairReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = BridgeService.start(context, intent.getStringExtra("uri"))
}
