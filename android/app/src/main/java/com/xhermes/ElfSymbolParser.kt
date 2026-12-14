package com.xhermes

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
 */
object ElfSymbolParser {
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
        val bytes = file.readBytes()
        if (bytes.size < 64 ||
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
            val eShoff = buf.getLong(40).toInt()
            val eShentsize = buf.getShort(58).toInt() and 0xFFFF
            val eShnum = buf.getShort(60).toInt() and 0xFFFF
            if (eShoff <= 0 || eShentsize <= 0 || eShnum <= 0) {
                return ElfSymbolsResult(emptyList(), emptyList(), emptyList())
            }

            for (i in 0 until eShnum) {
                val shBase = eShoff + i * eShentsize
                if (shBase + 64 > bytes.size) break
                val shType = buf.getInt(shBase + 4)
                if (shType != SHT_DYNSYM) continue

                val symOffset = buf.getLong(shBase + 24).toInt()
                val symSize = buf.getLong(shBase + 32).toInt()
                val shLink = buf.getInt(shBase + 40)
                val symEntSize = buf.getLong(shBase + 56).toInt().let { if (it <= 0) 24 else it }

                if (shLink < 0 || shLink >= eShnum) continue
                val strShBase = eShoff + shLink * eShentsize
                if (strShBase < 0 || strShBase + 64 > bytes.size) continue
                val strOffset = buf.getLong(strShBase + 24).toInt()
                val strSize = buf.getLong(strShBase + 32).toInt()
                if (symOffset < 0 || symSize <= 0 || strOffset < 0 || strSize <= 0) continue

                val count = symSize / symEntSize
                for (s in 0 until count) {
                    val entryOff = symOffset + s * symEntSize
                    if (entryOff < 0 || entryOff + 24 > bytes.size) break
                    val stName = buf.getInt(entryOff)
                    val stInfo = bytes[entryOff + 4].toInt() and 0xFF
                    val stShndx = buf.getShort(entryOff + 6).toInt() and 0xFFFF

                    val bind = stInfo ushr 4
                    val type = stInfo and 0x0F
                    if (stShndx == SHN_UNDEF) continue
                    if (bind != STB_GLOBAL && bind != STB_WEAK) continue

                    val name = readCString(bytes, strOffset, strSize, stName)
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
            val eShoff = buf.getInt(32)
            val eShentsize = buf.getShort(46).toInt() and 0xFFFF
            val eShnum = buf.getShort(48).toInt() and 0xFFFF
            if (eShoff <= 0 || eShentsize <= 0 || eShnum <= 0) {
                return ElfSymbolsResult(emptyList(), emptyList(), emptyList())
            }

            for (i in 0 until eShnum) {
                val shBase = eShoff + i * eShentsize
                if (shBase + 40 > bytes.size) break
                val shType = buf.getInt(shBase + 4)
                if (shType != SHT_DYNSYM) continue

                val symOffset = buf.getInt(shBase + 16)
                val symSize = buf.getInt(shBase + 20)
                val shLink = buf.getInt(shBase + 24)
                val symEntSize = buf.getInt(shBase + 36).let { if (it <= 0) 16 else it }

                if (shLink < 0 || shLink >= eShnum) continue
                val strShBase = eShoff + shLink * eShentsize
                if (strShBase < 0 || strShBase + 40 > bytes.size) continue
                val strOffset = buf.getInt(strShBase + 16)
                val strSize = buf.getInt(strShBase + 20)
                if (symOffset < 0 || symSize <= 0 || strOffset < 0 || strSize <= 0) continue

                val count = symSize / symEntSize
                for (s in 0 until count) {
                    val entryOff = symOffset + s * symEntSize
                    if (entryOff < 0 || entryOff + 16 > bytes.size) break
                    val stName = buf.getInt(entryOff)
                    val stInfo = bytes[entryOff + 12].toInt() and 0xFF
                    val stShndx = buf.getShort(entryOff + 14).toInt() and 0xFFFF

                    val bind = stInfo ushr 4
                    val type = stInfo and 0x0F
                    if (stShndx == SHN_UNDEF) continue
                    if (bind != STB_GLOBAL && bind != STB_WEAK) continue

                    val name = readCString(bytes, strOffset, strSize, stName)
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

    private fun readCString(bytes: ByteArray, strTableOffset: Int, strTableSize: Int, index: Int): String {
        if (index <= 0 || index >= strTableSize) return ""
        val start = strTableOffset + index
        val limit = minOf(bytes.size, strTableOffset + strTableSize)
        if (start < 0 || start >= limit) return ""
        var end = start
        while (end < limit && bytes[end] != 0.toByte()) {
            end++
        }
        return String(bytes, start, end - start, Charsets.UTF_8)
    }
}
