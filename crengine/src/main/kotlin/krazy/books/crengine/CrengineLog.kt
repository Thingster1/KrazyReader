package krazy.books.crengine

enum class CrengineLogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR
}

object CrengineLog {

    private val lock = Any()

    @Volatile
    private var sink: ((CrengineLogLevel, String, String, Throwable?) -> Unit)? = null

    @Volatile
    private var nativeLogFile: String? = null

    @Volatile
    private var appliedNativeLogFile: String? = null

    fun install(
        sink: ((CrengineLogLevel, String, String, Throwable?) -> Unit)?,
        nativeLogFile: String?
    ) {
        synchronized(lock) {
            this.sink = sink
            this.nativeLogFile = nativeLogFile
            this.appliedNativeLogFile = null
        }
    }

    fun debug(tag: String, message: String, throwable: Throwable? = null) {
        emit(CrengineLogLevel.DEBUG, tag, message, throwable)
    }

    fun info(tag: String, message: String, throwable: Throwable? = null) {
        emit(CrengineLogLevel.INFO, tag, message, throwable)
    }

    fun warn(tag: String, message: String, throwable: Throwable? = null) {
        emit(CrengineLogLevel.WARN, tag, message, throwable)
    }

    fun error(tag: String, message: String, throwable: Throwable? = null) {
        emit(CrengineLogLevel.ERROR, tag, message, throwable)
    }

    internal fun ensureNativeLogConfigured() {
        val target = nativeLogFile
        if (appliedNativeLogFile == target) return
        synchronized(lock) {
            if (appliedNativeLogFile == target) return
            runCatching {
                CrengineNative.nativeSetLogFile(target)
            }.onFailure { failure ->
                emit(
                    CrengineLogLevel.ERROR,
                    "CrengineLog",
                    "Failed to configure native CREngine log file: $target",
                    failure
                )
            }
            appliedNativeLogFile = target
        }
    }

    private fun emit(
        level: CrengineLogLevel,
        tag: String,
        message: String,
        throwable: Throwable?
    ) {
        sink?.invoke(level, tag, message, throwable)
    }
}
