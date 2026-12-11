package com.retra.emulator

import java.io.File
import java.io.RandomAccessFile
import java.text.Normalizer
import java.util.Locale

/**
 * Recognizes a new version of a game that is already in the library, such as
 * "Pokemon Radical Red v4.1.gba" replacing "Pokemon Radical Red v4.0.gba", so
 * the import can take over the old entry's romId and with it the battery save,
 * save states, playtime, favorites, categories and cover.
 *
 * Two files are versions of one game when:
 *  - they are for the same system,
 *  - their names match once version tags ("v4.1", "1.2.3", "(Beta 3)",
 *    "[Hotfix]", "(USA)") are removed, so different hacks of the same base
 *    game ("Radical Red" and "Unbound", both FireRed) stay separate, and
 *  - when both ROMs can be read, their headers carry the same game code and
 *    maker code.
 *
 * An import whose version number is lower than the library copy's is left as
 * a separate game, so adding an old version on purpose never downgrades.
 */
internal object RomVersionMatcher {
    data class Candidate(
        val id: String,
        val names: List<String>,
        val headerId: String?,
        val archived: Boolean,
        val updatedAt: Long
    )

    private val extensionPattern =
        Regex("""\.(gba|gbc|gb|nds|dsi|srl|zip|7z|mgba|ips|ups|bps)$""", RegexOption.IGNORE_CASE)
    private const val RELEASE_WORDS =
        "beta|alpha|rc|build|hotfix|fix|fixed|patch|patched|update|updated|final|release|demo|latest|complete|full|new|old"
    private const val REGION_WORDS =
        "usa|us|europe|eu|eur|world|en|eng|english|japan|jp|jpn|u|e|j"
    private val versionPattern =
        Regex("""(?i)(?:\bv|\bver\.?\s*|\bversion\s*)(\d+(?:\.\d+)*)[a-z]?\b|\b(\d+(?:\.\d+)+)[a-z]?\b""")
    private val bracketPattern = Regex("""[(\[{]([^)\]}]*)[)\]}]""")
    private val bracketDropPattern =
        Regex("""(?i)\d|\b($RELEASE_WORDS|$REGION_WORDS)\b|^\s*!\s*$""")
    // Outside brackets only unmistakable release tags go: "Final Fantasy" and
    // "Build-a-Bear" are titles.
    private val releaseWordPattern = Regex("""(?i)\b(?:(?:beta|alpha|hotfix)\b\s*\d*|(?:rc|build)\s*\d+\b)""")
    private val datePattern = Regex("""\b\d{4}[-_.]\d{1,2}[-_.]\d{1,2}\b""")

    /** The file or title name without its extension, version tags or punctuation. */
    fun baseName(name: String): String {
        var s = Normalizer.normalize(name.trim(), Normalizer.Form.NFD)
            .replace(Regex("""\p{Mn}+"""), "")
        s = s.replace(extensionPattern, "").replace('_', ' ')
        s = datePattern.replace(s, " ")
        s = bracketPattern.replace(s) { m ->
            if (bracketDropPattern.containsMatchIn(m.groupValues[1])) " " else " ${m.groupValues[1]} "
        }
        s = versionPattern.replace(s, " ")
        s = releaseWordPattern.replace(s, " ")
        s = s.lowercase(Locale.ROOT)
            .replace(Regex("""[^a-z0-9]+"""), " ")
            .trim()
            .replace(Regex("""\s+"""), " ")
        return s
    }

    /** The version number in a name, such as [4, 1] for "Radical Red v4.1", or null. */
    fun version(name: String): List<Int>? {
        val withoutDates = datePattern.replace(name.replace(extensionPattern, ""), " ")
        val match = versionPattern.find(withoutDates) ?: return null
        val raw = match.groupValues[1].ifEmpty { match.groupValues[2] }
        return raw.split('.').mapNotNull { it.toIntOrNull() }.takeIf { it.isNotEmpty() }
    }

    /** Negative when [a] is older than [b]; missing parts count as 0 (4.1 == 4.1.0). */
    fun compareVersions(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until maxOf(a.size, b.size)) {
            val diff = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
            if (diff != 0) return diff
        }
        return 0
    }

    /**
     * The game and maker codes from a ROM header, which a ROM hack keeps from
     * its base game across versions. Null for patches and unreadable files.
     */
    fun headerId(header: ByteArray, system: String): String? {
        fun text(from: Int, until: Int): String? {
            if (header.size < until) return null
            return header.copyOfRange(from, until)
                .map { (it.toInt() and 0xFF).takeIf { c -> c in 0x20..0x7E }?.toChar() ?: ' ' }
                .joinToString("").trim()
        }
        return when (system.uppercase(Locale.ROOT)) {
            "GBA" -> text(0xAC, 0xB2)?.takeIf { it.isNotBlank() }?.let { "GBA:$it" }
            "NDS" -> text(0x0C, 0x12)?.takeIf { it.isNotBlank() }?.let { "NDS:$it" }
            "GB", "GBC" -> {
                val title = text(0x134, 0x13F) ?: return null
                if (header.size < 0x14C) return null
                val licensee = "%02X%s".format(header[0x14B].toInt() and 0xFF, text(0x144, 0x146) ?: "")
                if (title.isBlank()) null else "GB:$title:$licensee"
            }
            else -> null
        }
    }

    fun headerId(file: File?, system: String): String? {
        if (file == null || !file.isFile) return null
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val bytes = ByteArray(minOf(raf.length(), 0x150L).toInt())
                raf.readFully(bytes)
                headerId(bytes, system)
            }
        }.getOrNull()
    }

    /**
     * The library game that [names] is a new version of, or null. [names] are
     * the imported file's names (archive and inner ROM name); the first that
     * gives a usable base name wins for the version check.
     */
    fun findOlderVersion(names: List<String>, headerId: String?, candidates: List<Candidate>): Candidate? {
        val incoming = names.map { it to baseName(it) }.filter { usable(it.second) }
        if (incoming.isEmpty()) return null
        val incomingVersion = names.firstNotNullOfOrNull { version(it) }
        return candidates.filter { candidate ->
            val shared = candidate.names.any { old -> baseName(old).let { b -> usable(b) && incoming.any { it.second == b } } }
            if (!shared) return@filter false
            if (headerId != null && candidate.headerId != null && headerId != candidate.headerId) return@filter false
            val oldVersion = candidate.names.firstNotNullOfOrNull { version(it) }
            incomingVersion == null || oldVersion == null || compareVersions(incomingVersion, oldVersion) >= 0
        }.sortedWith(compareBy<Candidate> { it.archived }.thenByDescending { it.updatedAt }).firstOrNull()
    }

    /** True when [title] is just the game's name (with or without a version), not a name the user typed. */
    fun isAutomaticTitle(title: String, fileNames: List<String>): Boolean {
        val base = baseName(title)
        return usable(base) && fileNames.any { baseName(it) == base }
    }

    private fun usable(base: String) = base.length >= 3 && base.any { it.isLetter() }
}

/** The library game an imported file is a new version of; see [RomVersionMatcher]. */
internal fun MainActivity.findOlderLibraryVersion(
    system: String,
    contentHash: String,
    names: List<String>,
    launchFile: File?
): RomIdentityStore.Record? {
    val records = romIdentityStore.all().filter {
        it.platform == system && !it.contentHash.equals(contentHash, ignoreCase = true) &&
            !it.finalContentHash.equals(contentHash, ignoreCase = true)
    }
    if (records.isEmpty()) return null
    val candidates = records.map { record ->
        RomVersionMatcher.Candidate(
            id = record.romId,
            names = listOf(record.fileName, record.displayName).filter { it.isNotBlank() },
            headerId = RomVersionMatcher.headerId(record.launchPath?.let(::File), system),
            archived = record.archived,
            updatedAt = record.updatedAt
        )
    }
    val match = RomVersionMatcher.findOlderVersion(names, RomVersionMatcher.headerId(launchFile, system), candidates)
    return match?.let { m -> records.firstOrNull { it.romId == m.id } }
}

/**
 * Deletes the replaced version's ROM and patch copies when the new version was
 * stored under a different file name (another extension, or a patch dropped).
 */
internal fun MainActivity.removeReplacedVersionFiles(item: NativeLibraryItem, replaced: ReplacedVersion) {
    val contentDir = File(filesDir, "library_content").absoluteFile
    val keep = setOfNotNull(item.launchPath, item.patchPath).map { File(it).absolutePath }.toSet()
    listOfNotNull(replaced.previousLaunchPath, replaced.previousPatchPath)
        .map { File(it).absoluteFile }
        .filter { it.parentFile == contentDir && it.absolutePath !in keep }
        .forEach { runCatching { it.delete() } }
}
