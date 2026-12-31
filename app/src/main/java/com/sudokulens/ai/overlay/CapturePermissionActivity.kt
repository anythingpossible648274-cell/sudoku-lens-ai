package com.sudokulens.ai.overlay

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast

/**
 * Transparent helper activity that re-requests MediaProjection permission if the
 * floating overlay is active without a live projection session.
 */
class CapturePermissionActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_CAPTURE && resultCode == RESULT_OK && data != null) {
            val autoSolve = intent.getBooleanExtra(EXTRA_AUTO_SOLVE, true)
            val svcIntent = Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_ATTACH_PROJECTION
                putExtra(OverlayService.EXTRA_RESULT_CODE, resultCode)
                putExtra(OverlayService.EXTRA_RESULT_DATA, data)
                putExtra(OverlayService.EXTRA_AUTO_SOLVE, autoSolve)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svcIntent)
            } else {
                startService(svcIntent)
            }
        } else {
            Toast.makeText(this, "Screen capture permission is needed to read Sudoku on screen.", Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    companion object {
        private const val REQ_CAPTURE = 9001
        const val EXTRA_AUTO_SOLVE = "extra_auto_solve"

        fun createIntent(context: Context, autoSolve: Boolean = true): Intent {
            return Intent(context, CapturePermissionActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                putExtra(EXTRA_AUTO_SOLVE, autoSolve)
            }
        }
    }
}
