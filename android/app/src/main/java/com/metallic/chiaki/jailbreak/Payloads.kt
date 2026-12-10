// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
// Fox Remote: Payloads fuer gejailbreakte PS5, damit Remote Play ohne PSN-Konto geht (Design by Mr.Fox)

package com.metallic.chiaki.jailbreak

import android.content.Context
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream

/** Ein Payload, den Fox Remote direkt vom GitHub-Release seiner Entwickler laedt */
class PayloadSource(val title: String, val url: String, val fileName: String)

/** Fehler mit einer Meldung, die man so anzeigen kann */
class PayloadException(message: String): IOException(message)

object Payloads
{
	/** Erzeugt den Kopplungs-Code ohne PSN und gibt Code und Konto-ID aus (idlesauce) */
	val GET_PIN = PayloadSource("rp-get-pin",
		"https://github.com/idlesauce/ps5-remoteplay-get-pin/releases/latest/download/rp-get-pin.elf", "rp-get-pin.elf")
	/** Webserver, der Homebrew wie OffAct und LinkDev auf dem Fernseher startet (ps5-payload-dev, GPLv3) */
	val WEBSRV = PayloadSource("websrv",
		"https://github.com/ps5-payload-dev/websrv/releases/latest/download/websrv-ps5.elf", "websrv-ps5.elf")
	/** Aktiviert ein PS5-Konto offline, mit einer selbst erzeugten Konto-ID (ps5-payload-dev, GPLv3) */
	val OFFACT = PayloadSource("OffAct",
		"https://github.com/ps5-payload-dev/offact/releases/latest/download/OffAct.zip", "OffAct.zip")
	/** Zeigt Kopplungs-Code und Konto-ID auf dem Fernseher (ps5-payload-dev, GPLv3) */
	val LINKDEV = PayloadSource("LinkDev",
		"https://github.com/ps5-payload-dev/linkdev/releases/latest/download/LinkDev.zip", "LinkDev.zip")

	/** FTP-Server fuer die PS5, falls etaHEN keinen laufen hat (ps5-payload-dev, GPLv3), Port 2121 */
	val FTPSRV = PayloadSource("ftpsrv",
		"https://github.com/ps5-payload-dev/ftpsrv/releases/latest/download/ftpsrv-ps5.elf", "ftpsrv-ps5.elf")
	const val FTPSRV_PORT = 2121

	const val DEFAULT_LOADER_PORT = 9021
	const val DEFAULT_FTP_PORT = 1337
	const val WEBSRV_PORT = 8080
	/** etaHEN: 1337, ftpsrv: 2121 */
	private val FTP_PORTS = listOf(1337, 2121)
	/** elfldr und etaHEN: 9021, manche etaHEN-Versionen: 9027 */
	val LOADER_PORTS = listOf(9021, 9027)

	/** Nach so langer Zeit wird die gespeicherte Datei neu von GitHub geholt */
	private const val MAX_AGE_MS = 3L * 24 * 60 * 60 * 1000

	fun size(bytes: Long) = if(bytes >= 1024 * 1024) "%.1f MB".format(bytes / 1048576.0) else "${(bytes + 1023) / 1024} KB"

	/**
	 * Gibt die Datei des Payloads zurueck: frisch von GitHub, oder die gespeicherte, wenn sie noch
	 * neu genug ist oder der Download nicht klappt.
	 */
	fun fetch(context: Context, src: PayloadSource, log: (String) -> Unit): File
	{
		val dir = File(context.filesDir, "payloads").apply { mkdirs() }
		val file = File(dir, src.fileName)
		if(file.length() > 0 && System.currentTimeMillis() - file.lastModified() < MAX_AGE_MS)
		{
			log("${src.title}: gespeicherte Version (${size(file.length())})")
			return file
		}
		log("${src.title}: wird von GitHub geladen …")
		val part = File(dir, src.fileName + ".part")
		try
		{
			download(src.url, part)
			if(file.exists())
				file.delete()
			if(!part.renameTo(file))
				throw IOException("Datei konnte nicht gespeichert werden")
			log("${src.title}: geladen (${size(file.length())})")
			return file
		}
		catch(e: Exception)
		{
			part.delete()
			if(file.length() > 0)
			{
				log("${src.title}: Download ging nicht (${e.message}), nehme die gespeicherte Version")
				return file
			}
			throw PayloadException("${src.title} konnte nicht geladen werden (${e.message}). Hat das Handy Internet?")
		}
	}

	private fun download(url: String, out: File)
	{
		val c = URL(url).openConnection() as HttpURLConnection
		try
		{
			c.connectTimeout = 15000
			c.readTimeout = 30000
			c.instanceFollowRedirects = true
			c.setRequestProperty("User-Agent", "FoxRemote")
			if(c.responseCode != 200)
				throw IOException("HTTP ${c.responseCode}")
			c.inputStream.use { input -> FileOutputStream(out).use { input.copyTo(it, 65536) } }
			if(out.length() < 1024)
				throw IOException("Datei zu klein")
		}
		finally
		{
			c.disconnect()
		}
	}

	/**
	 * Schickt einen Payload an den ELF-Loader der PS5. Mit [onLine] wird danach die Ausgabe des
	 * Payloads (stdout) zeilenweise gelesen, bis die PS5 die Verbindung schliesst, [stop] gesetzt
	 * wird oder [maxMs] vorbei sind.
	 */
	fun send(host: String, port: Int, data: ByteArray, maxMs: Long = 0, stop: AtomicBoolean? = null,
		onLine: ((String) -> Unit)? = null)
	{
		val socket = Socket()
		try
		{
			try
			{
				socket.connect(InetSocketAddress(host, port), 5000)
			}
			catch(e: IOException)
			{
				throw PayloadException("Keine Verbindung zu $host:$port. Läuft der Payload-Loader (elfldr oder etaHEN) auf der PS5, und ist das Handy im selben WLAN?")
			}
			socket.soTimeout = 500
			socket.getOutputStream().apply {
				write(data)
				flush()
			}
			try { socket.shutdownOutput() } catch(e: IOException) {}
			if(onLine == null)
			{
				// Kurz warten, damit der Loader alles abholt, bevor die Verbindung zugeht
				Thread.sleep(1500)
				return
			}
			val input = socket.getInputStream()
			val buf = ByteArray(4096)
			val line = StringBuilder()
			val end = System.currentTimeMillis() + maxMs
			while(System.currentTimeMillis() < end && stop?.get() != true)
			{
				val n = try { input.read(buf) } catch(e: SocketTimeoutException) { continue }
				if(n < 0)
					break
				for(i in 0 until n)
				{
					val c = (buf[i].toInt() and 0xff).toChar()
					if(c == '\n' || c == '\r')
					{
						if(line.isNotBlank())
							onLine(line.toString().trim())
						line.setLength(0)
					}
					else if(c != '\u0000')
						line.append(c)
				}
			}
			if(line.isNotBlank())
				onLine(line.toString().trim())
		}
		finally
		{
			try { socket.close() } catch(e: IOException) {}
		}
	}

	/** Schickt den Payload an den ersten offenen Loader-Port: erst [port], dann die ueblichen */
	fun loaderPort(host: String, port: Int): Int
	{
		for(p in (listOf(port) + LOADER_PORTS).distinct())
			if(isOpen(host, p, 2500))
				return p
		throw PayloadException("Kein Payload-Loader auf $host gefunden (Port ${(listOf(port) + LOADER_PORTS).distinct().joinToString(", ")}). Ist die PS5 gejailbreakt und läuft elfldr oder etaHEN?")
	}

	fun isOpen(host: String, port: Int, timeoutMs: Int): Boolean = try
	{
		Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
		true
	}
	catch(e: IOException)
	{
		false
	}

	/** Einfache HTTP-Anfrage ueber einen Socket (websrv kann kein HTTPS); Statuscode oder -1 */
	fun httpStatus(host: String, port: Int, path: String, timeoutMs: Int): Int = try
	{
		Socket().use { s ->
			s.connect(InetSocketAddress(host, port), minOf(timeoutMs, 5000))
			s.soTimeout = timeoutMs
			s.getOutputStream().write("GET $path HTTP/1.0\r\nHost: $host:$port\r\nConnection: close\r\n\r\n".toByteArray())
			val status = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1)).readLine()
			status?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: -1
		}
	}
	catch(e: IOException)
	{
		-1
	}

	/** Startet websrv auf der PS5, falls es nicht schon laeuft */
	fun ensureWebsrv(context: Context, host: String, loaderPort: Int, log: (String) -> Unit)
	{
		if(httpStatus(host, WEBSRV_PORT, "/version", 2500) == 200)
		{
			log("websrv läuft schon auf der PS5")
			return
		}
		val elf = fetch(context, WEBSRV, log)
		val port = loaderPort(host, loaderPort)
		log("Starte websrv über Port $port …")
		send(host, port, elf.readBytes())
		val end = System.currentTimeMillis() + 25000
		while(System.currentTimeMillis() < end)
		{
			if(httpStatus(host, WEBSRV_PORT, "/version", 2500) == 200)
			{
				log("websrv läuft (Port $WEBSRV_PORT)")
				return
			}
			Thread.sleep(1000)
		}
		throw PayloadException("websrv antwortet nicht auf Port $WEBSRV_PORT. Starte die PS5 neu, jailbreake sie wieder und versuch es nochmal.")
	}

	/**
	 * Gibt den Port eines laufenden FTP-Servers zurueck; laeuft keiner, startet Fox Remote ftpsrv
	 * ueber den Payload-Loader und wartet, bis er auf Port 2121 antwortet.
	 */
	fun ensureFtp(context: Context, host: String, loaderPort: Int, ftpPort: Int, log: (String) -> Unit): Int
	{
		(listOf(ftpPort) + FTP_PORTS).distinct().firstOrNull { isOpen(host, it, 2000) }?.let {
			log("FTP-Server läuft (Port $it)")
			return it
		}
		log("Kein FTP-Server gefunden, starte ftpsrv …")
		val elf = fetch(context, FTPSRV, log)
		val port = loaderPort(host, loaderPort)
		send(host, port, elf.readBytes())
		val end = System.currentTimeMillis() + 20000
		while(System.currentTimeMillis() < end)
		{
			if(isOpen(host, FTPSRV_PORT, 1500))
			{
				log("ftpsrv läuft (Port $FTPSRV_PORT)")
				return FTPSRV_PORT
			}
			Thread.sleep(1000)
		}
		throw PayloadException("ftpsrv antwortet nicht auf Port $FTPSRV_PORT. Starte die PS5 neu, jailbreake sie wieder und versuch es nochmal.")
	}

	/** Liest ein Homebrew-ZIP (z. B. OffAct.zip) ein: Pfad im Ordner und Inhalt */
	private fun unzip(zip: File, folder: String): List<Pair<String, ByteArray>>
	{
		val out = mutableListOf<Pair<String, ByteArray>>()
		ZipInputStream(zip.inputStream().buffered()).use { z ->
			while(true)
			{
				val e = z.nextEntry ?: break
				if(e.isDirectory)
					continue
				val bytes = ByteArrayOutputStream().also { z.copyTo(it, 65536) }.toByteArray()
				out.add(e.name.removePrefix("/") to bytes)
			}
		}
		// Manche Archive haben noch einen Ordner mit dem Namen des Programms drumherum
		if(out.isNotEmpty() && out.all { it.first.startsWith("$folder/") })
			return out.map { it.first.removePrefix("$folder/") to it.second }
		return out.filter { !it.first.contains("..") }
	}

	/**
	 * Uebertraegt ein Homebrew per FTP nach /data/homebrew/[folder] (dort sucht websrv danach)
	 * und gibt den Pfad seiner .elf-Datei auf der PS5 zurueck.
	 */
	fun uploadHomebrew(host: String, ftpPort: Int, folder: String, zip: File, log: (String) -> Unit): String
	{
		val files = unzip(zip, folder)
		val elf = files.firstOrNull { it.first.endsWith(".elf", true) && !it.first.contains('/') }
			?: throw PayloadException("Im Archiv von $folder ist keine .elf-Datei.")
		val ports = (listOf(ftpPort) + FTP_PORTS).distinct()
		val port = ports.firstOrNull { isOpen(host, it, 2500) }
			?: throw PayloadException("Kein FTP-Server auf $host gefunden (Port ${ports.joinToString(", ")}). Schalte FTP in etaHEN ein oder sende ftpsrv.")
		val base = "/data/homebrew/$folder"
		val f = FTPClient()
		f.connectTimeout = 6000
		f.defaultTimeout = 20000
		f.setDataTimeout(30000)
		try
		{
			log("FTP: verbinde mit $host:$port …")
			f.connect(host, port)
			if(!f.login("anonymous", "fox@remote"))
				throw PayloadException("FTP-Anmeldung abgelehnt: ${f.replyString?.trim()}")
			f.enterLocalPassiveMode()
			f.setFileType(FTP.BINARY_FILE_TYPE)
			f.bufferSize = 256 * 1024
			val made = mutableSetOf<String>()
			for((name, bytes) in files)
			{
				val remote = "$base/$name"
				mkdirs(f, remote.substringBeforeLast('/'), made)
				if(remoteSize(f, remote) == bytes.size.toLong())
				{
					log("FTP: $name ist schon auf der PS5")
					continue
				}
				log("FTP: übertrage $name (${size(bytes.size.toLong())}) …")
				if(!f.storeFile(remote, ByteArrayInputStream(bytes)))
					throw PayloadException("FTP: $name konnte nicht übertragen werden: ${f.replyString?.trim()}")
			}
			try { f.logout() } catch(e: IOException) {}
			return "$base/${elf.first}"
		}
		catch(e: PayloadException)
		{
			throw e
		}
		catch(e: IOException)
		{
			throw PayloadException("FTP-Fehler: ${e.message}")
		}
		finally
		{
			if(f.isConnected)
				try { f.disconnect() } catch(e: IOException) {}
		}
	}

	private fun mkdirs(f: FTPClient, path: String, made: MutableSet<String>)
	{
		var cur = ""
		for(part in path.split('/').filter { it.isNotEmpty() })
		{
			cur += "/$part"
			if(made.add(cur))
				f.makeDirectory(cur) // Fehler heisst meist: gibt es schon
		}
	}

	private fun remoteSize(f: FTPClient, path: String): Long = try
	{
		if(f.sendCommand("SIZE", path) == 213)
			f.replyString.trim().substringAfter(' ').trim().toLongOrNull() ?: -1
		else
			-1
	}
	catch(e: IOException)
	{
		-1
	}

	/** Startet ein Homebrew ueber websrv auf dem Fernseher (laufendes Spiel wird beendet) */
	fun launchHomebrew(host: String, elfPath: String)
	{
		val cwd = elfPath.substringBeforeLast('/')
		val query = "/hbldr?path=" + URLEncoder.encode(elfPath, "UTF-8") + "&cwd=" + URLEncoder.encode(cwd, "UTF-8")
		val status = httpStatus(host, WEBSRV_PORT, query, 45000)
		if(status != 200)
			throw PayloadException(if(status < 0) "websrv hat nicht geantwortet." else "websrv konnte das Programm nicht starten (HTTP $status).")
	}
}
