package com.artkashin.aiwalkingguide.group

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Convert only the current synthesized WAV into the same 50 ms blocks as GroupMixer.
 * The player clock chooses the block, so slow readers never replay a backlog. */
internal class StoryPcm(bytes: ByteArray) {
    private val wav = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val channels: Int
    private val rate: Int
    private val start: Int
    private val samples: Int

    init {
        require(bytes.size >= 44 && String(bytes,0,4,Charsets.US_ASCII)=="RIFF" &&
            String(bytes,8,4,Charsets.US_ASCII)=="WAVE")
        var fmt = 0
        var data = 0
        var length = 0
        var at = 12
        while (at <= bytes.size-8) {
            val size = wav.getInt(at+4)
            require(size in 0..bytes.size-at-8)
            when (String(bytes,at,4,Charsets.US_ASCII)) {
                "fmt " -> { require(size>=16); fmt=at+8 }
                "data" -> { data=at+8; length=size; break }
            }
            at += 8 + size + size%2
        }
        require(fmt>0 && data>0 && wav.getShort(fmt).toInt()==1 && wav.getShort(fmt+14).toInt()==16)
        channels=wav.getShort(fmt+2).toInt()
        rate=wav.getInt(fmt+4)
        require(channels in 1..2 && rate in 8000..96000)
        start=data
        samples=length/(2*channels)
        require(samples>0)
    }

    private fun sample(index: Int): Int {
        val offset=start+index*2*channels
        val left=wav.getShort(offset).toInt()
        return if(channels==1) left else (left+wav.getShort(offset+2).toInt())/2
    }

    fun block(number: Int): ByteArray? {
        require(number>=0)
        val first=number*1200L*rate
        if(first>=samples*24000L) return null
        val frame=ByteBuffer.allocate(2402)
        frame.putShort(2402.toShort()).order(ByteOrder.LITTLE_ENDIAN)
        repeat(1200) { i ->
            val t=first+i.toLong()*rate
            val index=(t/24000).toInt()
            if(index>=samples) return@repeat
            val a=sample(index)
            val b=sample(minOf(index+1,samples-1))
            frame.putShort((a+(b-a)*(t%24000)/24000).toShort())
        }
        return frame.array()
    }
}
