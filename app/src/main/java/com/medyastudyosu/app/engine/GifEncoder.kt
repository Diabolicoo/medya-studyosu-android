package com.medyastudyosu.app.engine

import java.io.OutputStream

/**
 * Pure-Kotlin GIF89a animated encoder with a compact 6x6x6 RGB + grayscale 256-color palette
 * and standard LZW compression (works on Android & JVM unit tests).
 */
class GifEncoder(
    private val width: Int,
    private val height: Int,
    private val delayCs: Int = 10, // centiseconds (10 = 100ms = 10 fps)
    private val loopCount: Int = 0, // 0 = infinite
) {
    private val palette = ByteArray(256 * 3)
    private var headerWritten = false

    init {
        var idx = 0
        // 6x6x6 color cube (216 colors)
        for (r in 0 until 6) {
            for (g in 0 until 6) {
                for (b in 0 until 6) {
                    palette[idx++] = (r * 51).toByte()
                    palette[idx++] = (g * 51).toByte()
                    palette[idx++] = (b * 51).toByte()
                }
            }
        }
        // 40 grayscale ramp entries
        for (i in 0 until 40) {
            val v = (i * 255 / 39).toByte()
            palette[idx++] = v
            palette[idx++] = v
            palette[idx++] = v
        }
    }

    fun start(out: OutputStream) {
        if (headerWritten) return
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        writeShort(out, width)
        writeShort(out, height)
        // Global Color Table Flag (1), Color Res (7), Sort (0), Size (7 => 256 colors)
        out.write(0xF7)
        out.write(0) // background color index
        out.write(0) // pixel aspect ratio
        out.write(palette)

        // Netscape 2.0 loop extension
        out.write(0x21)
        out.write(0xFF)
        out.write(11)
        out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        out.write(3)
        out.write(1)
        writeShort(out, loopCount)
        out.write(0)
        headerWritten = true
    }

    fun addFrame(out: OutputStream, argbPixels: IntArray) {
        start(out)
        val indexed = ByteArray(width * height)
        for (i in 0 until minOf(argbPixels.size, indexed.size)) {
            val p = argbPixels[i]
            val r = (p ushr 16) and 0xFF
            val g = (p ushr 8) and 0xFF
            val b = p and 0xFF
            if (kotlin.math.abs(r - g) < 10 && kotlin.math.abs(g - b) < 10) {
                val lum = (r * 3 + g * 6 + b) / 10
                val gi = (lum * 39 / 255).coerceIn(0, 39)
                indexed[i] = (216 + gi).toByte()
            } else {
                val rq = (r + 25) / 51
                val gq = (g + 25) / 51
                val bq = (b + 25) / 51
                indexed[i] = (rq.coerceIn(0, 5) * 36 + gq.coerceIn(0, 5) * 6 + bq.coerceIn(0, 5)).toByte()
            }
        }

        // Graphic Control Extension
        out.write(0x21)
        out.write(0xF9)
        out.write(4)
        out.write(0x04) // disposal = do not dispose
        writeShort(out, delayCs.coerceAtLeast(2))
        out.write(0)
        out.write(0)

        // Image Descriptor
        out.write(0x2C)
        writeShort(out, 0)
        writeShort(out, 0)
        writeShort(out, width)
        writeShort(out, height)
        out.write(0)

        lzwEncode(out, indexed, 8)
    }

    fun finish(out: OutputStream) {
        out.write(0x3B)
        out.flush()
    }

    private fun writeShort(out: OutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }

    private fun lzwEncode(out: OutputStream, pixels: ByteArray, minCodeSize: Int) {
        val clearCode = 1 shl minCodeSize
        val eoiCode = clearCode + 1
        var codeSize = minCodeSize + 1
        var nextCode = eoiCode + 1

        out.write(minCodeSize)

        val bitBuf = BitSubBlockWriter(out)
        val table = HashMap<Int, Int>(4096)

        bitBuf.writeCode(clearCode, codeSize)
        if (pixels.isEmpty()) {
            bitBuf.writeCode(eoiCode, codeSize)
            bitBuf.flush()
            out.write(0)
            return
        }

        var prefix = pixels[0].toInt() and 0xFF
        for (i in 1 until pixels.size) {
            val k = pixels[i].toInt() and 0xFF
            val key = (prefix shl 8) or k
            val found = table[key]
            if (found != null) {
                prefix = found
            } else {
                bitBuf.writeCode(prefix, codeSize)
                if (nextCode < 4096) {
                    table[key] = nextCode
                    if (nextCode == (1 shl codeSize) && codeSize < 12) {
                        codeSize++
                    }
                    nextCode++
                } else {
                    bitBuf.writeCode(clearCode, codeSize)
                    table.clear()
                    codeSize = minCodeSize + 1
                    nextCode = eoiCode + 1
                }
                prefix = k
            }
        }
        bitBuf.writeCode(prefix, codeSize)
        bitBuf.writeCode(eoiCode, codeSize)
        bitBuf.flush()
        out.write(0) // block terminator
    }

    private class BitSubBlockWriter(private val out: OutputStream) {
        private val block = ByteArray(255)
        private var blockLen = 0
        private var acc = 0
        private var bits = 0

        fun writeCode(code: Int, codeSize: Int) {
            acc = acc or (code shl bits)
            bits += codeSize
            while (bits >= 8) {
                emitByte(acc and 0xFF)
                acc = acc ushr 8
                bits -= 8
            }
        }

        fun flush() {
            if (bits > 0) {
                emitByte(acc and 0xFF)
                acc = 0
                bits = 0
            }
            if (blockLen > 0) {
                out.write(blockLen)
                out.write(block, 0, blockLen)
                blockLen = 0
            }
        }

        private fun emitByte(b: Int) {
            block[blockLen++] = b.toByte()
            if (blockLen == 255) {
                out.write(255)
                out.write(block, 0, 255)
                blockLen = 0
            }
        }
    }
}
