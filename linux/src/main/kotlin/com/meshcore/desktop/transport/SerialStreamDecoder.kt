package com.meshcore.desktop.transport

import java.io.ByteArrayOutputStream

/**
 * Zerlegt den USB-Seriell-Datenstrom in Companion-Frames und CLI-Textzeilen – gleiche Regeln wie
 * `SerialConnectionManager.startReading` der Android-App (dort an Android-USB gebunden, hier rein und testbar):
 *  - Companion-Frame: `>` (0x3E) + len_lo + len_hi + payload (len 1..1024, payload[0] < 0x20 = Response, >= 0x80 = Push)
 *  - sonst Text, zeilenweise an `\n` getrennt. Das `>` in "  -> > Name" ist KEIN Frame-Start.
 * Unvollständige Frames werden bis zu [frameWaitMs] gepuffert; eine Teilzeile ohne Zeilenende (Prompt "> ")
 * wird nach [lineIdleMs] Ruhe über [flushIdle] ausgegeben.
 */
class SerialStreamDecoder(
    private val headerWaitMs: Long = 300L,
    private val frameWaitMs: Long = 1500L,
    private val lineIdleMs: Long = 400L
) {
    sealed class Event {
        class Frame(val payload: ByteArray) : Event()
        data class Line(val text: String) : Event()
    }

    private val pending = ByteArrayOutputStream()
    private val text = ByteArrayOutputStream()
    private var pendingSince = 0L

    /** Neue Bytes verarbeiten (len = 0 erlaubt: prüft nur Zeitgrenzen). */
    fun feed(data: ByteArray, len: Int = data.size, nowMs: Long = System.currentTimeMillis()): List<Event> {
        val out = ArrayList<Event>()
        if (len > 0) { pending.write(data, 0, len); pendingSince = nowMs }
        val arr = pending.toByteArray()
        var i = 0
        var waitForMore = false
        while (i < arr.size) {
            val b = arr[i]
            if (b == 0x3E.toByte()) {
                if (arr.size - i < 4) {
                    if (nowMs - pendingSince < headerWaitMs) { waitForMore = true; break }
                } else {
                    val pLen = (arr[i + 1].toInt() and 0xFF) or ((arr[i + 2].toInt() and 0xFF) shl 8)
                    val code = arr[i + 3].toInt() and 0xFF
                    if (pLen in 1..1024 && (code < 0x20 || code >= 0x80)) {
                        if (i + 3 + pLen > arr.size) {
                            if (nowMs - pendingSince < frameWaitMs) { waitForMore = true; break }
                        } else {
                            out += Event.Frame(arr.copyOfRange(i + 3, i + 3 + pLen))
                            i += 3 + pLen
                            continue
                        }
                    }
                }
            }
            if (b == 0x0A.toByte()) flushLine(out) else text.write(b.toInt())
            i++
        }
        pending.reset()
        if (waitForMore) pending.write(arr, i, arr.size - i)
        if (len <= 0 && !waitForMore && text.size() > 0 && nowMs - pendingSince > lineIdleMs) flushLine(out)
        return out
    }

    /** Nach Lese-Timeout ohne Daten aufrufen. */
    fun flushIdle(nowMs: Long = System.currentTimeMillis()): List<Event> = feed(ByteArray(0), 0, nowMs)

    private fun flushLine(out: MutableList<Event>) {
        val line = String(text.toByteArray(), Charsets.UTF_8).trimEnd('\r', '\n')
        text.reset()
        if (line.isNotBlank()) out += Event.Line(line)
    }

    companion object {
        /** USB-Umhüllung eines Companion-Frames: `<` + len_lo + len_hi + payload. */
        fun wrapFrame(payload: ByteArray): ByteArray {
            val w = ByteArray(3 + payload.size)
            w[0] = 0x3C
            w[1] = (payload.size and 0xFF).toByte()
            w[2] = ((payload.size shr 8) and 0xFF).toByte()
            System.arraycopy(payload, 0, w, 3, payload.size)
            return w
        }
    }
}
