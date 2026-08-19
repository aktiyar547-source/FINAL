package android.content
class ContentValues {
    fun put(k: String, v: String?) {}
    fun put(k: String, v: Int) {}
    fun put(k: String, v: Long) {}
    fun clear() {}
}
interface Cursor : java.io.Closeable {
    fun moveToNext(): Boolean
    fun getColumnIndexOrThrow(name: String): Int
    fun getLong(index: Int): Long
    fun getString(index: Int): String?
    override fun close()
}
interface ContentResolver {
    fun query(uri: android.net.Uri, projection: Array<String>?, selection: String?,
              args: Array<String>?, sort: String?): Cursor?
    fun insert(u: android.net.Uri, v: ContentValues): android.net.Uri?
    fun update(u: android.net.Uri, v: ContentValues, w: String?, a: Array<String>?): Int
    fun delete(u: android.net.Uri, w: String?, a: Array<String>?): Int
    fun openOutputStream(u: android.net.Uri): java.io.OutputStream?
    fun openInputStream(u: android.net.Uri): java.io.InputStream?
}
