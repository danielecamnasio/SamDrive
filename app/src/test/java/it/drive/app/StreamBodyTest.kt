package it.drive.app

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.blackholeSink
import okio.buffer
import org.junit.Test
import org.junit.Assert.*
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class StreamBodyTest {
    private val chunk=ByteArray(65536){it.toByte()}
    private fun writeAll(total:Long,out:java.io.OutputStream){
        var left=total
        while(left>0){val n=minOf(left,chunk.size.toLong()).toInt();out.write(chunk,0,n);left-=n}
    }
    /** Minimal HTTP server: reads headers, then the declared body, and reports what it received. */
    private fun put(body:StreamBody,status:String="201 Created"):Triple<Int,Long,Long>{
        ServerSocket(0,1,InetAddress.getLoopbackAddress()).use{server->
            var declared=-1L;var received=0L
            val worker=thread{
                runCatching{server.accept().use{s->
                    val input=s.getInputStream().buffered()
                    val line=StringBuilder()
                    while(true){
                        val c=input.read();if(c<0)return@use
                        if(c=='\n'.code){
                            val h=line.toString().trim();line.clear()
                            if(h.isEmpty())break
                            if(h.startsWith("Content-Length:",true))declared=h.substringAfter(':').trim().toLong()
                        }else line.append(c.toChar())
                    }
                    val bytes=ByteArray(65536)
                    while(received<declared){val n=input.read(bytes);if(n<0)return@use;received+=n}
                    s.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: 0\r\n\r\n".toByteArray())
                }}
            }
            try{
                val url="http://127.0.0.1:"+server.localPort+"/file"
                val code=OkHttpClient().newCall(Request.Builder().url(url).put(body).build()).execute().use{it.code}
                worker.join(5000)
                return Triple(code,declared,received)
            }finally{server.close();worker.join(5000)}
        }
    }
    @Test fun bodyLargerThanMemoryIsStreamed(){
        val total=Runtime.getRuntime().maxMemory()+chunk.size
        val sink=blackholeSink().buffer()
        StreamBody(null,total){writeAll(total,it)}.writeTo(sink)
    }
    @Test fun serverReceivesExactLengthAndBody(){
        val total=20_000_003L
        assertEquals(Triple(201,total,total),put(StreamBody("video/mp4".toMediaType(),total){writeAll(total,it)}))
    }
    @Test fun emptyFileIsAccepted(){
        assertEquals(Triple(201,0L,0L),put(StreamBody(null,0){}))
    }
    @Test fun serverErrorIsReported(){
        assertEquals(413,put(StreamBody(null,1000){writeAll(1000,it)},"413 Too Large").first)
    }
    @Test fun cancellationStopsUploadWithoutRetry(){
        var runs=0
        assertThrows(InterruptedIOException::class.java){
            put(StreamBody(null,10_000_000){runs++;writeAll(200_000,it);throw InterruptedIOException("Trasferimento annullato")})
        }
        assertEquals(1,runs)
    }
    @Test fun wrongLengthFailsInsteadOfTruncating(){
        assertThrows(IOException::class.java){put(StreamBody(null,1000){writeAll(500,it)})}
        assertThrows(IOException::class.java){put(StreamBody(null,1000){writeAll(1500,it)})}
    }
}
