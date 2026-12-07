package com.dlsautopilot.capture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import com.dlsautopilot.overlay.AutopilotService

/**
 * Shows the system screen-capture consent dialog and forwards the result to [AutopilotService].
 * Android 14+: the consent token is single-use, so a new consent is requested for every capture session.
 */
class ProjectionRequestActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            @Suppress("DEPRECATION")
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ)
        }
    }

    @Deprecated("Activity result API not needed for a single system dialog")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ) {
            val i = Intent(this, AutopilotService::class.java).setAction(AutopilotService.ACTION_PROJECTION_RESULT)
                .putExtra(AutopilotService.EXTRA_RESULT_CODE, resultCode)
                .putExtra(AutopilotService.EXTRA_AUTO_START, intent.getBooleanExtra(AutopilotService.EXTRA_AUTO_START, false))
            if (resultCode == RESULT_OK && data != null) i.putExtra(AutopilotService.EXTRA_RESULT_DATA, data)
            startService(i)
        }
        finish()
    }

    companion object {
        private const val REQ = 7

        /** [startAgentAfter]: the user pressed START, so begin the agent once capture runs. */
        fun launch(context: Context, startAgentAfter: Boolean) {
            context.startActivity(
                Intent(context, ProjectionRequestActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(AutopilotService.EXTRA_AUTO_START, startAgentAfter)
            )
        }
    }
}
