/*
 * rd_host.c - RecompDroid native host.
 *
 * Loads one game module (librd_<id>.so) with dlopen, runs it on a dedicated
 * render thread with an EGL/GLES3 context, paces frames at the module's
 * refresh rate, feeds input from the Java side and pulls audio via AAudio.
 */
#include <jni.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <aaudio/AAudio.h>
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <fcntl.h>
#include <signal.h>
#include <ucontext.h>

#include "rd_module.h"

#ifndef RD_VERSION
#define RD_VERSION "0.0.0"
#endif

#define TAG "RecompDroid"
static void host_msg(int level, const char *tag, const char *fmt, va_list ap);
static void host_logf(int level, const char *fmt, ...)
{
    va_list ap;
    va_start(ap, fmt);
    host_msg(level, TAG, fmt, ap);
    va_end(ap);
}
#define LOGI(...) host_logf(ANDROID_LOG_INFO, __VA_ARGS__)
#define LOGE(...) host_logf(ANDROID_LOG_ERROR, __VA_ARGS__)

typedef struct {
    /* module */
    void            *lib;
    const rd_module *mod;
    rd_host_api      api;
    char             lib_path[512];
    char             data_dir[512];
    char             game_path[512];
    char             log_tag[64];
    char             report_dir[512];
    char            *settings;

    /* thread / state */
    pthread_t        thread;
    int              thread_started;
    atomic_int       running;
    atomic_int       paused;
    atomic_int       init_result;   /* 1 = pending, 0 = ok, -1 = failed */

    /* window handover (main thread <-> render thread) */
    pthread_mutex_t  wlock;
    pthread_cond_t   wcond;
    ANativeWindow   *pending_window;
    int              window_changed;
    ANativeWindow   *window;

    /* input */
    pthread_mutex_t  ilock;
    rd_input         input;

    /* audio */
    AAudioStream    *audio;
    atomic_int       audio_lost;     /* the output device went away (headset plugged / unplugged): reopen */

    /* EGL / GL */
    EGLDisplay       dpy;
    EGLConfig        cfg;
    EGLContext       ctx;
    EGLSurface       pbuf;
    EGLSurface       surf;
    int              win_w, win_h;
    int              vp_x, vp_y, vp_w, vp_h;
    GLuint           prog, tex, vao;
    int              tex_w, tex_h;
    int              has_frame;
} host_state;

static host_state g = {
    .wlock = PTHREAD_MUTEX_INITIALIZER,
    .wcond = PTHREAD_COND_INITIALIZER,
    .ilock = PTHREAD_MUTEX_INITIALIZER,
};

/* ------------------------------------------------------------------ utils */

static double now_s(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (double)ts.tv_sec + (double)ts.tv_nsec * 1e-9;
}

/* Log: logcat + a ring of recent lines (shown by the app when a game fails) + <report_dir>/log.txt
 * (readable over USB at Android/data/org.recompdroid.app/files/). */
#define LOGBUF 16384
static char            g_logbuf[LOGBUF];
static size_t          g_loglen;
static pthread_mutex_t g_loglock = PTHREAD_MUTEX_INITIALIZER;
static int             g_logfd = -1;

static void host_msg(int level, const char *tag, const char *fmt, va_list ap)
{
    char line[1024];
    va_list ap2;
    va_copy(ap2, ap);
    __android_log_vprint(level, tag, fmt, ap);
    int n = vsnprintf(line, sizeof line - 2, fmt, ap2);
    va_end(ap2);
    if (n < 0) return;
    if (n > (int)sizeof line - 2) n = (int)sizeof line - 2;
    if (n == 0 || line[n - 1] != '\n') line[n++] = '\n';
    line[n] = 0;
    pthread_mutex_lock(&g_loglock);
    if (g_loglen + (size_t)n >= LOGBUF) {                /* drop the oldest half */
        size_t keep = g_loglen / 2;
        memmove(g_logbuf, g_logbuf + g_loglen - keep, keep);
        g_loglen = keep;
    }
    memcpy(g_logbuf + g_loglen, line, (size_t)n);
    g_loglen += (size_t)n;
    g_logbuf[g_loglen] = 0;
    if (g_logfd >= 0) write(g_logfd, line, (size_t)n);
    pthread_mutex_unlock(&g_loglock);
}

static void host_log(int level, const char *fmt, ...)
{
    va_list ap;
    va_start(ap, fmt);
    host_msg(level, g.log_tag, fmt, ap);
    va_end(ap);
}

/* Crash report: on a fatal signal, <report_dir>/crash.txt gets the signal, the faulting address, the code address
 * (library + offset) and the recent log; the app shows it at its next start. */
static const int CRASH_SIGS[] = { SIGSEGV, SIGBUS, SIGILL, SIGFPE, SIGABRT, SIGTRAP };
static struct sigaction g_old_sa[sizeof CRASH_SIGS / sizeof CRASH_SIGS[0]];

static void wr(int fd, const char *s) { write(fd, s, strlen(s)); }
static void wr_hex(int fd, uintptr_t v)
{
    char b[19] = "0x";
    for (int i = 0; i < 16; i++) b[2 + i] = "0123456789abcdef"[(v >> (60 - 4 * i)) & 15];
    b[18] = 0;
    wr(fd, b);
}

static void crash_handler(int sig, siginfo_t *si, void *uc_)
{
    char path[600];
    snprintf(path, sizeof path, "%s/crash.txt", g.report_dir);
    int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd >= 0) {
        uintptr_t pc = 0, lr = 0;
#if defined(__aarch64__)
        ucontext_t *uc = (ucontext_t *)uc_;
        pc = (uintptr_t)uc->uc_mcontext.pc;
        lr = (uintptr_t)uc->uc_mcontext.regs[30];
#else
        (void)uc_;
#endif
        wr(fd, "RecompDroid " RD_VERSION " - crash in ");
        wr(fd, g.mod && g.mod->info ? g.mod->info->name : "?");
        wr(fd, g.mod && g.mod->info ? " " : "");
        wr(fd, g.mod && g.mod->info ? g.mod->info->version : "");
        wr(fd, "\nsignal ");
        char n[16]; snprintf(n, sizeof n, "%d", sig); wr(fd, n);
        wr(fd, " code "); snprintf(n, sizeof n, "%d", si ? si->si_code : 0); wr(fd, n);
        wr(fd, ", fault address "); wr_hex(fd, si ? (uintptr_t)si->si_addr : 0);
        uintptr_t addrs[2] = { pc, lr };
        const char *names[2] = { "\npc ", "\nlr " };
        for (int k = 0; k < 2; k++) {
            wr(fd, names[k]); wr_hex(fd, addrs[k]);
            Dl_info di;
            if (addrs[k] && dladdr((void *)addrs[k], &di) && di.dli_fname) {
                const char *f = strrchr(di.dli_fname, '/');
                wr(fd, " = "); wr(fd, f ? f + 1 : di.dli_fname); wr(fd, " + ");
                wr_hex(fd, addrs[k] - (uintptr_t)di.dli_fbase);
                if (di.dli_sname) { wr(fd, " ("); wr(fd, di.dli_sname); wr(fd, ")"); }
            }
        }
        wr(fd, "\n\n-- recent log --\n");
        write(fd, g_logbuf, g_loglen);                  /* no lock: the process is dying */
        close(fd);
    }
    /* chain to the previous handler (debuggerd: tombstone + logcat backtrace) */
    for (size_t i = 0; i < sizeof CRASH_SIGS / sizeof CRASH_SIGS[0]; i++)
        if (CRASH_SIGS[i] == sig) sigaction(sig, &g_old_sa[i], NULL);
    raise(sig);
}

static void install_crash_handler(void)
{
    static int done;
    if (done) return;
    done = 1;
    struct sigaction sa;
    memset(&sa, 0, sizeof sa);
    sa.sa_sigaction = crash_handler;
    sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
    sigemptyset(&sa.sa_mask);
    for (size_t i = 0; i < sizeof CRASH_SIGS / sizeof CRASH_SIGS[0]; i++)
        sigaction(CRASH_SIGS[i], &sa, &g_old_sa[i]);
}

/* ------------------------------------------------------------------ GL */

static const char *VS =
    "#version 300 es\n"
    "out vec2 uv;\n"
    "void main(){\n"
    "  vec2 p = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));\n"
    "  uv = vec2(p.x, 1.0 - p.y);\n"
    "  gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);\n"
    "}\n";

static const char *FS =
    "#version 300 es\n"
    "precision mediump float;\n"
    "in vec2 uv;\n"
    "uniform sampler2D tex;\n"
    "out vec4 color;\n"
    "void main(){ color = vec4(texture(tex, uv).rgb, 1.0); }\n";

static GLuint compile(GLenum type, const char *src)
{
    GLuint s = glCreateShader(type);
    glShaderSource(s, 1, &src, NULL);
    glCompileShader(s);
    GLint ok = 0;
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char buf[512];
        glGetShaderInfoLog(s, sizeof buf, NULL, buf);
        LOGE("shader: %s", buf);
    }
    return s;
}

static void gl_setup(void)
{
    GLuint vs = compile(GL_VERTEX_SHADER, VS), fs = compile(GL_FRAGMENT_SHADER, FS);
    g.prog = glCreateProgram();
    glAttachShader(g.prog, vs);
    glAttachShader(g.prog, fs);
    glLinkProgram(g.prog);
    glDeleteShader(vs);
    glDeleteShader(fs);
    glGenVertexArrays(1, &g.vao);
    glGenTextures(1, &g.tex);
    glBindTexture(GL_TEXTURE_2D, g.tex);
    /* Nearest for now; the arcade screen filter (kit CRT) will replace this pass. */
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    g.tex_w = g.tex_h = 0;
}

static void gl_teardown(void)
{
    if (g.tex) glDeleteTextures(1, &g.tex);
    if (g.vao) glDeleteVertexArrays(1, &g.vao);
    if (g.prog) glDeleteProgram(g.prog);
    g.tex = g.vao = g.prog = 0;
}

static void host_present_rgba(const void *pixels, int w, int h, int stride_bytes)
{
    glBindTexture(GL_TEXTURE_2D, g.tex);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
    glPixelStorei(GL_UNPACK_ROW_LENGTH, stride_bytes / 4);
    if (w != g.tex_w || h != g.tex_h) {
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
        g.tex_w = w;
        g.tex_h = h;
    } else {
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
    }
    glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
    g.has_frame = 1;
}

static void compute_viewport(void)
{
    if ((g.mod->info->flags & (RD_FLAG_GL | RD_FLAG_FILL)) == (RD_FLAG_GL | RD_FLAG_FILL)) {   /* module lays out itself */
        g.vp_x = g.vp_y = 0; g.vp_w = g.win_w; g.vp_h = g.win_h;
        return;
    }
    float aspect = g.mod->info->aspect > 0.f ? g.mod->info->aspect : 4.f / 3.f;
    int w = g.win_w, h = (int)((float)g.win_w / aspect);
    if (h > g.win_h) {
        h = g.win_h;
        w = (int)((float)g.win_h * aspect);
    }
    g.vp_w = w;
    g.vp_h = h;
    g.vp_x = (g.win_w - w) / 2;
    g.vp_y = (g.win_h - h) / 2;
}

/* ------------------------------------------------------------------ EGL */

static int egl_init(void)
{
    g.dpy = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (!eglInitialize(g.dpy, NULL, NULL)) return -1;
    const EGLint attrs[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
        EGL_SURFACE_TYPE, EGL_WINDOW_BIT | EGL_PBUFFER_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8,
        EGL_DEPTH_SIZE, 24, EGL_STENCIL_SIZE, 8,
        EGL_NONE
    };
    EGLint n = 0;
    if (!eglChooseConfig(g.dpy, attrs, &g.cfg, 1, &n) || n < 1) return -2;
    const EGLint cattrs[] = { EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE };
    g.ctx = eglCreateContext(g.dpy, g.cfg, EGL_NO_CONTEXT, cattrs);
    if (g.ctx == EGL_NO_CONTEXT) return -3;
    /* 1x1 pbuffer so the context can be current before a window exists. */
    const EGLint pattrs[] = { EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE };
    g.pbuf = eglCreatePbufferSurface(g.dpy, g.cfg, pattrs);
    if (!eglMakeCurrent(g.dpy, g.pbuf, g.pbuf, g.ctx)) return -4;
    g.surf = EGL_NO_SURFACE;
    return 0;
}

static void egl_drop_window(void)
{
    eglMakeCurrent(g.dpy, g.pbuf, g.pbuf, g.ctx);
    if (g.surf != EGL_NO_SURFACE) eglDestroySurface(g.dpy, g.surf);
    g.surf = EGL_NO_SURFACE;
    if (g.window) ANativeWindow_release(g.window);
    g.window = NULL;
}

static void egl_take_window(ANativeWindow *w)
{
    g.window = w;
    g.surf = eglCreateWindowSurface(g.dpy, g.cfg, w, NULL);
    if (g.surf == EGL_NO_SURFACE) {
        LOGE("eglCreateWindowSurface failed: 0x%x", eglGetError());
        return;
    }
    eglMakeCurrent(g.dpy, g.surf, g.surf, g.ctx);
    eglSwapInterval(g.dpy, 1);
    {   /* ask the display for the module's refresh rate (Android 11+): e.g. 57.524 Hz on a 60/120 Hz panel picks the
           closest mode, so frames are not shown alternately for 1 and 2 refreshes */
        typedef int32_t (*pfn_rate)(ANativeWindow *, float, int8_t);
        static pfn_rate set_rate; static int looked;
        if (!looked) { void *lib = dlopen("libandroid.so", RTLD_NOW); set_rate = lib ? (pfn_rate)dlsym(lib, "ANativeWindow_setFrameRate") : NULL; looked = 1; }
        float hz = g.mod && g.mod->info->refresh_hz > 1.f ? g.mod->info->refresh_hz : 60.f;
        if (set_rate) LOGI("frame rate %.3f Hz requested (%d)", hz, set_rate(w, hz, 1 /* FIXED_SOURCE */));
    }
    eglQuerySurface(g.dpy, g.surf, EGL_WIDTH, &g.win_w);
    eglQuerySurface(g.dpy, g.surf, EGL_HEIGHT, &g.win_h);
    compute_viewport();
    LOGI("surface %dx%d, viewport %dx%d+%d+%d", g.win_w, g.win_h, g.vp_w, g.vp_h, g.vp_x, g.vp_y);
}

static void egl_shutdown(void)
{
    egl_drop_window();
    eglMakeCurrent(g.dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    if (g.pbuf != EGL_NO_SURFACE) eglDestroySurface(g.dpy, g.pbuf);
    if (g.ctx != EGL_NO_CONTEXT) eglDestroyContext(g.dpy, g.ctx);
    eglTerminate(g.dpy);
    g.pbuf = EGL_NO_SURFACE;
    g.ctx = EGL_NO_CONTEXT;
    g.dpy = EGL_NO_DISPLAY;
}

/* ------------------------------------------------------------------ audio */

static aaudio_data_callback_result_t audio_cb(AAudioStream *s, void *user, void *data, int32_t frames)
{
    (void)s; (void)user;
    if (atomic_load(&g.paused) || !g.mod || !g.mod->audio)
        memset(data, 0, (size_t)frames * 2 * sizeof(int16_t));
    else
        g.mod->audio((int16_t *)data, frames);
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

/* AAudio calls this on its own thread; the stream cannot be closed from here, the render thread reopens it. */
static void audio_error_cb(AAudioStream *s, void *user, aaudio_result_t err)
{
    (void)s; (void)user;
    if (err == AAUDIO_ERROR_DISCONNECTED) atomic_store(&g.audio_lost, 1);
}

static void audio_start(void)
{
    int rate = g.mod->info->audio_rate;
    if (rate <= 0 || !g.mod->audio) return;
    AAudioStreamBuilder *b = NULL;
    if (AAudio_createStreamBuilder(&b) != AAUDIO_OK) return;
    AAudioStreamBuilder_setFormat(b, AAUDIO_FORMAT_PCM_I16);
    AAudioStreamBuilder_setChannelCount(b, 2);
    AAudioStreamBuilder_setSampleRate(b, rate);
    AAudioStreamBuilder_setPerformanceMode(b, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setDataCallback(b, audio_cb, NULL);
    AAudioStreamBuilder_setErrorCallback(b, audio_error_cb, NULL);
    atomic_store(&g.audio_lost, 0);
    if (AAudioStreamBuilder_openStream(b, &g.audio) == AAUDIO_OK) {
        /* a few bursts of headroom: game modules mix heavy sound boards in the callback */
        int32_t burst = AAudioStream_getFramesPerBurst(g.audio);
        if (burst > 0) AAudioStream_setBufferSizeInFrames(g.audio, burst * 4);
        AAudioStream_requestStart(g.audio);
        LOGI("audio %d Hz started", AAudioStream_getSampleRate(g.audio));
    } else {
        g.audio = NULL;
        LOGE("audio open failed");
    }
    AAudioStreamBuilder_delete(b);
}

static void audio_stop(void)
{
    if (!g.audio) return;
    AAudioStream_requestStop(g.audio);
    AAudioStream_close(g.audio);
    g.audio = NULL;
}

/* ------------------------------------------------------------------ render thread */

static void handle_window_change(void)
{
    pthread_mutex_lock(&g.wlock);
    /* Wait here while we have no window (app in background), unless stopping. */
    while (!g.window_changed && !g.window && atomic_load(&g.running))
        pthread_cond_wait(&g.wcond, &g.wlock);
    if (g.window_changed) {
        egl_drop_window();
        if (g.pending_window) egl_take_window(g.pending_window);
        g.pending_window = NULL;
        g.window_changed = 0;
        pthread_cond_broadcast(&g.wcond);
    }
    pthread_mutex_unlock(&g.wlock);
}

static void *render_main(void *arg)
{
    (void)arg;
    int err = egl_init();
    if (err) {
        LOGE("EGL init failed (%d)", err);
        atomic_store(&g.init_result, -1);
        return NULL;
    }
    gl_setup();

    if (g.mod->init(&g.api) != 0) {
        LOGE("module init failed");
        gl_teardown();
        egl_shutdown();
        atomic_store(&g.init_result, -1);
        return NULL;
    }
    atomic_store(&g.init_result, 0);
    audio_start();

    const int gl_module = (g.mod->info->flags & RD_FLAG_GL) != 0;
    const double step = 1.0 / (g.mod->info->refresh_hz > 1.f ? g.mod->info->refresh_hz : 60.0);
    double acc = 0.0, last = now_s();
    int was_paused = 0;

    while (atomic_load(&g.running)) {
        handle_window_change();
        if (!atomic_load(&g.running)) break;
        if (atomic_load(&g.audio_lost)) {                 /* new output device: same stream settings on it */
            LOGI("audio device changed: reopening");
            audio_stop();
            audio_start();
        }

        int paused = atomic_load(&g.paused);
        if (paused != was_paused) {
            if (g.mod->pause) g.mod->pause(paused);
            was_paused = paused;
        }
        if (paused || g.surf == EGL_NO_SURFACE) {
            usleep(16000);
            last = now_s();
            continue;
        }

        double t = now_s();
        acc += t - last;
        last = t;
        if (acc > 0.25) acc = step; /* skip ahead after a stall instead of fast-forwarding */

        int ran = 0;
        while (acc >= step) {
            rd_input in;
            pthread_mutex_lock(&g.ilock);
            in = g.input;
            pthread_mutex_unlock(&g.ilock);
            if (gl_module) glViewport(g.vp_x, g.vp_y, g.vp_w, g.vp_h);
            g.mod->frame(&in);
            acc -= step;
            ran = 1;
        }

        if (!gl_module) {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glViewport(0, 0, g.win_w, g.win_h);
            glClearColor(0.f, 0.f, 0.f, 1.f);
            glClear(GL_COLOR_BUFFER_BIT);
            if (g.has_frame) {
                glViewport(g.vp_x, g.vp_y, g.vp_w, g.vp_h);
                glUseProgram(g.prog);
                glActiveTexture(GL_TEXTURE0);
                glBindTexture(GL_TEXTURE_2D, g.tex);
                glBindVertexArray(g.vao);
                glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
            }
            eglSwapBuffers(g.dpy, g.surf);
        } else if (ran) {
            eglSwapBuffers(g.dpy, g.surf);
        } else {
            usleep(1000);
        }
    }

    audio_stop();
    g.mod->shutdown();
    gl_teardown();
    pthread_mutex_lock(&g.wlock);
    egl_shutdown();
    if (g.pending_window) ANativeWindow_release(g.pending_window);
    g.pending_window = NULL;
    g.window_changed = 0;
    pthread_cond_broadcast(&g.wcond);
    pthread_mutex_unlock(&g.wlock);
    return NULL;
}

/* ------------------------------------------------------------------ module loading */

static const rd_module *load_module(const char *path, void **out_lib)
{
    void *lib = dlopen(path, RTLD_NOW | RTLD_LOCAL);
    if (!lib) {
        LOGE("dlopen %s: %s", path, dlerror());
        return NULL;
    }
    rd_get_module_fn fn = (rd_get_module_fn)dlsym(lib, RD_ENTRY_SYMBOL);
    const rd_module *m = fn ? fn() : NULL;
    if (!m || !m->info || m->info->abi != RD_ABI_VERSION || !m->init || !m->frame || !m->shutdown) {
        LOGE("%s: not a valid RecompDroid module (ABI %u expected)", path, RD_ABI_VERSION);
        dlclose(lib);
        return NULL;
    }
    *out_lib = lib;
    return m;
}

/* ------------------------------------------------------------------ JNI */

#define JNI(name) Java_org_recompdroid_app_NativeHost_##name

static void copy_jstr(JNIEnv *env, jstring s, char *dst, size_t n)
{
    dst[0] = 0;
    if (!s) return;
    const char *c = (*env)->GetStringUTFChars(env, s, NULL);
    snprintf(dst, n, "%s", c);
    (*env)->ReleaseStringUTFChars(env, s, c);
}

JNIEXPORT jstring JNICALL JNI(hostVersion)(JNIEnv *env, jclass cls)
{
    (void)cls;
    return (*env)->NewStringUTF(env, RD_VERSION);
}

/* Returns {id, name, system, version, imageHint or "", aspect, nativeW, nativeH, settings spec or "", flags} or null. */
JNIEXPORT jobjectArray JNICALL JNI(probe)(JNIEnv *env, jclass cls, jstring jpath)
{
    (void)cls;
    char path[512], buf[32];
    copy_jstr(env, jpath, path, sizeof path);
    void *lib = NULL;
    const rd_module *m = load_module(path, &lib);
    if (!m) return NULL;
    const rd_module_info *i = m->info;
    jobjectArray arr = (*env)->NewObjectArray(env, 10, (*env)->FindClass(env, "java/lang/String"), NULL);
    const char *fields[5] = { i->id, i->name, i->system, i->version, i->image_hint ? i->image_hint : "" };
    for (int k = 0; k < 5; k++)
        (*env)->SetObjectArrayElement(env, arr, k, (*env)->NewStringUTF(env, fields[k] ? fields[k] : ""));
    snprintf(buf, sizeof buf, "%f", (double)i->aspect);
    (*env)->SetObjectArrayElement(env, arr, 5, (*env)->NewStringUTF(env, buf));
    snprintf(buf, sizeof buf, "%d", i->native_w);
    (*env)->SetObjectArrayElement(env, arr, 6, (*env)->NewStringUTF(env, buf));
    snprintf(buf, sizeof buf, "%d", i->native_h);
    (*env)->SetObjectArrayElement(env, arr, 7, (*env)->NewStringUTF(env, buf));
    (*env)->SetObjectArrayElement(env, arr, 8, (*env)->NewStringUTF(env, i->settings ? i->settings : ""));
    snprintf(buf, sizeof buf, "%u", i->flags);
    (*env)->SetObjectArrayElement(env, arr, 9, (*env)->NewStringUTF(env, buf));
    /* dlopen counts references: closing the probe's one never unloads a module that is running (it holds its own). */
    dlclose(lib);
    return arr;
}

JNIEXPORT jstring JNICALL JNI(lastLog)(JNIEnv *env, jclass cls)
{
    (void)cls;
    pthread_mutex_lock(&g_loglock);
    jstring r = (*env)->NewStringUTF(env, g_logbuf);
    pthread_mutex_unlock(&g_loglock);
    return r;
}

JNIEXPORT jboolean JNICALL JNI(start)(JNIEnv *env, jclass cls, jstring jlib, jstring jgame, jstring jdata, jstring jreport,
                                      jstring jsettings)
{
    (void)cls;
    free(g.settings);
    g.settings = NULL;
    if (jsettings) {
        const char *c = (*env)->GetStringUTFChars(env, jsettings, NULL);
        g.settings = strdup(c);
        (*env)->ReleaseStringUTFChars(env, jsettings, c);
    }
    copy_jstr(env, jreport, g.report_dir, sizeof g.report_dir);
    if (g.report_dir[0]) {
        char lp[600];
        snprintf(lp, sizeof lp, "%s/log.txt", g.report_dir);
        if (g_logfd >= 0) close(g_logfd);
        g_logfd = open(lp, O_WRONLY | O_CREAT | O_TRUNC, 0644);
        install_crash_handler();
    }
    snprintf(g.log_tag, sizeof g.log_tag, "%s", TAG);
    LOGI("RecompDroid %s", RD_VERSION);
    if (g.thread_started) {
        LOGE("start: a module is already running");
        return JNI_FALSE;
    }
    copy_jstr(env, jlib, g.lib_path, sizeof g.lib_path);
    copy_jstr(env, jgame, g.game_path, sizeof g.game_path);
    copy_jstr(env, jdata, g.data_dir, sizeof g.data_dir);
    LOGI("module %s, image %s, data %s", g.lib_path, g.game_path[0] ? g.game_path : "(none)", g.data_dir);

    g.mod = load_module(g.lib_path, &g.lib);
    if (!g.mod) return JNI_FALSE;
    snprintf(g.log_tag, sizeof g.log_tag, "RecompDroid/%s", g.mod->info->id);

    g.api.abi = RD_ABI_VERSION;
    g.api.log = host_log;
    g.api.present_rgba = host_present_rgba;
    g.api.data_dir = g.data_dir;
    g.api.game_path = g.game_path[0] ? g.game_path : NULL;
    g.api.host_version = RD_VERSION;
    g.api.settings = g.settings ? g.settings : "";
    if (g.settings && g.settings[0]) LOGI("settings: %s", g.settings);

    memset(&g.input, 0, sizeof g.input);
    g.window = NULL;
    g.pending_window = NULL;
    g.window_changed = 0;
    g.has_frame = 0;
    atomic_store(&g.paused, 0);
    atomic_store(&g.running, 1);
    atomic_store(&g.init_result, 1);

    if (pthread_create(&g.thread, NULL, render_main, NULL) != 0) {
        dlclose(g.lib);
        g.lib = NULL;
        g.mod = NULL;
        return JNI_FALSE;
    }
    g.thread_started = 1;

    /* Wait for module init so the caller gets a real success/failure. */
    while (atomic_load(&g.init_result) == 1) usleep(1000);
    if (atomic_load(&g.init_result) != 0) {
        atomic_store(&g.running, 0);
        pthread_join(g.thread, NULL);
        g.thread_started = 0;
        dlclose(g.lib);
        g.lib = NULL;
        g.mod = NULL;
        return JNI_FALSE;
    }
    LOGI("started %s %s (host %s)", g.mod->info->name, g.mod->info->version, RD_VERSION);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL JNI(setSurface)(JNIEnv *env, jclass cls, jobject surface)
{
    (void)cls;
    if (!g.thread_started) return;
    ANativeWindow *w = surface ? ANativeWindow_fromSurface(env, surface) : NULL;
    pthread_mutex_lock(&g.wlock);
    if (g.pending_window) ANativeWindow_release(g.pending_window);
    g.pending_window = w;
    g.window_changed = 1;
    pthread_cond_broadcast(&g.wcond);
    /* Block until the render thread has released the old surface. */
    while (g.window_changed && atomic_load(&g.running))
        pthread_cond_wait(&g.wcond, &g.wlock);
    pthread_mutex_unlock(&g.wlock);
}

JNIEXPORT void JNICALL JNI(setInput)(JNIEnv *env, jclass cls, jint buttons,
                                     jfloat a0, jfloat a1, jfloat a2, jfloat a3)
{
    (void)env; (void)cls;
    pthread_mutex_lock(&g.ilock);
    g.input.buttons = (uint32_t)buttons;
    g.input.axis[0] = a0;
    g.input.axis[1] = a1;
    g.input.axis[2] = a2;
    g.input.axis[3] = a3;
    pthread_mutex_unlock(&g.ilock);
}

/* Touch as a pointer (RD_FLAG_POINTER modules, optional rd_pointer export): surface fractions, see rd_module.h. */
JNIEXPORT void JNICALL JNI(setPointer)(JNIEnv *env, jclass cls, jint id, jfloat x, jfloat y, jboolean down)
{
    (void)env; (void)cls;
    static void *lib; static rd_pointer_fn fn;
    if (!g.thread_started || !g.lib) return;
    if (lib != g.lib) { lib = g.lib; fn = (rd_pointer_fn)dlsym(g.lib, RD_POINTER_SYMBOL); }
    if (fn) fn((int)id, x, y, down ? 1 : 0);
}

/* In-game menu: hand a changed setting to the running module (optional rd_setting_changed export). */
JNIEXPORT jboolean JNICALL JNI(applySetting)(JNIEnv *env, jclass cls, jstring jkey, jstring jval)
{
    (void)cls;
    if (!g.thread_started || !g.lib) return JNI_FALSE;
    rd_setting_changed_fn fn = (rd_setting_changed_fn)dlsym(g.lib, RD_SETTING_SYMBOL);
    if (!fn) return JNI_FALSE;
    char k[128], v[128];
    copy_jstr(env, jkey, k, sizeof k);
    copy_jstr(env, jval, v, sizeof v);
    int r = fn(k, v);
    LOGI("setting %s=%s (%s)", k, v, r ? "now" : "next launch");
    return r ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL JNI(setPaused)(JNIEnv *env, jclass cls, jboolean p)
{
    (void)env; (void)cls;
    atomic_store(&g.paused, p ? 1 : 0);
}

JNIEXPORT void JNICALL JNI(stop)(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    if (!g.thread_started) return;
    pthread_mutex_lock(&g.wlock);
    atomic_store(&g.running, 0);
    pthread_cond_broadcast(&g.wcond);
    pthread_mutex_unlock(&g.wlock);
    pthread_join(g.thread, NULL);
    g.thread_started = 0;
    dlclose(g.lib);
    g.lib = NULL;
    g.mod = NULL;
    LOGI("stopped");
}
