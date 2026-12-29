package mihon.domain.extension.model

enum class ContentWarning {
    SAFE,
    MIXED,
    NSFW,
    ;

    // SY -->
    companion object {
        /**
         * The `tachiyomix.contentWarning` manifest value: 0 safe, 1 mixed,
         * 2 nsfw. A missing or unknown value is not evidence of safety, so
         * it fails closed as [MIXED] instead of [SAFE].
         */
        fun fromManifestValue(value: Int?): ContentWarning = when (value) {
            0 -> SAFE
            1 -> MIXED
            2 -> NSFW
            else -> MIXED
        }

        /**
         * The legacy index `nsfw` flag: 0 safe, 1 nsfw, 2 mixed. Legacy
         * generators that only knew 0/1 wrote mixed extensions as 0, which
         * no client can tell apart from safe; generators that do know
         * mixed write 2 and must not be shown as safe. Unknown values
         * fail closed as [MIXED].
         */
        fun fromLegacyNsfwFlag(value: Int): ContentWarning = when (value) {
            0 -> SAFE
            1 -> NSFW
            else -> MIXED
        }
    }
    // SY <--
}
