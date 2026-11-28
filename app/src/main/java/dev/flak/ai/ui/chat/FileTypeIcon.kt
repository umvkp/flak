package dev.flak.ai.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * What a file is, seen at a glance (the user, 2026-10-26: «створи іконки для файлів», of ChatGPT's PDF card: «іконку таку ж»):
 * the top of a page with its folded corner and the format's name under it, in the format's own colour (red PDF, blue
 * document, green table…). One owner of a file's look for every file card. Each colour has a light-theme and a dark-theme
 * shade, both at least 4.5:1 on the card they sit on.
 */
internal enum class FileKind(private val light: Long, private val dark: Long, vararg extensions: String) {
    PDF(0xFFBF2236, 0xFFFF6478, "PDF"),
    DOCUMENT(0xFF1F5FD6, 0xFF6A9EFF, "DOC", "DOCX", "DOCM", "DOT", "DOTX", "RTF", "ODT", "PAGES", "WPD", "HWP"),
    TABLE(0xFF0E7541, 0xFF4CC985, "XLS", "XLSX", "XLSM", "XLSB", "XLT", "XLTX", "CSV", "TSV", "ODS", "NUMBERS"),
    SLIDES(0xFFA84906, 0xFFFF9447, "PPT", "PPTX", "PPTM", "PPS", "PPSX", "POT", "POTX", "ODP", "KEY"),
    CODE(0xFF6B45D1, 0xFFAE93FF, "KT", "KTS", "JAVA", "PY", "JS", "MJS", "CJS", "TS", "TSX", "JSX", "C", "H", "CPP", "CC", "HPP", "CS",
        "GO", "RS", "SWIFT", "M", "MM", "RB", "PHP", "PL", "LUA", "R", "DART", "SCALA", "GROOVY", "GRADLE", "SH", "BASH", "ZSH", "PS1",
        "BAT", "CMD", "VUE", "SVELTE", "ASM", "HS", "EX", "EXS", "CLJ", "ERL", "F", "F90", "JL", "NIM", "ZIG", "SOL", "IPYNB", "DIFF", "PATCH"),
    WEB(0xFFB23B0A, 0xFFFF8A4C, "HTML", "HTM", "XHTML", "CSS", "SCSS", "SASS", "LESS", "MHTML", "WEBARCHIVE"),
    DATA(0xFF0E7169, 0xFF34D3C0, "JSON", "JSONL", "NDJSON", "XML", "YAML", "YML", "TOML", "INI", "CFG", "CONF", "ENV", "PLIST", "PROPERTIES",
        "PARQUET", "AVRO", "PROTO", "GRAPHQL", "GQL", "GEOJSON", "KML", "GPX"),
    DATABASE(0xFF4E5BA6, 0xFF9CA8F0, "SQL", "DB", "SQLITE", "SQLITE3", "MDB", "ACCDB", "DBF", "REALM"),
    TEXT(0xFF56606C, 0xFFB4BCC6, "TXT", "MD", "MARKDOWN", "LOG", "TEX", "RST", "ADOC", "ORG", "NFO", "SRT", "VTT", "ASS", "SUB"),
    EBOOK(0xFF8A4B2A, 0xFFE0A07A, "EPUB", "FB2", "MOBI", "AZW", "AZW3", "DJVU", "CBZ", "CBR", "IBOOKS"),
    ARCHIVE(0xFF85590F, 0xFFE0B25A, "ZIP", "RAR", "7Z", "TAR", "GZ", "TGZ", "BZ2", "XZ", "ZST", "LZ", "ISO", "DMG", "CAB"),
    IMAGE(0xFFA82A86, 0xFFF07BD3, "JPG", "JPEG", "JFIF", "PNG", "GIF", "WEBP", "HEIC", "HEIF", "AVIF", "BMP", "TIF", "TIFF", "ICO", "RAW",
        "DNG", "CR2", "CR3", "NEF", "ARW", "ORF", "RW2"),
    VECTOR(0xFF8E3BA8, 0xFFD98BF0, "SVG", "SVGZ", "AI", "EPS", "PSD", "PSB", "FIG", "SKETCH", "XD", "CDR", "AFDESIGN", "AFPHOTO", "XCF", "KRA"),
    AUDIO(0xFF0A6A91, 0xFF5CC6F0, "MP3", "WAV", "M4A", "AAC", "OGG", "OGA", "OPUS", "FLAC", "ALAC", "AIFF", "AIF", "WMA", "AMR", "MID", "MIDI", "3GA"),
    VIDEO(0xFFB52A58, 0xFFFF7AA4, "MP4", "M4V", "MOV", "WEBM", "MKV", "AVI", "WMV", "FLV", "3GP", "3G2", "MPG", "MPEG", "MTS", "M2TS", "OGV"),
    APP(0xFF2A732E, 0xFF7BD67F, "APK", "APKS", "XAPK", "AAB", "EXE", "MSI", "IPA", "DEB", "RPM", "JAR", "APPIMAGE", "PKG"),
    CALENDAR(0xFFBE2626, 0xFFFF7B7B, "ICS", "ICAL", "VCS"),
    CONTACT(0xFF3949AB, 0xFF8FA0FF, "VCF", "VCARD"),
    FONT(0xFF37474F, 0xFFC5CED3, "TTF", "OTF", "WOFF", "WOFF2", "EOT"),
    KEY(0xFF6D5D00, 0xFFE8CF4A, "PEM", "CRT", "CER", "DER", "P12", "PFX", "KEYSTORE", "JKS", "GPG", "ASC", "SIG", "PUB"),
    OTHER(0xFF56606C, 0xFFB4BCC6),
    ;

    private val names = extensions.toSet()

    fun color(dark: Boolean) = Color(if (dark) this.dark else light)

    companion object {
        private val byName = entries.flatMap { k -> k.names.map { it to k } }.toMap()

        /** [type] is a card's label or the file's extension («PDF», «docx», «csv»…), [mime] the file's own type. */
        fun of(type: String?, mime: String = ""): FileKind = type?.uppercase()?.let(byName::get) ?: when {
            mime == "application/pdf" -> PDF
            mime.startsWith("image/svg") -> VECTOR
            mime.startsWith("image/") -> IMAGE
            mime.startsWith("audio/") -> AUDIO
            mime.startsWith("video/") -> VIDEO
            mime.startsWith("font/") -> FONT
            mime == "text/html" || mime == "text/css" -> WEB
            mime == "application/json" || mime.endsWith("+json") || mime.endsWith("/xml") || mime.endsWith("+xml") -> DATA
            mime == "application/zip" || mime.contains("compressed") || mime.contains("x-tar") -> ARCHIVE
            mime == "application/vnd.android.package-archive" -> APP
            mime == "text/calendar" -> CALENDAR
            mime == "text/vcard" || mime == "text/x-vcard" -> CONTACT
            mime.startsWith("text/") -> TEXT
            else -> OTHER
        }
    }
}

/** The format's name as the icon writes it: four letters at most, none for a file of no known type. */
internal fun fileIconLabel(type: String?): String {
    val name = type?.uppercase().orEmpty()
    if (name.length <= 4) return name
    // A longer name keeps its first letter and its consonants («SWIFT» → «SWFT»), cut at four.
    return (name.first() + name.drop(1).filterNot { it in "AEIOUY" }).take(4)
}

@android.annotation.SuppressLint("ModifierParameter")
@Composable
internal fun FileTypeIcon(type: String?, mime: String = "", modifier: Modifier = Modifier, size: Dp = 28.dp) {
    val kind = FileKind.of(type, mime)
    val color = kind.color(MaterialTheme.colorScheme.surface.luminance() < 0.5f)
    val label = fileIconLabel(type)
    val density = LocalDensity.current
    Box(modifier.size(size).testTag("file-icon-${kind.name}")) {
        Canvas(Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height
            val stroke = w * 0.085f
            val left = w * 0.24f
            val right = w * 0.76f
            val top = h * 0.12f
            val fold = w * 0.24f
            val radius = w * 0.08f
            // With a label the page ends halfway and the name is its lower half (ChatGPT's PDF); without one it is whole.
            val bottom = if (label.isEmpty()) h * 0.88f else h * 0.46f
            val page = Path().apply {
                moveTo(left, bottom)
                lineTo(left, top + radius)
                quadraticTo(left, top, left + radius, top)
                lineTo(right - fold, top)
                lineTo(right, top + fold)
                lineTo(right, bottom)
                if (label.isEmpty()) close()
                moveTo(right - fold, top)
                lineTo(right - fold, top + fold - radius * 0.5f)
                quadraticTo(right - fold, top + fold, right - fold + radius * 0.5f, top + fold)
                lineTo(right, top + fold)
            }
            drawPath(page, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
            if (label.isEmpty()) drawLine(color, Offset(left + w * 0.1f, h * 0.6f), Offset(right - w * 0.1f, h * 0.6f), stroke, StrokeCap.Round)
        }
        if (label.isNotEmpty()) {
            val share = if (label.length <= 3) 0.36f else 0.29f
            Text(
                label,
                Modifier.align(Alignment.BottomCenter),
                style = TextStyle(color = color, fontWeight = FontWeight.Black, fontSize = with(density) { (size * share).toSp() },
                    lineHeight = with(density) { (size * share).toSp() }, textAlign = TextAlign.Center, letterSpacing = with(density) { (size * 0.01f).toSp() }),
                maxLines = 1, softWrap = false,
            )
        }
    }
}
