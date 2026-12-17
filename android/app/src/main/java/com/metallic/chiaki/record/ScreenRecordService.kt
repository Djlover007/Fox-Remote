// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
// Fox Remote: Vordergrund-Dienst fuer die Video-Aufnahme, den Android dafuer verlangt (Design by Mr.Fox)

package com.metallic.chiaki.record

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.lifecycle.MutableLiveData
import com.metallic.chiaki.R
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class ScreenRecordService: Service()
{
	companion object
	{
		private const val TAG = "ScreenRecordService"
		const val ACTION_START = "de.foxremote.record.START"
		const val ACTION_STOP = "de.foxremote.record.STOP"
		const val EXTRA_RESULT_CODE = "result_code"
		const val EXTRA_RESULT_DATA = "result_data"
		const val EXTRA_WIDTH = "width"
		const val EXTRA_HEIGHT = "height"
		const val EXTRA_DPI = "dpi"
		const val EXTRA_AUDIO = "audio"
		private const val CHANNEL = "fox_record"
		private const val NOTIFICATION_ID = 4711

		/** Laeuft gerade eine Aufnahme? (fuer die REC-Anzeige im Stream) */
		val recording = MutableLiveData(false)
		/** Seit wann (SystemClock.elapsedRealtime) */
		@Volatile var startedAtMs = 0L
		/** Meldung nach dem Speichern; die Anzeige setzt sie danach auf null */
		val result = MutableLiveData<String?>(null)

		fun stopIntent(context: Context) = Intent(context, ScreenRecordService::class.java).setAction(ACTION_STOP)
	}

	private val main = Handler(Looper.getMainLooper())
	private var recorder: FoxRecorder? = null
	private var projection: MediaProjection? = null
	private var stopping = false

	override fun onBind(intent: Intent?): IBinder? = null

	override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int
	{
		when(intent?.action)
		{
			ACTION_START -> start(intent)
			ACTION_STOP -> stopRecording()
			else -> stopSelf()
		}
		return START_NOT_STICKY
	}

	private fun start(intent: Intent)
	{
		// Zuerst in den Vordergrund, erst danach darf Android die Aufnahme erlauben
		val notification = buildNotification()
		try
		{
			if(Build.VERSION.SDK_INT >= 29)
				startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
			else
				startForeground(NOTIFICATION_ID, notification)
		}
		catch(e: Exception)
		{
			Log.e(TAG, "startForeground failed", e)
			fail()
			return
		}
		if(recorder != null)
			return
		val code = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
		@Suppress("DEPRECATION")
		val data: Intent? = if(Build.VERSION.SDK_INT >= 33)
			intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
		else
			intent.getParcelableExtra(EXTRA_RESULT_DATA)
		if(data == null)
		{
			fail()
			return
		}
		try
		{
			val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
			val mp = mpm.getMediaProjection(code, data) ?: throw IllegalStateException("no projection")
			// Ab Android 14 Pflicht, bevor das Bild abgegriffen wird
			mp.registerCallback(object: MediaProjection.Callback()
			{
				override fun onStop() { main.post { stopRecording() } }
			}, main)
			projection = mp
			val rec = FoxRecorder(this, mp,
				intent.getIntExtra(EXTRA_WIDTH, 1280), intent.getIntExtra(EXTRA_HEIGHT, 720),
				intent.getIntExtra(EXTRA_DPI, 320), intent.getBooleanExtra(EXTRA_AUDIO, false))
			rec.start()
			recorder = rec
			startedAtMs = SystemClock.elapsedRealtime()
			recording.value = true
		}
		catch(e: Exception)
		{
			Log.e(TAG, "Recording could not start", e)
			try { projection?.stop() } catch(x: Exception) {}
			projection = null
			fail()
		}
	}

	private fun fail()
	{
		recording.value = false
		report(getString(R.string.record_failed))
		finish()
	}

	/** Im Stream als Hinweis, sonst (Stream schon verlassen) als kurze Meldung */
	private fun report(message: String)
	{
		if(result.hasActiveObservers())
			result.value = message
		else
			android.widget.Toast.makeText(applicationContext, message, android.widget.Toast.LENGTH_LONG).show()
	}

	private fun stopRecording()
	{
		if(stopping)
			return
		val rec = recorder
		if(rec == null)
		{
			finish()
			return
		}
		stopping = true
		recorder = null
		thread(name = "FoxRecStop") {
			val file = rec.stop()
			val withSound = rec.hasAudio
			try { projection?.stop() } catch(e: Exception) {}
			projection = null
			val saved = file?.let { save(it) } ?: false
			file?.delete()
			main.post {
				recording.value = false
				report(getString(when
				{
					!saved -> R.string.record_failed
					withSound -> R.string.record_saved
					else -> R.string.record_saved_no_sound
				}))
				stopping = false
				finish()
			}
		}
	}

	private fun finish()
	{
		if(Build.VERSION.SDK_INT >= 24)
			stopForeground(STOP_FOREGROUND_REMOVE)
		stopSelf()
	}

	/** Kopiert das Video in die Galerie: Filme › Fox Remote */
	private fun save(source: File): Boolean = try
	{
		val name = "FoxRemote_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
		if(Build.VERSION.SDK_INT >= 29)
		{
			val values = ContentValues().apply {
				put(MediaStore.Video.Media.DISPLAY_NAME, name)
				put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
				put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Fox Remote")
				put(MediaStore.Video.Media.IS_PENDING, 1)
			}
			val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)!!
			contentResolver.openOutputStream(uri)!!.use { out -> source.inputStream().use { it.copyTo(out, 1 shl 16) } }
			values.clear()
			values.put(MediaStore.Video.Media.IS_PENDING, 0)
			contentResolver.update(uri, values, null, null)
		}
		else
		{
			// Aeltere Android-Versionen: im App-Ordner unter Filme, ohne Speicher-Berechtigung
			val dir = File(getExternalFilesDir(Environment.DIRECTORY_MOVIES), "Fox Remote").apply { mkdirs() }
			source.copyTo(File(dir, name), overwrite = true)
		}
		true
	}
	catch(e: Exception)
	{
		Log.e(TAG, "Saving the video failed", e)
		false
	}

	private fun buildNotification(): Notification
	{
		val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
		if(Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null)
			nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.record_channel), NotificationManager.IMPORTANCE_LOW))
		val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if(Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
		val stop = PendingIntent.getService(this, 1, stopIntent(this), flags)
		return NotificationCompat.Builder(this, CHANNEL)
			.setSmallIcon(R.drawable.ic_tile)
			.setContentTitle(getString(R.string.record_notification_title))
			.setContentText(getString(R.string.record_notification_text))
			.setOngoing(true)
			.setPriority(NotificationCompat.PRIORITY_LOW)
			.addAction(0, getString(R.string.record_stop), stop)
			.build()
	}

	override fun onDestroy()
	{
		// Falls Android den Dienst beendet, die Aufnahme trotzdem sauber abschliessen
		recorder?.let { rec ->
			recorder = null
			thread { rec.stop()?.let { save(it); it.delete() } }
		}
		try { projection?.stop() } catch(e: Exception) {}
		projection = null
		recording.value = false
		super.onDestroy()
	}
}
