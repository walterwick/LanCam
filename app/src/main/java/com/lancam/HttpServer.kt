package com.lancam

import android.content.Context
import android.util.Log
import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject

class HttpServer(
    port: Int,
    context: Context,
    private val callbacks: Callbacks
) : NanoHTTPD(port) {

    interface Callbacks {
        fun onOffer(sdp: String): String
        fun onClose()
        fun onState(): JSONObject
        fun onControl(body: JSONObject): JSONObject
    }

    private val pageHtml: String =
        context.assets.open("viewer.html").use { String(it.readBytes(), Charsets.UTF_8) }

    override fun serve(session: IHTTPSession): Response {
        return try {
            when (session.uri) {
                "/", "/index.html" -> {
                    if (session.method == Method.GET) {
                        newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", pageHtml).apply {
                            addHeader("Cache-Control", "no-store")
                        }
                    } else {
                        methodNotAllowed()
                    }
                }

                "/offer" -> if (session.method == Method.POST) handleOffer(session) else methodNotAllowed()
                "/close" -> if (session.method == Method.POST) handleClose(session) else methodNotAllowed()
                "/state" -> if (session.method == Method.GET) handleState() else methodNotAllowed()
                "/control" -> if (session.method == Method.POST) handleControl(session) else methodNotAllowed()
                "/favicon.ico" -> newFixedLengthResponse(Response.Status.NO_CONTENT, MIME_PLAINTEXT, "")
                else -> newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "not found")
            }
        } catch (t: Throwable) {
            Log.e("LanCam", "http error", t)
            json(Response.Status.INTERNAL_ERROR, JSONObject().put("error", t.message ?: "error").toString())
        }
    }

    private fun handleOffer(session: IHTTPSession): Response {
        val body = readBody(session)
        val sdp = try {
            JSONObject(body).optString("sdp")
        } catch (t: Throwable) {
            ""
        }
        if (sdp.isBlank()) {
            return json(Response.Status.BAD_REQUEST, JSONObject().put("error", "missing sdp").toString())
        }
        val answer = callbacks.onOffer(sdp)
        return json(Response.Status.OK, JSONObject().put("sdp", answer).toString())
    }

    private fun handleClose(session: IHTTPSession): Response {
        readBody(session)
        callbacks.onClose()
        return json(Response.Status.OK, "{\"ok\":true}")
    }

    private fun handleState(): Response {
        val state = try {
            callbacks.onState()
        } catch (t: Throwable) {
            return json(Response.Status.INTERNAL_ERROR, JSONObject().put("error", t.message ?: "error").toString())
        }
        return json(Response.Status.OK, state.toString())
    }

    private fun handleControl(session: IHTTPSession): Response {
        val body = readBody(session)
        val request = try {
            JSONObject(body)
        } catch (t: Throwable) {
            return json(Response.Status.BAD_REQUEST, JSONObject().put("error", "invalid json").toString())
        }
        val state = try {
            callbacks.onControl(request)
        } catch (t: IllegalArgumentException) {
            return json(Response.Status.BAD_REQUEST, JSONObject().put("error", t.message ?: "invalid").toString())
        } catch (t: Throwable) {
            return json(Response.Status.INTERNAL_ERROR, JSONObject().put("error", t.message ?: "error").toString())
        }
        return json(Response.Status.OK, state.toString())
    }

    private fun readBody(session: IHTTPSession): String {
        val length = session.headers["content-length"]?.toIntOrNull() ?: 0
        if (length <= 0) return ""
        if (length > 1_000_000) throw IllegalArgumentException("body too large")
        val buffer = ByteArray(length)
        var offset = 0
        val input = session.inputStream
        while (offset < length) {
            val read = input.read(buffer, offset, length - offset)
            if (read < 0) break
            offset += read
        }
        return String(buffer, 0, offset, Charsets.UTF_8)
    }

    private fun methodNotAllowed(): Response =
        json(Response.Status.METHOD_NOT_ALLOWED, "{\"error\":\"method not allowed\"}")

    private fun json(status: Response.IStatus, body: String): Response =
        newFixedLengthResponse(status, "application/json; charset=utf-8", body).apply {
            addHeader("Cache-Control", "no-store")
        }
}
