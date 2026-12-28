package com.box.app.data.backend

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Structural checks only; an ELF header is not evidence that the publisher is trustworthy. */
internal object CoreBinary {
    private const val MAX_BYTES = 256L * 1024 * 1024
    private const val HEADER_SIZE = 64
    private const val PROGRAM_HEADER_SIZE = 56

    fun stage(input: InputStream, temp: File, limit: Long = MAX_BYTES): Boolean {
        temp.outputStream().use { out ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var size = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                size += count
                if (count == 0 || size > limit) return false
                out.write(buffer, 0, count)
            }
        }
        return isArm64Executable(temp)
    }

    private fun isArm64Executable(file: File): Boolean = RandomAccessFile(file, "r").use { source ->
        val size = source.length()
        if (size < HEADER_SIZE) return false
        val header = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        source.readFully(header.array())
        if (header.getInt(0) != 0x464c457f || header[4].toInt() != 2 ||
            header[5].toInt() != 1 || header[6].toInt() != 1 ||
            header.getShort(16).toInt() !in 2..3 || header.getShort(18).toInt() != 183 ||
            header.getInt(20) != 1 || header.getShort(52).toInt() != HEADER_SIZE ||
            header.getShort(54).toInt() != PROGRAM_HEADER_SIZE) return false
        val entry = header.getLong(24)
        val offset = header.getLong(32)
        val count = header.getShort(56).toInt()
        if (entry <= 0 || offset < HEADER_SIZE || count !in 1..1024 ||
            offset > size - count * PROGRAM_HEADER_SIZE) return false
        source.seek(offset)
        val segment = ByteBuffer.allocate(PROGRAM_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        var executableEntry = false
        repeat(count) {
            source.readFully(segment.array())
            if (segment.getInt(0) == 1) { // PT_LOAD
                val start = segment.getLong(8)
                val address = segment.getLong(16)
                val length = segment.getLong(32)
                if (start < 0 || length < 0 || address < 0 || start > size - length ||
                    segment.getLong(40) < length) return false
                if ((segment.getInt(4) and 1) != 0 && entry >= address && entry - address < length) {
                    executableEntry = true
                }
            }
        }
        executableEntry
    }
}
