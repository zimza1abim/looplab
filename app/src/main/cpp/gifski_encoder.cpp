#include "anim.h"

#include <vector>

#include "gifski.h"

namespace {

// High-quality GIF output through Gifski. Slower than the built-in encoder; it does its own
// per-frame palettes with temporal dithering.
class GifskiEncoder : public AnimEncoder {
    gifski* g_;
    int w_, h_;
    uint32_t count_ = 0;
    int64_t lastTs_ = -1;
    std::vector<uint8_t> last_;

public:
    GifskiEncoder(gifski* g, int w, int h) : g_(g), w_(w), h_(h), last_((size_t)w * h * 4) {}

    ~GifskiEncoder() override {
        // Finishing is the only way to free the handle, also after a failure or a cancel.
        if (g_) gifski_finish(g_);
    }

    bool add(const uint8_t* rgba, int64_t tsMs) override {
        if (gifski_add_frame_rgba(g_, count_, (uint32_t)w_, (uint32_t)h_, rgba, tsMs / 1000.0) != GIFSKI_OK) return false;
        count_++;
        lastTs_ = tsMs;
        last_.assign(rgba, rgba + last_.size());
        return true;
    }

    bool finish(int64_t endMs) override {
        // Gifski gives the last frame the same length as the gap before it. Repeating the last
        // picture halfway to the end makes that gap, and so the total length, come out right.
        if (count_ > 0 && endMs - lastTs_ >= 40) {
            gifski_add_frame_rgba(g_, count_++, (uint32_t)w_, (uint32_t)h_, last_.data(),
                                  (lastTs_ + (endMs - lastTs_) / 2) / 1000.0);
        }
        GifskiError result = gifski_finish(g_);
        g_ = nullptr;
        return result == GIFSKI_OK;
    }
};

}  // namespace

AnimEncoder* openGifskiEncoder(const char* path, int w, int h, int quality) {
    GifskiSettings settings{};
    settings.quality = (uint8_t)quality;
    settings.repeat = 0;
    gifski* g = gifski_new(&settings);
    if (!g) return nullptr;
    if (gifski_set_file_output(g, path) != GIFSKI_OK) {
        gifski_finish(g);
        return nullptr;
    }
    return new GifskiEncoder(g, w, h);
}

bool hasGifski() { return true; }
