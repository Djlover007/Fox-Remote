// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
// Fox Remote: gejailbreakte PS5 ohne PSN koppeln (Design by Mr.Fox)

package com.metallic.chiaki.jailbreak

import android.content.Context
import android.content.Intent
import android.widget.Toast
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.metallic.chiaki.R
import com.metallic.chiaki.common.ext.fitSystemBars
import com.metallic.chiaki.databinding.ActivityJailbreakBinding
import com.metallic.chiaki.lib.RegistInfo
import com.metallic.chiaki.lib.Target
import com.metallic.chiaki.regist.RegistActivity
import com.metallic.chiaki.regist.RegistExecuteActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class JailbreakActivity: AppCompatActivity()
{
	companion object
	{
		/** String: IP der PS5, zum Vorausfuellen */
		const val EXTRA_HOST = "jailbreak_host"
		/** ArrayList<String>: IPs der gefundenen PS5 im Netzwerk, als Auswahl */
		const val EXTRA_HOSTS = "jailbreak_hosts"

		private const val PREFS = "fox_jailbreak"
		private const val REQUEST_REGIST = 1
		/** Fox Remote: the Fox PS5 app (FTP and payloads) */
		private const val FOX_PS5_PACKAGE = "de.foxps5.app"
		/** So lange wartet Fox Remote auf Code und Konto-ID von rp-get-pin */
		private const val PIN_WAIT_MS = 25000L
		/** rp-get-pin wartet 120 s auf das Koppeln, danach kommt sein Ergebnis */
		private const val PAYLOAD_RUN_MS = 150000L
		private const val MAX_LOG_LINES = 200

		private val PIN_REGEX = Regex("""Pin\s*code\s*:\s*(\d{4})\s*(\d{4})""", RegexOption.IGNORE_CASE)
		private val ACCOUNT_REGEX = Regex("""Account\s*ID\s*:\s*([A-Za-z0-9+/=]{8,})""", RegexOption.IGNORE_CASE)

		fun intent(context: Context, host: String?, hosts: List<String> = emptyList()) =
			Intent(context, JailbreakActivity::class.java).also {
				if(!host.isNullOrBlank())
					it.putExtra(EXTRA_HOST, host)
				if(hosts.isNotEmpty())
					it.putStringArrayListExtra(EXTRA_HOSTS, ArrayList(hosts))
			}
	}

	private class Ps5(val host: String, val loaderPort: Int, val ftpPort: Int)

	private lateinit var binding: ActivityJailbreakBinding
	private val main = Handler(Looper.getMainLooper())
	private val logLines = ArrayDeque<String>()
	private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.GERMANY)
	private var busy = false
	/** Laeuft gerade ein rp-get-pin; gesetzt = aufhoeren zu lesen */
	private var pinSession: AtomicBoolean? = null
	private var registStarted = false

	override fun onCreate(savedInstanceState: Bundle?)
	{
		super.onCreate(savedInstanceState)
		binding = ActivityJailbreakBinding.inflate(layoutInflater)
		setContentView(binding.root)
		binding.root.fitSystemBars(keyboard = true)

		val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
		val host = intent.getStringExtra(EXTRA_HOST)?.takeIf { it.isNotBlank() && it != "255.255.255.255" }
			?: prefs.getString("host", "")
		binding.hostEditText.setText(host)
		binding.loaderPortEditText.setText(prefs.getInt("loaderPort", Payloads.DEFAULT_LOADER_PORT).toString())
		binding.ftpPortEditText.setText(prefs.getInt("ftpPort", Payloads.DEFAULT_FTP_PORT).toString())

		val hosts = intent.getStringArrayListExtra(EXTRA_HOSTS).orEmpty().filter { it.isNotBlank() }.distinct()
		for(h in hosts)
		{
			binding.hostChipGroup.addView(Chip(this).also { chip ->
				chip.text = h
				chip.setChipIconResource(R.drawable.ic_console_simple)
				chip.setOnClickListener { binding.hostEditText.setText(h) }
			})
		}
		binding.hostChipGroup.isVisible = hosts.isNotEmpty()

		binding.offactButton.setOnClickListener { startHomebrew(Payloads.OFFACT, "OffAct", R.string.jb_offact_started_title, R.string.jb_offact_started) }
		binding.linkDevButton.setOnClickListener { startHomebrew(Payloads.LINKDEV, "LinkDev", R.string.jb_linkdev_started_title, R.string.jb_linkdev_started) }
		binding.pinButton.setOnClickListener { getPinAndPair() }
		binding.manualButton.setOnClickListener { openManualRegist(null, null) }
		binding.foxPs5Button.setOnClickListener { openFoxPs5() }
		binding.statusButton.setOnClickListener { checkStatus() }
		for(v in listOf(binding.statusLoaderTextView, binding.statusFtpTextView, binding.statusWebsrvTextView))
			setStatus(v, null)
	}

	override fun onResume()
	{
		super.onResume()
		// Gleich beim Oeffnen nachsehen, wenn schon eine IP da ist
		if(binding.hostEditText.text.toString().trim().isNotEmpty())
			checkStatus()
	}

	/** null = unbekannt/pruefe, true = laeuft, false = laeuft nicht; [onStart] = rot und antippbar */
	private fun setStatus(view: android.widget.TextView, ok: Boolean?, detail: String? = null, onStart: (() -> Unit)? = null)
	{
		val label = view.tag as? String ?: view.text.toString().also { view.tag = it }
		if(ok == false && onStart != null)
		{
			view.setOnClickListener { onStart() }
			view.isClickable = true
		}
		else
		{
			view.setOnClickListener(null)
			view.isClickable = false
		}
		val (dot, color) = when(ok)
		{
			true -> "●" to 0xFF4CAF50.toInt()
			false -> "●" to 0xFFE57373.toInt()
			null -> "○" to getColor(R.color.md_on_surface_variant)
		}
		val start = if(ok == false && onStart != null) " – " + getString(R.string.jb_status_tap_to_start) else ""
		val text = android.text.SpannableString("$dot  $label" + (detail?.let { " ($it)" } ?: "") + start)
		text.setSpan(android.text.style.ForegroundColorSpan(color), 0, 1, 0)
		view.text = text
	}

	/** Fox Remote: startet ftpsrv oder websrv auf der PS5 und prueft danach den Status neu */
	private fun startService(ftp: Boolean) = runTask { ps5 ->
		if(ftp)
		{
			val port = Payloads.ensureFtp(this, ps5.host, ps5.loaderPort, ps5.ftpPort, this::log)
			main.post { binding.ftpPortEditText.setText(port.toString()) }
		}
		else
			Payloads.ensureWebsrv(this, ps5.host, ps5.loaderPort, this::log)
		main.post { checkStatus() }
	}

	/** Fox Remote: Status-Ampel – Payload-Loader, FTP und websrv auf der PS5 */
	private fun checkStatus()
	{
		val host = binding.hostEditText.text.toString().trim()
		if(host.isEmpty() || host.contains(' '))
			return
		val loaderPort = binding.loaderPortEditText.text.toString().toIntOrNull() ?: Payloads.DEFAULT_LOADER_PORT
		val ftpPort = binding.ftpPortEditText.text.toString().toIntOrNull() ?: Payloads.DEFAULT_FTP_PORT
		binding.statusButton.isEnabled = false
		for(v in listOf(binding.statusLoaderTextView, binding.statusFtpTextView, binding.statusWebsrvTextView))
			setStatus(v, null)
		Thread {
			val loader = (listOf(loaderPort) + Payloads.LOADER_PORTS).distinct().firstOrNull { Payloads.isOpen(host, it, 1500) }
			val ftp = (listOf(ftpPort, 1337, 2121)).distinct().firstOrNull { Payloads.isOpen(host, it, 1500) }
			val websrv = Payloads.httpStatus(host, Payloads.WEBSRV_PORT, "/version", 1500) == 200
			runOnUiThread {
				if(isFinishing)
					return@runOnUiThread
				binding.statusButton.isEnabled = true
				setStatus(binding.statusLoaderTextView, loader != null, loader?.let { "Port $it" })
				// Laeuft der Loader, kann Fox Remote fehlende Dienste per Antippen starten
				setStatus(binding.statusFtpTextView, ftp != null, ftp?.let { "Port $it" },
					if(loader != null) ({ startService(ftp = true) }) else null)
				setStatus(binding.statusWebsrvTextView, websrv, if(websrv) "Port ${Payloads.WEBSRV_PORT}" else null,
					if(loader != null) ({ startService(ftp = false) }) else null)
			}
		}.start()
	}

	/** Fox Remote: opens the Fox PS5 app (FTP and payloads), or its page if it isn't installed */
	private fun openFoxPs5()
	{
		val launch = packageManager.getLaunchIntentForPackage(FOX_PS5_PACKAGE)
		if(launch != null)
			startActivity(launch)
		else
		{
			Toast.makeText(this, R.string.jb_fox_ps5_missing, Toast.LENGTH_LONG).show()
			try
			{
				startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/Djlover007/Fox-PS5/releases/latest")))
			}
			catch(e: Exception) {}
		}
	}

	override fun onDestroy()
	{
		pinSession?.set(true)
		super.onDestroy()
	}

	/** Liest IP und Ports, merkt sie sich fuers naechste Mal */
	private fun readPs5(): Ps5?
	{
		val host = binding.hostEditText.text.toString().trim()
		if(host.isEmpty() || host.contains(' ') || host == "255.255.255.255")
		{
			binding.hostTextInputLayout.error = getString(R.string.jb_host_invalid)
			binding.hostEditText.requestFocus()
			return null
		}
		binding.hostTextInputLayout.error = null
		val loaderPort = binding.loaderPortEditText.text.toString().toIntOrNull()?.takeIf { it in 1..65535 } ?: Payloads.DEFAULT_LOADER_PORT
		val ftpPort = binding.ftpPortEditText.text.toString().toIntOrNull()?.takeIf { it in 1..65535 } ?: Payloads.DEFAULT_FTP_PORT
		getSharedPreferences(PREFS, MODE_PRIVATE).edit()
			.putString("host", host)
			.putInt("loaderPort", loaderPort)
			.putInt("ftpPort", ftpPort)
			.apply()
		return Ps5(host, loaderPort, ftpPort)
	}

	private fun log(text: String)
	{
		val line = timeFormat.format(Date()) + "  " + text
		main.post {
			logLines.addLast(line)
			while(logLines.size > MAX_LOG_LINES)
				logLines.removeFirst()
			binding.logCard.visibility = View.VISIBLE
			binding.logTextView.text = logLines.joinToString("\n")
		}
	}

	private fun setBusy(value: Boolean)
	{
		busy = value
		binding.progressIndicator.isVisible = value
		if(value)
			binding.logCard.visibility = View.VISIBLE
		for(b in listOf(binding.offactButton, binding.linkDevButton, binding.pinButton, binding.manualButton))
			b.isEnabled = !value
	}

	/** Fuehrt [task] im Hintergrund aus; Fehler kommen ins Protokoll und als Hinweis */
	private fun runTask(task: (Ps5) -> Unit)
	{
		if(busy)
			return
		val ps5 = readPs5() ?: return
		setBusy(true)
		Thread {
			try
			{
				task(ps5)
			}
			catch(e: Exception)
			{
				val msg = e.message ?: e.toString()
				log("Fehler: $msg")
				main.post { if(!isFinishing) showMessage(R.string.jb_error_title, msg) }
			}
			finally
			{
				main.post { setBusy(false) }
			}
		}.start()
	}

	private fun showMessage(title: Int, message: String)
	{
		MaterialAlertDialogBuilder(this)
			.setTitle(title)
			.setMessage(message)
			.setPositiveButton(android.R.string.ok, null)
			.show()
	}

	/** Schritt 1 und Ersatz fuer Schritt 2: OffAct oder LinkDev auf dem Fernseher starten */
	private fun startHomebrew(src: PayloadSource, folder: String, doneTitle: Int, doneText: Int) = runTask { ps5 ->
		log("— $folder starten —")
		val zip = Payloads.fetch(this, src, this::log)
		Payloads.ensureWebsrv(this, ps5.host, ps5.loaderPort, this::log)
		// Fox Remote: laeuft kein FTP-Server, startet Fox Remote ftpsrv selbst
		val ftpPort = Payloads.ensureFtp(this, ps5.host, ps5.loaderPort, ps5.ftpPort, this::log)
		val elfPath = Payloads.uploadHomebrew(ps5.host, ftpPort, folder, zip, this::log)
		log("Starte $folder auf der PS5 …")
		Payloads.launchHomebrew(ps5.host, elfPath)
		log("$folder läuft jetzt auf dem Fernseher.")
		main.post { if(!isFinishing) showMessage(doneTitle, getString(doneText)) }
	}

	/** Schritt 2: rp-get-pin senden, Code und Konto-ID auslesen und sofort koppeln */
	private fun getPinAndPair() = runTask { ps5 ->
		log("— Code holen —")
		val elf = Payloads.fetch(this, Payloads.GET_PIN, this::log).readBytes()
		val port = Payloads.loaderPort(ps5.host, ps5.loaderPort)
		pinSession?.set(true)
		val session = AtomicBoolean(false)
		pinSession = session
		registStarted = false
		main.post {
			binding.resultLayout.visibility = View.GONE
		}

		var pin: String? = null
		var account: String? = null
		val found = AtomicBoolean(false)
		val startedAt = System.currentTimeMillis()

		// Liest die Ausgabe weiter, auch nachdem der Code da ist: so steht im Protokoll, ob das Koppeln geklappt hat
		val reader = Thread {
			try
			{
				log("Sende rp-get-pin an ${ps5.host}:$port …")
				Payloads.send(ps5.host, port, elf, PAYLOAD_RUN_MS, session) { line ->
					log("PS5: $line")
					PIN_REGEX.find(line)?.let { pin = it.groupValues[1] + it.groupValues[2] }
					ACCOUNT_REGEX.find(line)?.let { account = it.groupValues[1] }
					val p = pin
					val a = account
					if(p != null && a != null && found.compareAndSet(false, true))
						main.post { onPin(ps5.host, p, a) }
				}
				log("rp-get-pin ist fertig.")
			}
			catch(e: Exception)
			{
				log("Fehler: ${e.message}")
			}
		}
		reader.start()

		// Hier nur warten, bis der Code da ist; der Rest laeuft im Hintergrund weiter
		while(!found.get() && reader.isAlive && System.currentTimeMillis() - startedAt < PIN_WAIT_MS)
			Thread.sleep(200)
		if(!found.get())
		{
			log("Kein Code in der Ausgabe gefunden.")
			main.post {
				if(!isFinishing)
				{
					MaterialAlertDialogBuilder(this)
						.setTitle(R.string.jb_no_pin_title)
						.setMessage(R.string.jb_no_pin)
						.setPositiveButton(R.string.jb_action_manual) { _, _ -> openManualRegist(pin, account) }
						.setNegativeButton(android.R.string.cancel, null)
						.show()
				}
			}
		}
	}

	private fun onPin(host: String, pin: String, accountId: String)
	{
		if(isFinishing || registStarted)
			return
		binding.resultLayout.visibility = View.VISIBLE
		binding.pinTextView.text = pin.substring(0, 4) + " " + pin.substring(4)
		binding.accountTextView.text = getString(R.string.jb_account_id, accountId)
		val accountBytes = try { Base64.decode(accountId, Base64.DEFAULT) } catch(e: IllegalArgumentException) { null }
		if(accountBytes == null || accountBytes.size != RegistInfo.ACCOUNT_ID_SIZE)
		{
			log("Die Konto-ID hat nicht das erwartete Format, bitte selbst prüfen.")
			openManualRegist(pin, accountId)
			return
		}
		log("Code und Konto-ID erhalten, kopple jetzt …")
		registStarted = true
		val info = RegistInfo(Target.PS5_1, host, false, null, accountBytes, pin.toInt())
		startActivityForResult(Intent(this, RegistExecuteActivity::class.java)
			.putExtra(RegistExecuteActivity.EXTRA_REGIST_INFO, info), REQUEST_REGIST)
	}

	/** Der normale Koppel-Bildschirm, mit allem vorausgefuellt, was schon bekannt ist */
	private fun openManualRegist(pin: String?, accountId: String?)
	{
		val host = binding.hostEditText.text.toString().trim()
		Intent(this, RegistActivity::class.java).also {
			if(host.isNotEmpty())
			{
				it.putExtra(RegistActivity.EXTRA_HOST, host)
				it.putExtra(RegistActivity.EXTRA_BROADCAST, false)
			}
			it.putExtra(RegistActivity.EXTRA_TARGET, Target.PS5_1.value)
			if(!accountId.isNullOrEmpty())
				it.putExtra(RegistActivity.EXTRA_PSN_ACCOUNT_ID, accountId)
			if(!pin.isNullOrEmpty())
				it.putExtra(RegistActivity.EXTRA_PIN, pin)
			startActivity(it)
		}
	}

	@Deprecated("Deprecated in Java")
	override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?)
	{
		super.onActivityResult(requestCode, resultCode, data)
		if(requestCode == REQUEST_REGIST)
		{
			if(resultCode == RESULT_OK)
			{
				log("Gekoppelt!")
				finish()
			}
			else
			{
				registStarted = false
				log("Koppeln nicht abgeschlossen. Für einen neuen Code einfach nochmal auf „Code holen“ tippen.")
			}
		}
	}
}
