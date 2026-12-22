package com.lumaplay.app.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.TimeUnit

data class DlnaDevice(
    val friendlyName: String,
    val host: String,
    val controlUrl: String,
    val serviceType: String = "urn:schemas-upnp-org:service:AVTransport:1"
)

object DlnaCaster {

    private val http = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    suspend fun discoverDevices(timeoutMs: Int = 2200): List<DlnaDevice> = withContext(Dispatchers.IO) {
        val locations = linkedSetOf<String>()
        val searchMsg = (
            "M-SEARCH * HTTP/1.1\r\n" +
            "HOST: 239.255.255.250:1900\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "MX: 2\r\n" +
            "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n"
        ).toByteArray()

        runCatching {
            DatagramSocket().use { sock ->
                sock.soTimeout = 500
                sock.broadcast = true
                val target = InetAddress.getByName("239.255.255.250")
                sock.send(DatagramPacket(searchMsg, searchMsg.size, target, 1900))
                val deadline = System.currentTimeMillis() + timeoutMs
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < deadline) {
                    val pkt = DatagramPacket(buf, buf.size)
                    try {
                        sock.receive(pkt)
                        val resp = String(pkt.data, 0, pkt.length)
                        val loc = Regex("(?im)^LOCATION:\\s*(.+)$").find(resp)?.groupValues?.get(1)?.trim()
                        if (!loc.isNullOrBlank()) locations.add(loc)
                    } catch (_: Exception) {
                        // continue until deadline
                    }
                }
            }
        }

        val devices = mutableListOf<DlnaDevice>()
        val seenHosts = mutableSetOf<String>()
        for (loc in locations) {
            parseDevice(loc)?.let { dev ->
                if (seenHosts.add("${dev.host}|${dev.friendlyName}")) {
                    devices.add(dev)
                }
            }
        }
        devices
    }

    private fun parseDevice(locationUrl: String): DlnaDevice? = runCatching {
        val req = Request.Builder().url(locationUrl).build()
        val xml = http.newCall(req).execute().use { if (it.isSuccessful) it.body?.string() else null } ?: return null
        val name = Regex("<friendlyName>(.*?)</friendlyName>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(xml)?.groupValues?.get(1)?.trim() ?: URL(locationUrl).host

        // Find AVTransport service block
        val svcRegex = Regex("<service>.*?AVTransport.*?</service>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val svcBlock = svcRegex.find(xml)?.value ?: return null
        val ctrl = Regex("<controlURL>(.*?)</controlURL>", RegexOption.IGNORE_CASE).find(svcBlock)?.groupValues?.get(1)?.trim() ?: return null
        val stype = Regex("<serviceType>(.*?)</serviceType>", RegexOption.IGNORE_CASE).find(svcBlock)?.groupValues?.get(1)?.trim()
            ?: "urn:schemas-upnp-org:service:AVTransport:1"

        val base = URL(locationUrl)
        val fullCtrl = if (ctrl.startsWith("http", ignoreCase = true)) ctrl else URL(base, ctrl).toString()
        DlnaDevice(friendlyName = name, host = base.host, controlUrl = fullCtrl, serviceType = stype)
    }.getOrNull()

    private fun escXml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private suspend fun sendSoap(dev: DlnaDevice, action: String, innerXml: String): Boolean = withContext(Dispatchers.IO) {
        val envelope = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
              <s:Body>
                <u:$action xmlns:u="${dev.serviceType}">
                  $innerXml
                </u:$action>
              </s:Body>
            </s:Envelope>
        """.trimIndent()
        val req = Request.Builder()
            .url(dev.controlUrl)
            .header("SOAPACTION", "\"${dev.serviceType}#$action\"")
            .post(envelope.toRequestBody("text/xml; charset=utf-8".toMediaType()))
            .build()
        runCatching { http.newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
    }

    suspend fun castMedia(dev: DlnaDevice, mediaUrl: String, title: String): Boolean {
        val didl = escXml(
            """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"><item id="0" parentID="-1" restricted="1"><dc:title>${escXml(title)}</dc:title><upnp:class>object.item.videoItem</upnp:class><res protocolInfo="http-get:*:video/*:*">${escXml(mediaUrl)}</res></item></DIDL-Lite>"""
        )
        val setOk = sendSoap(
            dev,
            "SetAVTransportURI",
            "<InstanceID>0</InstanceID><CurrentURI>${escXml(mediaUrl)}</CurrentURI><CurrentURIMetaData>$didl</CurrentURIMetaData>"
        )
        if (!setOk) return false
        return sendSoap(dev, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>")
    }

    suspend fun pause(dev: DlnaDevice): Boolean = sendSoap(dev, "Pause", "<InstanceID>0</InstanceID>")
    suspend fun play(dev: DlnaDevice): Boolean = sendSoap(dev, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>")
    suspend fun stop(dev: DlnaDevice): Boolean = sendSoap(dev, "Stop", "<InstanceID>0</InstanceID>")
}
