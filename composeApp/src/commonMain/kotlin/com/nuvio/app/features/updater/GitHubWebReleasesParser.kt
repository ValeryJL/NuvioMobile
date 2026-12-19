package com.nuvio.app.features.updater

import kotlin.text.RegexOption

private val atomEntryRegex = Regex(
    "<entry\\b[^>]*>(.*?)</entry>",
    setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
)
private val atomAlternateLinkRegex = Regex(
    "<link\\b(?=[^>]*\\brel\\s*=\\s*[\"']alternate[\"'])[^>]*\\bhref\\s*=\\s*[\"']([^\"']+)[\"']",
    RegexOption.IGNORE_CASE,
)
private val atomAnyLinkRegex = Regex(
    "<link\\b[^>]*\\bhref\\s*=\\s*[\"']([^\"']+)[\"']",
    RegexOption.IGNORE_CASE,
)
private val atomIdRegex = Regex(
    "<id\\b[^>]*>(.*?)</id>",
    setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
)
private val atomTitleRegex = Regex(
    "<title\\b[^>]*>(.*?)</title>",
    setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
)
private val atomContentRegex = Regex(
    "<content\\b[^>]*>(.*?)</content>",
    setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
)
private val expandedAssetLiRegex = Regex(
    "<li\\b[^>]*>(.*?)</li>",
    setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
)
private val expandedAssetHrefRegex = Regex(
    "href\\s*=\\s*[\"']([^\"']*?/releases/download/[^\"']+)[\"']",
    RegexOption.IGNORE_CASE,
)
private val expandedAssetSizeRegex = Regex(
    """(\d+(?:\.\d+)?)\s*(Bytes|KB|MB|GB|B)\b""",
    RegexOption.IGNORE_CASE,
)
private val htmlListItemStartRegex = Regex("<li\\b[^>]*>", RegexOption.IGNORE_CASE)
private val htmlLineBreakRegex = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
private val htmlBlockEndRegex = Regex("</(p|li|h[1-6]|div|tr|ul|ol|blockquote)>", RegexOption.IGNORE_CASE)
private val htmlTagRegex = Regex("<[^>]+>")
private val trailingHorizontalWhitespaceRegex = Regex("[ \\t]+\\n")
private val excessiveNewlinesRegex = Regex("\\n{3,}")
private val hexDigits = "0123456789ABCDEF"

internal fun parseGitHubReleasesAtom(xml: String): List<GitHubReleaseDto> {
    if (xml.isBlank()) return emptyList()
    return atomEntryRegex.findAll(xml).mapNotNull { match ->
        val block = match.groupValues[1]
        val href = (atomAlternateLinkRegex.find(block) ?: atomAnyLinkRegex.find(block))
            ?.groupValues
            ?.getOrNull(1)
            ?.let(::unescapeXmlEntities)
            ?.trim()
            ?.takeIf(String::isNotBlank)
        val entryId = atomIdRegex.find(block)
            ?.groupValues
            ?.getOrNull(1)
            ?.let(::unescapeXmlEntities)
            ?.trim()
        val tagName = extractTagFromLatestRedirectLocation(href)
            ?: entryId
                ?.substringAfterLast('/')
                ?.let(::percentDecode)
                ?.trim()
                ?.takeIf(String::isNotBlank)
        val title = atomTitleRegex.find(block)
            ?.groupValues
            ?.getOrNull(1)
            ?.let(::unescapeXmlEntities)
            ?.trim()
            ?.takeIf(String::isNotBlank)
        if (tagName.isNullOrBlank() && title.isNullOrBlank()) return@mapNotNull null

        val rawContent = atomContentRegex.find(block)
            ?.groupValues
            ?.getOrNull(1)
            ?.let(::unescapeXmlEntities)
            .orEmpty()
        val notes = htmlToPlainText(rawContent)

        GitHubReleaseDto(
            tagName = tagName,
            name = title ?: tagName,
            body = notes,
            draft = false,
            prerelease = false,
            htmlUrl = href,
            assets = emptyList(),
        )
    }.toList()
}

internal fun parseGitHubExpandedAssetsHtml(
    html: String,
    baseUrl: String = "https://github.com",
): List<GitHubAssetDto> {
    if (html.isBlank()) return emptyList()
    val trimmedBase = baseUrl.trimEnd('/')
    return expandedAssetLiRegex.findAll(html).mapNotNull { match ->
        val liContent = match.groupValues[1]
        val rawHref = expandedAssetHrefRegex.find(liContent)
            ?.groupValues
            ?.getOrNull(1)
            ?.let(::unescapeXmlEntities)
            ?.trim()
            ?: return@mapNotNull null
        val pathWithoutQuery = rawHref.substringBefore('?').substringBefore('#')
        val encodedName = pathWithoutQuery.substringAfterLast('/')
        val name = percentDecode(encodedName).trim()
        if (name.isEmpty()) return@mapNotNull null

        val downloadUrl = if (
            rawHref.startsWith("https://", ignoreCase = true) ||
            rawHref.startsWith("http://", ignoreCase = true)
        ) {
            rawHref
        } else if (rawHref.startsWith("/")) {
            "$trimmedBase$rawHref"
        } else {
            "$trimmedBase/$rawHref"
        }

        val sizeBytes = parseHumanAssetSizeBytes(liContent)
        GitHubAssetDto(
            name = name,
            browserDownloadUrl = downloadUrl,
            size = sizeBytes,
            contentType = null,
        )
    }
        .distinctBy { it.browserDownloadUrl }
        .toList()
}

internal fun extractTagFromLatestRedirectLocation(location: String?): String? {
    val raw = location?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val marker = "/releases/tag/"
    val markerIndex = raw.indexOf(marker, ignoreCase = true)
    if (markerIndex < 0) return null
    val tail = raw.substring(markerIndex + marker.length)
        .substringBefore('?')
        .substringBefore('#')
        .substringBefore('/')
    return percentDecode(tail).trim().takeIf(String::isNotEmpty)
}

internal fun percentEncodePathSegment(segment: String): String {
    val bytes = segment.encodeToByteArray()
    val out = StringBuilder(bytes.size)
    for (byte in bytes) {
        val code = byte.toInt() and 0xFF
        if (isUnreservedUrlByte(code)) {
            out.append(code.toChar())
        } else {
            out.append('%')
            out.append(hexDigits[(code ushr 4) and 0x0F])
            out.append(hexDigits[code and 0x0F])
        }
    }
    return out.toString()
}

private fun parseHumanAssetSizeBytes(fragment: String): Long? {
    val plain = fragment.replace(htmlTagRegex, " ")
    val match = expandedAssetSizeRegex.findAll(plain).lastOrNull() ?: return null
    val amount = match.groupValues[1].toDoubleOrNull() ?: return null
    val multiplier = when (match.groupValues[2].lowercase()) {
        "b", "bytes" -> 1.0
        "kb" -> 1024.0
        "mb" -> 1024.0 * 1024.0
        "gb" -> 1024.0 * 1024.0 * 1024.0
        else -> return null
    }
    return (amount * multiplier).toLong().takeIf { it > 0L }
}

private fun htmlToPlainText(html: String): String {
    if (html.isBlank()) return ""
    return html
        .replace(htmlListItemStartRegex, "- ")
        .replace(htmlLineBreakRegex, "\n")
        .replace(htmlBlockEndRegex, "\n")
        .replace(htmlTagRegex, "")
        .let(::unescapeXmlEntities)
        .replace("\r\n", "\n")
        .replace(trailingHorizontalWhitespaceRegex, "\n")
        .replace(excessiveNewlinesRegex, "\n\n")
        .trim()
}

private fun unescapeXmlEntities(text: String): String = text
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&quot;", "\"")
    .replace("&#39;", "'")
    .replace("&apos;", "'")
    .replace("&nbsp;", " ")
    .replace("&amp;", "&")

private fun isUnreservedUrlByte(code: Int): Boolean =
    (code in 'A'.code..'Z'.code) ||
        (code in 'a'.code..'z'.code) ||
        (code in '0'.code..'9'.code) ||
        code == '-'.code ||
        code == '.'.code ||
        code == '_'.code ||
        code == '~'.code

private fun percentDecode(value: String): String {
    if ('%' !in value) return value
    val out = ArrayList<Byte>(value.length)
    var index = 0
    while (index < value.length) {
        val ch = value[index]
        if (ch == '%' && index + 2 < value.length) {
            val hi = hexValue(value[index + 1])
            val lo = hexValue(value[index + 2])
            if (hi >= 0 && lo >= 0) {
                out.add(((hi shl 4) or lo).toByte())
                index += 3
                continue
            }
        }
        for (byte in ch.toString().encodeToByteArray()) {
            out.add(byte)
        }
        index += 1
    }
    return out.toByteArray().decodeToString()
}

private fun hexValue(ch: Char): Int = when (ch) {
    in '0'..'9' -> ch.code - '0'.code
    in 'a'..'f' -> ch.code - 'a'.code + 10
    in 'A'..'F' -> ch.code - 'A'.code + 10
    else -> -1
}
