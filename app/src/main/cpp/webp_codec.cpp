#include "anim.h"

#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#include "webp/demux.h"
#include "webp/encode.h"
#include "webp/mux.h"

namespace {

uint32_t le32(const uint8_t* p) { return p[0] | (p[1] << 8) | (p[2] << 16) | ((uint32_t)p[3] << 24); }

/**
 * A copy of a WebP file whose RIFF header gives a size the file does not have, as happens when
 * a download is cut short or a site rewrites the file: every complete chunk is kept, a chunk
 * cut off at the end is dropped, and the header is corrected. Empty when nothing is left.
 */
std::vector<uint8_t> repairRiff(const uint8_t* d, size_t n) {
    if (n < 20 || memcmp(d, "RIFF", 4) != 0 || memcmp(d + 8, "WEBP", 4) != 0) return {};
    std::vector<uint8_t> out(d, d + 12);
    size_t pos = 12;
    while (pos + 8 <= n) {
        uint32_t size = le32(d + pos + 4);
        if ((uint64_t)pos + 8 + size > n) break;
        out.insert(out.end(), d + pos, d + pos + 8 + size);
        if (size & 1) out.push_back(pos + 8 + size < n ? d[pos + 8 + size] : 0);
        pos += 8 + (size_t)size + (size & 1);
    }
    if (out.size() <= 12) return {};
    uint32_t riff = (uint32_t)(out.size() - 8);
    out[4] = (uint8_t)riff;
    out[5] = (uint8_t)(riff >> 8);
    out[6] = (uint8_t)(riff >> 16);
    out[7] = (uint8_t)(riff >> 24);
    return out;
}

class WebpDecoder : public AnimDecoder {
    MappedFile file_;
    std::vector<uint8_t> repaired_;  // must outlive dec_, which reads from it
    WebPAnimDecoder* dec_ = nullptr;
    int prevTs_ = 0;

public:
    ~WebpDecoder() override {
        if (dec_) WebPAnimDecoderDelete(dec_);
    }

    bool open(const char* path) {
        if (!file_.open(path)) return false;
        WebPData data{file_.data, file_.size};
        WebPAnimDecoderOptions options;
        if (!WebPAnimDecoderOptionsInit(&options)) return false;
        options.color_mode = MODE_RGBA;
        options.use_threads = 1;
        dec_ = WebPAnimDecoderNew(&data, &options);
        if (!dec_) {
            repaired_ = repairRiff(file_.data, file_.size);
            if (repaired_.empty()) return false;
            WebPData fixed{repaired_.data(), repaired_.size()};
            dec_ = WebPAnimDecoderNew(&fixed, &options);
            if (!dec_) return false;
        }
        WebPAnimInfo info;
        if (!WebPAnimDecoderGetInfo(dec_, &info)) return false;
        width = (int)info.canvas_width;
        height = (int)info.canvas_height;
        frameCount = (int)info.frame_count;
        if (width <= 0 || height <= 0 || frameCount <= 0 || (int64_t)width * height > 36000000) return false;

        WebPIterator it;
        if (WebPDemuxGetFrame(WebPAnimDecoderGetDemuxer(dec_), 1, &it)) {
            do {
                durationMs += fixDelay(it.duration);
            } while (WebPDemuxNextFrame(&it));
            WebPDemuxReleaseIterator(&it);
        }
        return true;
    }

    int next(const uint8_t** rgba) override {
        if (!WebPAnimDecoderHasMoreFrames(dec_)) return -1;
        uint8_t* buf = nullptr;
        int ts = 0;
        if (!WebPAnimDecoderGetNext(dec_, &buf, &ts)) return -2;
        int duration = ts - prevTs_;
        prevTs_ = ts;
        *rgba = buf;
        return fixDelay(duration);
    }
};

class WebpEncoder : public AnimEncoder {
    WebPAnimEncoder* enc_ = nullptr;
    WebPConfig config_;
    std::string path_;
    int w_, h_;

public:
    WebpEncoder(const char* path, int w, int h) : path_(path), w_(w), h_(h) {}

    ~WebpEncoder() override {
        if (enc_) WebPAnimEncoderDelete(enc_);
    }

    bool open(float quality, int method, bool lossless) {
        WebPAnimEncoderOptions options;
        if (!WebPAnimEncoderOptionsInit(&options)) return false;
        options.anim_params.loop_count = 0;
        if (!WebPConfigInit(&config_)) return false;
        config_.quality = quality;
        config_.method = method;
        config_.lossless = lossless ? 1 : 0;
        config_.thread_level = 1;
        if (!WebPValidateConfig(&config_)) return false;
        enc_ = WebPAnimEncoderNew(w_, h_, &options);
        return enc_ != nullptr;
    }

    bool add(const uint8_t* rgba, int64_t tsMs) override {
        WebPPicture pic;
        if (!WebPPictureInit(&pic)) return false;
        pic.use_argb = 1;
        pic.width = w_;
        pic.height = h_;
        bool ok = WebPPictureImportRGBA(&pic, rgba, w_ * 4) && WebPAnimEncoderAdd(enc_, &pic, (int)tsMs, &config_);
        WebPPictureFree(&pic);
        return ok;
    }

    bool finish(int64_t endMs) override {
        if (!WebPAnimEncoderAdd(enc_, nullptr, (int)endMs, nullptr)) return false;
        WebPData data;
        WebPDataInit(&data);
        bool ok = WebPAnimEncoderAssemble(enc_, &data) != 0;
        if (ok) {
            FILE* fp = fopen(path_.c_str(), "wb");
            ok = fp && fwrite(data.bytes, 1, data.size, fp) == data.size;
            if (fp) ok = fclose(fp) == 0 && ok;
        }
        WebPDataClear(&data);
        return ok;
    }
};

}  // namespace

AnimDecoder* openWebpDecoder(const char* path) {
    auto* d = new WebpDecoder();
    if (!d->open(path)) {
        delete d;
        return nullptr;
    }
    return d;
}

AnimEncoder* openWebpEncoder(const char* path, int w, int h, float quality, int method, bool lossless) {
    if (w <= 0 || h <= 0 || w > 16383 || h > 16383) return nullptr;
    auto* e = new WebpEncoder(path, w, h);
    if (!e->open(quality, method, lossless)) {
        delete e;
        return nullptr;
    }
    return e;
}
