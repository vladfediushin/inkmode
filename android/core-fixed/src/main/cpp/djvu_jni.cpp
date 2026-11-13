// The DjVu engine for the reader: a thin JNI layer over DjVuLibre's ddjvuapi.
// Every call comes from one Kotlin object that holds a lock, so nothing here is called twice at once.

#include <jni.h>
#include <android/bitmap.h>
#include <string>
#include <vector>
#include "ddjvuapi.h"
#include "miniexp.h"

namespace {

struct Doc {
    ddjvu_context_t *context;
    ddjvu_document_t *document;
};

/** Handles what DjVuLibre has to say; with [wait], first waits for it to say something. */
void drain(ddjvu_context_t *context, bool wait) {
    if (wait) ddjvu_message_wait(context);
    while (ddjvu_message_peek(context)) ddjvu_message_pop(context);
}

Doc *doc(jlong handle) { return reinterpret_cast<Doc *>(handle); }

/** Waits for a value DjVuLibre computes lazily, such as the outline or a page's text. */
miniexp_t await(ddjvu_context_t *context, miniexp_t (*get)(void *), void *arg) {
    miniexp_t r;
    while ((r = get(arg)) == miniexp_dummy) drain(context, true);
    return r;
}

struct TextArg { ddjvu_document_t *document; int page; };

miniexp_t getOutline(void *arg) { return ddjvu_document_get_outline(static_cast<ddjvu_document_t *>(arg)); }

miniexp_t getText(void *arg) {
    auto *a = static_cast<TextArg *>(arg);
    return ddjvu_document_get_pagetext(a->document, a->page, "line");
}

/** All the strings under [e], with spaces between them. */
void collectText(miniexp_t e, std::string &out) {
    if (miniexp_stringp(e)) {
        if (!out.empty() && out.back() != ' ') out += ' ';
        out += miniexp_to_str(e);
        return;
    }
    while (miniexp_consp(e)) {
        collectText(miniexp_car(e), out);
        e = miniexp_cdr(e);
    }
}

/** Lines of the text layer: their top (in page pixels from the bottom) and text, found anywhere in [e]. */
void collectLines(miniexp_t e, std::vector<std::pair<int, std::string>> &out) {
    if (!miniexp_consp(e)) return;
    miniexp_t head = miniexp_car(e);
    if (miniexp_symbolp(head) && std::string(miniexp_to_name(head)) == "line") {
        int y1 = miniexp_to_int(miniexp_nth(4, e));
        std::string text;
        collectText(miniexp_cddr(miniexp_cdddr(e)), text);
        if (!text.empty()) out.emplace_back(y1, text);
        return;
    }
    // Skip the kind and the four coordinates of a zone; walk its children.
    miniexp_t rest = miniexp_symbolp(head) ? miniexp_cdr(miniexp_cdddr(miniexp_cdr(e))) : e;
    while (miniexp_consp(rest)) {
        collectLines(miniexp_car(rest), out);
        rest = miniexp_cdr(rest);
    }
}

void collectOutline(ddjvu_document_t *document, miniexp_t list, int level, std::vector<std::string> &out) {
    while (miniexp_consp(list)) {
        miniexp_t item = miniexp_car(list);
        list = miniexp_cdr(list);
        if (!miniexp_consp(item)) continue;
        miniexp_t title = miniexp_car(item);
        miniexp_t url = miniexp_cadr(item);
        if (miniexp_stringp(title) && miniexp_stringp(url)) {
            const char *link = miniexp_to_str(url);
            int page = -1;
            if (link[0] == '#') page = ddjvu_document_search_pageno(document, link + 1);
            if (page >= 0) {
                out.push_back(std::to_string(level));
                out.push_back(std::to_string(page));
                out.push_back(miniexp_to_str(title));
            }
        }
        collectOutline(document, miniexp_cddr(item), level + 1, out);
    }
}

jobjectArray strings(JNIEnv *env, const std::vector<std::string> &values) {
    jobjectArray array = env->NewObjectArray(static_cast<jsize>(values.size()), env->FindClass("java/lang/String"), nullptr);
    for (size_t i = 0; i < values.size(); i++) {
        jstring s = env->NewStringUTF(values[i].c_str());
        env->SetObjectArrayElement(array, static_cast<jsize>(i), s);
        env->DeleteLocalRef(s);
    }
    return array;
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_app_inkmode_fixed_DjvuNative_open(JNIEnv *env, jclass, jstring path) {
    ddjvu_context_t *context = ddjvu_context_create("inkmode");
    if (!context) return 0;
    // A small cache: the reader keeps its own drawn screens.
    ddjvu_cache_set_size(context, 16 * 1024 * 1024);
    const char *p = env->GetStringUTFChars(path, nullptr);
    ddjvu_document_t *document = ddjvu_document_create_by_filename_utf8(context, p, TRUE);
    env->ReleaseStringUTFChars(path, p);
    if (!document) {
        ddjvu_context_release(context);
        return 0;
    }
    while (!ddjvu_document_decoding_done(document)) drain(context, true);
    if (ddjvu_document_decoding_error(document)) {
        ddjvu_document_release(document);
        ddjvu_context_release(context);
        return 0;
    }
    return reinterpret_cast<jlong>(new Doc{context, document});
}

JNIEXPORT void JNICALL Java_app_inkmode_fixed_DjvuNative_close(JNIEnv *, jclass, jlong handle) {
    Doc *d = doc(handle);
    ddjvu_document_release(d->document);
    ddjvu_context_release(d->context);
    delete d;
}

JNIEXPORT jint JNICALL Java_app_inkmode_fixed_DjvuNative_pageCount(JNIEnv *, jclass, jlong handle) {
    return ddjvu_document_get_pagenum(doc(handle)->document);
}

/** Width and height in pixels, resolution in dots per inch; null when the page cannot be read. */
JNIEXPORT jintArray JNICALL Java_app_inkmode_fixed_DjvuNative_pageInfo(JNIEnv *env, jclass, jlong handle, jint page) {
    Doc *d = doc(handle);
    ddjvu_pageinfo_t info;
    ddjvu_status_t status;
    while ((status = ddjvu_document_get_pageinfo(d->document, page, &info)) < DDJVU_JOB_OK) drain(d->context, true);
    if (status != DDJVU_JOB_OK) return nullptr;
    jint values[3] = {info.width, info.height, info.dpi > 0 ? info.dpi : 300};
    jintArray out = env->NewIntArray(3);
    env->SetIntArrayRegion(out, 0, 3, values);
    return out;
}

JNIEXPORT jlong JNICALL Java_app_inkmode_fixed_DjvuNative_openPage(JNIEnv *, jclass, jlong handle, jint index) {
    Doc *d = doc(handle);
    ddjvu_page_t *page = ddjvu_page_create_by_pageno(d->document, index);
    if (!page) return 0;
    while (!ddjvu_page_decoding_done(page)) drain(d->context, true);
    if (ddjvu_page_decoding_error(page)) {
        ddjvu_page_release(page);
        return 0;
    }
    return reinterpret_cast<jlong>(page);
}

JNIEXPORT void JNICALL Java_app_inkmode_fixed_DjvuNative_closePage(JNIEnv *, jclass, jlong page) {
    ddjvu_page_release(reinterpret_cast<ddjvu_page_t *>(page));
}

/**
 * Draws the part (x, y, w, h) of the page scaled to pageW × pageH pixels into the bitmap at
 * (dstX, dstY). The caller keeps the part inside the bitmap.
 */
JNIEXPORT jboolean JNICALL Java_app_inkmode_fixed_DjvuNative_render(
    JNIEnv *env, jclass, jlong pageHandle, jobject bitmap,
    jint pageW, jint pageH, jint x, jint y, jint w, jint h, jint dstX, jint dstY) {
    auto *page = reinterpret_cast<ddjvu_page_t *>(pageHandle);
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return JNI_FALSE;
    if (w <= 0 || h <= 0 || dstX < 0 || dstY < 0 || dstX + w > (jint) info.width || dstY + h > (jint) info.height) return JNI_FALSE;
    void *pixels;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    // RGBA in memory, alpha forced opaque by the xor value.
    unsigned int masks[4] = {0x000000ff, 0x0000ff00, 0x00ff0000, 0xff000000};
    ddjvu_format_t *format = ddjvu_format_create(DDJVU_FORMAT_RGBMASK32, 4, masks);
    ddjvu_format_set_row_order(format, 1);
    ddjvu_format_set_y_direction(format, 1);
    ddjvu_rect_t pageRect = {0, 0, static_cast<unsigned int>(pageW), static_cast<unsigned int>(pageH)};
    ddjvu_rect_t renderRect = {x, y, static_cast<unsigned int>(w), static_cast<unsigned int>(h)};
    char *start = static_cast<char *>(pixels) + dstY * info.stride + dstX * 4;
    int ok = ddjvu_page_render(page, DDJVU_RENDER_COLOR, &pageRect, &renderRect, format, info.stride, start);
    if (!ok) {
        // Nothing to draw (an empty page): white.
        for (int row = 0; row < h; row++) {
            auto *line = reinterpret_cast<uint32_t *>(start + row * info.stride);
            for (int col = 0; col < w; col++) line[col] = 0xffffffff;
        }
    }
    ddjvu_format_release(format);
    AndroidBitmap_unlockPixels(env, bitmap);
    return JNI_TRUE;
}

/** The outline flattened: level, page index, title, level, page index, title, … */
JNIEXPORT jobjectArray JNICALL Java_app_inkmode_fixed_DjvuNative_outline(JNIEnv *env, jclass, jlong handle) {
    Doc *d = doc(handle);
    std::vector<std::string> out;
    miniexp_t outline = await(d->context, getOutline, d->document);
    if (miniexp_consp(outline) && miniexp_car(outline) == miniexp_symbol("bookmarks")) {
        collectOutline(d->document, miniexp_cdr(outline), 0, out);
    }
    ddjvu_miniexp_release(d->document, outline);
    return strings(env, out);
}

/** The text layer by lines: the top of each, in pixels from the bottom of the page, then its text. */
JNIEXPORT jobjectArray JNICALL Java_app_inkmode_fixed_DjvuNative_lines(JNIEnv *env, jclass, jlong handle, jint page) {
    Doc *d = doc(handle);
    TextArg arg{d->document, page};
    miniexp_t text = await(d->context, getText, &arg);
    std::vector<std::pair<int, std::string>> lines;
    collectLines(text, lines);
    ddjvu_miniexp_release(d->document, text);
    std::vector<std::string> out;
    for (auto &line : lines) {
        out.push_back(std::to_string(line.first));
        out.push_back(line.second);
    }
    return strings(env, out);
}

}  // extern "C"
