package tech.thorley.cadence.ingest

data class CoverImage(
    val bytes: ByteArray,
    val mimeType: String
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CoverImage) return false
        return mimeType == other.mimeType && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * bytes.contentHashCode() + mimeType.hashCode()
}

data class Chapter(
    val index: Int,
    val title: String,
    val text: String
)

data class Book(
    val title: String,
    val author: String,
    val chapters: List<Chapter>,
    val source: String = "",
    val cover: CoverImage? = null
)
