package com.solitare.game.controller

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.solitare.game.MainActivity
import com.solitare.game.R
import com.solitare.game.capture.CapturePermissionActivity
import com.solitare.game.capture.ScreenCaptureHolder
import com.solitare.game.capture.ScreenCaptureService
import com.solitare.game.databinding.ActivityBotSetupBinding
import com.solitare.game.vision.OpenCvInitializer
import com.solitare.game.vision.SyntheticTemplateFactory
import com.solitare.game.vision.TemplateBank
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Setup hub for Solitaire Cash automation. Demo game remains available.
 */
class BotSetupActivity : AppCompatActivity() {

    private lateinit var binding: ActivityBotSetupBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityBotSetupBinding.inflate(layoutInflater)
        setContentView(binding.root)
        OpenCvInitializer.ensureLoaded()

        binding.btnA11y.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        binding.btnOverlayPerm.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            } else {
                Toast.makeText(this, "Overlay already allowed", Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnCapture.setOnClickListener {
            startActivity(CapturePermissionActivity.intent(this))
        }
        binding.btnTemplates.setOnClickListener { reloadTemplates() }
        binding.btnStartOverlay.setOnClickListener { startOverlay() }
        binding.btnOpenDemo.setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        binding.txtSessionLog.text = BotSession.lastStatus
    }

    private fun refreshStatus() {
        setStatus(binding.statusA11y, BotAccessibilityService.isEnabled())
        val overlayOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)
        setStatus(binding.statusOverlay, overlayOk)
        val captureOk = ScreenCaptureHolder.hasPermission() ||
            ScreenCaptureService.frameProvider()?.isReady() == true
        setStatus(binding.statusCapture, captureOk)

        lifecycleScope.launch {
            val ready = withContext(Dispatchers.IO) {
                OpenCvInitializer.ensureLoaded()
                val bank = TemplateBank(applicationContext)
                bank.reload()
                bank.isReady
            }
            setStatus(binding.statusTemplates, ready)
        }
    }

    private fun setStatus(view: android.widget.TextView, ok: Boolean) {
        view.text = if (ok) getString(R.string.setup_status_ready) else getString(R.string.setup_status_missing)
        view.setTextColor(
            ContextCompat.getColor(this, if (ok) R.color.status_on else R.color.status_off)
        )
    }

    private fun reloadTemplates() {
        binding.txtSessionLog.text = "Generating templates…"
        lifecycleScope.launch {
            val count = withContext(Dispatchers.IO) {
                OpenCvInitializer.ensureLoaded()
                SyntheticTemplateFactory(applicationContext).generateAll()
                TemplateBank(applicationContext).reload()
            }
            binding.txtSessionLog.text =
                "Templates: $count (replace with Solitaire Cash crops in filesDir/card_templates for 95%+)"
            refreshStatus()
            Toast.makeText(this@BotSetupActivity, "Templates ready ($count)", Toast.LENGTH_LONG).show()
        }
    }

    private fun startOverlay() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Grant overlay permission first", Toast.LENGTH_SHORT).show()
            return
        }
        if (!BotAccessibilityService.isEnabled()) {
            Toast.makeText(this, "Enable Accessibility service first", Toast.LENGTH_SHORT).show()
        }
        OverlayService.start(this)
        Toast.makeText(
            this,
            "Floating controls shown — open Solitaire Cash, deal, then Start",
            Toast.LENGTH_LONG
        ).show()
        moveTaskToBack(true)
    }
}
