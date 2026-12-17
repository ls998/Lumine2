package org.example.helloworld

import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque

internal class AppLog(private val capacity: Int = 500) {
    private val entries = ArrayDeque<Entry>()
    private var nextId = 1L

    @Synchronized
    fun add(message: String): Long {
        val entry = Entry(nextId++, System.currentTimeMillis(), message.take(4000))
        entries.addLast(entry)
        while (entries.size > capacity) entries.removeFirst()
        return entry.id
    }

    @Synchronized
    fun after(id: Long): JSONObject {
        val result = JSONArray()
        entries.filter { it.id > id }.forEach {
            result.put(JSONObject().put("id", it.id).put("time", it.time).put("message", it.message))
        }
        return JSONObject().put("entries", result).put("latest", nextId - 1)
    }

    private data class Entry(val id: Long, val time: Long, val message: String)
}
