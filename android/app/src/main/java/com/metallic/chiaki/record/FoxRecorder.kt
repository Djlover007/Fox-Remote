// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
// Fox Remote: nimmt den Bildschirm als Video auf, ab Android 10 mit dem Spielton (Design by Mr.Fox)

package com.metallic.chiaki.record

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.File
import java.nio.ByteBuffer
import kotlin.concurrent.thread

/**
 * Bild: VirtualDisplay → H.264-Encoder (Eingabe-Surface).
 * Ton (ab Android 10): AudioPlaybackCapture → AAC-Encoder.
 * Beides landet ueber MediaMuxer in einer MP4-Datei im Cache.
 */
class FoxRecorder(
	context: Context,
	private val projection: MediaProjection,
	private val width: Int,
	private val height: Int,
	private val dpi: Int,
	private val withAudio: Boolean)
{
	companion object
	{
		private const val TAG = "FoxRecorder"
		private const val VIDEO_MIME = "video/avc"
		private const val AUDIO_MIME = "audio/mp4a-latm"
		private const val AUDIO_RATE = 48000
		private const val AUDIO_CHANNELS = 2
		/** So lange wartet das Video hoechstens auf die Tonspur, sonst ohne Ton */
		private const val AUDIO_TRACK_WAIT_MS = 3000L
	}

	private class Pending(val video: Boolean, val data: ByteBuffer, val info: MediaCodec.BufferInfo)

	val file = File(context.cacheDir, "fox_record.mp4")

	private val lock = Object()
	private var muxer: MediaMuxer? = null
	private var videoCodec: MediaCodec? = null
	private var audioCodec: MediaCodec? = null
	private var audioRecord: AudioRecord? = null
	private var display: VirtualDisplay? = null
	private var videoTrack = -1
	private var audioTrack = -1
	private var audioDropped = false
	private var muxerStarted = false
	private var videoTrackAddedAt = 0L
	private var lastVideoPts = -1L
	private var lastAudioPts = -1L
	private val pending = ArrayList<Pending>()
	@Volatile private var running = false
	private var videoThread: Thread? = null
	private var audioThread: Thread? = null

	/** Startet die Aufnahme; wirft eine Exception, wenn der Video-Encoder nicht geht */
	fun start()
	{
		file.delete()
		muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

		val vf = MediaFormat.createVideoFormat(VIDEO_MIME, width, height).apply {
			setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
			setInteger(MediaFormat.KEY_BIT_RATE, 6_000_000)
			setInteger(MediaFormat.KEY_FRAME_RATE, 30)
			setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
			// Steht das Bild still, kommen trotzdem Bilder, damit das Video weiterlaeuft
			setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / 30)
		}
		val vc = MediaCodec.createEncoderByType(VIDEO_MIME)
		vc.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
		val surface = vc.createInputSurface()
		vc.start()
		videoCodec = vc
		display = projection.createVirtualDisplay("FoxRemoteRecord", width, height, dpi,
			DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null)

		if(withAudio && Build.VERSION.SDK_INT >= 29)
			setupAudio()

		running = true
		videoThread = thread(name = "FoxRecVideo") { videoLoop(vc) }
		audioCodec?.let { ac -> audioThread = thread(name = "FoxRecAudio") { audioLoop(ac) } }
	}

	@RequiresApi(29)
	@SuppressLint("MissingPermission")
	private fun setupAudio()
	{
		try
		{
			val config = AudioPlaybackCaptureConfiguration.Builder(projection)
				.addMatchingUsage(AudioAttributes.USAGE_GAME)
				.addMatchingUsage(AudioAttributes.USAGE_MEDIA)
				.addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
				.build()
			val format = AudioFormat.Builder()
				.setEncoding(AudioFormat.ENCODING_PCM_16BIT)
				.setSampleRate(AUDIO_RATE)
				.setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
				.build()
			val minBuf = AudioRecord.getMinBufferSize(AUDIO_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
			val record = AudioRecord.Builder()
				.setAudioFormat(format)
				.setBufferSizeInBytes(maxOf(minBuf, AUDIO_RATE * 4 / 5))
				.setAudioPlaybackCaptureConfig(config)
				.build()
			if(record.state != AudioRecord.STATE_INITIALIZED)
			{
				record.release()
				return
			}
			val af = MediaFormat.createAudioFormat(AUDIO_MIME, AUDIO_RATE, AUDIO_CHANNELS).apply {
				setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
				setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
				setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
			}
			val ac = MediaCodec.createEncoderByType(AUDIO_MIME)
			ac.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
			ac.start()
			audioRecord = record
			audioCodec = ac
		}
		catch(e: Exception)
		{
			Log.e(TAG, "Audio capture not possible, recording without sound", e)
			audioRecord?.release()
			audioRecord = null
			audioCodec = null
		}
	}

	private fun videoLoop(codec: MediaCodec)
	{
		val info = MediaCodec.BufferInfo()
		var eosSignaled = false
		var eosDeadline = 0L
		try
		{
			while(true)
			{
				if(!running && !eosSignaled)
				{
					try { codec.signalEndOfInputStream() } catch(e: Exception) {}
					eosSignaled = true
					eosDeadline = SystemClock.elapsedRealtime() + 3000
				}
				val idx = codec.dequeueOutputBuffer(info, 10_000)
				if(idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED)
					addTrack(true, codec.outputFormat)
				else if(idx >= 0)
				{
					val buf = codec.getOutputBuffer(idx)
					if(buf != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0)
						writeSample(true, buf, info)
					codec.releaseOutputBuffer(idx, false)
					if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0)
						break
				}
				else if(eosSignaled && SystemClock.elapsedRealtime() > eosDeadline)
					break
			}
		}
		catch(e: Exception)
		{
			Log.e(TAG, "Video encoding stopped", e)
		}
	}

	private fun audioLoop(codec: MediaCodec)
	{
		val record = audioRecord ?: return
		val pcm = ByteArray(4096)
		val info = MediaCodec.BufferInfo()
		var frames = 0L
		var startUs = -1L
		fun ptsNow() = startUs + frames * 1_000_000L / AUDIO_RATE
		try
		{
			record.startRecording()
			while(running)
			{
				val n = record.read(pcm, 0, pcm.size)
				if(n < 0)
					break
				if(n > 0)
				{
					val nowUs = System.nanoTime() / 1000
					val chunkUs = (n / (2 * AUDIO_CHANNELS)) * 1_000_000L / AUDIO_RATE
					if(startUs < 0)
						startUs = nowUs - chunkUs
					// Lief eine Weile kein Ton (Pause, Menue), die Zeit nachziehen, damit Bild und Ton zusammenpassen
					val behindUs = (nowUs - chunkUs) - ptsNow()
					if(behindUs > 200_000)
						startUs += behindUs
					val inIdx = codec.dequeueInputBuffer(10_000)
					if(inIdx >= 0)
					{
						codec.getInputBuffer(inIdx)?.let { ib ->
							ib.clear()
							ib.put(pcm, 0, minOf(n, ib.remaining()))
						}
						codec.queueInputBuffer(inIdx, 0, n, ptsNow(), 0)
						frames += n / (2 * AUDIO_CHANNELS)
					}
				}
				drainAudio(codec, info, 0)
			}
			// Ende der Tonspur
			val inIdx = codec.dequeueInputBuffer(10_000)
			if(inIdx >= 0)
				codec.queueInputBuffer(inIdx, 0, 0, if(startUs < 0) 0 else ptsNow(), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
			val deadline = SystemClock.elapsedRealtime() + 2000
			while(SystemClock.elapsedRealtime() < deadline)
				if(drainAudio(codec, info, 10_000))
					break
		}
		catch(e: Exception)
		{
			Log.e(TAG, "Audio encoding stopped", e)
		}
		finally
		{
			try { record.stop() } catch(e: Exception) {}
			record.release()
		}
	}

	/** Holt fertige AAC-Stuecke ab; true beim Ende der Tonspur */
	private fun drainAudio(codec: MediaCodec, info: MediaCodec.BufferInfo, timeoutUs: Long): Boolean
	{
		while(true)
		{
			val idx = codec.dequeueOutputBuffer(info, timeoutUs)
			when
			{
				idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> addTrack(false, codec.outputFormat)
				idx >= 0 ->
				{
					val buf = codec.getOutputBuffer(idx)
					if(buf != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0)
						writeSample(false, buf, info)
					codec.releaseOutputBuffer(idx, false)
					if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0)
						return true
				}
				else -> return false
			}
		}
	}

	private fun addTrack(video: Boolean, format: MediaFormat)
	{
		synchronized(lock) {
			val m = muxer ?: return
			if(muxerStarted)
				return // Eine Spur, die zu spaet kommt (Ton nach dem Start), bleibt weg
			if(video)
			{
				videoTrack = m.addTrack(format)
				videoTrackAddedAt = SystemClock.elapsedRealtime()
			}
			else
				audioTrack = m.addTrack(format)
			startMuxerIfReady(force = false)
		}
	}

	/** Muss mit [lock] aufgerufen werden */
	private fun startMuxerIfReady(force: Boolean)
	{
		val m = muxer ?: return
		if(muxerStarted || videoTrack < 0)
			return
		val audioExpected = audioCodec != null && !audioDropped
		if(audioExpected && audioTrack < 0 && !force)
			return
		if(audioExpected && audioTrack < 0)
			audioDropped = true
		m.start()
		muxerStarted = true
		// Was vor dem Start schon fertig war, jetzt der Reihe nach schreiben
		for(p in pending)
			writeToMuxer(p.video, p.data, p.info)
		pending.clear()
		// Neues Schluesselbild, damit das Video sauber beginnt
		try { videoCodec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) } catch(e: Exception) {}
	}

	private fun writeSample(video: Boolean, buf: ByteBuffer, info: MediaCodec.BufferInfo)
	{
		synchronized(lock) {
			if(!muxerStarted)
			{
				// Wartet das Video zu lange auf den Ton, ohne Ton weitermachen
				if(video && videoTrack >= 0 && SystemClock.elapsedRealtime() - videoTrackAddedAt > AUDIO_TRACK_WAIT_MS)
					startMuxerIfReady(force = true)
			}
			if(!muxerStarted)
			{
				if(pending.size < 400)
				{
					val copy = ByteBuffer.allocate(info.size)
					buf.position(info.offset)
					buf.limit(info.offset + info.size)
					copy.put(buf)
					copy.flip()
					pending.add(Pending(video, copy, MediaCodec.BufferInfo().apply {
						set(0, info.size, info.presentationTimeUs, info.flags)
					}))
				}
				return
			}
			writeToMuxer(video, buf, info)
		}
	}

	/** Muss mit [lock] aufgerufen werden, nachdem der Muxer laeuft */
	private fun writeToMuxer(video: Boolean, buf: ByteBuffer, info: MediaCodec.BufferInfo)
	{
		val m = muxer ?: return
		val track = if(video) videoTrack else audioTrack
		if(track < 0 || (!video && audioDropped))
			return
		// Zeitstempel je Spur nur vorwaerts
		var pts = info.presentationTimeUs
		if(video)
		{
			if(pts <= lastVideoPts)
				pts = lastVideoPts + 1
			lastVideoPts = pts
		}
		else
		{
			if(pts <= lastAudioPts)
				pts = lastAudioPts + 1
			lastAudioPts = pts
		}
		val out = MediaCodec.BufferInfo().apply { set(info.offset, info.size, pts, info.flags) }
		buf.position(info.offset)
		buf.limit(info.offset + info.size)
		try
		{
			m.writeSampleData(track, buf, out)
		}
		catch(e: Exception)
		{
			Log.e(TAG, "writeSampleData failed", e)
		}
	}

	/** Beendet die Aufnahme; gibt die Datei zurueck, oder null, wenn nichts Brauchbares entstanden ist */
	fun stop(): File?
	{
		running = false
		// Weckt ein wartendes read() auf, falls gerade kein Ton kommt
		try { audioRecord?.stop() } catch(e: Exception) {}
		videoThread?.join(5000)
		audioThread?.join(5000)
		try { display?.release() } catch(e: Exception) {}
		display = null
		try { videoCodec?.stop() } catch(e: Exception) {}
		try { videoCodec?.release() } catch(e: Exception) {}
		videoCodec = null
		try { audioCodec?.stop() } catch(e: Exception) {}
		try { audioCodec?.release() } catch(e: Exception) {}
		audioCodec = null
		val ok = synchronized(lock) {
			val m = muxer
			var stopped = false
			if(m != null && muxerStarted && lastVideoPts >= 0)
			{
				stopped = try
				{
					m.stop()
					true
				}
				catch(e: Exception)
				{
					Log.e(TAG, "Muxer stop failed", e)
					false
				}
			}
			try { m?.release() } catch(e: Exception) {}
			muxer = null
			stopped
		}
		return if(ok && file.length() > 0) file else null
	}

	/** Ob der Ton wirklich mit aufgenommen wurde */
	val hasAudio get() = synchronized(lock) { audioTrack >= 0 && !audioDropped }
}
