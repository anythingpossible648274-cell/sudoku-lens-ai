package com.sudokulens.ai.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.sudokulens.ai.R
import com.sudokulens.ai.automation.SudokuAutoFillService
import com.sudokulens.ai.data.AppSettings
import com.sudokulens.ai.databinding.ActivityMainBinding
import com.sudokulens.ai.model.ReaderMode
import com.sudokulens.ai.overlay.OverlayService
import com.sudokulens.ai.vision.GeminiVisionReader
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var settings: AppSettings
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshChecklist() }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            saveFormToSettings()
            val intent = Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_START
                putExtra(OverlayService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(OverlayService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, intent)
            Toast.makeText(
                this,
                "Floating overlay started! Open any Sudoku app and tap Solve.",
                Toast.LENGTH_LONG
            ).show()
            binding.root.postDelayed({ refreshChecklist() }, 300L)
        } else {
            Toast.makeText(this, "Screen capture permission cancelled.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        settings = AppSettings(this)
        bindForm()
        setupListeners()
        refreshChecklist()
    }

    override fun onResume() {
        super.onResume()
        refreshChecklist()
    }

    private fun bindForm() {
        val modes = ReaderMode.entries
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            modes.map { it.label }
        )
        binding.spinnerMode.adapter = adapter
        binding.spinnerMode.setSelection(modes.indexOf(settings.readerMode).coerceAtLeast(0))

        binding.etGeminiKey.setText(settings.geminiApiKey)
        binding.etGeminiModel.setText(settings.geminiModel)
        binding.etCustomUrl.setText(settings.customEndpointUrl)
        binding.etCustomKey.setText(settings.customApiKey)
        binding.etRemoteConfigUrl.setText(settings.remoteConfigUrl)

        when (settings.accentColorIndex) {
            1 -> binding.rbEmerald.isChecked = true
            2 -> binding.rbAmber.isChecked = true
            else -> binding.rbCyan.isChecked = true
        }
        binding.cbShowBadges.isChecked = settings.showBadges

        val progress = ((settings.fontScale - 0.7f) * 100f).roundToInt().coerceIn(0, 55)
        binding.sbFontScale.progress = progress
        binding.tvFontScaleLabel.text = "Number size: ${(settings.fontScale * 100).roundToInt()}%"

        when {
            settings.autoFillDelayMs <= 110 -> binding.rbSpeedFast.isChecked = true
            settings.autoFillDelayMs >= 220 -> binding.rbSpeedSafe.isChecked = true
            else -> binding.rbSpeedNormal.isChecked = true
        }
    }

    private fun setupListeners() {
        binding.cardDevInfo.setOnClickListener {
            try {
                startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://www.instagram.com/NaahNotMeDude/"))
                )
            } catch (_: Exception) {
                Toast.makeText(this, "Instagram: @NaahNotMeDude", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnGrantOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } else {
                Toast.makeText(this, "Overlay permission already granted!", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnGrantNotif.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    Toast.makeText(this, "Notifications already allowed!", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "Not required on this Android version.", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnGrantAccess.setOnClickListener {
            if (SudokuAutoFillService.isEnabled(this)) {
                Toast.makeText(this, "Auto-Fill Accessibility service is already enabled!", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(
                    this,
                    "Enable 'Sudoku Lens AI Auto-Fill' in Accessibility settings",
                    Toast.LENGTH_LONG
                ).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        binding.btnStartOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "First tap 'Allow' for Display Over Other Apps.", Toast.LENGTH_LONG).show()
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
                return@setOnClickListener
            }
            saveFormToSettings()
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
        }

        binding.btnStopOverlay.setOnClickListener {
            startService(Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_STOP
            })
            binding.root.postDelayed({ refreshChecklist() }, 250L)
        }

        binding.btnPractice.setOnClickListener {
            startActivity(Intent(this, PracticeActivity::class.java))
        }

        binding.spinnerMode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                settings.readerMode = ReaderMode.entries[position]
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        binding.rgColor.setOnCheckedChangeListener { _, checkedId ->
            settings.accentColorIndex = when (checkedId) {
                R.id.rbEmerald -> 1
                R.id.rbAmber -> 2
                else -> 0
            }
            notifyStyleChanged()
        }

        binding.cbShowBadges.setOnCheckedChangeListener { _, isChecked ->
            settings.showBadges = isChecked
            notifyStyleChanged()
        }

        binding.sbFontScale.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val scale = 0.7f + progress / 100f
                settings.fontScale = scale
                binding.tvFontScaleLabel.text = "Number size: ${(scale * 100).roundToInt()}%"
                notifyStyleChanged()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.rgFillSpeed.setOnCheckedChangeListener { _, checkedId ->
            settings.autoFillDelayMs = when (checkedId) {
                R.id.rbSpeedFast -> 90
                R.id.rbSpeedSafe -> 260
                else -> 150
            }
        }

        binding.btnSaveSettings.setOnClickListener {
            saveFormToSettings()
            notifyStyleChanged()
            Toast.makeText(this, "Settings saved!", Toast.LENGTH_SHORT).show()
        }

        binding.btnTestAi.setOnClickListener {
            saveFormToSettings()
            binding.tvAiStatus.visibility = View.VISIBLE
            binding.tvAiStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_cyan))
            binding.tvAiStatus.text = "Testing Gemini API connection…"
            ioExecutor.execute {
                val res = GeminiVisionReader.testGeminiConnection(settings)
                runOnUiThread {
                    binding.etGeminiModel.setText(settings.geminiModel)
                    if (res.isSuccess) {
                        binding.tvAiStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_emerald))
                        binding.tvAiStatus.text = "✓ ${res.getOrThrow()}"
                    } else {
                        binding.tvAiStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_rose))
                        binding.tvAiStatus.text = "✕ ${res.exceptionOrNull()?.message}"
                    }
                }
            }
        }

        binding.btnSyncConfig.setOnClickListener {
            saveFormToSettings()
            Toast.makeText(this, "Syncing remote config…", Toast.LENGTH_SHORT).show()
            ioExecutor.execute {
                val res = settings.refreshRemoteConfig()
                runOnUiThread {
                    if (res.isSuccess) {
                        bindForm()
                        Toast.makeText(this, res.getOrThrow(), Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(
                            this,
                            "Sync failed: ${res.exceptionOrNull()?.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    private fun saveFormToSettings() {
        settings.geminiApiKey = binding.etGeminiKey.text.toString()
        settings.geminiModel = binding.etGeminiModel.text.toString()
        settings.customEndpointUrl = binding.etCustomUrl.text.toString()
        settings.customApiKey = binding.etCustomKey.text.toString()
        settings.remoteConfigUrl = binding.etRemoteConfigUrl.text.toString()
    }

    private fun notifyStyleChanged() {
        if (OverlayService.isRunning) {
            startService(Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_REFRESH_STYLE
            })
        }
    }

    private fun refreshChecklist() {
        val overlayOk = Settings.canDrawOverlays(this)
        binding.tvOverlayPermStatus.text = if (overlayOk) "✓ Display Over Other Apps" else "Display Over Other Apps"
        binding.tvOverlayPermStatus.setTextColor(
            ContextCompat.getColor(this, if (overlayOk) R.color.accent_emerald else R.color.text_primary)
        )
        binding.btnGrantOverlay.text = if (overlayOk) "Done" else "Allow"

        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        binding.tvNotifPermStatus.text = if (notifOk) "✓ Notification Permission" else "Notification Permission"
        binding.tvNotifPermStatus.setTextColor(
            ContextCompat.getColor(this, if (notifOk) R.color.accent_emerald else R.color.text_primary)
        )
        binding.btnGrantNotif.text = if (notifOk) "Done" else "Allow"

        val accessOk = SudokuAutoFillService.isEnabled(this)
        binding.tvAccessPermStatus.text = if (accessOk) {
            "✓ Auto-Fill Permission (Accessibility)"
        } else {
            "Auto-Fill Permission (Accessibility)"
        }
        binding.tvAccessPermStatus.setTextColor(
            ContextCompat.getColor(this, if (accessOk) R.color.accent_emerald else R.color.text_primary)
        )
        binding.btnGrantAccess.text = if (accessOk) "Done" else "Allow"

        if (OverlayService.isRunning) {
            binding.tvServiceState.text = "● Floating Overlay is ACTIVE"
            binding.tvServiceState.setTextColor(ContextCompat.getColor(this, R.color.accent_emerald))
            binding.btnStartOverlay.text = "Restart Floating Overlay"
        } else {
            binding.tvServiceState.text = "● Overlay stopped — ready to launch"
            binding.tvServiceState.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            binding.btnStartOverlay.text = "Start Floating Overlay"
        }
    }

    override fun onDestroy() {
        ioExecutor.shutdownNow()
        super.onDestroy()
    }
}
