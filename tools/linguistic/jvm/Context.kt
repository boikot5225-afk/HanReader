package android.content

import java.io.File

/** Only the Context calls used by the offline dictionaries. Each run has a fresh filesDir. */
class Context(private val root: File, val filesDir: File) {
    val assets = this
    fun open(path: String) = File(root, path).inputStream()
    val applicationContext = this
    val packageManager = this
    val packageName = "reader"
    val lastUpdateTime = 1L
    fun getPackageInfo(name: String, flags: Int) = this
}
