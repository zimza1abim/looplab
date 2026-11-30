#include "anim.h"

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <vector>

namespace {

// Median-cut quantizer over a 15-bit colour histogram.
struct Quantizer {
    struct Entry {
        uint8_t c[3];
        uint32_t w;
    };
    struct Box {
        int lo, hi, axis;
        double score, mean;
    };

    std::vector<uint32_t> cnt, sr, sg, sb;
    std::vector<int> used;
    std::vector<int16_t> cache;
    std::vector<Entry> entries;
    uint8_t pal[768];
    int n = 0;

    Quantizer() : cnt(32768), sr(32768), sg(32768), sb(32768), cache(32768) {}

    void reset() {
        for (int k : used) cnt[k] = sr[k] = sg[k] = sb[k] = 0;
        used.clear();
    }

    void add(const uint8_t* p) {
        int k = ((p[0] >> 3) << 10) | ((p[1] >> 3) << 5) | (p[2] >> 3);
        if (cnt[k]++ == 0) used.push_back(k);
        sr[k] += p[0];
        sg[k] += p[1];
        sb[k] += p[2];
    }

    void evaluate(Box& b) const {
        double sw = 0, s[3] = {0, 0, 0}, q[3] = {0, 0, 0};
        for (int i = b.lo; i < b.hi; i++) {
            double w = entries[i].w;
            sw += w;
            for (int c = 0; c < 3; c++) {
                double v = entries[i].c[c];
                s[c] += w * v;
                q[c] += w * v * v;
            }
        }
        b.score = -1;
        for (int c = 0; c < 3; c++) {
            double var = q[c] - s[c] * s[c] / sw;
            if (var > b.score) {
                b.score = var;
                b.axis = c;
                b.mean = s[c] / sw;
            }
        }
        if (b.hi - b.lo < 2) b.score = 0;
    }

    void build(int maxColors) {
        entries.clear();
        for (int k : used) {
            uint32_t w = cnt[k];
            entries.push_back({{(uint8_t)(sr[k] / w), (uint8_t)(sg[k] / w), (uint8_t)(sb[k] / w)}, w});
        }
        memset(pal, 0, sizeof(pal));
        std::fill(cache.begin(), cache.end(), (int16_t)-1);

        std::vector<Box> boxes;
        if (!entries.empty()) {
            Box all{0, (int)entries.size(), 0, 0, 0};
            evaluate(all);
            boxes.push_back(all);
        }
        while ((int)boxes.size() < maxColors) {
            int best = -1;
            for (int i = 0; i < (int)boxes.size(); i++) {
                if (boxes[i].score > 0 && (best < 0 || boxes[i].score > boxes[best].score)) best = i;
            }
            if (best < 0) break;
            Box b = boxes[best];
            int axis = b.axis;
            std::sort(entries.begin() + b.lo, entries.begin() + b.hi,
                      [axis](const Entry& x, const Entry& y) { return x.c[axis] < y.c[axis]; });
            int mid = b.lo;
            while (mid < b.hi && entries[mid].c[axis] <= b.mean) mid++;
            mid = std::max(b.lo + 1, std::min(b.hi - 1, mid));
            Box left{b.lo, mid, 0, 0, 0}, right{mid, b.hi, 0, 0, 0};
            evaluate(left);
            evaluate(right);
            boxes[best] = left;
            boxes.push_back(right);
        }

        n = (int)boxes.size();
        for (int i = 0; i < n; i++) {
            double sw = 0, s[3] = {0, 0, 0};
            for (int j = boxes[i].lo; j < boxes[i].hi; j++) {
                double w = entries[j].w;
                sw += w;
                for (int c = 0; c < 3; c++) s[c] += w * entries[j].c[c];
            }
            for (int c = 0; c < 3; c++) pal[i * 3 + c] = (uint8_t)(s[c] / sw + 0.5);
        }
    }

    int nearest(int r, int g, int b) {
        r = std::max(0, std::min(255, r));
        g = std::max(0, std::min(255, g));
        b = std::max(0, std::min(255, b));
        int k = ((r >> 3) << 10) | ((g >> 3) << 5) | (b >> 3);
        if (cache[k] >= 0) return cache[k];
        int best = 0, bestD = INT32_MAX;
        for (int i = 0; i < n; i++) {
            int dr = r - pal[i * 3], dg = g - pal[i * 3 + 1], db = b - pal[i * 3 + 2];
            int d = dr * dr + dg * dg + db * db;
            if (d < bestD) {
                bestD = d;
                best = i;
            }
        }
        cache[k] = (int16_t)best;
        return best;
    }
};

// LZW with 8-bit symbols, packed into GIF sub-blocks.
void lzwEncode(const uint8_t* px, size_t count, std::vector<uint8_t>& out) {
    const int clear = 256, eoi = 257;
    const int tableSize = 16384;
    static thread_local std::vector<int32_t> keys;
    static thread_local std::vector<uint16_t> vals;
    keys.assign(tableSize, -1);
    vals.resize(tableSize);

    uint8_t block[255];
    int blockLen = 0;
    uint32_t acc = 0;
    int nbits = 0;
    auto emit = [&](int code, int size) {
        acc |= (uint32_t)code << nbits;
        nbits += size;
        while (nbits >= 8) {
            block[blockLen++] = (uint8_t)acc;
            acc >>= 8;
            nbits -= 8;
            if (blockLen == 255) {
                out.push_back(255);
                out.insert(out.end(), block, block + 255);
                blockLen = 0;
            }
        }
    };

    int codeSize = 9, next = eoi + 1;
    emit(clear, codeSize);
    if (count > 0) {
        int cur = px[0];
        for (size_t i = 1; i < count; i++) {
            int c = px[i];
            int32_t key = (cur << 8) | c;
            int slot = (int)(((uint32_t)key * 2654435761u) >> 18);
            int found = -1;
            while (keys[slot] != -1) {
                if (keys[slot] == key) {
                    found = vals[slot];
                    break;
                }
                slot = (slot + 1) & (tableSize - 1);
            }
            if (found >= 0) {
                cur = found;
                continue;
            }
            emit(cur, codeSize);
            if (next < 4096) {
                keys[slot] = key;
                vals[slot] = (uint16_t)next;
                if (next >= (1 << codeSize)) codeSize++;
                next++;
            } else {
                emit(clear, codeSize);
                std::fill(keys.begin(), keys.end(), -1);
                codeSize = 9;
                next = eoi + 1;
            }
            cur = c;
        }
        emit(cur, codeSize);
        // A decoder adds one more table entry after this code, which can widen the code size
        // for the end marker.
        if (next < 4096 && next >= (1 << codeSize)) codeSize++;
    }
    emit(eoi, codeSize);
    if (nbits > 0) block[blockLen++] = (uint8_t)acc;
    if (blockLen > 0) {
        out.push_back((uint8_t)blockLen);
        out.insert(out.end(), block, block + blockLen);
    }
    out.push_back(0);
}

class GifEncoder : public AnimEncoder {
    FILE* fp_;
    int w_, h_;
    GifOptions o_;
    Quantizer q_;
    std::vector<uint8_t> cur_, ref_, mask_, idx_, pending_;
    std::vector<int> err_;
    bool first_ = true, alpha_ = false, hasPending_ = false;
    int64_t pendingTs_ = 0, carry_ = 0;

    void flush(int64_t durationMs) {
        // Delays are stored in centiseconds; the rounding error carries to the next frame so the
        // total length stays right.
        int64_t total = durationMs + carry_;
        int64_t cs = std::max<int64_t>(2, std::min<int64_t>(65535, (total + 5) / 10));
        carry_ = total - cs * 10;
        pending_[4] = (uint8_t)(cs & 255);
        pending_[5] = (uint8_t)(cs >> 8);
        fwrite(pending_.data(), 1, pending_.size(), fp_);
        hasPending_ = false;
    }

    // Maps the masked pixels of a rectangle of cur_ to palette indices; the rest become 255.
    void mapRect(int x0, int y0, int bw, int bh) {
        idx_.resize((size_t)bw * bh);
        if (!o_.dither) {
            for (int y = 0; y < bh; y++) {
                size_t src = (size_t)(y0 + y) * w_ + x0;
                uint8_t* out = &idx_[(size_t)y * bw];
                for (int x = 0; x < bw; x++, src++) {
                    const uint8_t* p = &cur_[src * 3];
                    out[x] = mask_[src] ? (uint8_t)q_.nearest(p[0], p[1], p[2]) : 255;
                }
            }
            return;
        }
        // Serpentine Floyd-Steinberg at three-quarter strength. Error is not carried across kept
        // pixels, so a still background does not pick up noise from the moving part.
        size_t rowLen = (size_t)(bw + 2) * 3;
        err_.assign(rowLen * 2, 0);
        int* e0 = &err_[0];
        int* e1 = &err_[rowLen];
        for (int y = 0; y < bh; y++) {
            std::fill(e1, e1 + rowLen, 0);
            bool rev = y & 1;
            int dir = rev ? -1 : 1;
            for (int k = 0; k < bw; k++) {
                int x = rev ? bw - 1 - k : k;
                size_t src = (size_t)(y0 + y) * w_ + x0 + x;
                uint8_t& out = idx_[(size_t)y * bw + x];
                if (!mask_[src]) {
                    out = 255;
                    continue;
                }
                const uint8_t* p = &cur_[src * 3];
                int* e = e0 + (x + 1) * 3;
                int v[3];
                for (int c = 0; c < 3; c++) v[c] = std::max(0, std::min(255, p[c] + e[c] / 16));
                int i = q_.nearest(v[0], v[1], v[2]);
                out = (uint8_t)i;
                for (int c = 0; c < 3; c++) {
                    int d = (v[c] - q_.pal[i * 3 + c]) * 3 / 4;
                    e0[(x + 1 + dir) * 3 + c] += d * 7;
                    e1[(x + 1 - dir) * 3 + c] += d * 3;
                    e1[(x + 1) * 3 + c] += d * 5;
                    e1[(x + 1 + dir) * 3 + c] += d;
                }
            }
            std::swap(e0, e1);
        }
    }

    void writeFrame(std::vector<uint8_t>& out, int x, int y, int bw, int bh, bool hasTransparent, int disposal) {
        const uint8_t head[] = {
            0x21, 0xF9, 4, (uint8_t)((disposal << 2) | (hasTransparent ? 1 : 0)), 0, 0,
            (uint8_t)(hasTransparent ? 255 : 0), 0,
            0x2C, (uint8_t)x, (uint8_t)(x >> 8), (uint8_t)y, (uint8_t)(y >> 8),
            (uint8_t)bw, (uint8_t)(bw >> 8), (uint8_t)bh, (uint8_t)(bh >> 8), 0x87,
        };
        out.assign(head, head + sizeof(head));
        out.insert(out.end(), q_.pal, q_.pal + 768);
        out.push_back(8);
        lzwEncode(idx_.data(), idx_.size(), out);
    }

    // Opaque animation: only pixels that moved away from what is on screen are redrawn. Returns
    // false when nothing changed, so the caller lets the previous frame last longer.
    bool buildOpaque(const uint8_t* rgba, std::vector<uint8_t>& out) {
        size_t np = (size_t)w_ * h_;
        int x0 = w_, y0 = h_, x1 = -1, y1 = -1;
        for (int y = 0; y < h_; y++) {
            for (int x = 0; x < w_; x++) {
                size_t i = (size_t)y * w_ + x;
                const uint8_t* p = rgba + i * 4;
                uint8_t* c = &cur_[i * 3];
                int a = p[3];
                if (a == 255) {
                    c[0] = p[0];
                    c[1] = p[1];
                    c[2] = p[2];
                } else {
                    for (int k = 0; k < 3; k++) c[k] = (uint8_t)((p[k] * a + o_.bg[k] * (255 - a) + 127) / 255);
                }
                bool changed = first_;
                if (!changed) {
                    const uint8_t* r = &ref_[i * 3];
                    int dr = c[0] - r[0], dg = c[1] - r[1], db = c[2] - r[2];
                    changed = dr * dr + dg * dg + db * db > o_.threshold;
                }
                mask_[i] = changed;
                if (changed) {
                    x0 = std::min(x0, x);
                    x1 = std::max(x1, x);
                    y0 = std::min(y0, y);
                    y1 = std::max(y1, y);
                }
            }
        }
        if (x1 < 0) return false;

        int bw = x1 - x0 + 1, bh = y1 - y0 + 1;
        q_.reset();
        bool anyKept = false;
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                size_t i = (size_t)y * w_ + x;
                if (mask_[i]) {
                    q_.add(&cur_[i * 3]);
                    memcpy(&ref_[i * 3], &cur_[i * 3], 3);
                } else {
                    anyKept = true;
                }
            }
        }
        (void)np;
        q_.build(anyKept ? 255 : 256);
        mapRect(x0, y0, bw, bh);
        writeFrame(out, x0, y0, bw, bh, anyKept, 1);
        return true;
    }

    // Transparent animation: every frame is drawn whole and cleared afterwards, because a pixel
    // cannot go from opaque back to transparent any other way.
    void buildAlpha(const uint8_t* rgba, std::vector<uint8_t>& out) {
        int x0 = w_, y0 = h_, x1 = -1, y1 = -1;
        q_.reset();
        for (int y = 0; y < h_; y++) {
            for (int x = 0; x < w_; x++) {
                size_t i = (size_t)y * w_ + x;
                const uint8_t* p = rgba + i * 4;
                bool opaque = p[3] >= 128;
                mask_[i] = opaque;
                if (!opaque) continue;
                memcpy(&cur_[i * 3], p, 3);
                q_.add(p);
                x0 = std::min(x0, x);
                x1 = std::max(x1, x);
                y0 = std::min(y0, y);
                y1 = std::max(y1, y);
            }
        }
        if (x1 < 0) x0 = y0 = x1 = y1 = 0;
        q_.build(255);
        mapRect(x0, y0, x1 - x0 + 1, y1 - y0 + 1);
        writeFrame(out, x0, y0, x1 - x0 + 1, y1 - y0 + 1, true, 2);
    }

public:
    GifEncoder(FILE* fp, int w, int h, const GifOptions& o) : fp_(fp), w_(w), h_(h), o_(o) {
        size_t np = (size_t)w * h;
        cur_.resize(np * 3);
        ref_.resize(np * 3);
        mask_.resize(np);
        const uint8_t head[] = {
            'G', 'I', 'F', '8', '9', 'a', (uint8_t)w, (uint8_t)(w >> 8), (uint8_t)h, (uint8_t)(h >> 8), 0x70, 0, 0,
            0x21, 0xFF, 11, 'N', 'E', 'T', 'S', 'C', 'A', 'P', 'E', '2', '.', '0', 3, 1, 0, 0, 0,
        };
        fwrite(head, 1, sizeof(head), fp_);
    }

    ~GifEncoder() override {
        if (fp_) fclose(fp_);
    }

    bool add(const uint8_t* rgba, int64_t tsMs) override {
        if (first_) {
            // Whether the animation is transparent is decided by its first frame. One that only
            // turns transparent later is blended onto the background colour instead.
            size_t np = (size_t)w_ * h_;
            for (size_t i = 0; i < np; i++) {
                if (rgba[i * 4 + 3] < 128) {
                    alpha_ = true;
                    break;
                }
            }
        }
        std::vector<uint8_t> frame;
        if (alpha_) {
            buildAlpha(rgba, frame);
        } else if (!buildOpaque(rgba, frame)) {
            return !ferror(fp_);
        }
        if (hasPending_) flush(tsMs - pendingTs_);
        pending_.swap(frame);
        pendingTs_ = tsMs;
        hasPending_ = true;
        first_ = false;
        return !ferror(fp_);
    }

    bool finish(int64_t endMs) override {
        if (hasPending_) flush(std::max<int64_t>(10, endMs - pendingTs_));
        fputc(0x3B, fp_);
        bool ok = !ferror(fp_);
        ok = fclose(fp_) == 0 && ok;
        fp_ = nullptr;
        return ok;
    }
};

}  // namespace

AnimEncoder* openGifEncoder(const char* path, int w, int h, const GifOptions& options) {
    if (w <= 0 || h <= 0 || w > 65535 || h > 65535) return nullptr;
    FILE* fp = fopen(path, "wb");
    if (!fp) return nullptr;
    return new GifEncoder(fp, w, h, options);
}
