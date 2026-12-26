package com.flx_apps.digitaldetox.system_integration

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.features.PauseButtonFeature

/**
 * The [PauseTileService] is the tile that is shown in the quick settings. It allows the user to
 * toggle the pause state of the [DetoxDroidAccessibilityService].
 */
class PauseTileService : TileService() {
    /**
     * Called when the user clicks the tile.
     * Will toggle the pause state of the [DetoxDroidAccessibilityService].
     */
    override fun onClick() {
        super.onClick()

        if (DetoxDroidAccessibilityService.instance == null) {
            return
        }

        PauseButtonFeature.togglePause(this)
        updateTile()
    }

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    /**
     * Updates the tile to the current state of the [DetoxDroidAccessibilityService]. It cannot be
     * used while DetoxDroid is stopped or the pause is switched off, and says so instead of taking
     * taps that do nothing. While paused, it says until when.
     * @see DetoxDroidAccessibilityService
     * @see DetoxDroidState
     */
    private fun updateTile() {
        val serviceState = DetoxDroidAccessibilityService.updateState()
        // qsTile is null outside the listening window
        val tile = qsTile ?: return
        tile.state = when {
            serviceState == DetoxDroidState.Inactive -> Tile.STATE_UNAVAILABLE
            !PauseButtonFeature.isActivated -> Tile.STATE_UNAVAILABLE
            serviceState == DetoxDroidState.Paused -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (PauseButtonFeature.isPausing()) {
                getString(R.string.app_brakeTile_until, PauseButtonFeature.endsAtText())
            } else null
        }
        tile.updateTile()
    }
}
