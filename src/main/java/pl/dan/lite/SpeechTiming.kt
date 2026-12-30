package pl.dan.lite

import kotlin.math.abs

// OmniVoice has no word timestamps. Count only speech time, so a long spoken
// digit moves continuously and a real pause freezes even a fractional glyph.
internal class SpeechTiming(pcm: ByteArray, row: Row) {
    private val block = 480 // 20 ms at 24 kHz
    private val audible: IntArray
    private val offsets = IntArray(row.length + 1)

    init {
        val size = pcm.size / 2
        val energy = IntArray((size + block - 1) / block) { i ->
            var sum = 0
            for (p in i * block until minOf((i + 1) * block, size)) {
                sum += abs((pcm[2 * p + 1].toInt() shl 8) or (pcm[2 * p].toInt() and 255))
            }
            sum
        }
        val floor = (energy.maxOrNull() ?: 0) / 50
        val active = ArrayList<Int>(energy.size)
        for (i in energy.indices) {
            if (energy[i] <= floor) continue
            // Bridge up to 80 ms of quiet inside a word.
            val start = active.lastOrNull()?.plus(1) ?: i
            if (i - start <= 4) for (j in start until i) active.add(j)
            active.add(i)
        }
        audible = active.toIntArray()
        val duration = if (audible.isEmpty()) 0 else
            audible.lastIndex * block + minOf(block, size - audible.last() * block)
        for (i in 1 until row.length) {
            val fraction = if (row.spoken.isEmpty()) i.toFloat() / row.length
                else row.spoken[i] / row.spoken.last()
            offsets[i] = minOf((fraction * duration).toInt(), maxOf(0, duration - 1))
        }
        offsets[row.length] = duration
    }

    // Android range callbacks use the original PCM clock, including pauses.
    fun frame(index: Int): Int {
        if (audible.isEmpty()) return 0
        val pos = offsets[index]
        val i = minOf(pos / block, audible.lastIndex)
        return (audible[i] - i) * block + pos
    }

    fun position(frame: Int): Float {
        if (audible.isEmpty() || frame < audible.first() * block) return 0f
        val i = audible.binarySearch(frame / block)
        val pos = if (i < 0) (-i - 1) * block else i * block + frame % block
        if (pos >= offsets.last()) return offsets.lastIndex.toFloat()
        val hit = offsets.binarySearch(pos)
        if (hit >= 0) return hit.toFloat()
        val left = -hit - 2
        return left + (pos - offsets[left]).toFloat() / (offsets[left + 1] - offsets[left])
    }
}
