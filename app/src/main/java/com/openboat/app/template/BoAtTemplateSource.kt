package com.openboat.app.template

import android.content.Context
import org.json.JSONArray
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * Reads a TouchGUI watch-face template out of the user's own installed boAt
 * Wearables app.
 *
 * The vendor app ships its templates inside its APK:
 *
 * ```
 * assets/touchwatchface/config.json          // project metadata
 * assets/touchwatchface/<project>.zip        // template bundle
 *   cfg_res.watch | cfg_res1.watch ...       // the actual .watch template
 * ```
 *
 * Nothing is bundled with OpenBoat or sent anywhere; the bytes are read
 * on-device from the APK the user already installed and kept in memory.
 */
class BoAtTemplateSource(private val context: Context) {

    data class Extracted(
        val project: String,
        val watchBytes: ByteArray,
        val width: Int,
        val height: Int,
        val styles: List<Int>,
    )

    private data class Project(
        val name: String,
        val width: Int,
        val height: Int,
        val shape: Int,
        val styles: List<Int>,
    )

    fun isInstalled(): Boolean = findApk() != null

    /**
     * Picks the template that matches [watchName] (or the panel size) and
     * returns the first `.watch` file inside that project bundle.
     */
    fun extract(watchName: String?, width: Int, height: Int): Extracted? {
        val apk = findApk() ?: return null
        ZipFile(apk).use { zip ->
            val projects = readProjects(zip)
            if (projects.isEmpty()) return null
            val chosen = choose(projects, watchName, width, height) ?: return null

            val bundle = zip.getEntry("assets/touchwatchface/${chosen.name}.zip") ?: return null
            val bundleBytes = zip.getInputStream(bundle).use { it.readBytes() }
            val watchBytes = firstWatch(bundleBytes) ?: return null

            return Extracted(
                project = chosen.name,
                watchBytes = watchBytes,
                width = chosen.width,
                height = chosen.height,
                styles = chosen.styles,
            )
        }
    }

    /**
     * Returns the first `.watch` file inside a named project bundle, without
     * parsing it. Used to pull the 240x282 Variant B (scene) template raw.
     */
    fun extractProject(project: String): ByteArray? {
        val apk = findApk() ?: return null
        ZipFile(apk).use { zip ->
            val bundle = zip.getEntry("assets/touchwatchface/$project.zip") ?: return null
            val bundleBytes = zip.getInputStream(bundle).use { it.readBytes() }
            return firstWatch(bundleBytes)
        }
    }

    private fun findApk(): File? {
        val pm = context.packageManager
        return try {
            val info = pm.getApplicationInfo(PACKAGE, 0)
            val candidates = ArrayList<File>()
            info.sourceDir?.let { candidates.add(File(it)) }
            info.splitSourceDirs?.forEach { candidates.add(File(it)) }
            candidates.firstOrNull { it.isFile && it.canRead() }
                ?: candidates.firstOrNull { it.isFile }
        } catch (_: Exception) {
            null
        }
    }

    private fun readProjects(zip: ZipFile): List<Project> {
        val config = zip.getEntry("assets/touchwatchface/config.json")
        if (config != null) {
            val text = zip.getInputStream(config).use {
                it.readBytes().toString(Charsets.UTF_8)
            }
            val array = runCatching { JSONArray(text) }.getOrNull()
            if (array != null) {
                val projects = ArrayList<Project>()
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val name = obj.optString("project")
                    if (name.isBlank()) continue
                    val styles = obj.optJSONArray("style")?.let { list ->
                        (0 until list.length()).map { list.optInt(it) }
                    } ?: emptyList()
                    projects.add(
                        Project(
                            name = name,
                            width = obj.optInt("width"),
                            height = obj.optInt("height"),
                            shape = obj.optInt("shape"),
                            styles = styles,
                        ),
                    )
                }
                if (projects.isNotEmpty()) return projects
            }
        }

        // No readable config.json: derive project names from the bundle names.
        val projects = ArrayList<Project>()
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val name = entries.nextElement().name
            if (!name.startsWith(PREFIX) || !name.endsWith(".zip")) continue
            val project = name.removePrefix(PREFIX).removeSuffix(".zip")
            if (project.isBlank() || project.contains('/')) continue
            projects.add(Project(project, 0, 0, 0, emptyList()))
        }
        return projects
    }

    private fun choose(
        projects: List<Project>,
        watchName: String?,
        width: Int,
        height: Int,
    ): Project? {
        projectFor(watchName)?.let { wanted ->
            projects.firstOrNull { it.name.equals(wanted, ignoreCase = true) }?.let { return it }
        }

        val sized = projects.filter {
            (it.width == 0 || it.width == width) && (it.height == 0 || it.height == height)
        }
        if (sized.size == 1) return sized.first()

        // 240x282 TouchElx watches share k602l and k622b; the Wave Magma
        // family uses k622b for photo dials.
        return sized.firstOrNull { it.name.equals("k622b", ignoreCase = true) }
            ?: sized.firstOrNull()
            ?: projects.firstOrNull()
    }

    private fun projectFor(watchName: String?): String? {
        val name = watchName?.uppercase() ?: return null
        return when {
            name.contains("MAGMA") -> "k622b"
            name.contains("WAVE CALL 2") -> "k622b"
            name.contains("STORM CONNECT") -> "k602l"
            name.contains("XTEND CALL") -> "k602l"
            else -> null
        }
    }

    private fun firstWatch(bundleBytes: ByteArray): ByteArray? {
        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bundleBytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                if (entry.name.lowercase().endsWith(".watch")) {
                    entries[entry.name] = zip.readBytes()
                }
            }
        }
        return entries.entries.firstOrNull {
            it.key.endsWith("cfg_res.watch", ignoreCase = true)
        }?.value ?: entries.entries.firstOrNull {
            it.key.endsWith("cfg_res1.watch", ignoreCase = true)
        }?.value ?: entries.values.firstOrNull()
    }

    companion object {
        const val PACKAGE = "com.coveiot.android.boat"
        private const val PREFIX = "assets/touchwatchface/"
    }
}