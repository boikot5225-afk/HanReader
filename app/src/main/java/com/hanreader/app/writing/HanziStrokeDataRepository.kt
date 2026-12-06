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

data class HanziCharacterData(
    val character: String,
    val strokeShapes: List<Path>,
    val medians: List<List<StrokePoint>>,
)

class HanziStrokeDataRepository private constructor(
    context: Context,
) {
    private val applicationContext = context.applicationContext
    private val localArchive = File(
        applicationContext.noBackupFilesDir,
        "hanzi-strokes-format-2.zip",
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

        ensureArchive()
        val data = runCatching {
            ZipFile(localArchive).use { archive ->
                val entry = archive.getEntry("characters/$key.json") ?: return@use null
                val json = archive.getInputStream(entry).bufferedReader().use { it.readText() }
                parse(JSONObject(json))
            }
        }.getOrNull()

        if (data != null) {
            synchronized(cache) { cache[key] = data }
        }
        data
    }

    private fun ensureArchive() {
        if (localArchive.isFile && localArchive.length() > MIN_ARCHIVE_BYTES) return

        synchronized(archiveLock) {
            if (localArchive.isFile && localArchive.length() > MIN_ARCHIVE_BYTES) return
            localArchive.parentFile?.mkdirs()
            val temporary = File(localArchive.parentFile, "${localArchive.name}.tmp")
            applicationContext.assets.open(ASSET_PATH).use { input ->
                temporary.outputStream().buffered().use { output -> input.copyTo(output) }
            }
            check(temporary.length() > MIN_ARCHIVE_BYTES) {
                "Bundled Hanzi stroke archive is incomplete"
            }
            if (localArchive.exists()) localArchive.delete()
            check(temporary.renameTo(localArchive)) {
                "Could not install Hanzi stroke archive"
            }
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
                val rawPath = PathParser.createPathFromPathData(rawStrokeShapes.getString(index))
                    ?: Path()
                rawPath.transform(shapeTransform)
                add(rawPath)
            }
        }

        val rawMedians = json.getJSONArray("medians")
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
        private const val ASSET_PATH = "hanzi/hanzi-strokes.zip"
        private const val CACHE_SIZE = 96
        private const val MIN_ARCHIVE_BYTES = 1_000_000L
        private const val SOURCE_SIZE = 1024f
        private const val SOURCE_TOP = 900f
        private val archiveLock = Any()

        @Volatile
        private var instance: HanziStrokeDataRepository? = null

        fun get(context: Context): HanziStrokeDataRepository = instance
            ?: synchronized(this) {
                instance ?: HanziStrokeDataRepository(context).also { instance = it }
            }
    }
}
