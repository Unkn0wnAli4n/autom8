package dev.autom8.data

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Bounded read that also works on API 26; one extra byte detects oversized input. */
fun InputStream.readBounded(limit: Int): ByteArray {
    val out=ByteArrayOutputStream(minOf(limit,8192))
    val buffer=ByteArray(8192)
    while(out.size()<=limit) {
        val n=read(buffer,0,minOf(buffer.size,limit+1-out.size()))
        if(n<0) break
        if(n>0) out.write(buffer,0,n)
    }
    return out.toByteArray()
}
