// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
// Fox Remote: Diagnose-Bericht – alles Wichtige fuer die Fehlersuche auf einen Blick (Design by Mr.Fox)

package com.metallic.chiaki.common

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.metallic.chiaki.BuildConfig
import com.metallic.chiaki.R
import com.metallic.chiaki.jailbreak.Payloads
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

object FoxDiagnose
{
	private val main = Handler(Looper.getMainLooper())
	private const val LOG_LINES = 40

	/** Erstellt den Bericht im Hintergrund und zeigt ihn mit Teilen/Kopieren an */
	fun show(activity: Activity, onClose: (() -> Unit)? = null)
	{
		Toast.makeText(activity, R.string.diag_collecting, Toast.LENGTH_SHORT).show()
		val context = activity.applicationContext
		Thread {
			val report = try { build(context) } catch(e: Exception) { "Fox Remote Diagnose-Bericht\nFehler beim Erstellen: $e" }
			main.post {
				if(activity.isFinishing || activity.isDestroyed)
					return@post
				val pad = (20 * activity.resources.displayMetrics.density).toInt()
				val text = TextView(activity).apply {
					this.text = report
					setTextIsSelectable(true)
					typeface = Typeface.MONOSPACE
					textSize = 11f
					setPadding(pad, pad / 2, pad, 0)
				}
				MaterialAlertDialogBuilder(activity)
					.setTitle(R.string.diag_title)
					.setView(ScrollView(activity).apply { addView(text) })
					.setPositiveButton(R.string.diag_share) { _, _ -> share(activity, report) }
					.setNeutralButton(R.string.diag_copy) { _, _ -> copy(activity, report) }
					.setNegativeButton(R.string.diag_close, null)
					.setOnDismissListener { onClose?.invoke() }
					.show()
			}
		}.start()
	}

	private fun share(activity: Activity, report: String)
	{
		val send = Intent(Intent.ACTION_SEND)
			.setType("text/plain")
			.putExtra(Intent.EXTRA_SUBJECT, "Fox Remote Diagnose-Bericht")
			.putExtra(Intent.EXTRA_TEXT, report)
		try
		{
			activity.startActivity(Intent.createChooser(send, activity.getString(R.string.diag_share)))
		}
		catch(e: Exception)
		{
			copy(activity, report)
		}
	}

	private fun copy(context: Context, report: String)
	{
		val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		clipboard.setPrimaryClip(ClipData.newPlainText("Fox Remote Diagnose", report))
		Toast.makeText(context, R.string.diag_copied, Toast.LENGTH_SHORT).show()
	}

	/** Private Adressen (Heimnetz, Tailscale) zeigen; alles andere wird ausgeblendet */
	private fun maskHost(host: String): String
	{
		val parts = host.split('.').mapNotNull { it.toIntOrNull() }
		val private = parts.size == 4 && (parts[0] == 10 ||
			(parts[0] == 172 && parts[1] in 16..31) ||
			(parts[0] == 192 && parts[1] == 168) ||
			(parts[0] == 100 && parts[1] in 64..127) ||
			parts[0] == 127)
		return if(private) host else "(Internet-Adresse ausgeblendet)"
	}

	private fun yesNo(b: Boolean) = if(b) "ja" else "nein"

	private fun ping(host: String) = when(FoxNetwork.pingConsole(host, 2000))
	{
		FoxNetwork.PingResult.READY -> "an und bereit"
		FoxNetwork.PingResult.STANDBY -> "Ruhemodus"
		FoxNetwork.PingResult.OFF_OR_UNREACHABLE -> "keine Antwort"
	}

	fun build(context: Context): String
	{
		val sb = StringBuilder()
		fun line(s: String = "") { sb.append(s).append('\n') }
		val prefs = Preferences(context)

		line("Fox Remote Diagnose-Bericht")
		line(SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(Date()))
		line()
		line("== App ==")
		line("Version: ${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})")
		val libDir = context.applicationInfo.nativeLibraryDir?.substringAfterLast('/') ?: "?"
		line("APK-Bibliotheken: $libDir, Handy kann: ${Build.SUPPORTED_ABIS.joinToString()}")
		line()
		line("== Handy ==")
		line("Geraet: ${Build.MANUFACTURER} ${Build.MODEL}")
		line("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
		try
		{
			val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
			val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
			line("Akku: ${bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)} %" +
				(if(Build.VERSION.SDK_INT >= 23 && bm.isCharging) ", laedt" else "") +
				(if(pm.isPowerSaveMode) ", Energiesparmodus an" else ""))
		}
		catch(e: Exception) {}
		line()
		line("== Netz ==")
		try
		{
			val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
			val caps = cm.getNetworkCapabilities(cm.activeNetwork)
			val kinds = ArrayList<String>()
			if(caps == null)
				kinds.add("keine Verbindung")
			else
			{
				if(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) kinds.add("WLAN")
				if(caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) kinds.add("LAN-Kabel")
				if(caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) kinds.add("Mobilfunk")
				if(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) kinds.add("VPN")
			}
			line("Verbindung: ${kinds.joinToString(" + ").ifEmpty { "unbekannt" }}")
			line("VPN aktiv: ${yesNo(FoxNetwork.isVpn(context))}, unterwegs-Qualitaet greift: ${yesNo(FoxNetwork.isAway(context))}")
		}
		catch(e: Exception)
		{
			line("Verbindung: unbekannt")
		}
		try
		{
			val ips = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { nif ->
				nif.inetAddresses.toList().filterIsInstance<Inet4Address>().map { "${nif.name} ${it.hostAddress}" }
			}
			line("Handy-Adressen: ${ips.joinToString().ifEmpty { "keine" }}")
		}
		catch(e: Exception) {}
		line()
		line("== Einstellungen ==")
		line("Qualitaet: ${prefs.quality.value}, ${prefs.resolution.value}, ${prefs.fps.value} fps, " +
			"Bitrate ${prefs.bitrate?.let { "$it kbit/s" } ?: "auto"}, ${prefs.codec.value}")
		line("Unterwegs-Qualitaet: ${yesNo(prefs.autoQuality)}, Akku-Sparmodus: ${yesNo(prefs.batterySaver)}, " +
			"Schnellstart: ${yesNo(prefs.quickStart)}, Neu verbinden: ${yesNo(prefs.autoReconnect)}")
		line("Handy-Tastatur: ${yesNo(prefs.phoneKeyboard)}, Fernbedienung: ${yesNo(prefs.remoteControlEnabled)}, " +
			"Tasten ${prefs.controlsScalePercent} % / ${prefs.controlsAlphaPercent} %, Profil: ${prefs.activeControlsLayout ?: "-"}")
		line()
		line("== Berechtigungen ==")
		fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
		line("Mikrofon: ${yesNo(granted(Manifest.permission.RECORD_AUDIO))}")
		if(Build.VERSION.SDK_INT >= 33)
			line("Benachrichtigungen: ${yesNo(granted(Manifest.permission.POST_NOTIFICATIONS))}")
		if(Build.VERSION.SDK_INT >= 26)
			line("Updates installieren erlaubt: ${yesNo(context.packageManager.canRequestPackageInstalls())}")
		line()
		line("== Konsolen ==")
		val db = getDatabase(context)
		try
		{
			val registered = db.registeredHostDao().getAll().blockingFirst()
			if(registered.isEmpty())
				line("Gekoppelt: keine")
			for(h in registered)
				line("Gekoppelt: ${h.serverNickname ?: "ohne Namen"} (${h.target.name})")
		}
		catch(e: Exception)
		{
			line("Gekoppelt: konnte nicht gelesen werden")
		}
		try
		{
			val manual = db.manualHostDao().getAll().blockingFirst()
			for(h in manual)
				line("Von Hand: ${maskHost(h.host)} – ${ping(h.host)}" + (if(h.registeredHost != null) ", gekoppelt" else ""))
		}
		catch(e: Exception) {}
		line()
		line("== PS5 ohne PSN ==")
		val jb = context.getSharedPreferences("fox_jailbreak", Context.MODE_PRIVATE)
		val jbHost = jb.getString("host", null)
		if(jbHost.isNullOrBlank())
			line("Noch keine PS5-Adresse eingetragen")
		else
		{
			line("PS5: ${maskHost(jbHost)} – ${ping(jbHost)}")
			val loader = jb.getInt("loaderPort", Payloads.DEFAULT_LOADER_PORT)
			val ftp = jb.getInt("ftpPort", Payloads.DEFAULT_FTP_PORT)
			fun port(p: Int) = if(Payloads.isOpen(jbHost, p, 1200)) "offen" else "zu"
			line("Payload-Lader $loader: ${port(loader)}, FTP $ftp: ${port(ftp)}, " +
				"ftpsrv ${Payloads.FTPSRV_PORT}: ${port(Payloads.FTPSRV_PORT)}, websrv ${Payloads.WEBSRV_PORT}: ${port(Payloads.WEBSRV_PORT)}")
		}
		line()
		line("== Letzte Verbindung (Log) ==")
		try
		{
			val log = LogManager(context).files.firstOrNull()
			if(log == null)
				line("Noch kein Log vorhanden")
			else
			{
				line("Datei: ${log.file.name}, ${TimeUnit.MILLISECONDS.toMinutes(System.currentTimeMillis() - log.file.lastModified())} Min alt")
				// Schluessel, Konto-Daten und PINs bleiben draussen
				val secret = Regex("(?i)(key|account|psn|secret|token|pin|auth|regist|nonce|morning|\\bdid\\b)")
				log.file.readLines().takeLast(400).filterNot { secret.containsMatchIn(it) }.takeLast(LOG_LINES).forEach { line(it) }
			}
		}
		catch(e: Exception)
		{
			line("Log konnte nicht gelesen werden")
		}
		return sb.toString().trimEnd()
	}
}
