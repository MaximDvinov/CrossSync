package com.cross.sync.syncing.network

/** Normalizes MediaCodec AVC samples and decoder configuration to Annex B. */
object AvcAnnexB {
    fun normalize(bytes: ByteArray, configuration: Boolean = false): ByteArray {
        require(bytes.isNotEmpty())
        fun startCodeAt(index: Int): Boolean =
            index + 2 < bytes.size && bytes[index] == 0.toByte() && bytes[index + 1] == 0.toByte() &&
                (bytes[index + 2] == 1.toByte() ||
                    (index + 3 < bytes.size && bytes[index + 2] == 0.toByte() && bytes[index + 3] == 1.toByte()))
        if (startCodeAt(0)) return bytes
        if (configuration && (bytes[0].toInt() and 31) in 7..8) {
            return byteArrayOf(0, 0, 0, 1) + bytes
        }

        val units = mutableListOf<ByteArray>()
        var offset = 0
        fun readUnit(length: Int) {
            require(length > 0 && length <= bytes.size - offset)
            val unit = bytes.copyOfRange(offset, offset + length)
            require((unit[0].toInt() and 31) in 1..23)
            units += unit
            offset += length
        }
        fun readShort(): Int {
            require(offset + 2 <= bytes.size)
            val value = ((bytes[offset].toInt() and 255) shl 8) or (bytes[offset + 1].toInt() and 255)
            offset += 2
            return value
        }
        if (configuration && bytes[0] == 1.toByte()) {
            require(bytes.size >= 7)
            val spsCount = bytes[5].toInt() and 31
            offset = 6
            repeat(spsCount) { readUnit(readShort()) }
            require(offset < bytes.size)
            val ppsCount = bytes[offset++].toInt() and 255
            repeat(ppsCount) { readUnit(readShort()) }
        } else {
            while (offset < bytes.size) {
                require(offset + 4 <= bytes.size)
                var length = 0L
                repeat(4) { length = (length shl 8) or (bytes[offset++].toLong() and 255) }
                require(length <= Int.MAX_VALUE)
                readUnit(length.toInt())
            }
        }
        require(units.isNotEmpty())
        val result = ByteArray(units.sumOf { it.size + 4 })
        var position = 0
        units.forEach { unit ->
            result[position + 3] = 1
            unit.copyInto(result, position + 4)
            position += unit.size + 4
        }
        return result
    }
}
