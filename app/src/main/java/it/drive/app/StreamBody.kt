package it.drive.app

import okhttp3.MediaType
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.IOException
import java.io.OutputStream

/**
 * Request body written straight to the network, so an upload never has to fit in memory.
 * The source can be read only once: OkHttp must not silently retry it.
 */
internal class StreamBody(
    private val type: MediaType?,
    private val length: Long,
    private val writer: (OutputStream) -> Unit
) : RequestBody() {
    override fun contentType(): MediaType? = type
    override fun contentLength(): Long = length
    override fun isOneShot(): Boolean = true
    @Throws(IOException::class)
    override fun writeTo(sink: BufferedSink) {
        // The sink belongs to OkHttp: flush what was written, never close it here.
        val out = sink.outputStream()
        writer(out)
        out.flush()
    }
}
