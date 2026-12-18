// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.platform

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** The desktop "Context": shared preferences are JSON files under %APPDATA%\Rhythm\prefs. */
object DesktopContext : Context() {
    override val filesDir: File get() = AppDirs.config
    private val open = ConcurrentHashMap<String, JsonPreferences>()
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        open.getOrPut(name) { JsonPreferences(File(AppDirs.prefs, "$name.json")) }
}

class JsonPreferences(private val file: File) : SharedPreferences {
    private val lock = Any()
    private val map: MutableMap<String, Any?> = load()

    private fun load(): MutableMap<String, Any?> {
        val m = LinkedHashMap<String, Any?>()
        if (!file.isFile) return m
        runCatching {
            val o = JSONObject(file.readText())
            for (k in o.keys()) {
                m[k] = when (val v = o.get(k)) {
                    is JSONArray -> (0 until v.length()).map { v.getString(it) }.toSet()
                    JSONObject.NULL -> null
                    else -> v
                }
            }
        }
        return m
    }

    private fun save() {
        val o = JSONObject()
        for ((k, v) in map) o.put(k, if (v is Set<*>) JSONArray(v.toList()) else v)
        val tmp = File(file.path + ".tmp")
        tmp.writeText(o.toString(2))
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    override fun getString(key: String, defValue: String?) = synchronized(lock) { map[key] as? String ?: defValue }
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: Set<String>?) = synchronized(lock) { map[key] as? Set<String> ?: defValues }
    override fun getInt(key: String, defValue: Int) = synchronized(lock) { (map[key] as? Number)?.toInt() ?: defValue }
    override fun getLong(key: String, defValue: Long) = synchronized(lock) { (map[key] as? Number)?.toLong() ?: defValue }
    override fun getFloat(key: String, defValue: Float) = synchronized(lock) { (map[key] as? Number)?.toFloat() ?: defValue }
    override fun getBoolean(key: String, defValue: Boolean) = synchronized(lock) { map[key] as? Boolean ?: defValue }
    override fun contains(key: String) = synchronized(lock) { map.containsKey(key) }
    override fun getAll(): Map<String, *> = synchronized(lock) { HashMap(map) }

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val puts = LinkedHashMap<String, Any?>()
        private val removes = HashSet<String>()
        private var clear = false
        override fun putString(key: String, value: String?) = apply { puts[key] = value }
        override fun putStringSet(key: String, values: Set<String>?) = apply { puts[key] = values?.toSet() }
        override fun putInt(key: String, value: Int) = apply { puts[key] = value }
        override fun putLong(key: String, value: Long) = apply { puts[key] = value }
        override fun putFloat(key: String, value: Float) = apply { puts[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { puts[key] = value }
        override fun remove(key: String) = apply { removes += key }
        override fun clear() = apply { clear = true }
        override fun commit(): Boolean = synchronized(lock) {
            if (clear) map.clear()
            removes.forEach { map.remove(it) }
            for ((k, v) in puts) if (v == null) map.remove(k) else map[k] = v
            runCatching { save() }.isSuccess
        }
        override fun apply() { commit() }
    }
}
