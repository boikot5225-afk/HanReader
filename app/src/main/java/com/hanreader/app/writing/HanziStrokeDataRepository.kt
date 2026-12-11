package com.hanreader.app.writing

import android.content.Context
import android.graphics.Matrix
import android.graphics.Path
import androidx.core.graphics.PathParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.LinkedHashMap
import java.util.zip.ZipFile
import java.util.zip.ZipException

data class HanziCharacterData(
    val character: String,
    val strokeShapes: List<Path>,
    val medians: List<List<StrokePoint>>,
)

class HanziStrokeDataRepository private constructor(
    context: Context,
    private val script: WritingScript,
) {
    private val applicationContext = context.applicationContext
    private val localArchive = File(
        applicationContext.noBackupFilesDir,
        script.strokeArchive,
    )
    private val cache = object : LinkedHashMap<String, HanziCharacterData>(
        CACHE_SIZE,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, HanziCharacterData>?,
        ): Boolean = size > CACHE_SIZE
    }

    suspend fun load(character: String): HanziCharacterData? = withContext(Dispatchers.IO) {
        val normalizedCharacter = character
            .trim()
            .codePoints()
            .findFirst()
            .orElse(-1)
        if (normalizedCharacter < 0) return@withContext null
        val key = normalizedCharacter.toString(16).uppercase()

        synchronized(cache) {
            cache[key]?.let { return@withContext it }
        }

        val data = openArchive().use { archive ->
            val entry = archive.getEntry("characters/$key.json") ?: return@use null
            val json = archive.getInputStream(entry).bufferedReader().use { it.readText() }
            parse(JSONObject(json))
        }

        if (data != null) {
            synchronized(cache) { cache[key] = data }
        }
        data
    }

    private fun openArchive(): ZipFile = synchronized(archiveLock) {
        if (localArchive.isFile) {
            try { return@synchronized ZipFile(localArchive) }
            catch (_: ZipException) { /* Reinstall a corrupted local copy from the bundled asset. */ }
        }
        val temporary = File(localArchive.parentFile, "${localArchive.name}.tmp")
        try {
            applicationContext.assets.open(script.strokeAsset).use { input ->
                temporary.outputStream().buffered().use { output -> input.copyTo(output) }
            }
            ZipFile(temporary).use { check(it.size() > 0) }
            check(temporary.renameTo(localArchive)) { "Could not install stroke archive ${script.strokeAsset}" }
            ZipFile(localArchive)
        } finally {
            temporary.delete()
        }
    }

    private fun parse(json: JSONObject): HanziCharacterData {
        val character = json.getString("character")
        val rawStrokeShapes = json.getJSONArray("strokes")
        val shapeTransform = Matrix().apply {
            setValues(
                floatArrayOf(
                    1f / SOURCE_SIZE, 0f, 0f,
                    0f, -1f / SOURCE_SIZE, SOURCE_TOP / SOURCE_SIZE,
                    0f, 0f, 1f,
                ),
            )
        }
        val strokeShapes = buildList(rawStrokeShapes.length()) {
            for (index in 0 until rawStrokeShapes.length()) {
                val rawPath = requireNotNull(PathParser.createPathFromPathData(rawStrokeShapes.getString(index)))
                rawPath.transform(shapeTransform)
                add(rawPath)
            }
        }

        val rawMedians = json.getJSONArray("medians")
        require(strokeShapes.isNotEmpty() && strokeShapes.size == rawMedians.length())
        val medians = buildList(rawMedians.length()) {
            for (strokeIndex in 0 until rawMedians.length()) {
                val rawStroke = rawMedians.getJSONArray(strokeIndex)
                add(
                    buildList(rawStroke.length()) {
                        for (pointIndex in 0 until rawStroke.length()) {
                            val rawPoint = rawStroke.getJSONArray(pointIndex)
                            val x = rawPoint.getDouble(0).toFloat() / SOURCE_SIZE
                            val y = (SOURCE_TOP - rawPoint.getDouble(1).toFloat()) / SOURCE_SIZE
                            add(StrokePoint(x = x, y = y))
                        }
                    },
                )
            }
        }
        return HanziCharacterData(
            character = character,
            strokeShapes = strokeShapes,
            medians = medians,
        )
    }

    companion object {
        private const val CACHE_SIZE = 96
        private const val SOURCE_SIZE = 1024f
        private const val SOURCE_TOP = 900f
        private val archiveLock = Any()

        private val instances = java.util.EnumMap<WritingScript, HanziStrokeDataRepository>(WritingScript::class.java)

        fun get(context: Context, script: WritingScript = WritingScript.CHINESE): HanziStrokeDataRepository = synchronized(this) {
            instances.getOrPut(script) { HanziStrokeDataRepository(context, script) }
        }
    }
}
