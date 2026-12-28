package app.lumio.ui

import android.os.Handler
import android.os.Looper
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

/**
 * Kleiner Webserver im Heimnetz: Zugangsdaten bequem am Handy eintippen statt mit der Fernbedienung.
 * Laeuft nur, solange der Einrichtungs-Bildschirm offen ist.
 */
class PhoneSetup(private val onData: (Map<String, String>) -> Unit) {
    private var server: ServerSocket? = null
    private val main = Handler(Looper.getMainLooper())

    fun start(): String? {
        val ss = try { ServerSocket(8088) } catch (_: Exception) { try { ServerSocket(0) } catch (_: Exception) { return null } }
        server = ss
        Thread {
            while (!ss.isClosed) {
                try {
                    val s = ss.accept()
                    Thread { handle(s) }.apply { isDaemon = true }.start()
                } catch (_: Exception) { break }
            }
        }.apply { isDaemon = true }.start()
        val ip = localIp() ?: return null
        return "http://$ip:${ss.localPort}"
    }

    fun stop() { try { server?.close() } catch (_: Exception) {} }

    private fun localIp(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && it.isSiteLocalAddress }?.hostAddress
    } catch (_: Exception) { null }

    private fun handle(s: Socket) {
        try {
            s.soTimeout = 8000
            val inp = s.getInputStream()
            val head = ByteArrayOutputStream()
            var last4 = 0
            while (true) {
                val b = inp.read()
                if (b < 0) break
                head.write(b)
                last4 = (last4 shl 8) or b
                if (last4 == 0x0D0A0D0A) break
                if (head.size() > 16384) return
            }
            val h = head.toString("UTF-8")
            val first = h.lineSequence().firstOrNull() ?: return
            val len = Regex("(?i)content-length:\\s*(\\d+)").find(h)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val out = s.getOutputStream()
            if (first.startsWith("POST") && len in 1..20000) {
                val body = ByteArray(len)
                var n = 0
                while (n < len) { val r = inp.read(body, n, len - n); if (r < 0) break; n += r }
                val m = String(body, 0, n, Charsets.UTF_8).split('&').mapNotNull {
                    val kv = it.split('=', limit = 2)
                    if (kv.size == 2) URLDecoder.decode(kv[0], "UTF-8") to URLDecoder.decode(kv[1], "UTF-8") else null
                }.toMap()
                main.post { onData(m) }
                send(out, "<h2>Gespeichert.</h2><p>Schau jetzt auf den Fernseher - Lumio laedt deine Mediathek.</p>")
            } else {
                send(out, FORM)
            }
            out.flush()
        } catch (_: Exception) {
        } finally {
            try { s.close() } catch (_: Exception) {}
        }
    }

    private fun send(out: java.io.OutputStream, body: String) {
        val html = "<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>" +
            "<style>body{font-family:sans-serif;background:#0b0d12;color:#fff;max-width:480px;margin:0 auto;padding:20px}" +
            "input{width:100%;box-sizing:border-box;padding:14px;margin:6px 0 14px;border-radius:10px;border:1px solid #333;background:#151922;color:#fff;font-size:16px}" +
            "button{width:100%;padding:16px;border:0;border-radius:26px;background:#7c5cff;color:#fff;font-size:17px;font-weight:700}" +
            "label{color:#a7adbb;font-size:13px}h1{letter-spacing:-1px}</style></head><body>$body</body></html>"
        val b = html.toByteArray(Charsets.UTF_8)
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n").toByteArray())
        out.write(b)
    }

    private companion object {
        const val FORM = "<h1>Lumio</h1><form method=post action=/save>" +
            "<label>Server (leer lassen, wenn schon hinterlegt)</label><input name=server placeholder='http://example.com:8080' autocapitalize=none>" +
            "<label>Benutzername</label><input name=user autocapitalize=none>" +
            "<label>Passwort</label><input name=pass autocapitalize=none>" +
            "<label>oder M3U-Link</label><input name=m3u autocapitalize=none>" +
            "<label>TMDB-Key (optional)</label><input name=tmdb autocapitalize=none>" +
            "<label>OMDb-Key (optional, IMDb)</label><input name=omdb autocapitalize=none>" +
            "<button>An den Fernseher senden</button></form>"
    }
}
