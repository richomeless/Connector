package com.richomeless.connector

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast

class PullTileService : TileService() {

    override fun onStartListening() {
        qsTile?.apply { state = Tile.STATE_INACTIVE; updateTile() }
    }

    override fun onClick() {
        if (!Bridge.ready()) {
            Toast.makeText(this, "Open Connector and grant Shizuku access first", Toast.LENGTH_LONG).show()
            return
        }
        qsTile?.apply { state = Tile.STATE_ACTIVE; updateTile() }
        val app = applicationContext
        Thread {
            val r = try { Bridge.pull(app) } catch (e: Throwable) {
                Bridge.Result(false, e.message ?: "error")
            }
            Haptics.done(app, r.ok)
            android.os.Handler(app.mainLooper).post {
                Toast.makeText(
                    app,
                    if (r.ok) "Pulled: ${r.message}" else r.message,
                    Toast.LENGTH_LONG
                ).show()
                qsTile?.apply { state = Tile.STATE_INACTIVE; updateTile() }
            }
        }.start()
    }
}
