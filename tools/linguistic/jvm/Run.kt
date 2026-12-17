package com.hanreader.app.reader

import android.content.Context
import com.hanreader.app.en.EnEngine
import com.hanreader.app.es.EsEngine
import com.hanreader.app.lang.IN_PHRASE
import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.lang.TextOptions
import com.hanreader.app.zh.TokenKind
import java.io.File
import kotlinx.coroutines.runBlocking

fun main(args: Array<String>) = runBlocking {
    val context = Context(File(args[0]), File(args[1]))
    val reading = args.getOrNull(2) == "--reading"
    for ((language, source, target) in args.drop(if (reading) 3 else 2).chunked(3)) {
        val engine = when (language) {
            "en" -> EnEngine.warmUp(context).await()
            "es" -> EsEngine.warmUp(context).await()
            "zh" -> ZhEngine.warmUp(context).await()
            else -> error("Unsupported language: $language")
        }
        if (reading) auditReading(engine, File(source), File(target))
        else audit(engine, File(source), File(target))
    }
}

private fun audit(engine: LanguageModule, source: File, target: File) {
    var broken = 0
    var count = 0L
    target.bufferedWriter().use { out ->
        source.useLines { lines ->
            lines.forEachIndexed { i, line ->
                require(line.indexOf('\t') > 0) { "$source:${i + 1}: expected section<TAB>text" }
                val text = line.substringAfter('\t')
                // One paragraph per chapter to reproduce the historical audit exactly.
                val prepared = engine.chapter(listOf(text), TextOptions())(text)
                if (prepared.tokens.joinToString("") { it.text } != prepared.text) broken++
                for (t in prepared.tokens) {
                    if (t.kind != TokenKind.HAN) continue
                    val dep = t.pinyin == IN_PHRASE
                    val fields = listOf(
                        i + 1, t.start, t.text, t.pinyin,
                        if (dep) "" else engine.glossShort(t).orEmpty(),
                        if (dep) "" else adaptiveUnit(t, engine),
                        if (dep) "dep" else if (t.phraseLemma != null) "phrase" else "word",
                        engine.isName(t.text), t.contextMeaning.orEmpty()
                    )
                    out.write(fields.joinToString("\t") { it.toString().replace('\t', ' ').replace('\n', ' ') })
                    out.write("\n")
                    count++
                }
            }
        }
    }
    println("${source.nameWithoutExtension} $count broken=$broken")
    check(broken == 0) { "Token reconstruction failed" }
}
