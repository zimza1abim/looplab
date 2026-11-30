// Host-side checks for the GIF codec and the resizer. Build and run with scripts/host-test.sh.
//
//   host_test selftest
//   host_test decode <in.gif> <out.rgba>            writes every composited frame, prints delays
//   host_test encode <w> <h> <frameMs> <threshold> <dither> <in.rgba> <out.gif>

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

#include "../../main/cpp/anim.h"

AnimDecoder* openWebpDecoder(const char*) { return nullptr; }

static int failures = 0;

static void check(bool ok, const char* what) {
    printf("%s  %s\n", ok ? "ok  " : "FAIL", what);
    if (!ok) failures++;
}

static std::vector<uint8_t> scene(int w, int h, int frame, bool transparent) {
    std::vector<uint8_t> px((size_t)w * h * 4);
    for (int y = 0; y < h; y++) {
        for (int x = 0; x < w; x++) {
            uint8_t* p = &px[((size_t)y * w + x) * 4];
            bool inBox = x >= frame * 3 && x < frame * 3 + 20 && y >= 10 + frame && y < 30 + frame;
            if (inBox) {
                p[0] = 250;
                p[1] = (uint8_t)(frame * 20);
                p[2] = 30;
                p[3] = 255;
            } else if (transparent) {
                p[0] = p[1] = p[2] = p[3] = 0;
            } else {
                p[0] = (uint8_t)((x / 8) * 16);
                p[1] = (uint8_t)((y / 8) * 16);
                p[2] = 90;
                p[3] = 255;
            }
        }
    }
    return px;
}

// With no threshold and few enough colours the encoder is lossless, so every decoded frame must
// equal its source exactly.
static void roundTrip(bool transparent, bool repeatFrame) {
    const int w = 97, h = 61, frames = 8;
    const char* path = "/tmp/looplab_roundtrip.gif";
    GifOptions o{0, false, {255, 255, 255}};
    AnimEncoder* enc = openGifEncoder(path, w, h, o);
    std::vector<std::vector<uint8_t>> src;
    int64_t ts = 0;
    for (int i = 0; i < frames; i++) {
        int f = repeatFrame && i == 3 ? 2 : i;
        src.push_back(scene(w, h, f, transparent));
        enc->add(src.back().data(), ts);
        ts += 70;
    }
    bool finished = enc->finish(ts);
    delete enc;

    AnimDecoder* dec = openGifDecoder(path);
    bool ok = finished && dec && dec->width == w && dec->height == h;
    int64_t total = 0;
    int decoded = 0;
    if (ok) {
        // A repeated frame is merged into the one before it, so walk the sources by time.
        const uint8_t* rgba;
        int d;
        while ((d = dec->next(&rgba)) > 0) {
            int srcIndex = (int)(total / 70);
            if (srcIndex >= frames || memcmp(rgba, src[srcIndex].data(), src[srcIndex].size()) != 0) ok = false;
            total += d;
            decoded++;
        }
    }
    delete dec;
    std::string name = std::string("gif round trip") + (transparent ? ", transparent" : ", opaque") +
                       (repeatFrame ? ", repeated frame" : "");
    check(ok && total == frames * 70 && decoded == (repeatFrame && !transparent ? frames - 1 : frames), name.c_str());
}

static void resizeChecks() {
    std::vector<uint8_t> src(64 * 64 * 4), dst(16 * 16 * 4), same(64 * 64 * 4);
    for (size_t i = 0; i < src.size(); i += 4) {
        src[i] = 200;
        src[i + 1] = 100;
        src[i + 2] = 50;
        src[i + 3] = 255;
    }
    resizeRGBA(src.data(), 64, 64, dst.data(), 16, 16);
    bool flat = true;
    for (size_t i = 0; i < dst.size(); i += 4) {
        if (dst[i] != 200 || dst[i + 1] != 100 || dst[i + 2] != 50 || dst[i + 3] != 255) flat = false;
    }
    check(flat, "downscale keeps a flat colour");

    // A transparent half must not darken the opaque half's colour.
    for (int y = 0; y < 64; y++) {
        for (int x = 32; x < 64; x++) memset(&src[((size_t)y * 64 + x) * 4], 0, 4);
    }
    resizeRGBA(src.data(), 64, 64, dst.data(), 16, 16);
    bool edges = true;
    for (int y = 0; y < 16; y++) {
        const uint8_t* l = &dst[((size_t)y * 16 + 6) * 4];
        const uint8_t* r = &dst[((size_t)y * 16 + 10) * 4];
        if (l[0] != 200 || l[3] != 255 || r[3] != 0) edges = false;
        const uint8_t* m = &dst[((size_t)y * 16 + 8) * 4];
        if (m[3] != 0 && m[0] != 200) edges = false;
    }
    check(edges, "downscale does not bleed transparent pixels");

    resizeRGBA(src.data(), 64, 64, same.data(), 64, 64);
    check(memcmp(src.data(), same.data(), src.size()) == 0, "same size is a copy");
}

int main(int argc, char** argv) {
    std::string mode = argc > 1 ? argv[1] : "";
    if (mode == "selftest") {
        roundTrip(false, false);
        roundTrip(true, false);
        roundTrip(false, true);
        resizeChecks();
        printf("%d failure(s)\n", failures);
        return failures ? 1 : 0;
    }
    if (mode == "decode" && argc == 4) {
        AnimDecoder* dec = openGifDecoder(argv[2]);
        if (!dec) return 2;
        FILE* out = fopen(argv[3], "wb");
        printf("%d %d %d %lld\n", dec->width, dec->height, dec->frameCount, (long long)dec->durationMs);
        const uint8_t* rgba;
        int d;
        while ((d = dec->next(&rgba)) > 0) {
            printf("%d\n", d);
            fwrite(rgba, 1, (size_t)dec->width * dec->height * 4, out);
        }
        fclose(out);
        delete dec;
        return 0;
    }
    if (mode == "encode" && argc == 9) {
        int w = atoi(argv[2]), h = atoi(argv[3]), frameMs = atoi(argv[4]);
        GifOptions o{atoi(argv[5]), atoi(argv[6]) != 0, {255, 255, 255}};
        FILE* in = fopen(argv[7], "rb");
        AnimEncoder* enc = openGifEncoder(argv[8], w, h, o);
        if (!in || !enc) return 2;
        std::vector<uint8_t> frame((size_t)w * h * 4);
        int64_t ts = 0;
        while (fread(frame.data(), 1, frame.size(), in) == frame.size()) {
            enc->add(frame.data(), ts);
            ts += frameMs;
        }
        bool ok = enc->finish(ts);
        delete enc;
        fclose(in);
        return ok ? 0 : 1;
    }
    fprintf(stderr, "usage: see the top of host_test.cpp\n");
    return 64;
}
