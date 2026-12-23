package com.livetranslator.app

import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Invisible screen that starts captions, asking for permission first when capturing other apps.
 *
 * The microphone also goes through here: from Android 11 a service may only start using it while
 * the app has a screen in front, which is not the case for a tap on the floating window.
 */
class CaptureConsentActivity : ComponentActivity() {
    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            CaptionService.startInternal(this, data)
        } else {
            Toast.makeText(this, R.string.capture_denied, Toast.LENGTH_LONG).show()
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null || intent.getBooleanExtra(EXTRA_MICROPHONE, false)) return
        val manager = getSystemService(MediaProjectionManager::class.java)
        consent.launch(
            // Without this, Android 14 lets the user share a single app that may not be the stream.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                manager.createScreenCaptureIntent()
            },
        )
    }

    override fun onPostResume() {
        super.onPostResume()
        if (intent.getBooleanExtra(EXTRA_MICROPHONE, false) && !isFinishing) {
            CaptionService.startMicrophone(this)
            finish()
        }
    }

    companion object {
        private const val EXTRA_MICROPHONE = "microphone"

        fun intent(context: Context, microphone: Boolean): Intent =
            Intent(context, CaptureConsentActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_MICROPHONE, microphone)
    }
}
