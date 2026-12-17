// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
// Fox Remote: „Neu in dieser Version“ nach einem Update (Design by Mr.Fox)

package com.metallic.chiaki.common

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.metallic.chiaki.BuildConfig
import com.metallic.chiaki.R
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

object FoxWhatsNew
{
	private const val PREFS = "fox_whats_new"
	private const val KEY_LAST = "last_version"
	private var checkedThisRun = false
	private val main = Handler(Looper.getMainLooper())

	/**
	 * Beim App-Start: nach jedem Update einmal zeigen, was neu ist. Nach der ersten Installation
	 * nicht – da ist ja alles neu. Ohne Internet wird es beim naechsten Start nachgeholt.
	 */
	fun checkOnStart(activity: Activity)
	{
		if(checkedThisRun)
			return
		checkedThisRun = true
		val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
		val last = prefs.getInt(KEY_LAST, 0)
		val current = BuildConfig.VERSION_CODE
		if(last >= current)
			return
		if(last == 0 && isFreshInstall(activity))
		{
			prefs.edit().putInt(KEY_LAST, current).apply()
			return
		}
		// Erst nach dem Startbild zeigen
		val since = if(last == 0) current - 1 else last
		main.postDelayed({
			if(!activity.isFinishing && !activity.isDestroyed)
				load(activity, since, quiet = true)
		}, 1600)
	}

	/** Aus den Einstellungen: die Neuerungen dieser Version noch einmal zeigen */
	fun show(activity: Activity) = load(activity, since = BuildConfig.VERSION_CODE - 1, quiet = false)

	private fun isFreshInstall(context: Context): Boolean = try
	{
		val info = context.packageManager.getPackageInfo(context.packageName, 0)
		info.firstInstallTime == info.lastUpdateTime
	}
	catch(e: Exception)
	{
		false
	}

	private fun load(activity: Activity, since: Int, quiet: Boolean)
	{
		val current = BuildConfig.VERSION_CODE
		Thread {
			val notes = try { fetchNotes(since, current) } catch(e: Exception) { null }
			main.post {
				if(activity.isFinishing || activity.isDestroyed)
					return@post
				if(notes == null)
				{
					if(!quiet)
						Toast.makeText(activity, R.string.whats_new_failed, Toast.LENGTH_LONG).show()
					return@post
				}
				activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_LAST, current).apply()
				// Eine Version ohne eigene Seite (z. B. selbst gebaut) meldet sich beim Start nicht
				if(notes.isEmpty() && quiet)
					return@post
				MaterialAlertDialogBuilder(activity)
					.setTitle(activity.getString(R.string.whats_new_title, BuildConfig.VERSION_NAME))
					.setMessage(format(notes.ifEmpty { activity.getString(R.string.whats_new_small) }))
					.setPositiveButton(R.string.whats_new_ok, null)
					.show()
			}
		}.start()
	}

	/**
	 * Holt die Notizen aller Versionen nach [since] bis [current] von GitHub, neueste zuerst.
	 * Leer, wenn es keine passende Seite gibt; null, wenn GitHub nicht erreichbar ist.
	 */
	private fun fetchNotes(since: Int, current: Int): String?
	{
		val c = URL("https://api.github.com/repos/${FoxUpdate.REPO}/releases?per_page=20").openConnection() as HttpURLConnection
		try
		{
			c.connectTimeout = 10000
			c.readTimeout = 15000
			c.setRequestProperty("Accept", "application/vnd.github+json")
			c.setRequestProperty("User-Agent", "FoxRemote")
			if(c.responseCode != 200)
				return null
			val releases = JSONArray(c.inputStream.bufferedReader().readText())
			val found = ArrayList<Pair<Int, String>>()
			for(i in 0 until releases.length())
			{
				val r = releases.getJSONObject(i)
				val build = r.optString("tag_name").removePrefix("build-").toIntOrNull() ?: continue
				if(build in (since + 1)..current)
					found.add(build to r.optString("body").trim())
			}
			found.sortByDescending { it.first }
			if(found.size == 1)
				return found[0].second
			return found.joinToString("\n") { (build, body) -> "## Version 1.$build\n$body" }.trim()
		}
		finally
		{
			c.disconnect()
		}
	}

	/** „## …“ und „### …“ werden fett, „- …“ wird zu „• …“ */
	fun format(notes: String): CharSequence
	{
		val out = SpannableStringBuilder()
		for(raw in notes.lines())
		{
			val line = raw.trimEnd()
			if(line.isBlank())
				continue
			val heading = Regex("^#{1,4}\\s+(.*)$").find(line)?.groupValues?.get(1)
			if(heading != null)
			{
				if(out.isNotEmpty())
					out.append("\n")
				val start = out.length
				out.append(heading)
				out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
				out.append("\n")
				continue
			}
			out.append(if(line.startsWith("- ") || line.startsWith("* ")) "• " + line.substring(2) else line)
			out.append("\n")
		}
		return out.trim()
	}
}
