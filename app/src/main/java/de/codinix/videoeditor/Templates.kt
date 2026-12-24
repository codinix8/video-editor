package de.codinix.videoeditor

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Prerecorded sequences ("templates", Pro): up to [SLOTS] finished clips such as "please follow".
 * A template file never changes. Projects and drafts only refer to it, so it must not be moved or deleted with a
 * project; [collectGarbage] removes files that neither a slot nor a project uses any more.
 */
class TemplateStore(private val context: Context) {

    data class Template(val slot: Int, val name: String, val file: File, val durationMs: Long, val position: Int)

    private val index = File(dir(context), "index.json")

    fun all(): List<Template> = try {
        if (!index.exists()) emptyList() else {
            val a = JSONArray(index.readText())
            (0 until a.length()).map { a.getJSONObject(it) }
                .map { Template(it.getInt("slot"), it.getString("name"), File(dir(context), it.getString("file")), it.getLong("durationMs"), it.optInt("position", POS_OFF)) }
                .filter { it.file.exists() }.sortedBy { it.slot }
        }
    } catch (e: Exception) { Log.w(TAG, "index", e); emptyList() }

    fun get(slot: Int): Template? = all().firstOrNull { it.slot == slot }

    fun put(t: Template) = write(all().filter { it.slot != t.slot } + t)
    fun remove(slot: Int) = write(all().filter { it.slot != slot })

    fun newFile(slot: Int): File = File(dir(context), "template_${slot}_${System.currentTimeMillis()}.mp4")

    /** Deletes template files that are in no slot and not in [inUse] (file names used by projects and drafts). */
    fun collectGarbage(inUse: Set<String>) {
        if (index.exists() && try { JSONArray(index.readText()); false } catch (e: Exception) { true }) return
        val keep = inUse + all().map { it.file.name } + index.name
        dir(context).listFiles()?.filter { it.name !in keep }?.forEach { it.delete() }
    }

    private fun write(list: List<Template>) {
        val a = JSONArray()
        list.sortedBy { it.slot }.forEach { a.put(JSONObject().put("slot", it.slot).put("name", it.name).put("file", it.file.name)
            .put("durationMs", it.durationMs).put("position", it.position)) }
        val tmp = File(index.path + ".tmp"); tmp.writeText(a.toString())
        if (!tmp.renameTo(index)) { index.writeText(a.toString()); tmp.delete() }
    }

    companion object {
        private const val TAG = "Templates"
        const val SLOTS = 3
        const val MAX_MS = 60_000L
        const val POS_OFF = 0
        const val POS_FIRST = 1
        const val POS_LAST = -1
        /** Choices in the menu, same order as R.array.template_positions. */
        val POSITIONS = listOf(POS_OFF, POS_FIRST, 2, 3, 4, POS_LAST)

        fun dir(ctx: Context): File = File(ctx.filesDir, "templates").also { it.mkdirs() }
        fun isTemplateFile(ctx: Context, f: File): Boolean = f.absoluteFile.parentFile == dir(ctx).absoluteFile

        /**
         * Final order: every template of [auto] at its position (counted in the finished video, from 1). If the video
         * has too few segments the template goes to the end; [POS_LAST] always comes after everything else.
         * [POS_FIRST] (intro) goes in front and is not counted, so "2nd" stays behind the first own segment.
         */
        fun <T> arrange(own: List<T>, auto: List<Pair<T, Int>>): List<T> {
            val out = own.toMutableList()
            var previous = -1
            auto.filter { it.second > POS_FIRST }.sortedBy { it.second }.forEach { (item, pos) ->
                val at = maxOf(minOf(pos - 1, out.size), previous + 1)
                out.add(at, item); previous = at
            }
            auto.filter { it.second == POS_LAST }.forEach { out.add(it.first) }
            return auto.filter { it.second == POS_FIRST }.map { it.first } + out
        }
    }
}
