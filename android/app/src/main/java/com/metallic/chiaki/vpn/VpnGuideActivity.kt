// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
// Fox Remote: unterwegs spielen ohne PSN, per VPN ins Heimnetz (Design by Mr.Fox)

package com.metallic.chiaki.vpn

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.google.android.material.chip.Chip
import com.metallic.chiaki.R
import com.metallic.chiaki.common.FoxNetwork
import com.metallic.chiaki.common.ext.fitSystemBars
import com.metallic.chiaki.databinding.ActivityVpnGuideBinding
import com.metallic.chiaki.manualconsole.EditManualConsoleActivity

class VpnGuideActivity: AppCompatActivity()
{
	companion object
	{
		/** ArrayList<String>: IPs der PS5, die gerade im Heimnetz gefunden werden */
		const val EXTRA_HOSTS = "vpn_hosts"

		private const val PREFS = "fox_vpn"
		private const val WIREGUARD = "com.wireguard.android"
		private const val TAILSCALE = "com.tailscale.ipn"

		fun intent(context: Context, hosts: List<String> = emptyList()) =
			Intent(context, VpnGuideActivity::class.java).also {
				if(hosts.isNotEmpty())
					it.putStringArrayListExtra(EXTRA_HOSTS, ArrayList(hosts))
			}
	}

	private lateinit var binding: ActivityVpnGuideBinding

	override fun onCreate(savedInstanceState: Bundle?)
	{
		super.onCreate(savedInstanceState)
		binding = ActivityVpnGuideBinding.inflate(layoutInflater)
		setContentView(binding.root)
		binding.root.fitSystemBars(keyboard = true)

		val hosts = intent.getStringArrayListExtra(EXTRA_HOSTS).orEmpty().filter { it.isNotBlank() }.distinct()
		// Zuletzt benutzte IP, sonst die aus „PS5 ohne PSN“, sonst die erste gefundene PS5
		val saved = getSharedPreferences(PREFS, MODE_PRIVATE).getString("host", null)
			?: getSharedPreferences("fox_jailbreak", MODE_PRIVATE).getString("host", null)
		binding.hostEditText.setText(saved?.takeIf { it.isNotBlank() } ?: hosts.firstOrNull() ?: "")

		for(h in hosts)
		{
			binding.hostChipGroup.addView(Chip(this).also { chip ->
				chip.text = h
				chip.setChipIconResource(R.drawable.ic_console_simple)
				chip.setOnClickListener { binding.hostEditText.setText(h) }
			})
		}
		binding.hostChipGroup.isVisible = hosts.isNotEmpty()

		binding.wireguardButton.setOnClickListener { openApp(WIREGUARD) }
		binding.tailscaleButton.setOnClickListener { openApp(TAILSCALE) }
		binding.addConsoleButton.setOnClickListener { addConsole() }
		binding.testButton.setOnClickListener { testConnection() }
	}

	/** Fox Remote: fragt die PS5 unter der eingegebenen IP, ob sie an, im Ruhemodus oder weg ist */
	private fun testConnection()
	{
		val host = binding.hostEditText.text.toString().trim()
		if(host.isEmpty() || host.contains(' '))
		{
			binding.hostTextInputLayout.error = getString(R.string.jb_host_invalid)
			return
		}
		binding.hostTextInputLayout.error = null
		binding.testButton.isEnabled = false
		binding.testResultTextView.visibility = android.view.View.VISIBLE
		binding.testResultTextView.setTextColor(getColor(R.color.md_on_surface_variant))
		binding.testResultTextView.setText(R.string.vpn_test_running)
		val vpn = FoxNetwork.isVpn(this)
		Thread {
			val result = FoxNetwork.pingConsole(host)
			runOnUiThread {
				if(isFinishing)
					return@runOnUiThread
				binding.testButton.isEnabled = true
				val (text, color) = when(result)
				{
					FoxNetwork.PingResult.READY -> getString(R.string.vpn_test_ready) to 0xFF4CAF50.toInt()
					FoxNetwork.PingResult.STANDBY -> getString(R.string.vpn_test_standby) to 0xFFFFB300.toInt()
					FoxNetwork.PingResult.OFF_OR_UNREACHABLE -> getString(
						if(vpn) R.string.vpn_test_unreachable_vpn else R.string.vpn_test_unreachable) to 0xFFE57373.toInt()
				}
				binding.testResultTextView.text = text
				binding.testResultTextView.setTextColor(color)
			}
		}.start()
	}

	/** Oeffnet die VPN-App, oder ihre Seite im Play Store, wenn sie nicht installiert ist */
	private fun openApp(pkg: String)
	{
		packageManager.getLaunchIntentForPackage(pkg)?.let {
			startActivity(it)
			return
		}
		Toast.makeText(this, R.string.vpn_app_missing, Toast.LENGTH_SHORT).show()
		try
		{
			startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")))
		}
		catch(e: ActivityNotFoundException)
		{
			try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg"))) }
			catch(e: ActivityNotFoundException) {}
		}
	}

	/** Legt die PS5 mit ihrer Heim-IP fest an; dort waehlt man noch die gekoppelte Konsole dazu */
	private fun addConsole()
	{
		val host = binding.hostEditText.text.toString().trim()
		if(host.isEmpty() || host.contains(' '))
		{
			binding.hostTextInputLayout.error = getString(R.string.jb_host_invalid)
			return
		}
		binding.hostTextInputLayout.error = null
		getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("host", host).apply()
		Toast.makeText(this, R.string.vpn_pick_registered, Toast.LENGTH_LONG).show()
		startActivity(Intent(this, EditManualConsoleActivity::class.java)
			.putExtra(EditManualConsoleActivity.EXTRA_HOST, host))
	}
}
