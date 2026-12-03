package com.music.bitchord.data

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Puts back text that was UTF-8 but got read as Windows-1252 / Latin-1.
 *
 * Some taggers write UTF-8 into an ID3 frame that is flagged as ISO-8859-1, and
 * Android's own tag reader (MediaStore, MediaMetadataRetriever) believes the
 * flag: a closing curly quote, bytes E2 80 9D, comes out as "\u00e2\u20ac" plus a
 * control character, and "caf\u00c3\u00a9" for "caf\u00e9". A tag editor that sniffs the
 * bytes shows them right, which is how the same title can look fine in one place
 * and broken in another.
 *
 * The repair is only made when it is certain: the text has to contain one of the
 * lead characters such mojibake starts with, every character has to be one a
 * one-byte charset can hold, and the bytes they make have to be valid UTF-8 as a
 * whole. Ordinary text (an accented name, say) fails one of those and is returned
 * as it came.
 */
internal fun String.repairMisreadUtf8(): String {
    if (none { it == '\u00C3' || it == '\u00C2' || it == '\u00E2' }) return this
    val bytes = ByteArray(length)
    for (i in indices) {
        val c = this[i]
        val byte = WINDOWS_1252_EXTRAS[c] ?: if (c.code <= 0xFF) c.code else return this
        bytes[i] = byte.toByte()
    }
    val repaired = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        return this
    }
    return repaired.ifEmpty { this }
}

/** What Windows-1252 puts at 0x80-0x9F in place of the Latin-1 control characters. */
private val WINDOWS_1252_EXTRAS: Map<Char, Int> = mapOf(
    '\u20AC' to 0x80, '\u201A' to 0x82, '\u0192' to 0x83, '\u201E' to 0x84, '\u2026' to 0x85,
    '\u2020' to 0x86, '\u2021' to 0x87, '\u02C6' to 0x88, '\u2030' to 0x89, '\u0160' to 0x8A,
    '\u2039' to 0x8B, '\u0152' to 0x8C, '\u017D' to 0x8E, '\u2018' to 0x91, '\u2019' to 0x92,
    '\u201C' to 0x93, '\u201D' to 0x94, '\u2022' to 0x95, '\u2013' to 0x96, '\u2014' to 0x97,
    '\u02DC' to 0x98, '\u2122' to 0x99, '\u0161' to 0x9A, '\u203A' to 0x9B, '\u0153' to 0x9C,
    '\u017E' to 0x9E, '\u0178' to 0x9F,
)
