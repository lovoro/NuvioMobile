package com.nuvio.app.features.player

import android.graphics.Bitmap

/**
 * DVD VobSub (S_VOBSUB) bitmap subtitle support for the learning panel — the second image
 * channel, alongside PGS. A VobSub track stores no text: each Matroska block is one DVD
 * subpicture packet (2-bit palette-indexed RLE pixels in two interleaved fields, plus a
 * control sequence carrying the palette mapping, per-class alpha, display area and stop
 * delay). The 16-colour palette and the authored frame size live in the track's
 * CodecPrivate, which holds the text of the original .idx file.
 *
 * The decoder mirrors the reference implementation verified pixel-for-pixel against
 * ffmpeg's dvdsub decoder (see ~/workspace/vobsub-test/vobsub_mirror.py): nibble RLE with
 * the extension thresholds 4 / 0x10 / 0x40, byte alignment of the nibble stream at every
 * line end, even lines from the first pixel-data offset and odd lines from the second.
 * Decoded cues reuse [PgsDecodedCue] so the prefetcher's image pipeline (PNG writing,
 * pairing, panel rendering) is shared with the PGS channel unchanged.
 */

/** What the prefetcher needs to know about one S_VOBSUB track: its .idx text (palette and
 * frame size) and whether its blocks are zlib-compressed at the Matroska level. */
internal data class VobSubTrackInfo(
    val idxText: String?,
    val zlibCompressed: Boolean,
)

/** Parsed .idx data: the 16-entry RGB palette and the authored frame size. */
internal class VobSubIdx(
    val paletteRgb: IntArray,
    val canvasWidthPx: Int,
    val canvasHeightPx: Int,
) {
    companion object {
        // The classic VobSub default palette (RGB), used when the .idx carries no
        // "palette:" line. Entries 0 and 9 carry the values solved from ffmpeg ground
        // truth during the mirror verification (index 0 is the near-white most DVD
        // authoring tools place there; the bare default table's black there would hide
        // the common white-glyph class).
        private val DEFAULT_PALETTE = intArrayOf(
            0xfdfdfd, 0x828282, 0x828282, 0x828282, 0x828282, 0x828282, 0x828282, 0xfdfdfd,
            0x828282, 0x000000, 0x828282, 0x828282, 0x828282, 0x828282, 0x828282, 0x828282,
        )

        fun parse(idxText: String?): VobSubIdx {
            var palette = DEFAULT_PALETTE.copyOf()
            var width = 720
            var height = 480
            if (idxText != null) {
                for (rawLine in idxText.lineSequence()) {
                    val line = rawLine.trim()
                    if (line.startsWith("palette:", ignoreCase = true)) {
                        val values = line.substringAfter(':')
                            .split(',', ' ', '\t')
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .mapNotNull { it.toIntOrNull(16) }
                        if (values.size >= 16) {
                            palette = IntArray(16) { values[it] and 0xFFFFFF }
                        }
                    } else if (line.startsWith("size:", ignoreCase = true)) {
                        val parts = line.substringAfter(':').trim()
                            .split('x', 'X', ' ', '\t')
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                        val w = parts.getOrNull(0)?.toIntOrNull()
                        val h = parts.getOrNull(1)?.toIntOrNull()
                        if (w != null && h != null && w > 0 && h > 0) {
                            width = w
                            height = h
                        }
                    }
                }
            }
            return VobSubIdx(palette, width, height)
        }
    }
}

internal class VobSubSubtitleDecoder(private val idx: VobSubIdx) {

    /** Decodes one subpicture block into at most one image cue. Stateless: a DVD
     * subpicture is fully described by its own packet (unlike a PGS display set). */
    fun addBlock(block: PgsBlockData): List<PgsDecodedCue> {
        val cue = decode(block.payload, block.startTimeMs, block.endTimeMs) ?: return emptyList()
        return listOf(cue)
    }

    private fun decode(packet: ByteArray, startTimeMs: Long, endHintMs: Long): PgsDecodedCue? {
        if (packet.size < 4) return null
        val total = u16(packet, 0)
        val pkt = if (total in 4..packet.size) packet.copyOf(total) else packet
        val ctrlOff = u16(pkt, 2)
        if (ctrlOff < 4 || ctrlOff >= pkt.size) return null

        // Pixel classes in SET_COLOR / SET_CONTR order: background, pattern,
        // emphasis1, emphasis2 — each mapped to a palette index and an alpha nibble.
        val colors = IntArray(4)
        val alphas = IntArray(4)
        var darea: IntArray? = null // xs, xe, ys, ye
        var evenOffset = -1
        var oddOffset = -1
        var stopDelayTicks: Long? = null

        var off = ctrlOff
        var cumulativeDelay = 0L
        val seen = mutableSetOf<Int>()
        while (off in 4 until pkt.size && seen.add(off)) {
            if (off + 4 > pkt.size) break
            val delay = u16(pkt, off)
            val next = u16(pkt, off + 2)
            cumulativeDelay += delay
            var p = off + 4
            var hasStop = false
            var parsing = true
            while (parsing && p < pkt.size) {
                val cmd = pkt[p].toInt() and 0xFF
                p++
                when (cmd) {
                    0xFF -> parsing = false
                    0x00, 0x01 -> Unit // FSTA_DSP / STA_DSP: no arguments
                    0x02 -> hasStop = true // STP_DSP
                    0x03, 0x04 -> { // SET_COLOR / SET_CONTR: b0 = e2|e1, b1 = pattern|bg
                        if (p + 2 > pkt.size) { parsing = false; break }
                        val b0 = pkt[p].toInt() and 0xFF
                        val b1 = pkt[p + 1].toInt() and 0xFF
                        val target = if (cmd == 0x03) colors else alphas
                        target[0] = b1 and 0x0F
                        target[1] = b1 shr 4
                        target[2] = b0 and 0x0F
                        target[3] = b0 shr 4
                        p += 2
                    }
                    0x05 -> { // SET_DAREA: four 12-bit fields
                        if (p + 6 > pkt.size) { parsing = false; break }
                        val b = IntArray(6) { pkt[p + it].toInt() and 0xFF }
                        darea = intArrayOf(
                            (b[0] shl 4) or (b[1] shr 4),
                            ((b[1] and 0x0F) shl 8) or b[2],
                            (b[3] shl 4) or (b[4] shr 4),
                            ((b[4] and 0x0F) shl 8) or b[5],
                        )
                        p += 6
                    }
                    0x06 -> { // SET_DSPXA: even-field offset, odd-field offset
                        if (p + 4 > pkt.size) { parsing = false; break }
                        evenOffset = u16(pkt, p)
                        oddOffset = u16(pkt, p + 2)
                        p += 4
                    }
                    0x07 -> { // CHG_COLCON: u16 length (including itself) follows
                        if (p + 2 > pkt.size) { parsing = false; break }
                        val len = u16(pkt, p)
                        p += 2 + maxOf(0, len - 2)
                    }
                    else -> parsing = false
                }
            }
            if (hasStop && stopDelayTicks == null) stopDelayTicks = cumulativeDelay
            if (next == off) break
            off = next
        }

        val area = darea ?: return null
        if (evenOffset < 0 || oddOffset < 0) return null
        val width = area[1] - area[0] + 1
        val height = area[3] - area[2] + 1
        if (width !in 1..2048 || height !in 1..2048) return null

        val classes = ByteArray(width * height)
        decodeField(pkt, evenOffset, width, (height + 1) / 2, classes, 0)
        decodeField(pkt, oddOffset, width, height / 2, classes, 1)

        val argb = IntArray(width * height)
        for (i in classes.indices) {
            val cls = classes[i].toInt()
            val alpha = alphas[cls] * 17
            if (alpha == 0) continue
            argb[i] = (alpha shl 24) or (idx.paletteRgb[colors[cls]] and 0xFFFFFF)
        }
        val bitmap = composeCroppedBitmap(argb, width, height) ?: return null

        val durationMs = stopDelayTicks?.let { it * 1024 * 1000 / 90000 }
        val endTimeMs = when {
            durationMs != null && durationMs > 0 -> startTimeMs + durationMs
            endHintMs > startTimeMs -> endHintMs
            else -> startTimeMs + DEFAULT_DURATION_MS
        }
        return PgsDecodedCue(
            startTimeMs = startTimeMs,
            endTimeMs = endTimeMs,
            bitmap = bitmap,
            canvasWidthPx = idx.canvasWidthPx,
            canvasHeightPx = idx.canvasHeightPx,
        )
    }

    /** MSB-first nibble reader over the packet, one field's RLE stream. */
    private class NibbleReader(private val buf: ByteArray, private var byteIndex: Int) {
        var half = false // false = high nibble next
            private set

        fun get(): Int {
            if (byteIndex >= buf.size) return 0
            val b = buf[byteIndex].toInt() and 0xFF
            return if (!half) {
                half = true
                b shr 4
            } else {
                half = false
                byteIndex++
                b and 0x0F
            }
        }

        /** ffmpeg's dvdsubdec aligns the bit reader after every line. */
        fun alignToByte() {
            if (half) get()
        }
    }

    private fun decodeField(
        packet: ByteArray,
        offset: Int,
        width: Int,
        lineCount: Int,
        classes: ByteArray,
        firstLine: Int,
    ) {
        if (offset < 0 || offset >= packet.size) return
        val reader = NibbleReader(packet, offset)
        for (line in 0 until lineCount) {
            val y = firstLine + 2 * line
            val rowStart = y * width
            var x = 0
            var guard = 0
            while (x < width) {
                var v = reader.get()
                if (v < 0x4) {
                    v = (v shl 4) or reader.get()
                    if (v < 0x10) {
                        v = (v shl 4) or reader.get()
                        if (v < 0x40) {
                            v = (v shl 4) or reader.get()
                        }
                    }
                }
                var run = v shr 2
                val color = (v and 0x3).toByte()
                if (run == 0) run = width - x
                run = minOf(run, width - x)
                if (run > 0) {
                    classes.fill(color, rowStart + x, rowStart + x + run)
                    x += run
                }
                if (++guard > width + 16) break
            }
            reader.alignToByte()
        }
    }

    /** Crops the composed display-area bitmap to its non-transparent bounds, the same
     * treatment the PGS channel applies, so glyph sizes stay comparable across cues. */
    private fun composeCroppedBitmap(argb: IntArray, width: Int, height: Int): Bitmap? {
        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                if (argb[row + x] ushr 24 != 0) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < 0) return null
        val full = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)
        if (minX == 0 && minY == 0 && maxX == width - 1 && maxY == height - 1) return full
        return Bitmap.createBitmap(full, minX, minY, maxX - minX + 1, maxY - minY + 1)
    }

    private fun u16(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    private companion object {
        const val DEFAULT_DURATION_MS = 2_500L
    }
}




