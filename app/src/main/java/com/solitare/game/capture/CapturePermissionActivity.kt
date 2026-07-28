package com.solitare.game.capture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity

class CapturePermissionActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ) {
            if (resultCode == Activity.RESULT_OK && data != null) {
                ScreenCaptureHolder.storePermission(resultCode, data)
                startForegroundService(
                    Intent(this, ScreenCaptureService::class.java).apply {
                        action = ScreenCaptureService.ACTION_START
                        putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
                        putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
                    }
                )
            }
            setResult(resultCode)
        }
        finish()
    }

    companion object {
        private const val REQ = 9911
        fun intent(context: Context): Intent =
            Intent(context, CapturePermissionActivity::class.java)
    }
}

object ScreenCaptureHolder {
    @Volatile
    var resultCode: Int = Activity.RESULT_CANCELED
        private set

    @Volatile
    var resultData: Intent? = null
        private set

    fun storePermission(code: Int, data: Intent) {
        resultCode = code
        resultData = data.clone() as Intent
    }

    fun hasPermission(): Boolean =
        resultCode == Activity.RESULT_OK && resultData != null
}
