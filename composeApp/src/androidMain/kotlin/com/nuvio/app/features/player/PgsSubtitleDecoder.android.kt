package com.nuvio.app.features.player

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream

/**
 * Minimal PGS (Blu-ray "Presentation Graphic Stream", Matroska codec S_HDMV/PGS) support for the
 * learning panel. PGS tracks carry no text at all: each cue is a small palette bitmap plus a
 * timestamp. This file contains the two additive pieces needed to surface those bitmaps in the
 * learning list without touching the existing text-subtitle pipeline:
 *
 *  - [MatroskaPgsBlockReader] extracts the raw blocks of one PGS track from already-fetched
 *    Matroska Cluster bytes (the same bytes the text prefetcher downloads).
 *  - [PgsSubtitleDecoder] turns the block payloads (concatenated PGS segments) into one composed
 *    [Bitmap] per display set, cropped to the union of its composition objects.
 *
 * Only the common Blu-ray layout is handled: 8-bit palette objects, RLE data optionally split
 * across several Object Definition Segments, show display sets closed by a later clear set or by
 * the next display set. Palette-update-only sets and object cropping are parsed but do not
 * produce cues of their own.
 */

/** One raw Matroska block belonging to a PGS track. [endTimeMs] is a hint (explicit block
 * duration, or the next block's start on the same track); the decoder refines it from the
 * display-set sequence itself. */
internal data class PgsBlockData(
    val startTimeMs: Long,
    val endTimeMs: Long,
    val payload: ByteArray,
)

internal object MatroskaPgsBlockReader {
    private const val ID_CLUSTER = 0x1F43B675L
    private const val ID_TIMESTAMP = 0xE7L
    private const val ID_SIMPLE_BLOCK = 0xA3L
    private const val ID_BLOCK_GROUP = 0xA0L
    private const val ID_BLOCK = 0xA1L
    private const val ID_BLOCK_DURATION = 0x9BL
    private const val DEFAULT_DURATION_MS = 2_500L
    private const val MAX_BLOCK_BYTES = 4 * 1024 * 1024
    private const val MAX_INFLATED_BYTES = 32 * 1024 * 1024

    private data class Block(val trackNumber: Int, val relativeTimecode: Int, val payload: ByteArray)
    private data class BlockRecord(val block: Block, val durationTicks: Long?)
    private data class Element(val id: Long, val data: Int, val end: Int)

    /** Returns the blocks of [trackNumber] found in one Cluster, in file order. When the track
     * declares Matroska content compression ([zlibCompressed]), each block payload is inflated
     * first — muxers such as mkvmerge have historically zlib-compressed subtitle tracks, and a
     * compressed payload is not a valid PGS segment stream until inflated. */
    fun parseCluster(
        bytes: ByteArray,
        trackNumber: Int,
        timestampScaleNs: Long,
        zlibCompressed: Boolean = false,
    ): List<PgsBlockData> {
        if (timestampScaleNs <= 0L) return emptyList()
        val root = readElement(bytes, 0, bytes.size) ?: return emptyList()
        if (root.id != ID_CLUSTER) return emptyList()
        val clusterEnd = root.end.coerceAtMost(bytes.size)
        var clusterTimecode = 0L
        val blockRecords = mutableListOf<BlockRecord>()
        children(bytes, root.data, clusterEnd).forEach { element ->
            when (element.id) {
                ID_TIMESTAMP -> clusterTimecode = unsigned(bytes, element) ?: clusterTimecode
                ID_SIMPLE_BLOCK -> parseBlock(bytes, element)?.let {
                    if (it.trackNumber == trackNumber) blockRecords += BlockRecord(it, null)
                }
                ID_BLOCK_GROUP -> {
                    val nested = children(bytes, element.data, element.end.coerceAtMost(clusterEnd))
                    val block = nested.firstOrNull { it.id == ID_BLOCK }?.let { parseBlock(bytes, it) }
                    if (block != null && block.trackNumber == trackNumber) {
                        val duration = nested.firstOrNull { it.id == ID_BLOCK_DURATION }
                            ?.let { unsigned(bytes, it) }
                        blockRecords += BlockRecord(block, duration)
                    }
                }
            }
        }
        // End-time hint per block: explicit duration, else the next block's start, else default.
        val startsMs = blockRecords.map { record ->
            ticksToMs(clusterTimecode + record.block.relativeTimecode, timestampScaleNs)
        }
        return blockRecords.mapIndexedNotNull { index, record ->
            val startMs = startsMs[index] ?: return@mapIndexedNotNull null
            val explicitEnd = record.durationTicks
                ?.let { ticksToMs(it, timestampScaleNs) }
                ?.takeIf { it > 0L }
                ?.let { startMs + it }
            val nextStart = startsMs.subList(index + 1, startsMs.size).firstOrNull { it != null }
            val endMs = explicitEnd
                ?: nextStart?.takeIf { it > startMs }
                ?: startMs + DEFAULT_DURATION_MS
            val payload = if (zlibCompressed) {
                inflateZlib(record.block.payload) ?: record.block.payload
            } else {
                record.block.payload
            }
            PgsBlockData(startMs, endMs.coerceAtLeast(startMs + 1L), payload)
        }
    }

    /** Matroska content compression algorithm 0 is plain zlib (RFC 1950, with header). */
    private fun inflateZlib(payload: ByteArray): ByteArray? {
        if (payload.isEmpty() || payload.size > MAX_BLOCK_BYTES) return null
        return runCatching {
            val inflater = java.util.zip.Inflater()
            inflater.setInput(payload)
            val out = ByteArrayOutputStream(payload.size * 3)
            val buffer = ByteArray(64 * 1024)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count <= 0) break
                out.write(buffer, 0, count)
                if (out.size() > MAX_INFLATED_BYTES) return@runCatching null
            }
            inflater.end()
            out.toByteArray().takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private fun parseBlock(bytes: ByteArray, element: Element): Block? {
        var offset = element.data
        val end = element.end
        if (end - element.data > MAX_BLOCK_BYTES) return null
        val trackVint = readVint(bytes, offset, end, stripMarker = true) ?: return null
        val trackNumber = trackVint.first.toInt()
        offset += trackVint.second
        if (trackNumber <= 0 || offset + 3 > end) return null
        val relative = ((bytes[offset].toInt() shl 8) or (bytes[offset + 1].toInt() and 0xFF)).toShort().toInt()
        offset += 3 // signed relative timecode and flags (PGS blocks are not laced in practice)
        if (offset >= end) return null
        return Block(trackNumber, relative, bytes.copyOfRange(offset, end))
    }

    private fun ticksToMs(ticks: Long, scaleNs: Long): Long? {
        val nanos = runCatching { Math.multiplyExact(ticks, scaleNs) }.getOrNull() ?: return null
        return nanos / 1_000_000L
    }

    private fun children(bytes: ByteArray, start: Int, end: Int): List<Element> {
        val result = mutableListOf<Element>()
        var offset = start
        var count = 0
        while (offset < end && count++ < 200_000) {
            val child = readElement(bytes, offset, end) ?: break
            if (child.end <= offset) break
            result += child
            offset = child.end
        }
        return result
    }

    private fun readElement(bytes: ByteArray, offset: Int, limit: Int): Element? {
        val id = readVint(bytes, offset, limit, stripMarker = false) ?: return null
        val size = readVint(bytes, offset + id.second, limit, stripMarker = true) ?: return null
        val data = offset + id.second + size.second
        val sizeValue = size.first
        if (sizeValue < 0L || sizeValue > Int.MAX_VALUE || data.toLong() + sizeValue > limit) return null
        return Element(id.first, data, data + sizeValue.toInt())
    }

    private fun readVint(
        bytes: ByteArray,
        offset: Int,
        limit: Int,
        stripMarker: Boolean,
    ): Pair<Long, Int>? {
        if (offset < 0 || offset >= limit) return null
        val first = bytes[offset].toInt() and 0xFF
        if (first == 0) return null
        var mask = 0x80
        var length = 1
        while ((first and mask) == 0) {
            mask = mask ushr 1
            length++
            if (length > 8) return null
        }
        if (offset + length > limit) return null
        var value = (first and if (stripMarker) mask - 1 else 0xFF).toLong()
        for (i in 1 until length) value = (value shl 8) or (bytes[offset + i].toLong() and 0xFFL)
        return value to length
    }

    private fun unsigned(bytes: ByteArray, element: Element): Long? {
        val length = element.end - element.data
        if (length !in 1..8) return null
        var value = 0L
        for (i in element.data until element.end) {
            value = (value shl 8) or (bytes[i].toLong() and 0xFFL)
        }
        return value
    }
}

/** A fully composed PGS display: one learning-list image cue. */
internal data class PgsDecodedCue(
    val startTimeMs: Long,
    val endTimeMs: Long,
    val bitmap: Bitmap,
    // Size of the video canvas the display was composed for (from the PCS); the panel uses
    // bitmap/canvas to render every cue's glyphs at a consistent size.
    val canvasWidthPx: Int = 0,
    val canvasHeightPx: Int = 0,
)

/**
 * Stateful PGS segment decoder. Feed blocks in timestamp order via [addBlock]; each call returns
 * the cues completed by that block (a visible display is completed by the next display set, by a
 * clear set, or by [finish]).
 */
internal class PgsSubtitleDecoder {
    private data class WindowDef(val x: Int, val y: Int, val width: Int, val height: Int)
    private data class CompositionObject(val objectId: Int, val x: Int, val y: Int)
    private data class DecodedObject(val width: Int, val height: Int, val pixels: ByteArray)
    private data class PendingDisplay(
        val startTimeMs: Long,
        val blockEndHintMs: Long,
        val paletteId: Int,
        val objects: List<CompositionObject>,
        val canvasWidthPx: Int = 0,
        val canvasHeightPx: Int = 0,
    )

    private val palettes = mutableMapOf<Int, IntArray>()
    private val windows = mutableMapOf<Int, WindowDef>()
    private val objects = mutableMapOf<Int, DecodedObject>()
    private val objectFragments = mutableMapOf<Int, ByteArrayOutputStream>()
    private val objectSizes = mutableMapOf<Int, Pair<Int, Int>>()

    private var currentDisplay: PendingDisplay? = null
    private var currentBitmap: Bitmap? = null

    // The display set currently being collected (its PCS has been seen, its END has not).
    private var pendingPcs: PendingDisplay? = null
    private var pendingPcsIsClear = false
    private var pendingBlockStartMs = 0L
    private var pendingBlockEndMs = 0L

    fun addBlock(block: PgsBlockData): List<PgsDecodedCue> {
        val completed = mutableListOf<PgsDecodedCue>()
        runCatching {
            var offset = 0
            val payload = block.payload
            while (offset + 3 <= payload.size) {
                val type = payload[offset].toInt() and 0xFF
                val size = ((payload[offset + 1].toInt() and 0xFF) shl 8) or
                    (payload[offset + 2].toInt() and 0xFF)
                val dataStart = offset + 3
                val dataEnd = (dataStart + size).coerceAtMost(payload.size)
                if (dataEnd <= dataStart && type != SEGMENT_END) break
                when (type) {
                    SEGMENT_PCS -> {
                        // A new PCS implicitly terminates the previous display set.
                        commitPendingSet(completed)
                        parsePcs(payload, dataStart, dataEnd, block)
                    }
                    SEGMENT_WDS -> parseWds(payload, dataStart, dataEnd)
                    SEGMENT_PDS -> parsePds(payload, dataStart, dataEnd)
                    SEGMENT_ODS -> parseOds(payload, dataStart, dataEnd)
                    SEGMENT_END -> commitPendingSet(completed)
                    else -> Unit // unknown segment: skip
                }
                offset = dataStart + size
            }
            commitPendingSet(completed)
        }
        return completed
    }

    fun finish(): List<PgsDecodedCue> {
        val completed = mutableListOf<PgsDecodedCue>()
        commitPendingSet(completed)
        closeCurrentDisplay(completed, closeMs = Long.MAX_VALUE)
        return completed
    }

    /** Applies the collected PCS: either closes the visible display (clear set / palette-only
     * update) or composes and installs the new visible display. */
    private fun commitPendingSet(completed: MutableList<PgsDecodedCue>) {
        val pending = pendingPcs
        if (pending == null && !pendingPcsIsClear) return
        if (pendingPcsIsClear || pending == null || pending.objects.isEmpty()) {
            closeCurrentDisplay(completed, closeMs = pendingBlockStartMs)
        } else {
            closeCurrentDisplay(completed, closeMs = pending.startTimeMs)
            val bitmap = composeBitmap(pending)
            if (bitmap != null) {
                currentDisplay = pending
                currentBitmap = bitmap
            }
        }
        pendingPcs = null
        pendingPcsIsClear = false
    }

    private fun closeCurrentDisplay(completed: MutableList<PgsDecodedCue>, closeMs: Long) {
        val display = currentDisplay ?: return
        val bitmap = currentBitmap
        currentDisplay = null
        currentBitmap = null
        if (bitmap == null) return
        val endMs = when {
            closeMs > display.startTimeMs && closeMs != Long.MAX_VALUE -> closeMs
            display.blockEndHintMs > display.startTimeMs -> display.blockEndHintMs
            else -> display.startTimeMs + DEFAULT_DURATION_MS
        }
        completed += PgsDecodedCue(
            startTimeMs = display.startTimeMs,
            endTimeMs = endMs.coerceAtLeast(display.startTimeMs + 1L),
            bitmap = bitmap,
            canvasWidthPx = display.canvasWidthPx,
            canvasHeightPx = display.canvasHeightPx,
        )
    }

    private fun parsePcs(bytes: ByteArray, start: Int, end: Int, block: PgsBlockData) {
        if (end - start < 11) return
        var p = start
        val canvasWidth = ((bytes[p].toInt() and 0xFF) shl 8) or (bytes[p + 1].toInt() and 0xFF)
        val canvasHeight = ((bytes[p + 2].toInt() and 0xFF) shl 8) or (bytes[p + 3].toInt() and 0xFF)
        p += 4 // video width/height (kept so the panel can scale images proportionally)
        p += 1 // frame rate
        p += 2 // composition number
        val compositionState = bytes[p].toInt() and 0xFF; p += 1
        val paletteUpdateOnly = (bytes[p].toInt() and 0x80) != 0; p += 1
        val paletteId = bytes[p].toInt() and 0xFF; p += 1
        val objectCount = bytes[p].toInt() and 0xFF; p += 1
        pendingBlockStartMs = block.startTimeMs
        pendingBlockEndMs = block.endTimeMs
        // Composition states: 0x00 normal, 0x01 acquisition point, 0x02 epoch start,
        // 0x80 epoch continue. Only an epoch start discards previously defined state.
        if (compositionState == 0x02) {
            // Epoch start: all previously defined palettes/objects/windows are discarded.
            palettes.clear()
            windows.clear()
            objects.clear()
            objectFragments.clear()
            objectSizes.clear()
        }
        if (paletteUpdateOnly) {
            // No composition change; the visible display (if any) stays as it is.
            pendingPcs = null
            pendingPcsIsClear = false
            return
        }
        if (objectCount == 0) {
            pendingPcs = null
            pendingPcsIsClear = true
            return
        }
        val compositionObjects = mutableListOf<CompositionObject>()
        repeat(objectCount) {
            if (p + 8 > end) return@repeat
            val objectId = ((bytes[p].toInt() and 0xFF) shl 8) or (bytes[p + 1].toInt() and 0xFF)
            val flags = bytes[p + 3].toInt() and 0xFF
            val x = ((bytes[p + 4].toInt() and 0xFF) shl 8) or (bytes[p + 5].toInt() and 0xFF)
            val y = ((bytes[p + 6].toInt() and 0xFF) shl 8) or (bytes[p + 7].toInt() and 0xFF)
            compositionObjects += CompositionObject(objectId, x, y)
            p += if ((flags and 0x40) != 0) 16 else 8 // cropped objects carry an extra crop rect
        }
        pendingPcs = PendingDisplay(block.startTimeMs, block.endTimeMs, paletteId, compositionObjects, canvasWidth, canvasHeight)
        pendingPcsIsClear = false
    }

    private fun parseWds(bytes: ByteArray, start: Int, end: Int) {
        if (end - start < 1) return
        var p = start
        val count = bytes[p].toInt() and 0xFF; p += 1
        repeat(count) {
            if (p + 9 > end) return@repeat
            val id = bytes[p].toInt() and 0xFF
            val x = ((bytes[p + 1].toInt() and 0xFF) shl 8) or (bytes[p + 2].toInt() and 0xFF)
            val y = ((bytes[p + 3].toInt() and 0xFF) shl 8) or (bytes[p + 4].toInt() and 0xFF)
            val width = ((bytes[p + 5].toInt() and 0xFF) shl 8) or (bytes[p + 6].toInt() and 0xFF)
            val height = ((bytes[p + 7].toInt() and 0xFF) shl 8) or (bytes[p + 8].toInt() and 0xFF)
            windows[id] = WindowDef(x, y, width, height)
            p += 9
        }
    }

    private fun parsePds(bytes: ByteArray, start: Int, end: Int) {
        if (end - start < 2) return
        val paletteId = bytes[start].toInt() and 0xFF
        val palette = IntArray(256)
        var p = start + 2
        while (p + 5 <= end) {
            val entryId = bytes[p].toInt() and 0xFF
            val y = bytes[p + 1].toInt() and 0xFF
            val cr = bytes[p + 2].toInt() and 0xFF
            val cb = bytes[p + 3].toInt() and 0xFF
            val alpha = bytes[p + 4].toInt() and 0xFF
            palette[entryId] = ycbcrToArgb(y, cb, cr, alpha)
            p += 5
        }
        palettes[paletteId] = palette
    }

    private fun parseOds(bytes: ByteArray, start: Int, end: Int) {
        if (end - start < 4) return
        val objectId = ((bytes[start].toInt() and 0xFF) shl 8) or (bytes[start + 1].toInt() and 0xFF)
        val sequenceFlag = bytes[start + 3].toInt() and 0xFF
        var p = start + 4
        val isFirst = (sequenceFlag and 0x80) != 0
        val isLast = (sequenceFlag and 0x40) != 0
        if (isFirst) {
            if (end - p < 7) return
            // 3 bytes of total data length (includes the 4 width/height bytes), then dimensions.
            val width = ((bytes[p + 3].toInt() and 0xFF) shl 8) or (bytes[p + 4].toInt() and 0xFF)
            val height = ((bytes[p + 5].toInt() and 0xFF) shl 8) or (bytes[p + 6].toInt() and 0xFF)
            if (width <= 0 || height <= 0 || width > MAX_DIMENSION || height > MAX_DIMENSION) return
            objectSizes[objectId] = width to height
            objectFragments[objectId] = ByteArrayOutputStream()
            p += 7
        }
        val buffer = objectFragments[objectId] ?: return
        if (buffer.size() + (end - p) > MAX_OBJECT_BYTES) {
            objectFragments.remove(objectId)
            objectSizes.remove(objectId)
            return
        }
        buffer.write(bytes, p, end - p)
        if (isLast) {
            val size = objectSizes.remove(objectId)
            val data = buffer.toByteArray()
            objectFragments.remove(objectId)
            if (size != null) {
                decodeRle(data, size.first, size.second)?.let { objects[objectId] = it }
            }
        }
    }

    private fun decodeRle(data: ByteArray, width: Int, height: Int): DecodedObject? {
        val pixels = ByteArray(width * height)
        var index = 0
        var x = 0
        var y = 0
        fun fill(run: Int, color: Int) {
            var remaining = run
            while (remaining > 0 && y < height) {
                // PGS runs never cross a row: the row advances only on the explicit
                // end-of-line code. Auto-wrapping here inserted a blank row after
                // every full-width row (striped, half-height glyphs) and pushed a
                // second dialogue line past the bottom of the bitmap.
                if (x >= width) break
                val take = minOf(remaining, width - x)
                if (take <= 0) break
                val rowStart = y * width + x
                pixels.fill(color.toByte(), rowStart, rowStart + take)
                x += take
                remaining -= take
            }
        }
        while (index < data.size && y < height) {
            val first = data[index++].toInt() and 0xFF
            if (first != 0) {
                fill(1, first)
                continue
            }
            if (index >= data.size) break
            val second = data[index++].toInt() and 0xFF
            when {
                second == 0 -> {
                    x = 0
                    y++
                }
                (second and 0xC0) == 0 -> fill(second and 0x3F, 0)
                (second and 0xC0) == 0x40 -> {
                    if (index >= data.size) break
                    val run = ((second and 0x3F) shl 8) or (data[index++].toInt() and 0xFF)
                    fill(run, 0)
                }
                (second and 0xC0) == 0x80 -> {
                    if (index >= data.size) break
                    val color = data[index++].toInt() and 0xFF
                    fill(second and 0x3F, color)
                }
                else -> {
                    if (index + 1 >= data.size) break
                    val run = ((second and 0x3F) shl 8) or (data[index++].toInt() and 0xFF)
                    val color = data[index++].toInt() and 0xFF
                    fill(run, color)
                }
            }
        }
        return DecodedObject(width, height, pixels)
    }

    private fun composeBitmap(display: PendingDisplay): Bitmap? {
        val palette = palettes[display.paletteId] ?: palettes.values.firstOrNull() ?: return null
        data class Placed(val obj: DecodedObject, val x: Int, val y: Int)
        val placed = display.objects.mapNotNull { composition ->
            objects[composition.objectId]?.let { Placed(it, composition.x, composition.y) }
        }
        if (placed.isEmpty()) return null
        val minX = placed.minOf { it.x }
        val minY = placed.minOf { it.y }
        val maxX = placed.maxOf { it.x + it.obj.width }
        val maxY = placed.maxOf { it.y + it.obj.height }
        val width = (maxX - minX).coerceAtLeast(1)
        val height = (maxY - minY).coerceAtLeast(1)
        if (width > MAX_DIMENSION || height > MAX_DIMENSION) return null
        val argb = IntArray(width * height)
        placed.forEach { item ->
            val offsetX = item.x - minX
            val offsetY = item.y - minY
            for (row in 0 until item.obj.height) {
                val srcBase = row * item.obj.width
                val dstBase = (offsetY + row) * width + offsetX
                for (col in 0 until item.obj.width) {
                    val color = palette[item.obj.pixels[srcBase + col].toInt() and 0xFF]
                    if ((color ushr 24) != 0) argb[dstBase + col] = color
                }
            }
        }
        // Crop to the non-transparent bounding box. PGS objects routinely carry large
        // transparent padding, and the panel scales by bitmap/canvas width — without this
        // crop the padding shrinks some cues' glyphs and not others.
        var cropMinX = width
        var cropMinY = height
        var cropMaxX = -1
        var cropMaxY = -1
        for (row in 0 until height) {
            val base = row * width
            for (col in 0 until width) {
                if ((argb[base + col] ushr 24) != 0) {
                    if (col < cropMinX) cropMinX = col
                    if (col > cropMaxX) cropMaxX = col
                    if (row < cropMinY) cropMinY = row
                    if (row > cropMaxY) cropMaxY = row
                }
            }
        }
        // A display whose pixels are all transparent carries no readable subtitle.
        if (cropMaxX < 0) return null
        val full = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)
        if (cropMinX == 0 && cropMinY == 0 && cropMaxX == width - 1 && cropMaxY == height - 1) {
            return full
        }
        val cropped = Bitmap.createBitmap(
            full,
            cropMinX,
            cropMinY,
            cropMaxX - cropMinX + 1,
            cropMaxY - cropMinY + 1,
        )
        if (cropped !== full) full.recycle()
        return cropped
    }

    private fun ycbcrToArgb(y: Int, cb: Int, cr: Int, alpha: Int): Int {
        if (alpha == 0) return 0
        val yy = 1.164f * (y - 16)
        val r = (yy + 1.596f * (cr - 128)).toInt().coerceIn(0, 255)
        val g = (yy - 0.813f * (cr - 128) - 0.391f * (cb - 128)).toInt().coerceIn(0, 255)
        val b = (yy + 2.018f * (cb - 128)).toInt().coerceIn(0, 255)
        return (alpha shl 24) or (r shl 16) or (g shl 8) or b
    }

    private companion object {
        const val SEGMENT_PDS = 0x14
        const val SEGMENT_ODS = 0x15
        const val SEGMENT_PCS = 0x16
        const val SEGMENT_WDS = 0x17
        const val SEGMENT_END = 0x80
        const val DEFAULT_DURATION_MS = 2_500L
        const val MAX_DIMENSION = 4096
        const val MAX_OBJECT_BYTES = 8 * 1024 * 1024
    }
}
