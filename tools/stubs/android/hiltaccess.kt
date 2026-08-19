package dagger.hilt.android
object EntryPointAccessors {
    fun <T> fromApplication(context: Any?, entryPoint: Class<T>): T = throw RuntimeException()
}
