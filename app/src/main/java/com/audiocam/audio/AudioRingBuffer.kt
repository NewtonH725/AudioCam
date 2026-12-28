package com.audiocam.audio

/**
 * Ring buffer thread-safe per campioni PCM float interleaved.
 * Gestisce automaticamente overrun (drop dei campioni piu vecchi) e underrun (zero-fill)
 * per compensare il clock drift tra USB-C DAC (DJI Mic Mini) e codec interno Pixel.
 */
class AudioRingBuffer(private val capacitySamples: Int) {
    private val buffer = FloatArray(capacitySamples)
    private var readIndex = 0
    private var writeIndex = 0
    private var availableSamples = 0

    @Volatile
    var overruns: Long = 0L
        private set

    @Volatile
    var underruns: Long = 0L
        private set

    init {
        require(capacitySamples > 0) { "capacitySamples deve essere > 0" }
    }

    @Synchronized
    fun available(): Int = availableSamples

    @Synchronized
    fun clear() {
        readIndex = 0
        writeIndex = 0
        availableSamples = 0
    }

    /**
     * Scrive `count` campioni da `src[offset .. offset+count)`.
     * Se il buffer supera la capacita, scarta i campioni piu vecchi (slip controllato).
     */
    @Synchronized
    fun write(src: FloatArray, offset: Int = 0, count: Int = src.size - offset) {
        if (count <= 0) return

        val actualCount: Int
        val actualOffset: Int
        if (count >= capacitySamples) {
            // Se un singolo chunk supera l'intera capacita, teniamo solo la coda piu recente
            overruns++
            actualOffset = offset + (count - capacitySamples)
            actualCount = capacitySamples
            readIndex = 0
            writeIndex = 0
            availableSamples = 0
        } else {
            actualOffset = offset
            actualCount = count
            val freeSpace = capacitySamples - availableSamples
            if (actualCount > freeSpace) {
                val drop = actualCount - freeSpace
                readIndex = (readIndex + drop) % capacitySamples
                availableSamples -= drop
                overruns++
            }
        }

        val firstPart = minOf(actualCount, capacitySamples - writeIndex)
        System.arraycopy(src, actualOffset, buffer, writeIndex, firstPart)
        val remaining = actualCount - firstPart
        if (remaining > 0) {
            System.arraycopy(src, actualOffset + firstPart, buffer, 0, remaining)
        }
        writeIndex = (writeIndex + actualCount) % capacitySamples
        availableSamples += actualCount
    }

    /**
     * Legge esattamente `count` campioni in `dst`.
     * Se i campioni disponibili non bastano, riempie la parte mancante con 0.0f e incrementa `underruns`.
     * Restituisce il numero di campioni reali letti (escluso lo zero-fill).
     */
    @Synchronized
    fun read(dst: FloatArray, offset: Int = 0, count: Int = dst.size - offset): Int {
        if (count <= 0) return 0

        val toRead = minOf(count, availableSamples)
        if (toRead > 0) {
            val firstPart = minOf(toRead, capacitySamples - readIndex)
            System.arraycopy(buffer, readIndex, dst, offset, firstPart)
            val remaining = toRead - firstPart
            if (remaining > 0) {
                System.arraycopy(buffer, 0, dst, offset + firstPart, remaining)
            }
            readIndex = (readIndex + toRead) % capacitySamples
            availableSamples -= toRead
        }

        if (toRead < count) {
            underruns++
            java.util.Arrays.fill(dst, offset + toRead, offset + count, 0f)
        }
        return toRead
    }
}
