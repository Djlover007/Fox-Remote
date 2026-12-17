// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
// Fox Remote: App-Update ueber GitHub Releases (Design by Mr.Fox)

package com.metallic.chiaki.common

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.ProgressBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.metallic.chiaki.BuildConfig
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

object FoxUpdate
{
	const val REPO = "Djlover007/Fox-Remote"
	private const val APK = "FoxRemote.apk"
	private const val ACTION_RESULT = BuildConfig.APPLICATION_ID + ".INSTALL_RESULT"
	private var checkedThisRun = false
	private var receiver: BroadcastReceiver? = null
	private val main = Handler(Looper.getMainLooper())

	private class Release(val build: Long, val url: String, val notes: String)

	/**
	 * Picks the APK for this phone's processor: the 64-bit one (arm64) on modern phones,
	 * the 32-bit one (arm32) on old phones, otherwise the universal APK. Matches by the
	 * names the build produces (FoxRemote-arm64.apk, FoxRemote-arm32.apk, FoxRemote.apk).
	 */
	private fun chooseApk(apks: Map<String, String>): String?
	{
		val abis = Build.SUPPORTED_ABIS ?: emptyArray()
		fun find(part: String) = apks.entries.firstOrNull { it.key.contains(part, true) }?.value
		val universal = apks.entries.firstOrNull {
			!it.key.contains("arm64", true) && !it.key.contains("arm32", true) && !it.key.contains("armeabi", true)
		}?.value
		if(abis.contains("arm64-v8a"))
			find("arm64")?.let { return it }
		if(abis.contains("armeabi-v7a"))
			(find("arm32") ?: find("armeabi"))?.let { return it }
		// Nothing specific fit, so take the universal APK, or whatever single APK there is
		return universal ?: apks.values.firstOrNull()
	}

	private fun fetchLatest(): Release?
	{
		val c = URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection
		try
		{
			c.connectTimeout = 10000
			c.readTimeout = 15000
			c.setRequestProperty("Accept", "application/vnd.github+json")
			c.setRequestProperty("User-Agent", "FoxRemote")
			if(c.responseCode != 200)
				return null
			val json = JSONObject(c.inputStream.bufferedReader().readText())
			val tag = json.optString("tag_name")
			val build = tag.removePrefix("build-").toLongOrNull() ?: return null
			val assets = json.optJSONArray("assets") ?: return null
			// Collect the APKs, then pick the one that fits this phone's processor; the
			// universal APK is the fallback when there is no matching per-processor one.
			val apks = HashMap<String, String>()
			for(i in 0 until assets.length())
			{
				val a = assets.getJSONObject(i)
				val name = a.optString("name")
				if(name.endsWith(".apk", true))
					apks[name] = a.optString("browser_download_url")
			}
			if(apks.isEmpty())
				return null
			val url = chooseApk(apks) ?: return null
			return Release(build, url, json.optString("body"))
		}
		finally
		{
			c.disconnect()
		}
	}

	/** Beim Start einmal leise nachsehen, ob es eine neue Version gibt */
	fun checkOnStart(activity: Activity)
	{
		if(checkedThisRun)
			return
		checkedThisRun = true
		check(activity, quiet = true)
	}

	/** Aus den Einstellungen: App-Update */
	fun check(activity: Activity, quiet: Boolean = false)
	{
		if(!quiet)
			Toast.makeText(activity, "Suche nach Updates…", Toast.LENGTH_SHORT).show()
		Thread {
			val rel = try { fetchLatest() } catch(e: Exception) { null }
			main.post {
				if(activity.isFinishing || activity.isDestroyed)
					return@post
				when
				{
					rel == null -> if(!quiet) Toast.makeText(activity, "Update-Server nicht erreichbar", Toast.LENGTH_LONG).show()
					rel.build <= BuildConfig.VERSION_CODE -> if(!quiet)
						Toast.makeText(activity, "Fox Remote ist aktuell (Version ${BuildConfig.VERSION_NAME})", Toast.LENGTH_LONG).show()
					else -> offer(activity, rel)
				}
			}
		}.start()
	}

	private fun offer(activity: Activity, rel: Release)
	{
		val notes = rel.notes.trim().ifEmpty { "Kleine Verbesserungen und Fehlerbehebungen" }
		MaterialAlertDialogBuilder(activity)
			.setTitle("Update verfügbar: Version 1.${rel.build}")
			.setMessage(android.text.SpannableStringBuilder("Installiert: ${BuildConfig.VERSION_NAME}\n\nNeu:\n")
				.append(FoxWhatsNew.format(notes)))
			.setPositiveButton("Jetzt laden") { _, _ -> download(activity, rel) }
			.setNegativeButton("Später", null)
			.show()
	}

	private fun download(activity: Activity, rel: Release)
	{
		val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
			max = 100
			setPadding(64, 32, 64, 0)
		}
		val dialog: AlertDialog = MaterialAlertDialogBuilder(activity)
			.setTitle("Update wird geladen…")
			.setView(bar)
			.setCancelable(false)
			.show()
		Thread {
			val file = File(activity.cacheDir, "update.apk")
			var error: String? = null
			try
			{
				var url = rel.url
				var c: HttpURLConnection
				var hops = 0
				while(true)
				{
					c = URL(url).openConnection() as HttpURLConnection
					c.instanceFollowRedirects = false
					c.connectTimeout = 15000
					c.readTimeout = 30000
					c.setRequestProperty("User-Agent", "FoxRemote")
					val code = c.responseCode
					if(code in 300..399 && hops < 5)
					{
						url = c.getHeaderField("Location") ?: break
						c.disconnect()
						hops++
						continue
					}
					if(code != 200)
						throw Exception("HTTP $code")
					break
				}
				val total = c.contentLengthLong
				var got = 0L
				var last = -1
				c.inputStream.use { input ->
					FileOutputStream(file).use { out ->
						val buf = ByteArray(65536)
						while(true)
						{
							val n = input.read(buf)
							if(n <= 0)
								break
							out.write(buf, 0, n)
							got += n
							if(total > 0)
							{
								val pct = (got * 100 / total).toInt()
								if(pct != last)
								{
									last = pct
									main.post { bar.progress = pct }
								}
							}
						}
					}
				}
				c.disconnect()
				if(total > 0 && got != total)
					error = "Download unvollständig ($got von $total Bytes)"
				else if(got < 100000)
					error = "Download zu klein, das ist keine APK"
			}
			catch(e: Exception)
			{
				error = e.message ?: e.toString()
			}
			main.post {
				dialog.dismiss()
				if(error != null)
					Toast.makeText(activity, "Update fehlgeschlagen: $error", Toast.LENGTH_LONG).show()
				else
					install(activity, file)
			}
		}.start()
	}

	private fun install(activity: Activity, file: File)
	{
		if(Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls())
		{
			Toast.makeText(activity, "Bitte erlaube Fox Remote, Apps zu installieren, und tippe danach nochmal auf App-Update.", Toast.LENGTH_LONG).show()
			activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.packageName)))
			return
		}
		try
		{
			val ctx = activity.applicationContext
			val installer = ctx.packageManager.packageInstaller
			val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
			params.setAppPackageName(ctx.packageName)
			if(Build.VERSION.SDK_INT >= 31)
				params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
			val id = installer.createSession(params)
			installer.openSession(id).use { session ->
				file.inputStream().use { input ->
					session.openWrite("update.apk", 0, file.length()).use { out ->
						input.copyTo(out, 65536)
						session.fsync(out)
					}
				}
				registerReceiver(ctx)
				val cb = Intent(ACTION_RESULT).setPackage(ctx.packageName)
				val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if(Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
				session.commit(PendingIntent.getBroadcast(ctx, id, cb, flags).intentSender)
			}
		}
		catch(e: Exception)
		{
			Toast.makeText(activity, "Installation fehlgeschlagen: ${e.message}", Toast.LENGTH_LONG).show()
		}
	}

	@Synchronized
	private fun registerReceiver(ctx: Context)
	{
		if(receiver != null)
			return
		val rx = object: BroadcastReceiver()
		{
			override fun onReceive(c: Context, i: Intent)
			{
				val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)
				if(status == PackageInstaller.STATUS_PENDING_USER_ACTION)
				{
					@Suppress("DEPRECATION")
					val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
					confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
					try { if(confirm != null) c.startActivity(confirm) } catch(e: Exception) {}
					return
				}
				if(status != PackageInstaller.STATUS_SUCCESS)
				{
					val msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
					val hint = if(status == PackageInstaller.STATUS_FAILURE_CONFLICT || msg.contains("signature", true))
						"Die Signatur passt nicht. Deinstalliere Fox Remote einmal und installiere die neue Version."
					else msg
					Toast.makeText(c, "Update nicht installiert: $hint", Toast.LENGTH_LONG).show()
				}
			}
		}
		val filter = IntentFilter(ACTION_RESULT)
		if(Build.VERSION.SDK_INT >= 33)
			ctx.registerReceiver(rx, filter, Context.RECEIVER_NOT_EXPORTED)
		else
			ctx.registerReceiver(rx, filter)
		receiver = rx
	}
}
