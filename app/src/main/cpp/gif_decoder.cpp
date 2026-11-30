#include "anim.h"

#include <algorithm>
#include <cstring>
#include <vector>

namespace {

// Returns how many pixels were decoded; a truncated or corrupt stream yields a short count.
size_t lzwDecode(const std::vector<uint8_t>& in, int minCode, uint8_t* out, size_t npix) {
    if (minCode < 1 || minCode > 8) return 0;
    const int clear = 1 << minCode, eoi = clear + 1;
    uint16_t prefix[4096];
    uint8_t suffix[4096];
    uint8_t stack[4097];
    int codeSize = minCode + 1, next = eoi + 1, prev = -1, first = 0;
    uint32_t bits = 0;
    int nbits = 0;
    size_t ip = 0, op = 0;

    while (op < npix) {
        while (nbits < codeSize && ip < in.size()) {
            bits |= (uint32_t)in[ip++] << nbits;
            nbits += 8;
        }
        if (nbits < codeSize) break;
        int code = (int)(bits & ((1u << codeSize) - 1));
        bits >>= codeSize;
        nbits -= codeSize;

        if (code == clear) {
            codeSize = minCode + 1;
            next = eoi + 1;
            prev = -1;
            continue;
        }
        if (code == eoi) break;
        if (prev < 0) {
            if (code >= clear) break;
            out[op++] = (uint8_t)code;
            first = prev = code;
            continue;
        }
        if (code > next) break;

        int sp = 0, cur = code;
        if (code == next) {
            stack[sp++] = (uint8_t)first;
            cur = prev;
        }
        while (cur >= clear && sp < 4096) {
            stack[sp++] = suffix[cur];
            cur = prefix[cur];
        }
        first = cur;
        stack[sp++] = (uint8_t)cur;

        if (next < 4096) {
            prefix[next] = (uint16_t)prev;
            suffix[next] = (uint8_t)first;
            next++;
            if (next == (1 << codeSize) && codeSize < 12) codeSize++;
        }
        prev = code;
        while (sp > 0 && op < npix) out[op++] = stack[--sp];
    }
    return op;
}

class GifDecoder : public AnimDecoder {
    MappedFile file_;
    const uint8_t* d_ = nullptr;
    size_t n_ = 0, pos_ = 0;
    uint8_t gct_[768] = {0};
    std::vector<uint8_t> canvas_, saved_, idx_, data_;

    // How the frame already on the canvas must be removed before the next one is drawn.
    int prevDisposal_ = 0, px_ = 0, py_ = 0, pw_ = 0, ph_ = 0;

    // Graphic control values waiting for the image they describe.
    int gDisposal_ = 0, gDelay_ = 0, gTrans_ = -1;

    int u16(size_t p) const { return d_[p] | (d_[p + 1] << 8); }

    void resetControl() {
        gDisposal_ = 0;
        gDelay_ = 0;
        gTrans_ = -1;
    }

    bool skipSubBlocks() {
        while (pos_ < n_) {
            uint8_t s = d_[pos_++];
            if (s == 0) return true;
            pos_ += s;
        }
        return false;
    }

    bool readExtension() {
        if (pos_ >= n_) return false;
        uint8_t label = d_[pos_++];
        if (label == 0xF9 && pos_ + 5 <= n_ && d_[pos_] == 4) {
            uint8_t packed = d_[pos_ + 1];
            gDisposal_ = (packed >> 2) & 7;
            gDelay_ = u16(pos_ + 2) * 10;
            gTrans_ = (packed & 1) ? d_[pos_ + 4] : -1;
        }
        return skipSubBlocks();
    }

    void scan() {
        while (pos_ < n_) {
            uint8_t b = d_[pos_++];
            if (b == 0x21) {
                if (!readExtension()) break;
            } else if (b == 0x2C) {
                if (pos_ + 9 > n_) break;
                uint8_t packed = d_[pos_ + 8];
                pos_ += 9;
                if (packed & 0x80) pos_ += (size_t)3 << ((packed & 7) + 1);
                pos_++;
                bool complete = pos_ <= n_ && skipSubBlocks();
                frameCount++;
                durationMs += fixDelay(gDelay_);
                resetControl();
                if (!complete) break;
            } else {
                break;
            }
        }
        resetControl();
    }

    void clearRect(int x, int y, int w, int h) {
        int x1 = std::min(width, x + w), y1 = std::min(height, y + h);
        for (int yy = y; yy < y1; yy++) {
            if (x < x1) memset(&canvas_[((size_t)yy * width + x) * 4], 0, (size_t)(x1 - x) * 4);
        }
    }

public:
    bool open(const char* path) {
        if (!file_.open(path)) return false;
        d_ = file_.data;
        n_ = file_.size;
        if (n_ < 13 || memcmp(d_, "GIF8", 4) != 0 || (d_[4] != '7' && d_[4] != '9') || d_[5] != 'a') return false;
        width = u16(6);
        height = u16(8);
        if (width <= 0 || height <= 0 || (int64_t)width * height > 36000000) return false;
        uint8_t packed = d_[10];
        pos_ = 13;
        if (packed & 0x80) {
            size_t size = (size_t)3 << ((packed & 7) + 1);
            if (pos_ + size > n_) return false;
            memcpy(gct_, d_ + pos_, size);
            pos_ += size;
        }
        size_t first = pos_;
        scan();
        pos_ = first;
        if (frameCount == 0) return false;
        canvas_.assign((size_t)width * height * 4, 0);
        return true;
    }

    int next(const uint8_t** rgba) override {
        while (pos_ < n_) {
            uint8_t b = d_[pos_++];
            if (b == 0x21) {
                if (!readExtension()) return -1;
                continue;
            }
            if (b != 0x2C || pos_ + 9 > n_) return -1;

            int x = u16(pos_), y = u16(pos_ + 2), w = u16(pos_ + 4), h = u16(pos_ + 6);
            uint8_t packed = d_[pos_ + 8];
            pos_ += 9;

            uint8_t pal[768];
            memcpy(pal, gct_, sizeof(pal));
            if (packed & 0x80) {
                size_t size = (size_t)3 << ((packed & 7) + 1);
                if (pos_ + size > n_) return -1;
                memset(pal, 0, sizeof(pal));
                memcpy(pal, d_ + pos_, size);
                pos_ += size;
            }
            if (pos_ >= n_) return -1;
            int minCode = d_[pos_++];

            data_.clear();
            while (pos_ < n_) {
                size_t s = d_[pos_++];
                if (s == 0) break;
                s = std::min(s, n_ - pos_);
                data_.insert(data_.end(), d_ + pos_, d_ + pos_ + s);
                pos_ += s;
            }

            if (prevDisposal_ == 2) {
                clearRect(px_, py_, pw_, ph_);
            } else if (prevDisposal_ == 3 && !saved_.empty()) {
                canvas_ = saved_;
            }
            if (gDisposal_ == 3) saved_ = canvas_;

            size_t npix = (size_t)w * h;
            if (npix > 0 && npix <= (size_t)width * height * 4 + 65536) {
                idx_.resize(npix);
                size_t decoded = lzwDecode(data_, minCode, idx_.data(), npix);
                int trans = gTrans_;
                auto putRow = [&](int srcRow, int dstRow) {
                    int cy = y + dstRow;
                    size_t rowStart = (size_t)srcRow * w;
                    if (cy >= height || decoded <= rowStart) return;
                    size_t avail = std::min((size_t)w, decoded - rowStart);
                    avail = std::min(avail, (size_t)std::max(0, width - x));
                    const uint8_t* s = &idx_[rowStart];
                    uint8_t* p = &canvas_[((size_t)cy * width + x) * 4];
                    for (size_t col = 0; col < avail; col++, p += 4) {
                        int i = s[col];
                        if (i == trans) continue;
                        p[0] = pal[i * 3];
                        p[1] = pal[i * 3 + 1];
                        p[2] = pal[i * 3 + 2];
                        p[3] = 255;
                    }
                };
                if (packed & 0x40) {
                    static const int start[4] = {0, 4, 2, 1}, step[4] = {8, 8, 4, 2};
                    int r = 0;
                    for (int pass = 0; pass < 4; pass++) {
                        for (int yy = start[pass]; yy < h; yy += step[pass]) putRow(r++, yy);
                    }
                } else {
                    for (int r = 0; r < h; r++) putRow(r, r);
                }
            }

            prevDisposal_ = gDisposal_;
            px_ = x;
            py_ = y;
            pw_ = w;
            ph_ = h;
            int delay = fixDelay(gDelay_);
            resetControl();
            *rgba = canvas_.data();
            return delay;
        }
        return -1;
    }
};

}  // namespace

AnimDecoder* openGifDecoder(const char* path) {
    auto* d = new GifDecoder();
    if (!d->open(path)) {
        delete d;
        return nullptr;
    }
    return d;
}
