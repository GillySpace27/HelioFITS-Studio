#import <Foundation/Foundation.h>
#import <Metal/Metal.h>
#import <math.h>
#import <stdint.h>
#import <string.h>

// Metal compute implementations of HelioFITS Studio's per-frame filters (MGN, exact FP16 RHEF,
// and fused MGN -> RHEF 100%). Compiled into libjhvmetalhost.dylib on macOS so Apple Silicon
// GPUs run heavy 4K filtering in a few milliseconds without redlining the CPU. Non-macOS
// platforms and headless environments without a Metal device fall back to the Java CPU path.

typedef struct {
    uint32_t width;
    uint32_t height;
    int32_t r0;
    int32_t r1;
    int32_t r2;
    float w0Hi, w0Lo;
    float w1Hi, w1Lo;
    float w2Hi, w2Lo;
    float scaleWeight;
    uint32_t pad0;
} MgnParams;

typedef struct {
    uint32_t width;
    uint32_t height;
    uint32_t numBins;
    uint32_t minBinCount;
    float pixXHi, pixXLo;
    float pixYHi, pixYLo;
    float llxHi, llxLo;
    float llyHi, llyLo;
    float invBwHi, invBwLo;
} RhefParams;

static inline void split_double(double v, float *hi, float *lo) {
    float h = (float)v;
    *hi = h;
    *lo = (float)(v - (double)h);
}

static NSString *const kFilterShaderSource = @""
"#include <metal_stdlib>\n"
"using namespace metal;\n"
"\n"
"struct MgnParams {\n"
"    uint width;\n"
"    uint height;\n"
"    int r0;\n"
"    int r1;\n"
"    int r2;\n"
"    float w0Hi, w0Lo;\n"
"    float w1Hi, w1Lo;\n"
"    float w2Hi, w2Lo;\n"
"    float scaleWeight;\n"
"    uint pad0;\n"
"};\n"
"\n"
"struct RhefParams {\n"
"    uint width;\n"
"    uint height;\n"
"    uint numBins;\n"
"    uint minBinCount;\n"
"    float pixXHi, pixXLo;\n"
"    float pixYHi, pixYLo;\n"
"    float llxHi, llxLo;\n"
"    float llyHi, llyLo;\n"
"    float invBwHi, invBwLo;\n"
"};\n"
"\n"
"// --- Double-float (48-bit mantissa) helpers for exact prefix sums and RHEF bin geometry ---\n"
"struct df { float hi; float lo; };\n"
"\n"
"inline df df_two_sum(float a, float b) {\n"
"    float s = a + b;\n"
"    float v = s - a;\n"
"    float e = (a - (s - v)) + (b - v);\n"
"    return {s, e};\n"
"}\n"
"\n"
"inline df df_add(df a, df b) {\n"
"    df s = df_two_sum(a.hi, b.hi);\n"
"    float lo = s.lo + a.lo + b.lo;\n"
"    return df_two_sum(s.hi, lo);\n"
"}\n"
"\n"
"inline df df_sub(df a, df b) {\n"
"    return df_add(a, {-b.hi, -b.lo});\n"
"}\n"
"\n"
"inline df df_mul(df a, df b) {\n"
"    float p = a.hi * b.hi;\n"
"    float e = fma(a.hi, b.hi, -p) + (a.hi * b.lo + a.lo * b.hi);\n"
"    return df_two_sum(p, e);\n"
"}\n"
"\n"
"inline df df_sqrt(df a) {\n"
"    if (a.hi <= 0.0f) return {0.0f, 0.0f};\n"
"    float x = sqrt(a.hi);\n"
"    df x2 = df_mul({x, 0.0f}, {x, 0.0f});\n"
"    df rem = df_sub(a, x2);\n"
"    float corr = (rem.hi + rem.lo) / (2.0f * x);\n"
"    return df_two_sum(x, corr);\n"
"}\n"
"\n"
"// Reflect index into [0, N - 1], matching FilterMGN.GaussFilter.extension.\n"
"inline int reflect_idx(int N, int n) {\n"
"    while (n < 0 || n >= N) {\n"
"        if (n < 0) n = -1 - n;\n"
"        else n = 2 * N - 1 - n;\n"
"    }\n"
"    return n;\n"
"}\n"
"\n"
"// --- MGN kernels ---\n"
"\n"
"kernel void f16_to_f32(\n"
"    device const ushort *src [[buffer(0)]],\n"
"    device float *dst [[buffer(1)]],\n"
"    constant uint &count [[buffer(2)]],\n"
"    uint gid [[thread_position_in_grid]])\n"
"{\n"
"    if (gid < count)\n"
"        dst[gid] = float(as_type<half>(src[gid]));\n"
"}\n"
"\n"
"kernel void f32_to_f16_unclamped(\n"
"    device const float *src [[buffer(0)]],\n"
"    device ushort *dst [[buffer(1)]],\n"
"    constant uint &count [[buffer(2)]],\n"
"    uint gid [[thread_position_in_grid]])\n"
"{\n"
"    if (gid < count)\n"
"        dst[gid] = as_type<ushort>(half(src[gid]));\n"
"}\n"
"\n"
"// Coalesced 32x32 transpose (bank-conflict-free +1 padding).\n"
"kernel void transpose_f32(\n"
"    device const float *src [[buffer(0)]],\n"
"    device float *dst [[buffer(1)]],\n"
"    constant uint2 &dims [[buffer(2)]],\n"
"    uint2 gid [[thread_position_in_grid]],\n"
"    uint2 tid [[thread_position_in_threadgroup]],\n"
"    uint2 tgid [[threadgroup_position_in_grid]])\n"
"{\n"
"    threadgroup float tile[32][33];\n"
"    uint w = dims.x;\n"
"    uint h = dims.y;\n"
"    uint x = tgid.x * 32 + tid.x;\n"
"    uint y = tgid.y * 32 + tid.y;\n"
"    if (x < w && y < h)\n"
"        tile[tid.y][tid.x] = src[y * w + x];\n"
"    threadgroup_barrier(mem_flags::mem_threadgroup);\n"
"    uint ox = tgid.y * 32 + tid.x;\n"
"    uint oy = tgid.x * 32 + tid.y;\n"
"    if (ox < h && oy < w)\n"
"        dst[oy * h + ox] = tile[tid.x][tid.y];\n"
"}\n"
"\n"
"// Horizontal 3-box Gaussian blur with double-float prefix sums in threadgroup memory.\n"
"// Tile = 256 output pixels per threadgroup (256 threads for full latency hiding on loads/eval;\n"
"// 1 simdgroup runs the exact df prefix scan via register simd_shuffle_up with zero extra barriers).\n"
"// Max halo r0 = 153 -> max 564 elements.\n"
"constant uint MGN_TG = 256;\n"
"constant uint MGN_MAX_TILE = 640;\n"
"\n"
"inline void mgn_tile_prefix(\n"
"    device const float *row,\n"
"    int width,\n"
"    int xStart,\n"
"    int pad,\n"
"    int tileLen,\n"
"    uint tid,\n"
"    threadgroup float *pHi,\n"
"    threadgroup float *pLo)\n"
"{\n"
"    // Load reflected tile values into pHi.\n"
"    for (int i = int(tid); i < tileLen; i += int(MGN_TG)) {\n"
"        int sx = reflect_idx(width, xStart - pad + i);\n"
"        pHi[i] = row[sx];\n"
"    }\n"
"    threadgroup_barrier(mem_flags::mem_threadgroup);\n"
"\n"
"    // 1-simdgroup (32-lane) chunked double-float scan using register simd_shuffle_up.\n"
"    if (tid < 32u) {\n"
"        int chunk = (tileLen + 31) / 32;\n"
"        int s0 = int(tid) * chunk;\n"
"        int s1 = min(s0 + chunk, tileLen);\n"
"        df acc = {0.0f, 0.0f};\n"
"        for (int i = s0; i < s1; i++) {\n"
"            acc = df_add(acc, {pHi[i], 0.0f});\n"
"            pHi[i] = acc.hi;\n"
"            pLo[i] = acc.lo;\n"
"        }\n"
"        // 5-step inclusive prefix scan of acc across the 32 SIMD lanes in exact df.\n"
"        df tot = acc;\n"
"        for (ushort delta = 1u; delta < 32u; delta <<= 1u) {\n"
"            float otherHi = simd_shuffle_up(tot.hi, delta);\n"
"            float otherLo = simd_shuffle_up(tot.lo, delta);\n"
"            if (tid >= delta) {\n"
"                tot = df_add({otherHi, otherLo}, tot);\n"
"            }\n"
"        }\n"
"        float offHi = simd_shuffle_up(tot.hi, 1u);\n"
"        float offLo = simd_shuffle_up(tot.lo, 1u);\n"
"        if (tid > 0u) {\n"
"            df off = {offHi, offLo};\n"
"            for (int i = s0; i < s1; i++) {\n"
"                df v = df_add({pHi[i], pLo[i]}, off);\n"
"                pHi[i] = v.hi;\n"
"                pLo[i] = v.lo;\n"
"            }\n"
"        }\n"
"    }\n"
"    threadgroup_barrier(mem_flags::mem_threadgroup);\n"
"}\n"
"\n"
"inline float mgn_eval_box(\n"
"    int center,\n"
"    constant MgnParams &p,\n"
"    threadgroup const float *pHi,\n"
"    threadgroup const float *pLo)\n"
"{\n"
"    df d0 = df_sub({pHi[center + p.r0], pLo[center + p.r0]}, {pHi[center - p.r0 - 1], pLo[center - p.r0 - 1]});\n"
"    df d1 = df_sub({pHi[center + p.r1], pLo[center + p.r1]}, {pHi[center - p.r1 - 1], pLo[center - p.r1 - 1]});\n"
"    df d2 = df_sub({pHi[center + p.r2], pLo[center + p.r2]}, {pHi[center - p.r2 - 1], pLo[center - p.r2 - 1]});\n"
"    df t0 = df_mul({p.w0Hi, p.w0Lo}, d0);\n"
"    df t1 = df_mul({p.w1Hi, p.w1Lo}, d1);\n"
"    df t2 = df_mul({p.w2Hi, p.w2Lo}, d2);\n"
"    df total = df_add(df_add(t0, t1), t2);\n"
"    return total.hi + total.lo;\n"
"}\n"
"\n"
"kernel void mgn_blur_h(\n"
"    device const float *src [[buffer(0)]],\n"
"    device float *dst [[buffer(1)]],\n"
"    constant MgnParams &p [[buffer(2)]],\n"
"    uint2 tgid [[threadgroup_position_in_grid]],\n"
"    uint2 tid2 [[thread_position_in_threadgroup]])\n"
"{\n"
"    threadgroup float pHi[MGN_MAX_TILE];\n"
"    threadgroup float pLo[MGN_MAX_TILE];\n"
"    uint tid = tid2.x;\n"
"    uint y = tgid.y;\n"
"    if (y >= p.height) return;\n"
"    int width = int(p.width);\n"
"    int xStart = int(tgid.x * MGN_TG);\n"
"    int pad = p.r0 + 1;\n"
"    int outCount = min(int(MGN_TG), width - xStart);\n"
"    if (outCount <= 0) return;\n"
"    int tileLen = outCount + 2 * pad;\n"
"    device const float *row = src + y * p.width;\n"
"    mgn_tile_prefix(row, width, xStart, pad, tileLen, tid, pHi, pLo);\n"
"    if (int(tid) < outCount) {\n"
"        dst[y * p.width + uint(xStart) + tid] = mgn_eval_box(pad + int(tid), p, pHi, pLo);\n"
"    }\n"
"}\n"
"\n"
"// Fused vertical blur (on transposed buffer) + subtract + square.\n"
"kernel void mgn_blur_h_sub_sq(\n"
"    device const float *src [[buffer(0)]],\n"
"    device const float *dataT [[buffer(1)]],\n"
"    device float *convT [[buffer(2)]],\n"
"    device float *conv2T [[buffer(3)]],\n"
"    constant MgnParams &p [[buffer(4)]],\n"
"    uint2 tgid [[threadgroup_position_in_grid]],\n"
"    uint2 tid2 [[thread_position_in_threadgroup]])\n"
"{\n"
"    threadgroup float pHi[MGN_MAX_TILE];\n"
"    threadgroup float pLo[MGN_MAX_TILE];\n"
"    uint tid = tid2.x;\n"
"    uint y = tgid.y;\n"
"    if (y >= p.height) return;\n"
"    int width = int(p.width);\n"
"    int xStart = int(tgid.x * MGN_TG);\n"
"    int pad = p.r0 + 1;\n"
"    int outCount = min(int(MGN_TG), width - xStart);\n"
"    if (outCount <= 0) return;\n"
"    int tileLen = outCount + 2 * pad;\n"
"    device const float *row = src + y * p.width;\n"
"    mgn_tile_prefix(row, width, xStart, pad, tileLen, tid, pHi, pLo);\n"
"    if (int(tid) < outCount) {\n"
"        uint idx = y * p.width + uint(xStart) + tid;\n"
"        float blurred = mgn_eval_box(pad + int(tid), p, pHi, pLo);\n"
"        float v = dataT[idx] - blurred;\n"
"        convT[idx] = v;\n"
"        conv2T[idx] = v * v;\n"
"    }\n"
"}\n"
"\n"
"// Fused vertical blur of conv2 (transposed) + normalize + accumulate into accumT.\n"
"kernel void mgn_blur_h_accum(\n"
"    device const float *src [[buffer(0)]],\n"
"    device const float *convT [[buffer(1)]],\n"
"    device float *accumT [[buffer(2)]],\n"
"    constant MgnParams &p [[buffer(3)]],\n"
"    uint2 tgid [[threadgroup_position_in_grid]],\n"
"    uint2 tid2 [[thread_position_in_threadgroup]])\n"
"{\n"
"    threadgroup float pHi[MGN_MAX_TILE];\n"
"    threadgroup float pLo[MGN_MAX_TILE];\n"
"    uint tid = tid2.x;\n"
"    uint y = tgid.y;\n"
"    if (y >= p.height) return;\n"
"    int width = int(p.width);\n"
"    int xStart = int(tgid.x * MGN_TG);\n"
"    int pad = p.r0 + 1;\n"
"    int outCount = min(int(MGN_TG), width - xStart);\n"
"    if (outCount <= 0) return;\n"
"    int tileLen = outCount + 2 * pad;\n"
"    device const float *row = src + y * p.width;\n"
"    mgn_tile_prefix(row, width, xStart, pad, tileLen, tid, pHi, pLo);\n"
"    if (int(tid) < outCount) {\n"
"        uint idx = y * p.width + uint(xStart) + tid;\n"
"        float v2 = mgn_eval_box(pad + int(tid), p, pHi, pLo);\n"
"        float add = (v2 <= 0.0f) ? 0.0f : (p.scaleWeight * convT[idx] / sqrt(v2));\n"
"        accumT[idx] = (p.pad0 == 0u) ? add : (accumT[idx] + add);\n"
"    }\n"
"}\n"
"\n"
"// Final transpose + mix (0.03 * accumT + 0.97 * dataT) -> float32 output.\n"
"kernel void mgn_finalize_f32(\n"
"    device const float *accumT [[buffer(0)]],\n"
"    device const float *dataT [[buffer(1)]],\n"
"    device float *out [[buffer(2)]],\n"
"    constant uint2 &dims [[buffer(3)]],\n"
"    uint2 tid [[thread_position_in_threadgroup]],\n"
"    uint2 tgid [[threadgroup_position_in_grid]])\n"
"{\n"
"    threadgroup float tile[32][33];\n"
"    // accumT and dataT have dimensions (height x width), i.e., row-major in transposed space.\n"
"    uint tw = dims.y;\n"
"    uint th = dims.x;\n"
"    uint x = tgid.x * 32 + tid.x;\n"
"    uint y = tgid.y * 32 + tid.y;\n"
"    if (x < tw && y < th) {\n"
"        uint i = y * tw + x;\n"
"        tile[tid.y][tid.x] = accumT[i] * 0.03f + dataT[i] * 0.97f;\n"
"    }\n"
"    threadgroup_barrier(mem_flags::mem_threadgroup);\n"
"    uint ox = tgid.y * 32 + tid.x;\n"
"    uint oy = tgid.x * 32 + tid.y;\n"
"    if (ox < dims.x && oy < dims.y)\n"
"        out[oy * dims.x + ox] = tile[tid.x][tid.y];\n"
"}\n"
"\n"
"// Final transpose + mix -> clamped [0,1] half output (for standalone MGN) or unclamped half (for MGN->RHEF).\n"
"kernel void mgn_finalize_f16(\n"
"    device const float *accumT [[buffer(0)]],\n"
"    device const float *dataT [[buffer(1)]],\n"
"    device ushort *out [[buffer(2)]],\n"
"    constant uint3 &dimsClamp [[buffer(3)]],\n"
"    uint2 tid [[thread_position_in_threadgroup]],\n"
"    uint2 tgid [[threadgroup_position_in_grid]])\n"
"{\n"
"    threadgroup float tile[32][33];\n"
"    uint w = dimsClamp.x;\n"
"    uint h = dimsClamp.y;\n"
"    uint doClamp = dimsClamp.z;\n"
"    uint x = tgid.x * 32 + tid.x;\n"
"    uint y = tgid.y * 32 + tid.y;\n"
"    if (x < h && y < w) {\n"
"        uint i = y * h + x;\n"
"        float v = accumT[i] * 0.03f + dataT[i] * 0.97f;\n"
"        if (doClamp && !isnan(v)) v = clamp(v, 0.0f, 1.0f);\n"
"        tile[tid.y][tid.x] = v;\n"
"    }\n"
"    threadgroup_barrier(mem_flags::mem_threadgroup);\n"
"    uint ox = tgid.y * 32 + tid.x;\n"
"    uint oy = tgid.x * 32 + tid.y;\n"
"    if (ox < w && oy < h)\n"
"        out[oy * w + ox] = as_type<ushort>(half(tile[tid.x][tid.y]));\n"
"}\n"
"\n"
"// --- Exact FP16 RHEF kernels (oRHEF-2.0 hfstudio-java parity) ---\n"
"\n"
"inline uint rhef_bin_of(uint x, uint y, constant RhefParams &p) {\n"
"    df xOff = df_mul({float(x) + 0.5f, 0.0f}, {p.pixXHi, p.pixXLo});\n"
"    df dx = df_add({p.llxHi, p.llxLo}, xOff);\n"
"    df yOff = df_mul({float(y) + 0.5f, 0.0f}, {p.pixYHi, p.pixYLo});\n"
"    df dy = df_add({p.llyHi, p.llyLo}, yOff);\n"
"    df r2 = df_add(df_mul(dx, dx), df_mul(dy, dy));\n"
"    df r = df_sqrt(r2);\n"
"    df b = df_mul(r, {p.invBwHi, p.invBwLo});\n"
"    // Exact floor of double-float {b.hi, b.lo}: plain float(b.hi + b.lo) loses b.lo when b.hi is an integer.\n"
"    float fl = floor(b.hi);\n"
"    int bi = int(fl);\n"
"    if (fl == b.hi && b.lo < 0.0f) bi -= 1;\n"
"    if (bi < 0) bi = 0;\n"
"    if (uint(bi) >= p.numBins) bi = int(p.numBins - 1);\n"
"    return uint(bi);\n"
"}\n"
"\n"
"inline ushort clamp_half_01(ushort bits) {\n"
"    if (bits <= 0x3C00u) return bits;\n"
"    if (bits <= 0x7C00u) return 0x3C00u;\n"
"    if ((bits & 0x7FFFu) > 0x7C00u) return bits;\n"
"    return 0x0000u;\n"
"}\n"
"\n"
"// Pass 1: copy clamped fallback values to out, and count positive pixels (0x0001..0x7C00) per annulus.\n"
"kernel void rhef_count_bins(\n"
"    device const ushort *inHalves [[buffer(0)]],\n"
"    device ushort *outHalves [[buffer(1)]],\n"
"    device ushort *binOf [[buffer(2)]],\n"
"    device atomic_uint *binCounts [[buffer(3)]],\n"
"    constant RhefParams &p [[buffer(4)]],\n"
"    uint2 gid [[thread_position_in_grid]])\n"
"{\n"
"    if (gid.x >= p.width || gid.y >= p.height) return;\n"
"    uint idx = gid.y * p.width + gid.x;\n"
"    ushort h = inHalves[idx];\n"
"    outHalves[idx] = clamp_half_01(h);\n"
"    if (h >= 0x0001u && h <= 0x7C00u) {\n"
"        uint b = rhef_bin_of(gid.x, gid.y, p);\n"
"        binOf[idx] = ushort(b);\n"
"        atomic_fetch_add_explicit(&binCounts[b], 1u, memory_order_relaxed);\n"
"    } else {\n"
"        binOf[idx] = 0xFFFFu;\n"
"    }\n"
"}\n"
"\n"
"// Pass 2: single-threadgroup exclusive prefix sum over binCounts[0..numBins-1] -> offsets[0..numBins].\n"
"kernel void rhef_prefix_bins(\n"
"    device const uint *binCounts [[buffer(0)]],\n"
"    device uint *offsets [[buffer(1)]],\n"
"    device uint *cursors [[buffer(2)]],\n"
"    constant RhefParams &p [[buffer(3)]],\n"
"    uint tid [[thread_position_in_threadgroup]])\n"
"{\n"
"    if (tid != 0) return;\n"
"    uint acc = 0;\n"
"    for (uint b = 0; b < p.numBins; b++) {\n"
"        offsets[b] = acc;\n"
"        cursors[b] = acc;\n"
"        acc += binCounts[b];\n"
"    }\n"
"    offsets[p.numBins] = acc;\n"
"}\n"
"\n"
"// Pass 3: scatter positive pixels into contiguous per-annulus slices.\n"
"kernel void rhef_gather_annuli(\n"
"    device const ushort *inHalves [[buffer(0)]],\n"
"    device const ushort *binOf [[buffer(1)]],\n"
"    device atomic_uint *cursors [[buffer(2)]],\n"
"    device ushort *annVal [[buffer(3)]],\n"
"    device uint *annIdx [[buffer(4)]],\n"
"    constant RhefParams &p [[buffer(5)]],\n"
"    uint gid [[thread_position_in_grid]])\n"
"{\n"
"    uint total = p.width * p.height;\n"
"    if (gid >= total) return;\n"
"    ushort b = binOf[gid];\n"
"    if (b == 0xFFFFu) return;\n"
"    uint slot = atomic_fetch_add_explicit(&cursors[b], 1u, memory_order_relaxed);\n"
"    annVal[slot] = inHalves[gid];\n"
"    annIdx[slot] = gid;\n"
"}\n"
"\n"
"// Pass 4: exact 2-level FP16 histogram ranking, 1 threadgroup (256 threads) per annulus.\n"
"// Level 1 buckets by high 7 bits (0..124); Level 2 histograms low 8 bits (0..255) per non-empty bucket.\n"
"// Exact average tie rank: 0.5 * (2 * cumulative + count - 1) / (n - 1), bit-exact to FilterRHEF.java.\n"
"kernel void rhef_rank_annuli(\n"
"    device const ushort *annVal [[buffer(0)]],\n"
"    device const uint *annIdx [[buffer(1)]],\n"
"    device const uint *offsets [[buffer(2)]],\n"
"    device ushort *tmpVal [[buffer(3)]],\n"
"    device uint *tmpIdx [[buffer(4)]],\n"
"    device ushort *outHalves [[buffer(5)]],\n"
"    constant RhefParams &p [[buffer(6)]],\n"
"    uint tgid [[threadgroup_position_in_grid]],\n"
"    uint tid [[thread_position_in_threadgroup]],\n"
"    uint lid [[thread_index_in_simdgroup]],\n"
"    uint sid [[simdgroup_index_in_threadgroup]],\n"
"    uint simdSize [[threads_per_simdgroup]])\n"
"{\n"
"    uint b = tgid;\n"
"    if (b >= p.numBins) return;\n"
"    uint lo = offsets[b];\n"
"    uint hi = offsets[b + 1];\n"
"    uint n = hi - lo;\n"
"    if (n < p.minBinCount) return;\n"
"\n"
"    threadgroup atomic_uint hiCount[128];\n"
"    threadgroup uint hiOff[129];\n"
"    threadgroup atomic_uint hiCur[128];\n"
"    threadgroup atomic_uint loCount[256];\n"
"    threadgroup uint loCum[256];\n"
"\n"
"    if (tid < 128) {\n"
"        atomic_store_explicit(&hiCount[tid], 0u, memory_order_relaxed);\n"
"    }\n"
"    threadgroup_barrier(mem_flags::mem_threadgroup);\n"
"\n"
"    for (uint i = tid; i < n; i += 256u) {\n"
"        uint hb = uint(annVal[lo + i]) >> 8u;\n"
"        atomic_fetch_add_explicit(&hiCount[hb], 1u, memory_order_relaxed);\n"
"    }\n"
"    threadgroup_barrier(mem_flags::mem_threadgroup);\n"
"\n"
"    if (tid == 0) {\n"
"        uint acc = 0;\n"
"        for (uint hb = 0; hb < 128u; hb++) {\n"
"            hiOff[hb] = acc;\n"
"            atomic_store_explicit(&hiCur[hb], acc, memory_order_relaxed);\n"
"            acc += atomic_load_explicit(&hiCount[hb], memory_order_relaxed);\n"
"        }\n"
"        hiOff[128] = acc;\n"
"    }\n"
"    threadgroup_barrier(mem_flags::mem_threadgroup);\n"
"\n"
"    for (uint i = tid; i < n; i += 256u) {\n"
"        ushort v = annVal[lo + i];\n"
"        uint hb = uint(v) >> 8u;\n"
"        uint dst = atomic_fetch_add_explicit(&hiCur[hb], 1u, memory_order_relaxed);\n"
"        tmpVal[lo + dst] = v;\n"
"        tmpIdx[lo + dst] = annIdx[lo + i];\n"
"    }\n"
"    threadgroup_barrier(mem_flags::mem_threadgroup);\n"
"\n"
"    float invRange = 1.0f / float(n - 1u);\n"
"    for (uint hb = 0; hb <= 0x7Cu; hb++) {\n"
"        uint bLo = hiOff[hb];\n"
"        uint bHi = hiOff[hb + 1];\n"
"        if (bLo == bHi) continue;\n"
"\n"
"        atomic_store_explicit(&loCount[tid], 0u, memory_order_relaxed);\n"
"        threadgroup_barrier(mem_flags::mem_threadgroup);\n"
"\n"
"        for (uint i = bLo + tid; i < bHi; i += 256u) {\n"
"            uint lb = uint(tmpVal[lo + i]) & 0xFFu;\n"
"            atomic_fetch_add_explicit(&loCount[lb], 1u, memory_order_relaxed);\n"
"        }\n"
"        threadgroup_barrier(mem_flags::mem_threadgroup);\n"
"\n"
"        // Fast 2-level simd prefix sum over 256 counts (works for any simdgroup width 8/16/32/64).\n"
"        threadgroup uint sgSum[32];\n"
"        uint c = atomic_load_explicit(&loCount[tid], memory_order_relaxed);\n"
"        uint excl = simd_prefix_exclusive_sum(c);\n"
"        if (lid == simdSize - 1u)\n"
"            sgSum[sid] = excl + c;\n"
"        threadgroup_barrier(mem_flags::mem_threadgroup);\n"
"        if (tid == 0u) {\n"
"            uint numSg = 256u / simdSize;\n"
"            uint acc = 0u;\n"
"            for (uint s = 0u; s < numSg; s++) {\n"
"                uint v = sgSum[s];\n"
"                sgSum[s] = acc;\n"
"                acc += v;\n"
"            }\n"
"        }\n"
"        threadgroup_barrier(mem_flags::mem_threadgroup);\n"
"        loCum[tid] = excl + sgSum[sid];\n"
"        threadgroup_barrier(mem_flags::mem_threadgroup);\n"
"\n"
"        for (uint i = bLo + tid; i < bHi; i += 256u) {\n"
"            uint lb = uint(tmpVal[lo + i]) & 0xFFu;\n"
"            uint cnt = atomic_load_explicit(&loCount[lb], memory_order_relaxed);\n"
"            uint cum = bLo + loCum[lb];\n"
"            float rank = 0.5f * float(2u * cum + cnt - 1u) * invRange;\n"
"            outHalves[tmpIdx[lo + i]] = as_type<ushort>(half(clamp(rank, 0.0f, 1.0f)));\n"
"        }\n"
"        threadgroup_barrier(mem_flags::mem_threadgroup);\n"
"    }\n"
"}\n";

@interface JHVMetalFilterEngine : NSObject
@property(nonatomic, strong) id<MTLDevice> device;
@property(nonatomic, strong) id<MTLCommandQueue> queue;
@property(nonatomic, strong) id<MTLComputePipelineState> pF16ToF32;
@property(nonatomic, strong) id<MTLComputePipelineState> pF32ToF16;
@property(nonatomic, strong) id<MTLComputePipelineState> pTranspose;
@property(nonatomic, strong) id<MTLComputePipelineState> pMgnBlurH;
@property(nonatomic, strong) id<MTLComputePipelineState> pMgnBlurHSubSq;
@property(nonatomic, strong) id<MTLComputePipelineState> pMgnBlurHAccum;
@property(nonatomic, strong) id<MTLComputePipelineState> pMgnFinalizeF32;
@property(nonatomic, strong) id<MTLComputePipelineState> pMgnFinalizeF16;
@property(nonatomic, strong) id<MTLComputePipelineState> pRhefCount;
@property(nonatomic, strong) id<MTLComputePipelineState> pRhefPrefix;
@property(nonatomic, strong) id<MTLComputePipelineState> pRhefGather;
@property(nonatomic, strong) id<MTLComputePipelineState> pRhefRank;

// Reusable scratch buffers (serialized by lock) so repeated frames allocate 0 GPU buffers.
@property(nonatomic, assign) size_t mgnCapPixels;
@property(nonatomic, strong) id<MTLBuffer> bufData;
@property(nonatomic, strong) id<MTLBuffer> bufDataT;
@property(nonatomic, strong) id<MTLBuffer> bufTmp;
@property(nonatomic, strong) id<MTLBuffer> bufConvT;
@property(nonatomic, strong) id<MTLBuffer> bufConv2T;
@property(nonatomic, strong) id<MTLBuffer> bufAccumT;
@property(nonatomic, strong) id<MTLBuffer> bufOut;

@property(nonatomic, assign) size_t rhefCapPixels;
@property(nonatomic, assign) size_t rhefCapBins;
@property(nonatomic, strong) id<MTLBuffer> bufInF16;
@property(nonatomic, strong) id<MTLBuffer> bufOutF16;
@property(nonatomic, strong) id<MTLBuffer> bufBinOf;
@property(nonatomic, strong) id<MTLBuffer> bufBinCounts;
@property(nonatomic, strong) id<MTLBuffer> bufOffsets;
@property(nonatomic, strong) id<MTLBuffer> bufCursors;
@property(nonatomic, strong) id<MTLBuffer> bufAnnVal;
@property(nonatomic, strong) id<MTLBuffer> bufAnnIdx;
@property(nonatomic, strong) id<MTLBuffer> bufTmpVal;
@property(nonatomic, strong) id<MTLBuffer> bufTmpIdx;
@end

@implementation JHVMetalFilterEngine
@end

static JHVMetalFilterEngine *gEngine = nil;
static dispatch_once_t gEngineOnce;
static NSLock *gEngineLock = nil;

static id<MTLComputePipelineState> make_pipeline(id<MTLDevice> dev, id<MTLLibrary> lib, NSString *name) {
    id<MTLFunction> fn = [lib newFunctionWithName:name];
    if (fn == nil) {
        NSLog(@"jhv_metal_filters: missing kernel %@", name);
        return nil;
    }
    NSError *err = nil;
    id<MTLComputePipelineState> ps = [dev newComputePipelineStateWithFunction:fn error:&err];
    if (ps == nil) {
        NSLog(@"jhv_metal_filters: pipeline %@ failed: %@", name, err);
    }
    return ps;
}

static JHVMetalFilterEngine *filter_engine(void) {
    dispatch_once(&gEngineOnce, ^{
        @autoreleasepool {
            gEngineLock = [NSLock new];
            id<MTLDevice> dev = MTLCreateSystemDefaultDevice();
            if (dev == nil) return;
            id<MTLCommandQueue> q = [dev newCommandQueue];
            if (q == nil) return;
            NSError *err = nil;
            MTLCompileOptions *opts = [MTLCompileOptions new];
            // Disable fast-math so Dekker two-sum / double-float error terms are preserved intact.
            if (@available(macOS 15.0, *)) {
                opts.mathMode = MTLMathModeSafe;
            } else {
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wdeprecated-declarations"
                opts.fastMathEnabled = NO;
#pragma clang diagnostic pop
            }
            id<MTLLibrary> lib = [dev newLibraryWithSource:kFilterShaderSource options:opts error:&err];
            if (lib == nil) {
                NSLog(@"jhv_metal_filters: shader compile failed: %@", err);
                return;
            }
            JHVMetalFilterEngine *eng = [JHVMetalFilterEngine new];
            eng.device = dev;
            eng.queue = q;
            eng.pF16ToF32 = make_pipeline(dev, lib, @"f16_to_f32");
            eng.pF32ToF16 = make_pipeline(dev, lib, @"f32_to_f16_unclamped");
            eng.pTranspose = make_pipeline(dev, lib, @"transpose_f32");
            eng.pMgnBlurH = make_pipeline(dev, lib, @"mgn_blur_h");
            eng.pMgnBlurHSubSq = make_pipeline(dev, lib, @"mgn_blur_h_sub_sq");
            eng.pMgnBlurHAccum = make_pipeline(dev, lib, @"mgn_blur_h_accum");
            eng.pMgnFinalizeF32 = make_pipeline(dev, lib, @"mgn_finalize_f32");
            eng.pMgnFinalizeF16 = make_pipeline(dev, lib, @"mgn_finalize_f16");
            eng.pRhefCount = make_pipeline(dev, lib, @"rhef_count_bins");
            eng.pRhefPrefix = make_pipeline(dev, lib, @"rhef_prefix_bins");
            eng.pRhefGather = make_pipeline(dev, lib, @"rhef_gather_annuli");
            eng.pRhefRank = make_pipeline(dev, lib, @"rhef_rank_annuli");
            if (!eng.pF16ToF32 || !eng.pF32ToF16 || !eng.pTranspose || !eng.pMgnBlurH ||
                !eng.pMgnBlurHSubSq || !eng.pMgnBlurHAccum || !eng.pMgnFinalizeF32 ||
                !eng.pMgnFinalizeF16 || !eng.pRhefCount || !eng.pRhefPrefix ||
                !eng.pRhefGather || !eng.pRhefRank || eng.pMgnBlurH.threadExecutionWidth < 32) {
                return;
            }
            gEngine = eng;
        }
    });
    return gEngine;
}

static BOOL ensure_mgn_buffers(JHVMetalFilterEngine *eng, size_t pixels) {
    if (pixels <= eng.mgnCapPixels) return YES;
    size_t f32Bytes = pixels * sizeof(float);
    MTLResourceOptions priv = MTLResourceStorageModePrivate;
    MTLResourceOptions shared = MTLResourceStorageModeShared;
    eng.bufData = [eng.device newBufferWithLength:f32Bytes options:shared];
    eng.bufOut = [eng.device newBufferWithLength:f32Bytes options:shared];
    eng.bufDataT = [eng.device newBufferWithLength:f32Bytes options:priv];
    eng.bufTmp = [eng.device newBufferWithLength:f32Bytes options:priv];
    eng.bufConvT = [eng.device newBufferWithLength:f32Bytes options:priv];
    eng.bufConv2T = [eng.device newBufferWithLength:f32Bytes options:priv];
    eng.bufAccumT = [eng.device newBufferWithLength:f32Bytes options:priv];
    if (!eng.bufData || !eng.bufOut || !eng.bufDataT || !eng.bufTmp ||
        !eng.bufConvT || !eng.bufConv2T || !eng.bufAccumT) {
        eng.mgnCapPixels = 0;
        return NO;
    }
    eng.mgnCapPixels = pixels;
    return YES;
}

static BOOL ensure_rhef_buffers(JHVMetalFilterEngine *eng, size_t pixels, size_t numBins) {
    if (pixels > eng.rhefCapPixels) {
        MTLResourceOptions priv = MTLResourceStorageModePrivate;
        MTLResourceOptions shared = MTLResourceStorageModeShared;
        eng.bufInF16 = [eng.device newBufferWithLength:pixels * sizeof(uint16_t) options:shared];
        eng.bufOutF16 = [eng.device newBufferWithLength:pixels * sizeof(uint16_t) options:shared];
        eng.bufBinOf = [eng.device newBufferWithLength:pixels * sizeof(uint16_t) options:priv];
        eng.bufAnnVal = [eng.device newBufferWithLength:pixels * sizeof(uint16_t) options:priv];
        eng.bufAnnIdx = [eng.device newBufferWithLength:pixels * sizeof(uint32_t) options:priv];
        eng.bufTmpVal = [eng.device newBufferWithLength:pixels * sizeof(uint16_t) options:priv];
        eng.bufTmpIdx = [eng.device newBufferWithLength:pixels * sizeof(uint32_t) options:priv];
        if (!eng.bufInF16 || !eng.bufOutF16 || !eng.bufBinOf || !eng.bufAnnVal ||
            !eng.bufAnnIdx || !eng.bufTmpVal || !eng.bufTmpIdx) {
            eng.rhefCapPixels = 0;
            return NO;
        }
        eng.rhefCapPixels = pixels;
    }
    if (numBins > eng.rhefCapBins) {
        size_t cap = numBins < 4096 ? 4096 : numBins;
        MTLResourceOptions priv = MTLResourceStorageModePrivate;
        eng.bufBinCounts = [eng.device newBufferWithLength:cap * sizeof(uint32_t) options:priv];
        eng.bufOffsets = [eng.device newBufferWithLength:(cap + 1) * sizeof(uint32_t) options:priv];
        eng.bufCursors = [eng.device newBufferWithLength:cap * sizeof(uint32_t) options:priv];
        if (!eng.bufBinCounts || !eng.bufOffsets || !eng.bufCursors) {
            eng.rhefCapBins = 0;
            return NO;
        }
        eng.rhefCapBins = cap;
    }
    return YES;
}

static void encode_transpose(id<MTLComputeCommandEncoder> enc, JHVMetalFilterEngine *eng,
                             id<MTLBuffer> src, id<MTLBuffer> dst, uint32_t w, uint32_t h) {
    uint32_t dims[2] = {w, h};
    [enc setComputePipelineState:eng.pTranspose];
    [enc setBuffer:src offset:0 atIndex:0];
    [enc setBuffer:dst offset:0 atIndex:1];
    [enc setBytes:dims length:sizeof(dims) atIndex:2];
    MTLSize tg = MTLSizeMake(32, 32, 1);
    MTLSize grid = MTLSizeMake((w + 31) / 32, (h + 31) / 32, 1);
    [enc dispatchThreadgroups:grid threadsPerThreadgroup:tg];
}

static void encode_mgn_core(id<MTLComputeCommandEncoder> enc, JHVMetalFilterEngine *eng,
                            uint32_t w, uint32_t h) {
    // Matches FilterMGN.java exactly: K=3, sigmas={1,4,16,64}, weights={0.125,0.25,0.5,1}.
    static const double sigmas[4] = {1.0, 4.0, 16.0, 64.0};
    static const float scaleWeights[4] = {0.125f, 0.25f, 0.5f, 1.0f};
    static const int radii0[3] = {76, 46, 23};
    static const double weights0[3] = {0.1618, 0.5502, 0.9495};
    const double sigma0 = 100.0 / M_PI;

    encode_transpose(enc, eng, eng.bufData, eng.bufDataT, w, h);

    MTLSize tgH = MTLSizeMake(256, 1, 1);
    MTLSize gridRow = MTLSizeMake((w + 255) / 256, h, 1);
    MTLSize gridCol = MTLSizeMake((h + 255) / 256, w, 1);

    for (int s = 0; s < 4; s++) {
        int r[3];
        double sum = 0.0;
        for (int k = 0; k < 3; k++) {
            r[k] = (int)(radii0[k] * (sigmas[s] / sigma0) + 0.5);
            sum += weights0[k] * (2 * r[k] + 1);
        }
        float w0Hi, w0Lo, w1Hi, w1Lo, w2Hi, w2Lo;
        split_double(weights0[0] / sum, &w0Hi, &w0Lo);
        split_double(weights0[1] / sum, &w1Hi, &w1Lo);
        split_double(weights0[2] / sum, &w2Hi, &w2Lo);
        MgnParams pRow = {
            w, h, r[0], r[1], r[2],
            w0Hi, w0Lo, w1Hi, w1Lo, w2Hi, w2Lo,
            scaleWeights[s], (uint32_t)s
        };
        MgnParams pCol = {
            h, w, r[0], r[1], r[2],
            w0Hi, w0Lo, w1Hi, w1Lo, w2Hi, w2Lo,
            scaleWeights[s], (uint32_t)s
        };

        // 1. Horizontal blur of data -> tmp (w x h)
        [enc setComputePipelineState:eng.pMgnBlurH];
        [enc setBuffer:eng.bufData offset:0 atIndex:0];
        [enc setBuffer:eng.bufTmp offset:0 atIndex:1];
        [enc setBytes:&pRow length:sizeof(pRow) atIndex:2];
        [enc dispatchThreadgroups:gridRow threadsPerThreadgroup:tgH];

        // 2. Transpose tmp (w x h) -> conv2T (h x w)
        encode_transpose(enc, eng, eng.bufTmp, eng.bufConv2T, w, h);

        // 3. Vertical blur of conv2T + subtract from dataT + square -> convT, tmp (all disjoint!)
        [enc setComputePipelineState:eng.pMgnBlurHSubSq];
        [enc setBuffer:eng.bufConv2T offset:0 atIndex:0];
        [enc setBuffer:eng.bufDataT offset:0 atIndex:1];
        [enc setBuffer:eng.bufConvT offset:0 atIndex:2];
        [enc setBuffer:eng.bufTmp offset:0 atIndex:3];
        [enc setBytes:&pCol length:sizeof(pCol) atIndex:4];
        [enc dispatchThreadgroups:gridCol threadsPerThreadgroup:tgH];

        // 4. Transpose tmp (h x w) -> conv2T (w x h)
        encode_transpose(enc, eng, eng.bufTmp, eng.bufConv2T, h, w);

        // 5. Horizontal blur of conv2T -> tmp (w x h)
        [enc setComputePipelineState:eng.pMgnBlurH];
        [enc setBuffer:eng.bufConv2T offset:0 atIndex:0];
        [enc setBuffer:eng.bufTmp offset:0 atIndex:1];
        [enc setBytes:&pRow length:sizeof(pRow) atIndex:2];
        [enc dispatchThreadgroups:gridRow threadsPerThreadgroup:tgH];

        // 6. Transpose tmp (w x h) -> conv2T (h x w)
        encode_transpose(enc, eng, eng.bufTmp, eng.bufConv2T, w, h);

        // 7. Vertical blur of conv2T + normalize + accumulate into accumT
        [enc setComputePipelineState:eng.pMgnBlurHAccum];
        [enc setBuffer:eng.bufConv2T offset:0 atIndex:0];
        [enc setBuffer:eng.bufConvT offset:0 atIndex:1];
        [enc setBuffer:eng.bufAccumT offset:0 atIndex:2];
        [enc setBytes:&pCol length:sizeof(pCol) atIndex:3];
        [enc dispatchThreadgroups:gridCol threadsPerThreadgroup:tgH];
    }
}

static void encode_rhef_passes(id<MTLCommandBuffer> cb, JHVMetalFilterEngine *eng,
                               id<MTLBuffer> inF16, id<MTLBuffer> outF16,
                               const RhefParams *rp) {
    uint32_t w = rp->width;
    uint32_t h = rp->height;
    uint32_t total = w * h;

    id<MTLBlitCommandEncoder> blit = [cb blitCommandEncoder];
    [blit fillBuffer:eng.bufBinCounts range:NSMakeRange(0, rp->numBins * sizeof(uint32_t)) value:0];
    [blit endEncoding];

    id<MTLComputeCommandEncoder> enc = [cb computeCommandEncoder];

    // Pass 1: count positive pixels per annulus & write clamped fallback to outF16.
    [enc setComputePipelineState:eng.pRhefCount];
    [enc setBuffer:inF16 offset:0 atIndex:0];
    [enc setBuffer:outF16 offset:0 atIndex:1];
    [enc setBuffer:eng.bufBinOf offset:0 atIndex:2];
    [enc setBuffer:eng.bufBinCounts offset:0 atIndex:3];
    [enc setBytes:rp length:sizeof(*rp) atIndex:4];
    [enc dispatchThreads:MTLSizeMake(w, h, 1) threadsPerThreadgroup:MTLSizeMake(16, 16, 1)];

    // Pass 2: prefix sum binCounts -> offsets & cursors.
    [enc setComputePipelineState:eng.pRhefPrefix];
    [enc setBuffer:eng.bufBinCounts offset:0 atIndex:0];
    [enc setBuffer:eng.bufOffsets offset:0 atIndex:1];
    [enc setBuffer:eng.bufCursors offset:0 atIndex:2];
    [enc setBytes:rp length:sizeof(*rp) atIndex:3];
    [enc dispatchThreadgroups:MTLSizeMake(1, 1, 1) threadsPerThreadgroup:MTLSizeMake(1, 1, 1)];

    // Pass 3: gather positive pixels into contiguous per-annulus slices.
    [enc setComputePipelineState:eng.pRhefGather];
    [enc setBuffer:inF16 offset:0 atIndex:0];
    [enc setBuffer:eng.bufBinOf offset:0 atIndex:1];
    [enc setBuffer:eng.bufCursors offset:0 atIndex:2];
    [enc setBuffer:eng.bufAnnVal offset:0 atIndex:3];
    [enc setBuffer:eng.bufAnnIdx offset:0 atIndex:4];
    [enc setBytes:rp length:sizeof(*rp) atIndex:5];
    [enc dispatchThreads:MTLSizeMake(total, 1, 1) threadsPerThreadgroup:MTLSizeMake(256, 1, 1)];

    // Pass 4: exact 2-level FP16 histogram ranking, 1 threadgroup (256 threads) per annulus.
    [enc setComputePipelineState:eng.pRhefRank];
    [enc setBuffer:eng.bufAnnVal offset:0 atIndex:0];
    [enc setBuffer:eng.bufAnnIdx offset:0 atIndex:1];
    [enc setBuffer:eng.bufOffsets offset:0 atIndex:2];
    [enc setBuffer:eng.bufTmpVal offset:0 atIndex:3];
    [enc setBuffer:eng.bufTmpIdx offset:0 atIndex:4];
    [enc setBuffer:outF16 offset:0 atIndex:5];
    [enc setBytes:rp length:sizeof(*rp) atIndex:6];
    [enc dispatchThreadgroups:MTLSizeMake(rp->numBins, 1, 1) threadsPerThreadgroup:MTLSizeMake(256, 1, 1)];

    [enc endEncoding];
}

static RhefParams build_rhef_params(int width, int height, double pixX, double pixY, double llx, double lly) {
    double invBw = 1.0 / (pixX < pixY ? pixX : pixY);
    double dxMax = fmax(fabs(llx), fabs(llx + width * pixX));
    double dyMax = fmax(fabs(lly), fabs(lly + height * pixY));
    uint32_t numBins = (uint32_t)(sqrt(dxMax * dxMax + dyMax * dyMax) * invBw) + 1u;
    RhefParams rp;
    memset(&rp, 0, sizeof(rp));
    rp.width = (uint32_t)width;
    rp.height = (uint32_t)height;
    rp.numBins = numBins;
    rp.minBinCount = 5u;
    split_double(pixX, &rp.pixXHi, &rp.pixXLo);
    split_double(pixY, &rp.pixYHi, &rp.pixYLo);
    split_double(llx, &rp.llxHi, &rp.llxLo);
    split_double(lly, &rp.llyHi, &rp.llyLo);
    split_double(invBw, &rp.invBwHi, &rp.invBwLo);
    return rp;
}

// --- Exported C entry points ---

int jhv_metal_filters_available(void) {
    return filter_engine() != nil ? 1 : 0;
}

int jhv_metal_filter_mgn_f32(const float *inPtr, float *outPtr, int width, int height) {
    if (inPtr == NULL || outPtr == NULL || width < 1 || height < 1) return 0;
    JHVMetalFilterEngine *eng = filter_engine();
    if (eng == nil) return 0;
    size_t pixels = (size_t)width * (size_t)height;

    [gEngineLock lock];
    @try {
        @autoreleasepool {
            if (!ensure_mgn_buffers(eng, pixels)) return 0;
            memcpy(eng.bufData.contents, inPtr, pixels * sizeof(float));

            id<MTLCommandBuffer> cb = [eng.queue commandBuffer];
            if (cb == nil) return 0;
            id<MTLComputeCommandEncoder> enc = [cb computeCommandEncoder];
            encode_mgn_core(enc, eng, (uint32_t)width, (uint32_t)height);

            uint32_t dims[2] = {(uint32_t)width, (uint32_t)height};
            [enc setComputePipelineState:eng.pMgnFinalizeF32];
            [enc setBuffer:eng.bufAccumT offset:0 atIndex:0];
            [enc setBuffer:eng.bufDataT offset:0 atIndex:1];
            [enc setBuffer:eng.bufOut offset:0 atIndex:2];
            [enc setBytes:dims length:sizeof(dims) atIndex:3];
            [enc dispatchThreadgroups:MTLSizeMake((height + 31) / 32, (width + 31) / 32, 1)
                threadsPerThreadgroup:MTLSizeMake(32, 32, 1)];
            [enc endEncoding];

            [cb commit];
            [cb waitUntilCompleted];
            if (cb.status != MTLCommandBufferStatusCompleted) return 0;
            memcpy(outPtr, eng.bufOut.contents, pixels * sizeof(float));
            return 1;
        }
    } @finally {
        [gEngineLock unlock];
    }
}

int jhv_metal_filter_mgn_f16_to_f16(const uint16_t *inPtr, uint16_t *outPtr, int width, int height) {
    if (inPtr == NULL || outPtr == NULL || width < 1 || height < 1) return 0;
    JHVMetalFilterEngine *eng = filter_engine();
    if (eng == nil) return 0;
    size_t pixels = (size_t)width * (size_t)height;

    [gEngineLock lock];
    @try {
        @autoreleasepool {
            if (!ensure_mgn_buffers(eng, pixels) || !ensure_rhef_buffers(eng, pixels, 1)) return 0;
            memcpy(eng.bufInF16.contents, inPtr, pixels * sizeof(uint16_t));

            id<MTLCommandBuffer> cb = [eng.queue commandBuffer];
            if (cb == nil) return 0;
            id<MTLComputeCommandEncoder> enc = [cb computeCommandEncoder];

            uint32_t count = (uint32_t)pixels;
            [enc setComputePipelineState:eng.pF16ToF32];
            [enc setBuffer:eng.bufInF16 offset:0 atIndex:0];
            [enc setBuffer:eng.bufData offset:0 atIndex:1];
            [enc setBytes:&count length:sizeof(count) atIndex:2];
            [enc dispatchThreads:MTLSizeMake(count, 1, 1) threadsPerThreadgroup:MTLSizeMake(256, 1, 1)];

            encode_mgn_core(enc, eng, (uint32_t)width, (uint32_t)height);

            uint32_t dimsClamp[3] = {(uint32_t)width, (uint32_t)height, 1u};
            [enc setComputePipelineState:eng.pMgnFinalizeF16];
            [enc setBuffer:eng.bufAccumT offset:0 atIndex:0];
            [enc setBuffer:eng.bufDataT offset:0 atIndex:1];
            [enc setBuffer:eng.bufOutF16 offset:0 atIndex:2];
            [enc setBytes:dimsClamp length:sizeof(dimsClamp) atIndex:3];
            [enc dispatchThreadgroups:MTLSizeMake((height + 31) / 32, (width + 31) / 32, 1)
                threadsPerThreadgroup:MTLSizeMake(32, 32, 1)];
            [enc endEncoding];

            [cb commit];
            [cb waitUntilCompleted];
            if (cb.status != MTLCommandBufferStatusCompleted) return 0;
            memcpy(outPtr, eng.bufOutF16.contents, pixels * sizeof(uint16_t));
            return 1;
        }
    } @finally {
        [gEngineLock unlock];
    }
}

int jhv_metal_filter_rhef_f16(const uint16_t *inPtr, uint16_t *outPtr, int width, int height,
                              double pixX, double pixY, double llx, double lly) {
    if (inPtr == NULL || outPtr == NULL || width < 1 || height < 1) return 0;
    JHVMetalFilterEngine *eng = filter_engine();
    if (eng == nil) return 0;
    size_t pixels = (size_t)width * (size_t)height;
    RhefParams rp = build_rhef_params(width, height, pixX, pixY, llx, lly);
    // binOf is stored as uint16_t (0xFFFF = excluded), so cap at 65534 annuli (covers up to ~46000x46000).
    if (rp.numBins == 0 || rp.numBins >= 65535u) return 0;

    [gEngineLock lock];
    @try {
        @autoreleasepool {
            if (!ensure_rhef_buffers(eng, pixels, rp.numBins)) return 0;
            memcpy(eng.bufInF16.contents, inPtr, pixels * sizeof(uint16_t));

            id<MTLCommandBuffer> cb = [eng.queue commandBuffer];
            if (cb == nil) return 0;
            encode_rhef_passes(cb, eng, eng.bufInF16, eng.bufOutF16, &rp);
            [cb commit];
            [cb waitUntilCompleted];
            if (cb.status != MTLCommandBufferStatusCompleted) return 0;
            memcpy(outPtr, eng.bufOutF16.contents, pixels * sizeof(uint16_t));
            return 1;
        }
    } @finally {
        [gEngineLock unlock];
    }
}

int jhv_metal_filter_mgn_rhef_f16(const uint16_t *inPtr, uint16_t *outPtr, int width, int height,
                                  double pixX, double pixY, double llx, double lly) {
    if (inPtr == NULL || outPtr == NULL || width < 1 || height < 1) return 0;
    JHVMetalFilterEngine *eng = filter_engine();
    if (eng == nil) return 0;
    size_t pixels = (size_t)width * (size_t)height;
    RhefParams rp = build_rhef_params(width, height, pixX, pixY, llx, lly);
    if (rp.numBins == 0 || rp.numBins >= 65535u) return 0;

    [gEngineLock lock];
    @try {
        @autoreleasepool {
            if (!ensure_mgn_buffers(eng, pixels) || !ensure_rhef_buffers(eng, pixels, rp.numBins)) return 0;
            memcpy(eng.bufInF16.contents, inPtr, pixels * sizeof(uint16_t));

            id<MTLCommandBuffer> cb = [eng.queue commandBuffer];
            if (cb == nil) return 0;
            id<MTLComputeCommandEncoder> enc = [cb computeCommandEncoder];

            uint32_t count = (uint32_t)pixels;
            [enc setComputePipelineState:eng.pF16ToF32];
            [enc setBuffer:eng.bufInF16 offset:0 atIndex:0];
            [enc setBuffer:eng.bufData offset:0 atIndex:1];
            [enc setBytes:&count length:sizeof(count) atIndex:2];
            [enc dispatchThreads:MTLSizeMake(count, 1, 1) threadsPerThreadgroup:MTLSizeMake(256, 1, 1)];

            encode_mgn_core(enc, eng, (uint32_t)width, (uint32_t)height);

            // Finalize MGN directly into unclamped FP16 inside bufInF16 (exact input to RHEF stage).
            uint32_t dimsClamp[3] = {(uint32_t)width, (uint32_t)height, 0u};
            [enc setComputePipelineState:eng.pMgnFinalizeF16];
            [enc setBuffer:eng.bufAccumT offset:0 atIndex:0];
            [enc setBuffer:eng.bufDataT offset:0 atIndex:1];
            [enc setBuffer:eng.bufInF16 offset:0 atIndex:2];
            [enc setBytes:dimsClamp length:sizeof(dimsClamp) atIndex:3];
            [enc dispatchThreadgroups:MTLSizeMake((height + 31) / 32, (width + 31) / 32, 1)
                threadsPerThreadgroup:MTLSizeMake(32, 32, 1)];
            [enc endEncoding];

            // Run RHEF directly on bufInF16 -> bufOutF16 in the same command buffer, zero CPU round-trip.
            encode_rhef_passes(cb, eng, eng.bufInF16, eng.bufOutF16, &rp);
            [cb commit];
            [cb waitUntilCompleted];
            if (cb.status != MTLCommandBufferStatusCompleted) return 0;
            memcpy(outPtr, eng.bufOutF16.contents, pixels * sizeof(uint16_t));
            return 1;
        }
    } @finally {
        [gEngineLock unlock];
    }
}
