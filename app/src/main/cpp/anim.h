#pragma once

#include <cstddef>
#include <cstdint>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

struct MappedFile {
    const uint8_t* data = nullptr;
    size_t size = 0;

    bool open(const char* path) {
        int fd = ::open(path, O_RDONLY);
        if (fd < 0) return false;
        struct stat st {};
        if (fstat(fd, &st) != 0 || st.st_size <= 0) {
            close(fd);
            return false;
        }
        void* m = mmap(nullptr, (size_t)st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
        close(fd);
        if (m == MAP_FAILED) return false;
        data = (const uint8_t*)m;
        size = (size_t)st.st_size;
        return true;
    }

    ~MappedFile() {
        if (data) munmap((void*)data, size);
    }
};

// Browsers play frames of 10 ms or less at 100 ms; both decoders follow that so timing matches
// what the user saw in the source.
inline int fixDelay(int ms) { return ms <= 10 ? 100 : ms; }

// Decodes an animation frame by frame onto a full canvas of straight-alpha RGBA.
struct AnimDecoder {
    int width = 0, height = 0, frameCount = 0;
    int64_t durationMs = 0;
    const uint8_t* current = nullptr;  // canvas of the frame last returned by next()
    virtual ~AnimDecoder() = default;
    // Returns the frame's duration in ms, -1 at the end, -2 on a decode error. The canvas stays
    // valid until the next call.
    virtual int next(const uint8_t** rgba) = 0;
};

// Takes full-canvas straight-alpha RGBA frames with their start times.
struct AnimEncoder {
    virtual ~AnimEncoder() = default;
    virtual bool add(const uint8_t* rgba, int64_t tsMs) = 0;
    virtual bool finish(int64_t endMs) = 0;
};

struct GifOptions {
    int threshold;  // squared RGB distance below which a pixel keeps what is already on screen
    bool dither;
    uint8_t bg[3];  // what translucent pixels are blended onto when the animation is opaque
};

AnimDecoder* openGifDecoder(const char* path);
AnimDecoder* openWebpDecoder(const char* path);
AnimEncoder* openGifEncoder(const char* path, int w, int h, const GifOptions& options);
AnimEncoder* openWebpEncoder(const char* path, int w, int h, float quality, int method, bool lossless);
AnimEncoder* openGifskiEncoder(const char* path, int w, int h, int quality);
bool hasGifski();

void resizeRGBA(const uint8_t* src, int sw, int sh, uint8_t* dst, int dw, int dh);
