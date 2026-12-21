package net.gokturka.xhermes

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class ElfSymbolsResult(
    val functions: List<String>,
    val objects: List<String>,
    val other: List<String>,
)

/**
 * Pure Kotlin ELF32 / ELF64 exported dynamic symbol (.dynsym / .dynstr) parser.
 * Reads exported symbols directly from any Android .so without loading it into memory.
 * Uses 64-bit bounds arithmetic throughout to avoid signed Int overflow / OOB crashes.
 */
object ElfSymbolParser {
    private const val MAX_ELF_FILE_BYTES = 128L * 1024L * 1024L
    private const val MAX_SYMBOLS_PER_TABLE = 250_000L

    private const val SHT_DYNSYM = 11
    private const val SHN_UNDEF = 0
    private const val STB_GLOBAL = 1
    private const val STB_WEAK = 2
    private const val STT_OBJECT = 1
    private const val STT_FUNC = 2

    fun parseExportedSymbols(file: File): ElfSymbolsResult {
        if (!file.exists() || !file.isFile) {
            throw IllegalArgumentException("File not found: ${file.absolutePath}")
        }
        val fileLen = file.length()
        if (fileLen > MAX_ELF_FILE_BYTES) {
            throw IllegalArgumentException("ELF file too large to inspect (${fileLen / (1024 * 1024)} MB > 128 MB)")
        }
        val bytes = file.readBytes()
        val totalLen = bytes.size.toLong()
        if (totalLen < 64L ||
            bytes[0] != 0x7F.toByte() ||
            bytes[1] != 'E'.code.toByte() ||
            bytes[2] != 'L'.code.toByte() ||
            bytes[3] != 'F'.code.toByte()
        ) {
            throw IllegalArgumentException("Not a valid ELF shared library")
        }

        val elfClass = bytes[4].toInt() and 0xFF // 1 = 32-bit, 2 = 64-bit
        val endian = bytes[5].toInt() and 0xFF   // 1 = little, 2 = big
        val buf = ByteBuffer.wrap(bytes).order(
            if (endian == 2) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
        )

        val functions = linkedSetOf<String>()
        val objects = linkedSetOf<String>()
        val other = linkedSetOf<String>()

        if (elfClass == 2) {
            // ELF64
            val eShoff = buf.getLong(40)
            val eShentsize = (buf.getShort(58).toInt() and 0xFFFF).toLong()
            val eShnum = (buf.getShort(60).toInt() and 0xFFFF).toLong()
            if (eShoff <= 0L || eShoff >= totalLen || eShentsize < 64L || eShnum <= 0L) {
                return ElfSymbolsResult(emptyList(), emptyList(), emptyList())
            }

            for (i in 0L until eShnum) {
                val shBaseL = eShoff + i * eShentsize
                if (shBaseL < 0L || shBaseL > totalLen - 64L) break
                val shBase = shBaseL.toInt()
                val shType = buf.getInt(shBase + 4)
                if (shType != SHT_DYNSYM) continue

                val symOffsetL = buf.getLong(shBase + 24)
                val symSizeL = buf.getLong(shBase + 32)
                val shLink = buf.getInt(shBase + 40).toLong()
                val rawEntSize = buf.getLong(shBase + 56)
                val symEntSizeL = if (rawEntSize < 24L) 24L else rawEntSize

                if (shLink < 0L || shLink >= eShnum) continue
                val strShBaseL = eShoff + shLink * eShentsize
                if (strShBaseL < 0L || strShBaseL > totalLen - 64L) continue
                val strShBase = strShBaseL.toInt()
                val strOffsetL = buf.getLong(strShBase + 24)
                val strSizeL = buf.getLong(strShBase + 32)
                if (symOffsetL < 0L || symOffsetL >= totalLen || symSizeL <= 0L ||
                    strOffsetL < 0L || strOffsetL >= totalLen || strSizeL <= 0L
                ) continue

                val maxAvailable = (totalLen - symOffsetL) / symEntSizeL
                val count = minOf(symSizeL / symEntSizeL, maxAvailable, MAX_SYMBOLS_PER_TABLE)
                for (s in 0L until count) {
                    val entryOffL = symOffsetL + s * symEntSizeL
                    if (entryOffL < 0L || entryOffL > totalLen - 24L) break
                    val entryOff = entryOffL.toInt()
                    val stName = buf.getInt(entryOff).toLong() and 0xFFFF_FFFFL
                    val stInfo = bytes[entryOff + 4].toInt() and 0xFF
                    val stShndx = buf.getShort(entryOff + 6).toInt() and 0xFFFF

                    val bind = stInfo ushr 4
                    val type = stInfo and 0x0F
                    if (stShndx == SHN_UNDEF) continue
                    if (bind != STB_GLOBAL && bind != STB_WEAK) continue

                    val name = readCString(bytes, strOffsetL, strSizeL, stName)
                    if (name.isEmpty()) continue

                    when (type) {
                        STT_FUNC -> functions.add(name)
                        STT_OBJECT -> objects.add(name)
                        else -> other.add(name)
                    }
                }
            }
        } else if (elfClass == 1) {
            // ELF32
            val eShoff = buf.getInt(32).toLong() and 0xFFFF_FFFFL
            val eShentsize = (buf.getShort(46).toInt() and 0xFFFF).toLong()
            val eShnum = (buf.getShort(48).toInt() and 0xFFFF).toLong()
            if (eShoff <= 0L || eShoff >= totalLen || eShentsize < 40L || eShnum <= 0L) {
                return ElfSymbolsResult(emptyList(), emptyList(), emptyList())
            }

            for (i in 0L until eShnum) {
                val shBaseL = eShoff + i * eShentsize
                if (shBaseL < 0L || shBaseL > totalLen - 40L) break
                val shBase = shBaseL.toInt()
                val shType = buf.getInt(shBase + 4)
                if (shType != SHT_DYNSYM) continue

                val symOffsetL = buf.getInt(shBase + 16).toLong() and 0xFFFF_FFFFL
                val symSizeL = buf.getInt(shBase + 20).toLong() and 0xFFFF_FFFFL
                val shLink = buf.getInt(shBase + 24).toLong() and 0xFFFF_FFFFL
                val rawEntSize = buf.getInt(shBase + 36).toLong() and 0xFFFF_FFFFL
                val symEntSizeL = if (rawEntSize < 16L) 16L else rawEntSize

                if (shLink < 0L || shLink >= eShnum) continue
                val strShBaseL = eShoff + shLink * eShentsize
                if (strShBaseL < 0L || strShBaseL > totalLen - 40L) continue
                val strShBase = strShBaseL.toInt()
                val strOffsetL = buf.getInt(strShBase + 16).toLong() and 0xFFFF_FFFFL
                val strSizeL = buf.getInt(strShBase + 20).toLong() and 0xFFFF_FFFFL
                if (symOffsetL < 0L || symOffsetL >= totalLen || symSizeL <= 0L ||
                    strOffsetL < 0L || strOffsetL >= totalLen || strSizeL <= 0L
                ) continue

                val maxAvailable = (totalLen - symOffsetL) / symEntSizeL
                val count = minOf(symSizeL / symEntSizeL, maxAvailable, MAX_SYMBOLS_PER_TABLE)
                for (s in 0L until count) {
                    val entryOffL = symOffsetL + s * symEntSizeL
                    if (entryOffL < 0L || entryOffL > totalLen - 16L) break
                    val entryOff = entryOffL.toInt()
                    val stName = buf.getInt(entryOff).toLong() and 0xFFFF_FFFFL
                    val stInfo = bytes[entryOff + 12].toInt() and 0xFF
                    val stShndx = buf.getShort(entryOff + 14).toInt() and 0xFFFF

                    val bind = stInfo ushr 4
                    val type = stInfo and 0x0F
                    if (stShndx == SHN_UNDEF) continue
                    if (bind != STB_GLOBAL && bind != STB_WEAK) continue

                    val name = readCString(bytes, strOffsetL, strSizeL, stName)
                    if (name.isEmpty()) continue

                    when (type) {
                        STT_FUNC -> functions.add(name)
                        STT_OBJECT -> objects.add(name)
                        else -> other.add(name)
                    }
                }
            }
        }

        return ElfSymbolsResult(
            functions = functions.sorted(),
            objects = objects.sorted(),
            other = other.sorted(),
        )
    }

    private fun readCString(bytes: ByteArray, strTableOffset: Long, strTableSize: Long, index: Long): String {
        if (index <= 0L || index >= strTableSize) return ""
        val totalLen = bytes.size.toLong()
        val startL = strTableOffset + index
        val tableEndL = strTableOffset + strTableSize
        val limitL = if (tableEndL < 0L || tableEndL > totalLen) totalLen else tableEndL
        if (startL < 0L || startL >= limitL) return ""
        val start = startL.toInt()
        val limit = limitL.toInt()
        var end = start
        while (end < limit && bytes[end] != 0.toByte()) {
            end++
        }
        return String(bytes, start, end - start, Charsets.UTF_8)
    }
}
