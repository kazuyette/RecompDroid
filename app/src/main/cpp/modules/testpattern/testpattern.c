/*
 * testpattern.c - RecompDroid test module.
 *
 * Validates the whole pipeline without any game data: software framebuffer
 * at Model 3 resolution (496x384, 57.524 Hz), input display, and an audio
 * tone (pitch follows steering, gated by A / accelerator).
 */
#include <math.h>
#include <string.h>
#include "rd_module.h"

#define W 496
#define H 384
#define RATE 44100

static const rd_host_api *host;
static uint32_t fb[W * H];
static unsigned frame_no;
static volatile float tone_hz, tone_gain;
static float phase;

static const rd_module_info info = {
    .abi = RD_ABI_VERSION,
    .id = "testpattern",
    .name = "Test Pattern",
    .system = "RecompDroid",
    .version = "0.1.0",
    .image_hint = NULL,
    .native_w = W,
    .native_h = H,
    .aspect = 4.0f / 3.0f,
    .refresh_hz = 57.524f,
    .audio_rate = RATE,
    .flags = 0,
};

static uint32_t rgba(unsigned r, unsigned g, unsigned b)
{
    return 0xFF000000u | (b << 16) | (g << 8) | r; /* little-endian RGBA8888 */
}

static void rect(int x, int y, int w, int h, uint32_t c)
{
    for (int j = y; j < y + h; j++) {
        if (j < 0 || j >= H) continue;
        for (int i = x; i < x + w; i++)
            if (i >= 0 && i < W) fb[j * W + i] = c;
    }
}

static int init(const rd_host_api *h)
{
    host = h;
    host->log(RD_LOG_INFO, "test pattern init, data dir %s, host %s", h->data_dir, h->host_version);
    return 0;
}

static void frame(const rd_input *in)
{
    static const uint32_t bars[8][3] = {
        {192,192,192},{192,192,0},{0,192,192},{0,192,0},
        {192,0,192},{192,0,0},{0,0,192},{16,16,16}
    };
    frame_no++;

    /* Scrolling colour bars (top two thirds) */
    int off = (int)(frame_no * 2) % W;
    for (int y = 0; y < H * 2 / 3; y++)
        for (int x = 0; x < W; x++) {
            const uint32_t *c = bars[((x + off) % W) * 8 / W];
            fb[y * W + x] = rgba(c[0], c[1], c[2]);
        }

    /* Bottom third: input display */
    rect(0, H * 2 / 3, W, H / 3, rgba(10, 10, 24));
    for (int b = 0; b < 14; b++) {
        int on = (in->buttons >> b) & 1;
        rect(12 + b * 34, H * 2 / 3 + 12, 28, 28, on ? rgba(255, 210, 0) : rgba(60, 60, 80));
    }
    /* steering: centred bar */
    int cx = W / 2, by = H - 72;
    rect(16, by, W - 32, 14, rgba(40, 40, 60));
    int s = (int)(in->axis[RD_AXIS_STEER] * (W / 2 - 16));
    if (s >= 0) rect(cx, by, s, 14, rgba(0, 200, 255));
    else        rect(cx + s, by, -s, 14, rgba(0, 200, 255));
    rect(cx - 1, by - 4, 2, 22, rgba(255, 255, 255));
    /* accel / brake */
    rect(16, H - 44, (int)(in->axis[RD_AXIS_ACCEL] * (W / 2 - 24)), 14, rgba(0, 220, 80));
    rect(W / 2 + 8, H - 44, (int)(in->axis[RD_AXIS_BRAKE] * (W / 2 - 24)), 14, rgba(230, 40, 40));
    /* frame counter blip */
    rect((int)(frame_no % 58) * 8, H - 16, 8, 8, rgba(255, 255, 255));

    float accel = in->axis[RD_AXIS_ACCEL];
    if (in->buttons & RD_BTN_A && accel < 1.f) accel = 1.f;
    tone_hz = 220.f + 220.f * (in->axis[RD_AXIS_STEER] + 1.f);
    tone_gain = accel * 0.15f;

    host->present_rgba(fb, W, H, W * 4);
}

static void audio(int16_t *out, int frames)
{
    float hz = tone_hz, gain = tone_gain;
    for (int i = 0; i < frames; i++) {
        float v = sinf(phase) * gain;
        phase += 2.f * 3.14159265f * hz / RATE;
        if (phase > 6.2831853f) phase -= 6.2831853f;
        int16_t s = (int16_t)(v * 32767.f);
        out[2 * i] = out[2 * i + 1] = s;
    }
}

static void shutdown_(void)
{
    host->log(RD_LOG_INFO, "test pattern shutdown after %u frames", frame_no);
}

static const rd_module module = {
    .info = &info,
    .init = init,
    .frame = frame,
    .audio = audio,
    .pause = NULL,
    .shutdown = shutdown_,
};

RD_EXPORT const rd_module *rd_get_module(void)
{
    return &module;
}
