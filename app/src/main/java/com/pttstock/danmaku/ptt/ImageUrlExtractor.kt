package com.pttstock.danmaku.ptt

/**
 * Extracts and normalizes HTTPS image URLs from PTT push content, supporting:
 * - Direct HTTPS image links (.jpg, .jpeg, .png, .webp, .gif, including query parameters)
 * - Twitter/X HTTPS media links (?format=jpg/png/webp)
 * - Bare Imgur links (https://imgur.com/AbCd123 -> https://i.imgur.com/AbCd123.jpg)
 * - Bare meee.com.tw links (https://meee.com.tw/AbCd123 -> https://i.meee.com.tw/AbCd123.jpg)
 *
 * Security policy: rejects cleartext `http://` direct image URLs (only upgrades known hosts
 * imgur.com / meee.com.tw to HTTPS).
 */
object ImageUrlExtractor {

    data class ExtractedImage(
        val displayText: String,
        val imageUrl: String,
        val fallbackUrl: String? = null
    )

    private val URL_REGEX = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)

    private val DIRECT_HTTPS_IMAGE_EXT_REGEX = Regex(
        """^https://[^\s?#]+\.(?:jpg|jpeg|png|webp|gif)(?:[?#].*)?$""",
        RegexOption.IGNORE_CASE
    )

    private val QUERY_HTTPS_IMAGE_FORMAT_REGEX = Regex(
        """^https://[^\s]+?[?&]format=(?:jpg|jpeg|png|webp|gif)(?:&|$)""",
        RegexOption.IGNORE_CASE
    )

    private val IMGUR_BARE_REGEX = Regex(
        """^https?://(?:www\.|m\.)?imgur\.com/([A-Za-z0-9]{5,10})/?(?:[?#].*)?$""",
        RegexOption.IGNORE_CASE
    )

    private val MEEE_BARE_REGEX = Regex(
        """^https?://(?:www\.)?meee\.com\.tw/([A-Za-z0-9]{5,12})/?(?:[?#].*)?$""",
        RegexOption.IGNORE_CASE
    )

    fun extract(content: String): ExtractedImage? {
        for (match in URL_REGEX.findAll(content)) {
            val rawUrl = match.value.trimEnd(',', '.', ')', ']', '，', '。', '！')
            val resolved = normalizeImageUrl(rawUrl) ?: continue
            val cleanedText = content.replace(match.value, " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
            return ExtractedImage(
                displayText = cleanedText,
                imageUrl = resolved.first,
                fallbackUrl = resolved.second
            )
        }
        return null
    }

    fun normalizeImageUrl(rawUrl: String): Pair<String, String?>? {
        if (DIRECT_HTTPS_IMAGE_EXT_REGEX.matches(rawUrl)) {
            return rawUrl to null
        }

        if (QUERY_HTTPS_IMAGE_FORMAT_REGEX.containsMatchIn(rawUrl)) {
            return rawUrl to null
        }

        IMGUR_BARE_REGEX.matchEntire(rawUrl)?.let { m ->
            val id = m.groupValues[1]
            if (id.equals("gallery", ignoreCase = true) ||
                id.equals("upload", ignoreCase = true) ||
                id.equals("signin", ignoreCase = true)
            ) {
                return null
            }
            return "https://i.imgur.com/$id.jpg" to "https://i.imgur.com/$id.png"
        }

        MEEE_BARE_REGEX.matchEntire(rawUrl)?.let { m ->
            val id = m.groupValues[1]
            return "https://i.meee.com.tw/$id.jpg" to "https://i.meee.com.tw/$id.png"
        }

        return null
    }
}
