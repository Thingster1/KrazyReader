#include <jni.h>
#include <android/log.h>

#include <cstdio>
#include <cstdarg>
#include <ctime>
#include <mutex>
#include <string>
#include <vector>

#include "crengine.h"
#include "lvdocview.h"
#include "lvdocviewprops.h"
#include "crhyphman.h"
#include "crlog.h"
#include "ldomdoccache.h"
#include "ldomxpointer.h"
#include "lvcontaineriteminfo.h"
#include "lvfntman.h"
#include "lvstreamutils.h"
#include "lvstring.h"
#include "crprops.h"
#include "crtimerutil.h"

#include "jnigraphicslib.h"

#define KRAZY_LOG_TAG "KrazyCREngine"

namespace {

std::mutex g_jni_log_mutex;
FILE* g_jni_log_file = nullptr;
std::string g_jni_log_path;

std::string currentLogTimestamp() {
    time_t now = time(nullptr);
    struct tm localTime {};
    localtime_r(&now, &localTime);
    char timestamp[32];
    strftime(timestamp, sizeof(timestamp), "%Y-%m-%d %H:%M:%S", &localTime);
    return std::string(timestamp);
}

void writeNativeLogLocked(const char* levelName, const char* message) {
    if (!g_jni_log_file && !g_jni_log_path.empty()) {
        g_jni_log_file = fopen(g_jni_log_path.c_str(), "a");
        if (g_jni_log_file) {
            fprintf(
                g_jni_log_file,
                "%s [INFO] [JNI] Attached CREngine JNI log: %s\n",
                currentLogTimestamp().c_str(),
                g_jni_log_path.c_str()
            );
        }
    }
    if (!g_jni_log_file) return;
    fprintf(
        g_jni_log_file,
        "%s [%s] %s\n",
        currentLogTimestamp().c_str(),
        levelName,
        message
    );
    fflush(g_jni_log_file);
}

void jniLog(int prio, const char* levelName, const char* fmt, ...) {
    char buffer[2048];
    va_list args;
    va_start(args, fmt);
    vsnprintf(buffer, sizeof(buffer), fmt, args);
    va_end(args);
    __android_log_print(prio, KRAZY_LOG_TAG, "%s", buffer);
    try {
        std::lock_guard<std::mutex> lock(g_jni_log_mutex);
        writeNativeLogLocked(levelName, buffer);
    } catch (...) {
        // Logging must never take down the reader process.
    }
}

class AndroidLogger : public CRLog {
protected:
    void log(log_level level, const char* msg, va_list args) override {
        int prio = ANDROID_LOG_DEBUG;
        const char* levelName = "DEBUG";
        switch (level) {
            case LL_FATAL: prio = ANDROID_LOG_FATAL; levelName = "FATAL"; break;
            case LL_ERROR: prio = ANDROID_LOG_ERROR; levelName = "ERROR"; break;
            case LL_WARN: prio = ANDROID_LOG_WARN; levelName = "WARN"; break;
            case LL_INFO: prio = ANDROID_LOG_INFO; levelName = "INFO"; break;
            case LL_DEBUG: prio = ANDROID_LOG_DEBUG; levelName = "DEBUG"; break;
            case LL_TRACE: prio = ANDROID_LOG_VERBOSE; levelName = "TRACE"; break;
        }
        char buffer[2048];
        vsnprintf(buffer, sizeof(buffer), msg, args);
        jniLog(prio, levelName, "%s", buffer);
    }
};

std::once_flag g_init_once;
AndroidLogger* g_logger = nullptr;

lString32 jstringToUnicode(JNIEnv* env, jstring value) {
    if (!value) return lString32();
    const jchar* chars = env->GetStringChars(value, nullptr);
    if (!chars) return lString32();
    const jsize count = env->GetStringLength(value);
    lString32 result;
    for (jsize i = 0; i < count; ++i) {
        lUInt32 ch = chars[i];
        if (ch >= 0xD800 && ch <= 0xDBFF && i + 1 < count) {
            const lUInt32 low = chars[i + 1];
            if (low >= 0xDC00 && low <= 0xDFFF) {
                ch = 0x10000 + ((ch - 0xD800) << 10) + (low - 0xDC00);
                ++i;
            } else {
                ch = 0xFFFD;
            }
        } else if (ch >= 0xDC00 && ch <= 0xDFFF) {
            ch = 0xFFFD;
        }
        result += static_cast<lChar32>(ch);
    }
    env->ReleaseStringChars(value, chars);
    return result;
}

jstring unicodeToJstring(JNIEnv* env, const lString32& value) {
    std::vector<jchar> chars;
    chars.reserve(static_cast<size_t>(value.length()));
    for (int i = 0; i < value.length(); ++i) {
        lUInt32 ch = static_cast<lUInt32>(value[i]);
        if (ch <= 0xFFFF) {
            if (ch >= 0xD800 && ch <= 0xDFFF) ch = 0xFFFD;
            chars.push_back(static_cast<jchar>(ch));
        } else if (ch <= 0x10FFFF) {
            ch -= 0x10000;
            chars.push_back(static_cast<jchar>(0xD800 + (ch >> 10)));
            chars.push_back(static_cast<jchar>(0xDC00 + (ch & 0x3FF)));
        } else {
            chars.push_back(static_cast<jchar>(0xFFFD));
        }
    }
    return env->NewString(chars.data(), static_cast<jsize>(chars.size()));
}

bool initFontsFromDir(const lString32& fontDir) {
    lString32Collection fontExt;
    fontExt.add(cs32(".ttf"));
    fontExt.add(cs32(".ttc"));
    fontExt.add(cs32(".otf"));
    fontExt.add(cs32(".pfa"));
    fontExt.add(cs32(".pfb"));

    lString32Collection fonts;
    LVContainerRef dir = LVOpenDirectory(fontDir.c_str());
    if (!dir.isNull()) {
        for (int i = 0; i < dir->GetObjectCount(); ++i) {
            const LVContainerItemInfo* item = dir->GetObjectInfo(i);
            if (!item || item->IsContainer()) continue;
            lString32 fileName = item->GetName();
            lString32 lower = fileName;
            lower.lowercase();
            bool found = false;
            for (int j = 0; j < fontExt.length(); ++j) {
                if (lower.endsWith(fontExt[j])) {
                    found = true;
                    break;
                }
            }
            if (!found) continue;
            lString32 fullPath = fontDir;
            LVAppendPathDelimiter(fullPath);
            fullPath << fileName;
            fonts.add(fullPath);
        }
    }

    bool any = false;
    for (int i = 0; i < fonts.length(); ++i) {
        lString8 fn = UnicodeToLocal(fonts[i]);
        if (fontMan->RegisterFont(fn)) {
            any = true;
        }
    }
    return any || fontMan->GetFontCount() > 0;
}

void ensureInit() {
    std::call_once(g_init_once, []() {
        g_logger = new AndroidLogger();
        CRLog::setLogger(g_logger);
        CRLog::setLogLevel(CRLog::LL_INFO);
        InitFontManager(lString8::empty_str, false);
        initFontsFromDir(cs32("/system/fonts/"));
        HyphMan::initDictionaries(lString32::empty_str);
        HyphMan::activateDictionary(lString32(HYPH_DICT_ID_NONE));
    });
}

LVDocView* toView(jlong handle) {
    return reinterpret_cast<LVDocView*>(handle);
}

jobjectArray stringsToArray(JNIEnv* env, const std::vector<lString32>& values) {
    jclass stringClass = env->FindClass("java/lang/String");
    jobjectArray array = env->NewObjectArray(static_cast<jsize>(values.size()), stringClass, nullptr);
    for (size_t i = 0; i < values.size(); ++i) {
        jstring value = unicodeToJstring(env, values[i]);
        env->SetObjectArrayElement(array, static_cast<jsize>(i), value);
        env->DeleteLocalRef(value);
    }
    return array;
}

jintArray intsToArray(JNIEnv* env, const std::vector<int>& values) {
    jintArray array = env->NewIntArray(static_cast<jsize>(values.size()));
    if (!values.empty()) {
        env->SetIntArrayRegion(array, 0, static_cast<jsize>(values.size()), values.data());
    }
    return array;
}

void collectToc(LVTocItem* root, std::vector<lString32>& titles,
                std::vector<int>& pages, std::vector<int>& levels, int depth) {
    if (!root || depth > 16) return;
    int count = root->getChildCount();
    for (int i = 0; i < count; ++i) {
        LVTocItem* item = root->getChild(i);
        if (!item) continue;
        lString32 title = item->getName();
        if (title.empty()) title = cs32("Untitled");
        titles.push_back(title);
        int page = item->getPage();
        pages.push_back(page > 0 ? page - 1 : 0);
        levels.push_back(depth);
        collectToc(item, titles, pages, levels, depth + 1);
    }
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_krazy_books_crengine_CrengineNative_nativeEngineInfo(JNIEnv* env, jobject) {
    return env->NewStringUTF("crengine-ng 0.9.15");
}

JNIEXPORT void JNICALL
Java_krazy_books_crengine_CrengineNative_nativeSetLogFile(JNIEnv* env, jobject, jstring path) {
    std::string newPath;
    if (path) {
        const char* utf8 = env->GetStringUTFChars(path, nullptr);
        if (utf8) {
            newPath.assign(utf8);
            env->ReleaseStringUTFChars(path, utf8);
        }
    }
    {
        std::lock_guard<std::mutex> lock(g_jni_log_mutex);
        if (g_jni_log_file) {
            fclose(g_jni_log_file);
            g_jni_log_file = nullptr;
        }
        g_jni_log_path = newPath;
    }
    if (newPath.empty()) {
        __android_log_print(ANDROID_LOG_INFO, KRAZY_LOG_TAG, "Native log file disabled");
    } else {
        jniLog(ANDROID_LOG_INFO, "INFO", "Native log file configured: %s", newPath.c_str());
    }
}

JNIEXPORT void JNICALL
Java_krazy_books_crengine_CrengineNative_nativeInit(JNIEnv*, jobject) {
    jniLog(ANDROID_LOG_INFO, "INFO", "nativeInit");
    ensureInit();
}

JNIEXPORT jlong JNICALL
Java_krazy_books_crengine_CrengineNative_nativeCreate(JNIEnv*, jobject) {
    ensureInit();
    LVDocView* view = new LVDocView(32, false);
    view->setMinFontSize(8);
    view->setMaxFontSize(320);
    view->setViewMode(DVM_PAGES);
    view->setVisiblePageCount(1);
    view->setDrawBufferBits(32);
    view->setStatusMode(0, false, false, false, false, false, false, false, false);
    view->Resize(360, 640);
    const jlong handle = reinterpret_cast<jlong>(view);
    jniLog(ANDROID_LOG_INFO, "INFO", "nativeCreate handle=%lld", static_cast<long long>(handle));
    return handle;
}

JNIEXPORT void JNICALL
Java_krazy_books_crengine_CrengineNative_nativeDestroy(JNIEnv*, jobject, jlong handle) {
    LVDocView* view = toView(handle);
    if (!view) return;
    jniLog(ANDROID_LOG_INFO, "INFO", "nativeDestroy handle=%lld", static_cast<long long>(handle));
    if (view->isDocumentOpened()) {
        view->savePosition();
        if (view->getDocument()) view->getDocument()->updateMap();
        view->close();
    }
    delete view;
}

JNIEXPORT jboolean JNICALL
Java_krazy_books_crengine_CrengineNative_nativeOpen(
        JNIEnv* env, jobject, jlong handle, jstring path, jstring cacheDir) {
    LVDocView* view = toView(handle);
    if (!view || !path) {
        jniLog(ANDROID_LOG_WARN, "WARN", "nativeOpen invalid handle or path");
        return JNI_FALSE;
    }
    jniLog(ANDROID_LOG_INFO, "INFO", "nativeOpen step=enter handle=%lld", static_cast<long long>(handle));
    ensureInit();
    jniLog(ANDROID_LOG_INFO, "INFO", "nativeOpen step=init-complete handle=%lld", static_cast<long long>(handle));

    lString32 cachePath = jstringToUnicode(env, cacheDir);
    if (cachePath.empty()) {
        jniLog(ANDROID_LOG_INFO, "INFO", "nativeOpen step=cache-skip handle=%lld", static_cast<long long>(handle));
    } else {
        std::string utf8CachePath(UnicodeToUtf8(cachePath).c_str());
        jniLog(
            ANDROID_LOG_INFO,
            "INFO",
            "nativeOpen step=cache-config handle=%lld cacheDir=%s",
            static_cast<long long>(handle),
            utf8CachePath.c_str()
        );
        bool cacheChanged = false;
        {
            static std::mutex cacheMutex;
            static lString32 activeCachePath;
            std::lock_guard<std::mutex> lock(cacheMutex);
            if (activeCachePath != cachePath) {
                ldomDocCache::init(cachePath, 64 * 1024 * 1024);
                activeCachePath = cachePath;
                cacheChanged = true;
            }
        }
        jniLog(
            ANDROID_LOG_INFO,
            "INFO",
            "nativeOpen step=cache-ready handle=%lld changed=%d",
            static_cast<long long>(handle),
            cacheChanged ? 1 : 0
        );
    }

    lString32 filePath = jstringToUnicode(env, path);
    std::string utf8Path(UnicodeToUtf8(filePath).c_str());
    jniLog(
        ANDROID_LOG_INFO,
        "INFO",
        "nativeOpen step=path-ready handle=%lld path=%s",
        static_cast<long long>(handle),
        utf8Path.c_str()
    );
    const bool wasOpened = view->isDocumentOpened();
    jniLog(
        ANDROID_LOG_INFO,
        "INFO",
        "nativeOpen step=close-existing-start handle=%lld wasOpened=%d",
        static_cast<long long>(handle),
        wasOpened ? 1 : 0
    );
    if (wasOpened) view->close();
    jniLog(ANDROID_LOG_INFO, "INFO", "nativeOpen step=close-existing-done handle=%lld", static_cast<long long>(handle));
    jniLog(
        ANDROID_LOG_INFO,
        "INFO",
        "nativeOpen step=load-start handle=%lld path=%s",
        static_cast<long long>(handle),
        utf8Path.c_str()
    );
    bool ok = view->LoadDocument(filePath.c_str(), false);
    jniLog(
        ok ? ANDROID_LOG_INFO : ANDROID_LOG_ERROR,
        ok ? "INFO" : "ERROR",
        "nativeOpen step=load-done handle=%lld ok=%d path=%s",
        static_cast<long long>(handle),
        ok ? 1 : 0,
        utf8Path.c_str()
    );
    if (!ok) {
        jniLog(ANDROID_LOG_ERROR, "ERROR", "nativeOpen step=default-doc-start handle=%lld path=%s", static_cast<long long>(handle), utf8Path.c_str());
        view->createDefaultDocument(cs32("Unavailable"), cs32("Unable to open this document."));
        jniLog(ANDROID_LOG_WARN, "WARN", "nativeOpen step=default-doc-done handle=%lld", static_cast<long long>(handle));
    } else {
        jniLog(ANDROID_LOG_INFO, "INFO", "nativeOpen step=success handle=%lld path=%s", static_cast<long long>(handle), utf8Path.c_str());
    }
    jniLog(
        ANDROID_LOG_INFO,
        "INFO",
        "nativeOpen step=return handle=%lld ok=%d",
        static_cast<long long>(handle),
        ok ? 1 : 0
    );
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_krazy_books_crengine_CrengineNative_nativeRegisterFonts(
        JNIEnv* env, jobject, jobjectArray paths) {
    ensureInit();
    if (!paths) return 0;
    int registered = 0;
    jsize count = env->GetArrayLength(paths);
    for (jsize i = 0; i < count; ++i) {
        jstring path = static_cast<jstring>(env->GetObjectArrayElement(paths, i));
        if (!path) continue;
        lString32 filePath = jstringToUnicode(env, path);
        env->DeleteLocalRef(path);
        if (filePath.empty() || !fontMan) continue;
        if (fontMan->RegisterFont(UnicodeToLocal(filePath))) {
            ++registered;
        }
    }
    jniLog(ANDROID_LOG_INFO, "INFO", "nativeRegisterFonts requested=%d registered=%d total=%d",
           static_cast<int>(count), registered, fontMan ? fontMan->GetFontCount() : 0);
    return registered;
}

JNIEXPORT jboolean JNICALL
Java_krazy_books_crengine_CrengineNative_nativeRegisterFont(
        JNIEnv* env, jobject, jstring path) {
    if (!path) {
        jniLog(ANDROID_LOG_WARN, "WARN", "nativeRegisterFont missing path");
        return JNI_FALSE;
    }
    ensureInit();
    lString32 filePath = jstringToUnicode(env, path);
    if (filePath.empty() || !fontMan) {
        jniLog(ANDROID_LOG_WARN, "WARN", "nativeRegisterFont invalid path or font manager");
        return JNI_FALSE;
    }
    bool registered = fontMan->RegisterFont(UnicodeToLocal(filePath)) != 0;
    std::string utf8Path(UnicodeToUtf8(filePath).c_str());
    if (registered) {
        jniLog(ANDROID_LOG_INFO, "INFO", "nativeRegisterFont registered=%s", utf8Path.c_str());
        return JNI_TRUE;
    }
    jniLog(ANDROID_LOG_WARN, "WARN", "nativeRegisterFont failed path=%s", utf8Path.c_str());
    return JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_krazy_books_crengine_CrengineNative_nativeApplySettings(
        JNIEnv* env, jobject, jlong handle,
        jint fontSizePx, jint lineHeightPct,
        jint marginLeft, jint marginRight, jint marginTop, jint marginBottom,
        jstring fontFace, jint textColor, jint backgroundColor,
        jint viewMode, jboolean hyphenation, jint visiblePageCount) {
    LVDocView* view = toView(handle);
    if (!view || !view->isDocumentOpened()) {
        jniLog(ANDROID_LOG_WARN, "WARN", "nativeApplySettings invalid handle=%lld", static_cast<long long>(handle));
        return JNI_FALSE;
    }
    ensureInit();

    CRPropRef props = LVCreatePropsContainer();
    props->setInt(PROP_FONT_SIZE, fontSizePx > 0 ? fontSizePx : 20);
    props->setInt(PROP_INTERLINE_SPACE, lineHeightPct > 0 ? lineHeightPct : 120);
    props->setInt(PROP_PAGE_MARGIN_LEFT, marginLeft);
    props->setInt(PROP_PAGE_MARGIN_RIGHT, marginRight);
    props->setInt(PROP_PAGE_MARGIN_TOP, marginTop);
    props->setInt(PROP_PAGE_MARGIN_BOTTOM, marginBottom);
    props->setColor(PROP_FONT_COLOR, static_cast<lUInt32>(textColor) & 0xFFFFFFu);
    props->setColor(PROP_BACKGROUND_COLOR, static_cast<lUInt32>(backgroundColor) & 0xFFFFFFu);
    props->setInt(PROP_STATUS_LINE, 0);
    props->setInt(PROP_PAGE_VIEW_MODE, viewMode);
    props->setInt(PROP_TEXTLANG_HYPHENATION_ENABLED, hyphenation ? 1 : 0);
    if (fontFace) {
        lString32 face = jstringToUnicode(env, fontFace);
        if (!face.empty()) props->setString(PROP_FONT_FACE, UnicodeToUtf8(face).c_str());
    }
    view->overrideVisiblePageCount(visiblePageCount == 2 ? 2 : 1);
    view->propsUpdateDefaults(props);
    view->propsApply(props);
    jniLog(
        ANDROID_LOG_INFO,
        "INFO",
        "nativeApplySettings handle=%lld fontSizePx=%d lineHeightPct=%d viewMode=%d hyphenation=%d",
        static_cast<long long>(handle),
        fontSizePx,
        lineHeightPct,
        viewMode,
        hyphenation ? 1 : 0
    );
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_krazy_books_crengine_CrengineNative_nativeSetColors(
        JNIEnv*, jobject, jlong handle, jint textColor, jint backgroundColor) {
    LVDocView* view = toView(handle);
    if (!view || !view->isDocumentOpened()) {
        jniLog(ANDROID_LOG_WARN, "WARN", "nativeSetColors invalid handle=%lld", static_cast<long long>(handle));
        return;
    }
    view->setTextColor(static_cast<lUInt32>(textColor) & 0xFFFFFFu);
    view->setBackgroundColor(static_cast<lUInt32>(backgroundColor) & 0xFFFFFFu);
}

JNIEXPORT void JNICALL
Java_krazy_books_crengine_CrengineNative_nativeSetStyleSheet(
        JNIEnv* env, jobject, jlong handle, jstring css) {
    LVDocView* view = toView(handle);
    if (!view || !view->isDocumentOpened() || !css) {
        jniLog(ANDROID_LOG_WARN, "WARN", "nativeSetStyleSheet invalid state handle=%lld", static_cast<long long>(handle));
        return;
    }
    lString32 cssText = jstringToUnicode(env, css);
    view->setStyleSheet(UnicodeToUtf8(cssText));
}

JNIEXPORT void JNICALL
Java_krazy_books_crengine_CrengineNative_nativeResize(
        JNIEnv*, jobject, jlong handle, jint width, jint height) {
    LVDocView* view = toView(handle);
    if (!view) {
        jniLog(ANDROID_LOG_WARN, "WARN", "nativeResize invalid handle=%lld", static_cast<long long>(handle));
        return;
    }
    view->Resize(width > 0 ? width : 360, height > 0 ? height : 640);
}

JNIEXPORT jint JNICALL
Java_krazy_books_crengine_CrengineNative_nativeUpdateCache(
        JNIEnv*, jobject, jlong handle, jlong timeoutMs) {
    LVDocView* view = toView(handle);
    if (!view || !view->isDocumentOpened()) {
        jniLog(ANDROID_LOG_WARN, "WARN", "nativeUpdateCache invalid handle=%lld", static_cast<long long>(handle));
        return 2;
    }
    CRTimerUtil timer(timeoutMs > 0 ? timeoutMs : 10000);
    ContinuousOperationResult result = view->updateCache(timer);
    if (result == CR_DONE) return 0;
    if (result == CR_TIMEOUT) return 1;
    jniLog(ANDROID_LOG_WARN, "WARN", "nativeUpdateCache error handle=%lld", static_cast<long long>(handle));
    return 2;
}

JNIEXPORT jint JNICALL
Java_krazy_books_crengine_CrengineNative_nativePageCount(JNIEnv*, jobject, jlong handle) {
    LVDocView* view = toView(handle);
    if (!view || !view->isDocumentOpened()) return 1;
    return view->getPageCount();
}

JNIEXPORT jint JNICALL
Java_krazy_books_crengine_CrengineNative_nativeCurrentPage(JNIEnv*, jobject, jlong handle) {
    LVDocView* view = toView(handle);
    if (!view || !view->isDocumentOpened()) return 0;
    return view->getCurPage();
}

JNIEXPORT jboolean JNICALL
Java_krazy_books_crengine_CrengineNative_nativeGoToPage(
        JNIEnv*, jobject, jlong handle, jint page) {
    LVDocView* view = toView(handle);
    if (!view || !view->isDocumentOpened()) {
        jniLog(ANDROID_LOG_WARN, "WARN", "nativeGoToPage invalid handle=%lld page=%d", static_cast<long long>(handle), page);
        return JNI_FALSE;
    }
    int count = view->getPageCount();
    int target = page;
    if (target < 0) target = 0;
    if (target >= count) target = count > 0 ? count - 1 : 0;
    bool ok = view->goToPage(target);
    if (!ok) {
        jniLog(ANDROID_LOG_WARN, "WARN", "nativeGoToPage failed handle=%lld page=%d target=%d count=%d",
               static_cast<long long>(handle), page, target, count);
    }
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_krazy_books_crengine_CrengineNative_nativeRender(
        JNIEnv* env, jobject, jlong handle, jobject bitmap) {
    LVDocView* view = toView(handle);
    if (!view || !bitmap || !view->isDocumentOpened()) {
        jniLog(ANDROID_LOG_WARN, "WARN", "nativeRender invalid state handle=%lld", static_cast<long long>(handle));
        return JNI_FALSE;
    }
    LVDrawBuf* drawbuf = BitmapAccessorInterface::getInstance()->lock(env, bitmap);
    if (!drawbuf) {
        jniLog(ANDROID_LOG_ERROR, "ERROR", "nativeRender bitmap lock failed handle=%lld", static_cast<long long>(handle));
        return JNI_FALSE;
    }
    view->Draw(*drawbuf, false);
    BitmapAccessorInterface::getInstance()->unlock(env, bitmap, drawbuf);
    return JNI_TRUE;
}

JNIEXPORT jstring JNICALL
Java_krazy_books_crengine_CrengineNative_nativeGetPageText(JNIEnv* env, jobject, jlong handle) {
    LVDocView* view = toView(handle);
    if (!view || !view->isDocumentOpened()) return env->NewStringUTF("");
    lString32 text = view->getPageText(true, -1);
    return unicodeToJstring(env, text);
}

JNIEXPORT jobjectArray JNICALL
Java_krazy_books_crengine_CrengineNative_nativeGetMetadata(JNIEnv* env, jobject, jlong handle) {
    LVDocView* view = toView(handle);
    std::vector<lString32> values;
    if (!view || !view->isDocumentOpened()) {
        values.resize(5);
    } else {
        values.push_back(view->getTitle());
        values.push_back(view->getAuthors());
        values.push_back(view->getSeries());
        values.push_back(view->getLanguage());
        values.push_back(view->getDescription());
    }
    return stringsToArray(env, values);
}

JNIEXPORT jobjectArray JNICALL
Java_krazy_books_crengine_CrengineNative_nativeGetTocTitles(JNIEnv* env, jobject, jlong handle) {
    LVDocView* view = toView(handle);
    std::vector<lString32> titles;
    std::vector<int> pages;
    std::vector<int> levels;
    if (view && view->isDocumentOpened()) {
        LVTocItem* toc = view->getToc();
        if (toc) {
            view->updatePageNumbers(toc);
            collectToc(toc, titles, pages, levels, 0);
        }
    }
    return stringsToArray(env, titles);
}

JNIEXPORT jintArray JNICALL
Java_krazy_books_crengine_CrengineNative_nativeGetTocPages(JNIEnv* env, jobject, jlong handle) {
    LVDocView* view = toView(handle);
    std::vector<lString32> titles;
    std::vector<int> pages;
    std::vector<int> levels;
    if (view && view->isDocumentOpened()) {
        LVTocItem* toc = view->getToc();
        if (toc) {
            view->updatePageNumbers(toc);
            collectToc(toc, titles, pages, levels, 0);
        }
    }
    return intsToArray(env, pages);
}

JNIEXPORT jintArray JNICALL
Java_krazy_books_crengine_CrengineNative_nativeGetTocLevels(JNIEnv* env, jobject, jlong handle) {
    LVDocView* view = toView(handle);
    std::vector<lString32> titles;
    std::vector<int> pages;
    std::vector<int> levels;
    if (view && view->isDocumentOpened()) {
        LVTocItem* toc = view->getToc();
        if (toc) {
            view->updatePageNumbers(toc);
            collectToc(toc, titles, pages, levels, 0);
        }
    }
    return intsToArray(env, levels);
}

JNIEXPORT jstring JNICALL
Java_krazy_books_crengine_CrengineNative_nativeGetLink(
        JNIEnv* env, jobject, jlong handle, jint x, jint y) {
    LVDocView* view = toView(handle);
    if (!view || !view->isDocumentOpened()) return env->NewStringUTF("");
    ldomXPointer pointer = view->getNodeByPoint(lvPoint(x, y));
    if (pointer.isNull()) return env->NewStringUTF("");
    return unicodeToJstring(env, pointer.getHRef());
}

JNIEXPORT jboolean JNICALL
Java_krazy_books_crengine_CrengineNative_nativeFollowLink(
        JNIEnv* env, jobject, jlong handle, jstring href) {
    LVDocView* view = toView(handle);
    if (!view || !view->isDocumentOpened() || !href) return JNI_FALSE;
    lString32 link = jstringToUnicode(env, href);
    if (link.empty()) return JNI_FALSE;
    bool ok = view->goLink(link);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_krazy_books_crengine_CrengineNative_nativeGetPosPercent(JNIEnv*, jobject, jlong handle) {
    LVDocView* view = toView(handle);
    if (!view || !view->isDocumentOpened()) return 0;
    return view->getPosPercent();
}

JNIEXPORT jstring JNICALL
Java_krazy_books_crengine_CrengineNative_nativeGetMemoryInfo(JNIEnv* env, jobject, jlong handle) {
    LVDocView* view = toView(handle);
    if (!view) return env->NewStringUTF("{\"error\":\"invalid_handle\"}");
    ldomDocument* doc = view->getDocument();
    if (!doc) return env->NewStringUTF("{\"error\":\"no_document\"}");
    char buf[256];
    snprintf(buf, sizeof(buf),
        "{\"page_count\":%d,\"current_page\":%d,\"doc_format\":%d,\"render_hash\":%u}",
        view->getPageCount(), view->getCurPage(), (int)view->getDocFormat(), view->getDocumentRenderingHash());
    return env->NewStringUTF(buf);
}

JNIEXPORT void JNICALL
Java_krazy_books_crengine_CrengineNative_nativeClearImageCache(JNIEnv*, jobject, jlong handle) {
    LVDocView* view = toView(handle);
    if (!view) return;
    view->clearImageCache();
}

JNIEXPORT void JNICALL
Java_krazy_books_crengine_CrengineNative_nativeSetBackgroundImage(
        JNIEnv* env, jobject, jlong handle, jstring path) {
    LVDocView* view = toView(handle);
    if (!view) return;
    if (!path) {
        view->setBackgroundImage(LVImageSourceRef(), true);
        return;
    }
    lString32 filePath = jstringToUnicode(env, path);
    if (filePath.empty()) {
        view->setBackgroundImage(LVImageSourceRef(), true);
        return;
    }
    LVImageSourceRef img = LVCreateFileCopyImageSource(filePath);
    if (img.isNull()) {
        jniLog(ANDROID_LOG_WARN, "WARN", "nativeSetBackgroundImage could not load path");
    }
    view->setBackgroundImage(img, true);
}

}  // extern "C"
