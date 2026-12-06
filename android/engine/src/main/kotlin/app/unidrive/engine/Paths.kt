package app.unidrive.engine

/** Validation of logical paths in the pool. Same rules as the desktop engine's paths.py. */
object Paths {
    const val MAX_PATH_LEN = 4096
    const val MAX_NAME_BYTES = 255
    const val MAX_DEPTH = 64

    fun validateName(name: String): String {
        if (name.isEmpty()) throw InvalidPathException("Name must not be empty.")
        if (name == "." || name == "..") throw InvalidPathException("'.' and '..' are not valid names.")
        if ('/' in name || '\\' in name) throw InvalidPathException("Names may not contain '/' or '\\'.")
        if (name.any { it.code < 32 || it.code == 127 }) throw InvalidPathException("Names may not contain control characters.")
        if (name != name.trim { it.isWhitespace() }) throw InvalidPathException("Names may not start or end with whitespace.")
        if (name.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES) throw InvalidPathException("Names are limited to $MAX_NAME_BYTES bytes.")
        return name
    }

    /** The empty list is the root of the pool. */
    fun split(path: String): List<String> {
        if (path.length > MAX_PATH_LEN) throw InvalidPathException("Path is too long.")
        val parts = path.split('/').filter { it.isNotEmpty() }
        if (parts.size > MAX_DEPTH) throw InvalidPathException("Path is nested too deeply.")
        return parts.map(::validateName)
    }

    fun join(parts: List<String>): String = "/" + parts.joinToString("/")
}

/** Friendly type buckets for the storage view (port of categories.py; display only). */
object Categories {
    val ALL = listOf("Images", "Videos", "Audio", "Documents", "Spreadsheets", "Presentations", "Archives", "Code", "Other")

    private val ext = mapOf(
        "Documents" to setOf("pdf", "doc", "docx", "odt", "rtf", "txt", "md", "pages", "epub"),
        "Spreadsheets" to setOf("xls", "xlsx", "ods", "csv", "tsv", "numbers"),
        "Presentations" to setOf("ppt", "pptx", "odp", "key"),
        "Archives" to setOf("zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar", "dmg", "iso"),
        "Code" to setOf("py", "js", "ts", "java", "c", "cpp", "h", "cs", "go", "rs", "rb", "php", "html", "css", "json", "yaml", "yml", "xml", "sql", "sh", "ipynb"),
        "Images" to setOf("heic", "heif", "raw", "cr2", "nef", "psd", "webp", "svg", "jpg", "jpeg", "png", "gif", "bmp", "tif", "tiff", "ico"),
        "Videos" to setOf("mkv", "mov", "m4v", "mp4", "avi", "mpeg", "mpg", "webm", "wmv", "3gp"),
        "Audio" to setOf("flac", "m4a", "aac", "opus", "mp3", "wav", "ogg"),
    )

    fun forName(name: String): String {
        val e = if ('.' in name) name.substringAfterLast('.').lowercase() else ""
        return ext.entries.firstOrNull { e in it.value }?.key ?: "Other"
    }
}
