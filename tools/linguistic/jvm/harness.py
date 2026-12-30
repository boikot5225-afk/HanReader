"""Run the offline Kotlin reader on a local corpus without Android or Gradle."""
import argparse
from hashlib import sha256
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from urllib.request import urlopen

HERE = Path(__file__).resolve().parent
MAIN = HERE.parents[2] / "app/src/main"
SRC = MAIN / "java/com/hanreader/app"
CACHE = Path(os.getenv("AMAUTA_JVM_CACHE", Path.home() / ".cache/amauta-jvm")).expanduser()
LOCK = HERE / "dependencies.sha256"
LANGS = {"en": "en", "es": "es", "zh": "zh", "mega": "en", "long": "zh", "death": "zh"}
SOURCES = {
    "": "CardHistory CardLearning ReviewSchedule RussianText",
    "ai": "TranslationReview",
    "lang": "Alphabetic ContextRules SentenceBoundary",
    "reader": ("AdaptiveUnits AdaptiveHints AdaptiveCards EncounterPolicy DictionaryHint "
               "ChapterRecall ChapterMeanings ContextMeanings PhraseBounds ReadingReview StudyStages"),
    "en": "EnDictionary EnHints EnEngine EnForms EnSenseEvidence EnglishContext NarrativeContext",
    "es": "EsEngine EsGrammar EsHyphenator SortedTsv",
    "zh": "Palladius Polyphones ZhDictionary ZhNumbers ZhReadings ZhRules ZhScript ZhSegmenter",
}


def classpaths(work):
    compiler, runtime = [], []
    for line in LOCK.read_text().splitlines():
        digest, artifact = line.split()
        jar = CACHE / "jars" / Path(artifact).name
        if not jar.exists():
            tmp = work / jar.name
            with urlopen("https://repo.maven.apache.org/maven2/" + artifact, timeout=90) as src:
                with tmp.open("wb") as dest:
                    shutil.copyfileobj(src, dest)
            if sha256(tmp.read_bytes()).hexdigest() != digest:
                raise ValueError(f"Invalid download: {artifact}")
            tmp.replace(jar)
        elif sha256(jar.read_bytes()).hexdigest() != digest:
            raise ValueError(f"Checksum mismatch, remove {jar} before retrying")
        compiler.append(str(jar))
        if jar.name.startswith(("kotlin-stdlib-", "kotlinx-coroutines-", "json-")):
            runtime.append(str(jar))
    return os.pathsep.join(compiler), os.pathsep.join(runtime)


def slice_sources(work):
    # Extract declarations from files that also define Android-only functionality.
    # Require the boundaries to exist so reorganizing the reader fails loudly.
    lang = (SRC / "lang/LanguageModule.kt").read_text(encoding="utf-8")
    model = (SRC / "reader/ReaderModel.kt").read_text(encoding="utf-8")
    vocab = (SRC / "reader/BookVocabulary.kt").read_text(encoding="utf-8")
    familiarity = (SRC / "reader/WordFamiliarity.kt").read_text(encoding="utf-8")
    practice = (SRC / "WordPractice.kt").read_text(encoding="utf-8")
    storage = (SRC / "Storage.kt").read_text(encoding="utf-8")
    ai = (SRC / "ai/AiStorage.kt").read_text(encoding="utf-8")
    history = (SRC / "reader/WordHistory.kt").read_text(encoding="utf-8")
    summary = (SRC / "reader/ChapterSummary.kt").read_text(encoding="utf-8")
    ruby = (SRC / "reader/RubyText.kt").read_text(encoding="utf-8")
    sheet = (SRC / "reader/WordSheet.kt").read_text(encoding="utf-8")
    wiki = (SRC / "reader/WikipediaAi.kt").read_text(encoding="utf-8")
    components = (SRC / "Components.kt").read_text(encoding="utf-8")

    def declaration(source, start, end="\n\n"):
        index = source.index(start)
        return source[index:source.index(end, index)] + "\n"

    def without_room(content):
        return re.sub(r"@(?:PrimaryKey|ColumnInfo)(?:\([^)]*\))?\s*", "", content)

    files = {
        "WordCard.kt": (
            "package com.hanreader.app\n"
            + without_room(declaration(storage, "data class WordCard("))
            + declaration(components, "fun WordCard.isLearned()", "\n")
        ),
        "AiCheck.kt": (
            "package com.hanreader.app.ai\n"
            + without_room(declaration(ai, "data class AiCheck(", "@Dao"))
        ),
        "ReaderHistory.kt": (
            "package com.hanreader.app.reader\n"
            + "import com.hanreader.app.lang.*\nimport com.hanreader.app.zh.TokenKind\n"
            + "import java.security.MessageDigest\n"
            + declaration(wiki, "internal data class WikiVisibleSpan(")
            + declaration(summary, "data class SummaryItem(")
            + declaration(summary, "object ChapterSummary {", "\n}\n") + "\n}\n"
            + declaration(ruby, "internal fun glossOf(")
            + declaration(sheet, "internal fun idiomKind(")
            + without_room(declaration(history, "data class ReadingFragment("))
            + without_room(declaration(history, "data class WordEncounter("))
            + declaration(history, "data class EncounterSource(", "internal class WordHistorySession")
        ),
        "WordPractice.kt": (
            "package com.hanreader.app\n"
            + practice[practice.index("import org.json.JSONArray"):practice.index("    fun hasContext(")]
            + "}\n"
        ),
        "WordFamiliarity.kt": (
            "package com.hanreader.app.reader\n"
            + familiarity[familiarity.index("enum class FamiliarityLevel"):familiarity.index("@Composable")]
        ),
        "LanguageModule.kt": lang[:lang.index("    val JAPANESE = LanguageInfo(")] + "    var current = ENGLISH\n}\n",
        "ReaderModel.kt": (
            model[:model.index("    override fun isReadingQuery(")].replace(
                "import android.content.Context", "import android.content.Context\n"
                "import com.hanreader.app.lang.SentenceBoundary as Sentences"
            )
            + model[model.index("    override fun analyze(bookId:"):model.index("object ChapterBuilder {")]
            + "object ChapterBuilder {\n"
            + declaration(model, "    private val SENTENCE_END", "/** How much of a chapter")
            + model[model.index("object KnownExpansion {"):model.index("/**\n * Decides whether a token")]
        ),
        "BookVocabulary.kt": (
            vocab[:vocab.index("/** A word worth studying")]
            + vocab[vocab.index("object VocabularyStats {"):vocab.index("    /** A proper name from")]
            + "}\n"
        ),
    }
    for name, content in files.items():
        (work / name).write_text(content, encoding="utf-8")
        yield work / name


def compile_engine():
    (CACHE / "jars").mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=CACHE) as tmp:
        work = Path(tmp)
        compiler, runtime = classpaths(work)
        sources = [SRC / folder / (name + ".kt") for folder, names in SOURCES.items()
                   for name in names.split()]
        sources.extend(sorted(HERE.glob("*.kt")))
        sources.extend(slice_sources(work))
        key = sha256(LOCK.read_bytes() + Path(__file__).read_bytes())
        for source in sources:
            key.update(source.name.encode() + sha256(source.read_bytes()).digest())
        jar = CACHE / ("reader-" + key.hexdigest() + ".jar")
        if not jar.exists():
            build = work / "reader.jar"
            subprocess.run([
                "java", "-cp", compiler, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                "-XXLanguage:+BreakContinueInInlineLambdas", "-no-stdlib", "-no-reflect",
                "-classpath", runtime, "-d", build, *sources,
            ], check=True)
            build.replace(jar)
        return str(jar) + os.pathsep + runtime


def select(corpus, keys):
    jobs = {}
    for spec in keys or sorted(f.stem for f in corpus.glob("*.txt")):
        lang, sep, name = spec.partition(":")
        if not sep:
            name = spec
            lang = LANGS.get(name.split("_", 1)[0])
        if not name or name != Path(name).name or name in jobs:
            raise ValueError(f"Invalid or duplicate corpus key: {name}")
        if lang not in ("en", "es", "zh"):
            raise ValueError(f"Specify language for {name} using en:{name}, es:{name} or zh:{name}")
        source = corpus / (name + ".txt")
        if not source.is_file():
            raise ValueError(f"Missing file: {source}")
        jobs[name] = (lang, source)
    if not jobs:
        raise ValueError(f"No .txt files in {corpus}")
    return jobs


def main():
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest="action", required=True)
    commands.add_parser("compile")
    commands.add_parser("review")
    commands.add_parser("adaptive")
    for action in ("run", "reading"):
        run = commands.add_parser(action)
        run.add_argument("corpus", type=Path)
        run.add_argument("output", type=Path)
        run.add_argument("keys", nargs="*", metavar="[LANG:]KEY")
    args = parser.parse_args()
    if args.action == "review":
        subprocess.run(["java", "-cp", compile_engine(), "com.hanreader.app.ai.ReviewCasesKt"], check=True)
        return
    if args.action == "adaptive":
        with tempfile.TemporaryDirectory() as tmp:
            subprocess.run(["java", "-Xmx3g", "-cp", compile_engine(), "com.hanreader.app.reader.AdaptiveCasesKt",
                            MAIN / "assets", Path(tmp) / "data"], check=True)
        return
    if args.action == "compile":
        print(compile_engine())
        return
    jobs = select(args.corpus, args.keys)
    cp = compile_engine()
    args.output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.output) as tmp:
        work = Path(tmp)
        command = ["java", "-Xmx3g", "-cp", cp, "com.hanreader.app.reader.RunKt",
                   MAIN / "assets", work / "data"]
        suffix = ".reading.tsv" if args.action == "reading" else ".tsv"
        if args.action == "reading":
            command.append("--reading")
        for name, (lang, source) in jobs.items():
            command.extend([lang, source, work / (name + suffix)])
        subprocess.run(command, check=True)
        for name in jobs:
            (work / (name + suffix)).replace(args.output / (name + suffix))


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as exc:
        raise SystemExit(exc.returncode)
    except (OSError, ValueError) as exc:
        raise SystemExit(str(exc))
