package it.drive.app

import java.io.File
import java.util.zip.ZipFile
import android.util.Xml
import org.xmlpull.v1.XmlPullParser

internal object OfficePreview {
    fun supports(name: String): Boolean = name.substringAfterLast('.',"").lowercase(java.util.Locale.ROOT) in setOf("docx","xlsx","pptx")
    private const val LIMIT = 200000
    private fun read(zip: ZipFile, path: String, consume: (XmlPullParser) -> Unit) {
        val entry = zip.getEntry(path) ?: return
        require(entry.size in 0..8000000L) { "Documento troppo grande per l'anteprima" }
        zip.getInputStream(entry).use { input ->
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            parser.setInput(input, null)
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                require(parser.eventType != XmlPullParser.DOCDECL) { "XML non supportato" }
                consume(parser)
                parser.next()
            }
        }
    }
    fun extract(file: File, name: String): String = ZipFile(file).use { zip ->
        val out = StringBuilder()
        fun add(value: String) {
            if (out.length < LIMIT) out.append(value.take(LIMIT-out.length))
        }
        fun paragraphs(path: String) {
            read(zip,path) { p ->
                if (p.eventType == XmlPullParser.START_TAG && p.name == "t") add(p.nextText())
                if (p.eventType == XmlPullParser.END_TAG && p.name == "p") add("\n")
            }
        }
        fun parts(prefix: String, pattern: Regex): List<String> {
            val result = mutableListOf<String>()
            val entries = zip.entries()
            var count = 0
            while(entries.hasMoreElements()) {
                require(++count <= 10000) { "Archivio troppo grande" }
                val path = entries.nextElement().name
                if(path.startsWith(prefix) && pattern.matches(path.substringAfterLast('/'))) result.add(path)
            }
            return result.sortedBy { it.substringAfterLast('/').filter(Char::isDigit).toIntOrNull() ?: 0 }.take(100)
        }
        when(name.substringAfterLast('.').lowercase(java.util.Locale.ROOT)) {
            "docx" -> paragraphs("word/document.xml")
            "pptx" -> parts("ppt/slides/",Regex("slide[0-9]+[.]xml")).forEachIndexed { i,path ->
                if(out.length < LIMIT) { add("\nDiapositiva ${i+1}\n"); paragraphs(path) }
            }
            "xlsx" -> {
                val strings = mutableListOf<String>()
                var item = StringBuilder()
                read(zip,"xl/sharedStrings.xml") { p ->
                    if(p.eventType == XmlPullParser.START_TAG && p.name == "si") item = StringBuilder()
                    if(p.eventType == XmlPullParser.START_TAG && p.name == "t") item.append(p.nextText())
                    if(p.eventType == XmlPullParser.END_TAG && p.name == "si") {
                        require(strings.size < 100000) { "Troppe celle" }; strings.add(item.toString())
                    }
                }
                parts("xl/worksheets/",Regex("sheet[0-9]+[.]xml")).forEachIndexed { i,path ->
                    if(out.length < LIMIT) {
                        add("\nFoglio ${i+1}\n")
                        var type = ""; var ref = ""
                        read(zip,path) { p ->
                            if(p.eventType == XmlPullParser.START_TAG && p.name == "c") {
                                type=p.getAttributeValue(null,"t") ?: ""; ref=p.getAttributeValue(null,"r") ?: ""
                            }
                            if(p.eventType == XmlPullParser.START_TAG && (p.name=="v" || p.name=="t")) {
                                val v=p.nextText()
                                add(ref+": "+(if(type=="s") strings.getOrNull(v.toIntOrNull() ?: -1) ?: v else v)+"    ")
                            }
                            if(p.eventType == XmlPullParser.END_TAG && p.name=="row") add("\n")
                        }
                    }
                }
            }
        }
        if(out.length >= LIMIT) out.append("\n[Anteprima limitata]")
        out.toString().ifBlank { "Nessun testo visualizzabile nel documento." }
    }
}
