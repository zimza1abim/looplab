#include "anim.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <vector>

namespace {

struct Taps {
    std::vector<int> start;
    std::vector<int> count;
    std::vector<float> weight;
};

// Triangle filter widened by the scale factor, so a downscale averages every source pixel it
// covers instead of sampling two of them.
Taps makeTaps(int src, int dst) {
    Taps t;
    t.start.resize(dst);
    t.count.resize(dst);
    double scale = (double)src / dst;
    double support = std::max(scale, 1.0);
    for (int i = 0; i < dst; i++) {
        double center = (i + 0.5) * scale;
        int lo = std::max(0, (int)std::floor(center - support));
        int hi = std::min(src - 1, (int)std::ceil(center + support));
        size_t base = t.weight.size();
        double sum = 0;
        for (int x = lo; x <= hi; x++) {
            double w = std::max(0.0, 1.0 - std::fabs(x + 0.5 - center) / support);
            t.weight.push_back((float)w);
            sum += w;
        }
        if (sum <= 0) {
            t.weight.resize(base);
            int x = std::min(src - 1, std::max(0, (int)center));
            lo = hi = x;
            t.weight.push_back(1.0f);
            sum = 1;
        }
        for (size_t k = base; k < t.weight.size(); k++) t.weight[k] = (float)(t.weight[k] / sum);
        t.start[i] = lo;
        t.count[i] = hi - lo + 1;
    }
    return t;
}

}  // namespace

void resizeRGBA(const uint8_t* src, int sw, int sh, uint8_t* dst, int dw, int dh) {
    if (sw == dw && sh == dh) {
        memcpy(dst, src, (size_t)sw * sh * 4);
        return;
    }
    Taps tx = makeTaps(sw, dw);
    Taps ty = makeTaps(sh, dh);

    // Horizontal pass into premultiplied floats, so transparent pixels do not bleed their colour.
    std::vector<float> tmp((size_t)dw * sh * 4);
    for (int y = 0; y < sh; y++) {
        const uint8_t* row = src + (size_t)y * sw * 4;
        float* out = &tmp[(size_t)y * dw * 4];
        size_t wi = 0;
        for (int x = 0; x < dw; x++) {
            float r = 0, g = 0, b = 0, a = 0;
            const uint8_t* p = row + (size_t)tx.start[x] * 4;
            for (int k = 0; k < tx.count[x]; k++, p += 4) {
                float w = tx.weight[wi++];
                float wa = w * p[3];
                r += wa * p[0];
                g += wa * p[1];
                b += wa * p[2];
                a += wa;
            }
            out[0] = r;
            out[1] = g;
            out[2] = b;
            out[3] = a;
            out += 4;
        }
    }

    size_t wi = 0;
    for (int y = 0; y < dh; y++) {
        uint8_t* out = dst + (size_t)y * dw * 4;
        size_t rowTaps = wi;
        for (int x = 0; x < dw; x++) {
            float r = 0, g = 0, b = 0, a = 0;
            for (int k = 0; k < ty.count[y]; k++) {
                const float* p = &tmp[((size_t)(ty.start[y] + k) * dw + x) * 4];
                float w = ty.weight[rowTaps + k];
                r += w * p[0];
                g += w * p[1];
                b += w * p[2];
                a += w * p[3];
            }
            if (a >= 0.5f) {
                out[0] = (uint8_t)std::min(255.0f, r / a + 0.5f);
                out[1] = (uint8_t)std::min(255.0f, g / a + 0.5f);
                out[2] = (uint8_t)std::min(255.0f, b / a + 0.5f);
                out[3] = (uint8_t)std::min(255.0f, a + 0.5f);
            } else {
                out[0] = out[1] = out[2] = out[3] = 0;
            }
            out += 4;
        }
        wi += ty.count[y];
    }
}
