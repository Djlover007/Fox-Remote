// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
// Fox Remote: Netz-Hilfen – unterwegs erkennen, PS5 erreichbar?, Datenverbrauch (Design by Mr.Fox)

package com.metallic.chiaki.common

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.Process
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

object FoxNetwork
{
	/** Gerade per VPN oder Mobilfunk verbunden, also eher unterwegs mit weniger Bandbreite */
	fun isAway(context: Context): Boolean = try
	{
		val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
		val caps = cm.getNetworkCapabilities(cm.activeNetwork)
		caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
			|| caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))
	}
	catch(e: Exception)
	{
		false
	}

	fun isVpn(context: Context): Boolean = try
	{
		val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
		cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
	}
	catch(e: Exception)
	{
		false
	}

	/** Akku unter 20 % und laedt nicht, oder der Energiesparmodus des Handys ist an */
	fun isBatteryLow(context: Context): Boolean = try
	{
		val pm = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
		val bm = context.getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager
		val level = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
		pm.isPowerSaveMode || (level in 1..20 && !bm.isCharging)
	}
	catch(e: Exception)
	{
		false
	}

	enum class PingResult { READY, STANDBY, OFF_OR_UNREACHABLE }

	/**
	 * Fragt die PS5 direkt unter ihrer IP (Unicast, klappt auch ueber VPN) mit dem
	 * Such-Protokoll von Remote Play: an → „200 Ok“, Ruhemodus → „620 Server Standby“.
	 * Laeuft blockierend, nur im Hintergrund aufrufen.
	 */
	fun pingConsole(host: String, timeoutMs: Int = 2500): PingResult
	{
		val addr = try { InetAddress.getByName(host) } catch(e: Exception) { return PingResult.OFF_OR_UNREACHABLE }
		// PS5 auf 9302, PS4 auf 987
		for((port, version) in listOf(9302 to "00030010", 987 to "00020020"))
		{
			try
			{
				DatagramSocket().use { s ->
					s.soTimeout = timeoutMs
					val msg = "SRCH * HTTP/1.1\ndevice-discovery-protocol-version:$version\n".toByteArray()
					s.send(DatagramPacket(msg, msg.size, addr, port))
					val buf = ByteArray(2048)
					val p = DatagramPacket(buf, buf.size)
					s.receive(p)
					val reply = String(buf, 0, p.length, Charsets.ISO_8859_1)
					if(reply.contains("200"))
						return PingResult.READY
					if(reply.contains("620"))
						return PingResult.STANDBY
				}
			}
			catch(e: SocketTimeoutException) {}
			catch(e: Exception) {}
		}
		// Ohne Antwort aufs Such-Paket: laeuft Remote Play trotzdem (TCP 9295)?
		return try
		{
			Socket().use { it.connect(InetSocketAddress(addr, 9295), timeoutMs) }
			PingResult.READY
		}
		catch(e: Exception)
		{
			PingResult.OFF_OR_UNREACHABLE
		}
	}

	/** Bytes, die diese App insgesamt empfangen und gesendet hat (seit dem Handy-Start) */
	fun appTrafficBytes(): Long
	{
		val uid = Process.myUid()
		val rx = TrafficStats.getUidRxBytes(uid)
		val tx = TrafficStats.getUidTxBytes(uid)
		if(rx < 0 || tx < 0)
			return -1
		return rx + tx
	}

	fun formatBytes(bytes: Long): String = when
	{
		bytes >= 1024L * 1024 * 1024 -> "%.2f GB".format(bytes / 1073741824.0)
		bytes >= 1024L * 1024 -> "%.0f MB".format(bytes / 1048576.0)
		else -> "%.0f KB".format(bytes / 1024.0)
	}
}
