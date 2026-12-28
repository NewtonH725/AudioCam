package com.audiocam.audio

/**
 * Rallentamento audio 0.5x (time-stretch 2x con pitch-down stile Pixel/iPhone Slow-Mo)
 * su stream PCM 16-bit little-endian stereo (48 kHz -> 48 kHz, durata doppia).
 *
 * Usa interpolazione lineare continua tra campioni consecutivi e tra chunk consecutivi
 * tramite [State], evitando click o discontinuità.
 */
object AudioSlowMotion {

    class State {
        var initialized: Boolean = false
        var prevLeft: Int = 0
        var prevRight: Int = 0

        fun reset() {
            initialized = false
            prevLeft = 0
            prevRight = 0
        }
    }

    /**
     * Espande [byteCount] byte di PCM16 stereo (multipli di 4 byte) in un nuovo array
     * di lunghezza esattamente doppia (`frames * 2 * 4` byte).
     */
    fun stretch2xStereoPcm16(input: ByteArray, byteCount: Int, state: State): ByteArray {
        val frames = byteCount / 4
        if (frames <= 0) return ByteArray(0)
        val out = ByteArray(frames * 8)
        var outPos = 0
        for (i in 0 until frames) {
            val inPos = i * 4
            val curL = readShortLE(input, inPos)
            val curR = readShortLE(input, inPos + 2)
            val midL: Int
            val midR: Int
            if (!state.initialized) {
                midL = curL
                midR = curR
                state.initialized = true
            } else {
                midL = (state.prevLeft + curL) / 2
                midR = (state.prevRight + curR) / 2
            }
            writeShortLE(out, outPos, midL)
            writeShortLE(out, outPos + 2, midR)
            writeShortLE(out, outPos + 4, curL)
            writeShortLE(out, outPos + 6, curR)
            outPos += 8
            state.prevLeft = curL
            state.prevRight = curR
        }
        return out
    }

    private fun readShortLE(buf: ByteArray, offset: Int): Int {
        val lo = buf[offset].toInt() and 0xFF
        val hi = buf[offset + 1].toInt()
        return (hi shl 8) or lo
    }

    private fun writeShortLE(buf: ByteArray, offset: Int, value: Int) {
        val clamped = value.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        buf[offset] = (clamped and 0xFF).toByte()
        buf[offset + 1] = ((clamped ushr 8) and 0xFF).toByte()
    }
}
