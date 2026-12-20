package com.hanreader.app

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Offline, labelled drill audit. Reads mono s16le/16 kHz voice clips and
 * pre-rendered Kokoro WAVs. One row per recording, never per replay. */
private val choices = mapOf("ja" to "jf_alpha", "en" to "af_alloy", "es" to "ef_dora", "zh" to "zf_xiaobei")

private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
    .digest(bytes).joinToString("") { "%02x".format(it) }

private fun load(root: File, id: String, expected: String): ShortArray {
    val f = root.resolve("$id.raw").canonicalFile
    require(f.toPath().startsWith(root.canonicalFile.toPath()))
    require(f.length() in 2L..(2L * SpeechAnalysis.RATE * SpeechAnalysis.MAX_SECONDS) && f.length() % 2 == 0L)
    val bytes = f.readBytes()
    require(expected == sha256(bytes)) { "PCM digest mismatch for $id" }
    return ShortArray(bytes.size / 2).also {
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it)
    }
}

private data class Answer(val word: String?, val method: String)

private fun classify(lang: String, pair: SoundPair, sample: ShortArray, reference: (Int) -> ByteArray): Answer {
    val trace = SpeechAnalysis.practice(sample, lang, pair.a) ?: return Answer(null, "signal")
    if (trace.clipping || !trace.timingReliable) return Answer(null, "signal")
    val local = LocalContrast.assess(pair, sample, trace)
    if (local != null && !local.allowReference) {
        val wording = Regex("По этому признаку ближе к «([^»]+)»")
        for (second in listOf(false, true)) {
            val display = local.lines(pair, second).joinToString(" ")
            check(wording.find(display)?.groupValues?.get(1) == local.closer)
        }
        return Answer(local.closer, "local")
    }
    val a = reference(0)
    val b = reference(1)
    // Check the learner-facing text, including accidental leakage of the
    // selected answer. Only count an explicit comparison as a decision.
    val pattern = Regex("ближе к образцу «([^»]+)»")
    fun read(second: Boolean): String? {
        val lines = PhoneContrast.feedback(pair, second, sample, a, b)
        return pattern.find(lines.joinToString(" "))?.groupValues?.get(1)
    }
    val heard = read(false)
    check(heard == read(true)) { "Decision depends on the selected answer" }
    return Answer(heard, "reference")
}

fun main(args: Array<String>) {
    require(args.size == 3) { "ContrastAudit <manifest.tsv> <pcm-directory> <reference-directory>" }
    val pcm = File(args[1])
    val refs = File(args[2])
    val cache = mutableMapOf<String, ByteArray>()
    val seen = hashSetOf<String>()
    val speakers = mutableMapOf<Pair<String, String>, String>()
    println("id\tlang\tpair\tlabel\tsplit\tmethod\tdecision\tresult")
    File(args[0]).forEachLine { row ->
        val fields = row.split('\t')
        require(fields.size == 7)
        val (id, lang, number, label, speaker) = fields
        val split = fields[5]
        val hash = fields[6]
        require(seen.add(hash)) { "Duplicated PCM for $id" }
        val group = speakers.getOrPut(lang to speaker) { split }
        require(split == group) { "Speaker in different partitions for $id" }
        val sample = load(pcm, id, hash)
        // Feature checks do not get the desired pronunciation or spelling.
        val pair = number.toIntOrNull()?.let { SoundPair.drills(lang)[it] }
        val answer = when {
            pair != null -> classify(lang, pair, sample) { side ->
                val file = "${choices.getValue(lang)}-${2 * number.toInt() + side}.wav"
                cache.getOrPut(file) { refs.resolve(file).readBytes() }
            }
            lang == "zh" && number == "tone" && label in listOf("1", "2", "3", "4") -> {
                val trace = SpeechAnalysis.practice(sample, lang, "字")
                Answer(trace?.let(MandarinTone::observe)?.number?.toString(), "local")
            }
            lang == "zh" && number == "aspiration" && label in listOf("b", "p") -> {
                // Transfer the onset check to new finals, keeping the drill
                // quality gates. The expected consonant is used only below.
                val drill = SoundPair.drills(lang).single { it.a == "八" }
                val trace = SpeechAnalysis.practice(sample, lang, "字")
                val cue = trace?.let { LocalContrast.assess(drill, sample, it)?.closer }
                Answer(cue?.let { if (it == drill.b) "p" else "b" }, "local")
            }
            lang == "en" && number == "onset" && label in listOf("θ", "s") -> {
                val trace = SpeechAnalysis.analyze(sample)
                val cue = trace?.let { WordCue.onsetCue(sample, it) }
                Answer(cue?.let { if (it.second) "s" else "θ" }, "local")
            }
            else -> error("Unsupported feature or label for $id")
        }
        val result = when {
            pair != null && label != pair.a && label != pair.b -> if (answer.word == null) "rejected" else "out_of_pair"
            answer.word == null -> "abstain"
            answer.word == label -> "match"
            else -> "other"
        }
        println(listOf(id, lang, number, label, split, answer.method, answer.word ?: "-", result).joinToString("\t"))
    }
}
