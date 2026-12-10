// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
// Fox Remote: Handy-Mikrofon fuer den Sprach-Chat auf der Konsole (Design by Mr.Fox)

package com.metallic.chiaki.session

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.util.Log

/**
 * Nimmt das Mikrofon mit 48 kHz auf und gibt es in 10-ms-Stuecken (480 Werte je Kanal, Stereo
 * verschraenkt = 960 Werte) an [send] weiter, so wie die Konsole es als Opus erwartet.
 * VOICE_COMMUNICATION schaltet auf vielen Handys Echo- und Rauschunterdrueckung ein.
 */
class FoxMic(private val send: (ShortArray) -> Unit)
{
	companion object
	{
		private const val TAG = "FoxMic"
		const val RATE = 48000
		const val FRAME_SAMPLES = 480
	}

	@Volatile private var running = false
	private var thread: Thread? = null

	val isRunning get() = running

	/** Startet die Aufnahme; false, wenn das Mikrofon nicht geht (z. B. ohne Erlaubnis) */
	@SuppressLint("MissingPermission")
	fun start(): Boolean
	{
		if(running)
			return true
		val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
		if(minBuf <= 0)
			return false
		val recorder = try
		{
			AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO,
				AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, FRAME_SAMPLES * 2 * 8))
		}
		catch(e: Exception)
		{
			Log.e(TAG, "AudioRecord failed", e)
			return false
		}
		if(recorder.state != AudioRecord.STATE_INITIALIZED)
		{
			recorder.release()
			return false
		}
		running = true
		thread = Thread {
			Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
			val mono = ShortArray(FRAME_SAMPLES)
			val stereo = ShortArray(FRAME_SAMPLES * 2)
			try
			{
				recorder.startRecording()
				while(running)
				{
					var filled = 0
					while(filled < FRAME_SAMPLES && running)
					{
						val n = recorder.read(mono, filled, FRAME_SAMPLES - filled)
						if(n <= 0)
						{
							Log.w(TAG, "Microphone read failed: $n")
							running = false
							break
						}
						filled += n
					}
					if(filled < FRAME_SAMPLES)
						break
					for(i in 0 until FRAME_SAMPLES)
					{
						stereo[2 * i] = mono[i]
						stereo[2 * i + 1] = mono[i]
					}
					send(stereo)
				}
			}
			catch(e: Exception)
			{
				Log.e(TAG, "Microphone stopped", e)
			}
			finally
			{
				running = false
				try { recorder.stop() } catch(e: Exception) {}
				recorder.release()
			}
		}.apply {
			name = "FoxMic"
			start()
		}
		return true
	}

	/** Haelt die Aufnahme an; der Aufnahme-Faden endet nach spaetestens 10 ms von selbst */
	fun stop()
	{
		running = false
		thread = null
	}
}
