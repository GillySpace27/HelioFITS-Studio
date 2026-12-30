#version 300 es

precision highp float;

#define NODIFFERENCE 0.
#define COMPAREDIFFERENCE 3. // CompareDifference.SHADER_CODE; 1 and 2 are running and base
#define PI 3.1415926535897932384626433832795
#define HALFPI (PI / 2.)
#define TWOPI  (2. * PI)

#define BOOST 1. / (0.2 * 2.)

const float WCS_PROJECTION_TAN = 0.;
const float WCS_PROJECTION_ARC = 1.;
const float WCS_PROJECTION_AZP = 2.;
const float WCS_PROJECTION_ZPN = 3.;
const float WCS_PROJECTION_CAR = 4.;
const float WCS_PROJECTION_CEA = 5.;

out vec4 outColor;
in vec2 normalizedScreenpos;

struct Image {
    vec4 rect;
    vec4 planeToImage; // row-major 2x2 matrix
    vec2 crval;
    float planeUnitsPerRadian;
    float projectionCode;
    float zpnUpperEta;
    float observerDistance;
    float deltaT;
    // The footprint filter's kernel width in output pixels (plan E), 0 to draw the nearest texel.
    // What was this struct's padding slot, so the block's size and layout are unchanged.
    float footprint;
    vec4 cameraDiff;
    vec4 sourceViewQuat;
};

layout(std140) uniform ImageBlock {
    Image images[2];
};

layout(std140) uniform ScreenBlock {
    mat4 inverseMVP;
    vec4 mapBounds; // xStart, xStop, yStart, yStop
    vec2 latiOrigin;
    float iaspect;
    float lambda;
    // Fraction of the radial axis occupied by the linear disk. Zero means "use 1 / outerRadius",
    // the geometric limb; the Box-Cox scale supplies a non-trivial value so the disk keeps a
    // usable share of the page as lambda compresses the corona. See MapScale.BoxCoxRadialScale.
    float limb;
    float padding0;
    float padding1;
    float padding2;
} screen;

layout(std140) uniform DisplayBlock {
    vec4 color;
    vec3 sharpen;
    float isDiff;
    vec2 brightness;
    vec2 upsilon;
    vec2 userSector;
    vec2 metadataSector;
    vec3 cutOff;
    float calculateDepth;
    vec2 radii;
    vec2 slit;
    float enhanced;
    // Non-zero for index-coded categorical images, whose pixel value selects a LUT entry rather
    // than a position on a ramp. The Java-side put() sequence (GLSLImageShader.bindDisplay) must
    // mirror this member order byte-for-byte, and UniformBlockLayout.DISPLAY must carry this
    // block's std140 size rounded up to a multiple of 4 floats.
    float indexed;
    // Non-zero while capturing to a high-bit-depth destination. Dither exists to hide 8-bit
    // banding; writing it into a 16-bit file would just be recording the noise.
    float skipDither;
    // Non-zero to paint clipped pixels in flag colours instead of their LUT colour.
    float showClipping;
    // Non-zero while the export reads a layer as numbers: the value that would index the colour
    // table is written out as is, grey, alpha 1.
    float rawOutput;
    // Multiplies an image layer's RGB after the colour table, on the EDR canvas: 1 means
    // interface white, the screen's headroom means its peak. Alpha is never scaled.
    float hdrGain;
    // How the gain is applied. The knee modes are driven by the DATA value that indexed the
    // colour table, not by how bright the table's colour happens to be: a table that lives
    // near white (PUNCH) would otherwise put most of its field over white, and a saturated one
    // (LASCO blue) would go neon. Only the brightest data gets the headroom.
    //   0  linear:    every pixel's colour scaled by the gain;
    //   1  hard knee: unchanged up to hdrKnee of the data range, then expansion rising on a
    //                 straight line to the gain at the top;
    //   2  soft knee: as 1 with a curve that leaves the knee flat, and the colour rolling
    //                 toward white as it climbs, which is what bright light looks like;
    //   3  beyond range: the display range is the SDR picture, untouched; data ABOVE its top
    //                 (the texture keeps them, linear in physical units past 1) shine over
    //                 white in proportion, rolling to white. Nothing inside the range moves,
    //                 and what used to be a flat plateau is graded again;
    //   4  uniform:   CIE lightness runs in a straight line from black to the display's peak
    //                 over the whole range, in place of the table's own lightness. A gain of 2
    //                 in light is only ~30 L*, so the linear modes leave the top of a table
    //                 within a few percent of white; this is the mode where the legend reads
    //                 as one even ramp.
    float hdrMode;
    float hdrKnee;
    // Uniform only: the share of the headroom spent inside the display range rather than above it.
    float hdrInRange;
    // The Compare swipe (HS-11), in what were the first two padding slots, so the block's size and
    // every member before them are unchanged: the divider's x in framebuffer pixels (the space
    // gl_FragCoord uses) and which side this layer keeps, 0 none, 1 left of it, 2 right of it.
    float swipeX;
    float swipeSide;
    // The pixel-density overlay (display/PixelDensity.java), in what was the last padding slot of
    // that row: non-zero to draw log2 of this layer's texels per output pixel in place of its
    // colour, or, with rawOutput, to write that number itself (NaN on the unreliable rim).
    float pixelDensity;
    // The Compare palette's Difference (HS-11), read only when isDiff is COMPAREDIFFERENCE: A minus
    // B in physical units, each stretch undone, as scale of A, scale of B, offset (CompareDifference)
    // and the exponents that undo each layer's Gamma stretch.
    vec4 compareScale;
    vec4 compareExponent;
    // The sun pizza (HS-25, display/Pizza.java): which cell of the pizza this layer keeps.
    //   pizzaA: layout (0 off, 1 wedges, 2 squares, 3 polar tiles), this layer's slot, cells per
    //           turn K (slots times repeats), slots N
    //   pizzaB: turn in radians, gap (radians for wedges, a fraction of a tile otherwise), inner and
    //           outer radius of this layer's ring (0 for no outer limit), in solar radii or pixels
    //   pizzaC: tile size (solar radii or pixels), row shift, space (0 the image's own solar
    //           frame, so a wedge is a solar position angle; 1 the screen), spoke jitter
    //   pizzaD: the screen centre in framebuffer pixels, shuffle seed (0 none), polar rows counted
    //           on the warped radius (1, Helioradial) or on the radius itself (0)
    vec4 pizzaA;
    vec4 pizzaB;
    vec4 pizzaC;
    vec4 pizzaD;
} display;

uniform sampler2D image;
uniform sampler2D diffImage;
uniform sampler2D lut;
uniform sampler2D mask;

uniform float pv0[6]; // kept as plain uniforms for simple indexed access
uniform float pv1[6];

#define BLUR_TAP_COUNT (5 * 5)
// Sharpen's blur: the binomial-like Gaussian {0.06136, 0.24477, 0.38774, 0.24477, 0.06136} on five
// whole-pixel taps a side. The textures are sampled NEAREST, so the three-tap linear-sampling form
// this replaced (taps 1.2 pixels out, after rastergrid.com's "efficient Gaussian blur with linear
// sampling") landed on whole pixels with the wrong weights (plan D).
const float[] bc = float[](.06136, .24477, .38774, .24477, .06136);

vec2 blurOffset(const int i) {
    return vec2(float(i % 5 - 2), float(i / 5 - 2));
}

float blurWeight(const int i) {
    return bc[i % 5] * bc[i / 5];
}

// The pixel-density overlay (PixelDensity.java). How many of the layer's texels fall in one output
// pixel is |det J| of the map from output pixels to texels, J taken from the screen derivatives.
// Derivatives of the WCS plane coordinate, not of the texture coordinate: the plane coordinate is
// near zero at the reference pixel, so neighbouring pixels differ in many significant bits, where
// texture coordinates near 0.5 keep only a few once the step is a thousandth. The plane-to-texture
// map is affine (wcsPlaneToUnclampedTexcoord), so its determinant is applied afterwards, exactly.
// The first plane coordinate a fragment computes is image 0's, which every caller samples first.
vec2 densityPlane = vec2(0.);
bool densityPlaneSet = false;
// 1 on the solar disk and 0 off it, for modes whose mapping changes formula at the limb: where a
// 2x2 pixel quad straddles the two, its derivative mixes them, so that rim is marked unreliable.
float densityBranch = 0.;
// Which images this pixel's sight line meets on the solar surface: 1 for image 0 plus 2 for image 1.
// A 2x2 quad where it changes straddles one image's limb, or the edge of its visible side, where its
// mapping may jump: the footprint stays small there (getColor).
float limbSides = 0.;

// The overlay's colour ramp: log2 texels per output pixel at DENSITY_STOPS, sRGB, linear between
// and flat past the ends. ColorBrewer RdBu: blue where texels repeat, white at one texel per
// pixel, red where texels are skipped. PixelDensity.STOPS and .COLOURS must match these numbers
// (PixelDensityCheck reads this file to make sure).
const float[] DENSITY_STOPS = float[](-6., -3., 0., 3., 6.);
const vec3[] DENSITY_COLOURS = vec3[](
    vec3(0.0196, 0.1882, 0.3804), // #053061
    vec3(0.2627, 0.5765, 0.7647), // #4393c3
    vec3(0.9686, 0.9686, 0.9686), // #f7f7f7
    vec3(0.8392, 0.3765, 0.3020), // #d6604d
    vec3(0.4039, 0.0000, 0.1216)  // #67001f
);
const vec3 DENSITY_RIM = vec3(0.5020, 0.5020, 0.5020); // PixelDensity.RIM, 0x808080

vec3 densityColour(const float d) {
    if (d <= DENSITY_STOPS[0])
        return DENSITY_COLOURS[0];
    for (int i = 1; i < 5; i++)
        if (d <= DENSITY_STOPS[i])
            return mix(DENSITY_COLOURS[i - 1], DENSITY_COLOURS[i], (d - DENSITY_STOPS[i - 1]) / (DENSITY_STOPS[i] - DENSITY_STOPS[i - 1]));
    return DENSITY_COLOURS[4];
}

bool densityValid(const vec2 coord) {
    return coord.x >= 0. && coord.y >= 0. && coord.x <= 1. && coord.y <= 1. && texture(mask, coord).r != 0.;
}

// log2 of image 0's texels per output pixel; rim is true where the number cannot be trusted:
// a neighbour off the image or masked, the limb, a wrapped seam, or a degenerate Jacobian.
// Called at the top of getColor, before its discards, so every pixel of the quad still runs it.
float densityLog2(const vec2 texcoord, out bool rim) {
    vec2 size = vec2(textureSize(image, 0));
    vec2 tx = dFdx(texcoord), ty = dFdy(texcoord);
    float area;
    if (densityPlaneSet) {
        vec2 px = dFdx(densityPlane), py = dFdy(densityPlane);
        vec4 m = images[0].planeToImage; // row-major; texcoord = rect.zw * (P plane with y negated) + offset
        float affine = abs(images[0].rect.z * images[0].rect.w * (m.x * m.w - m.y * m.z));
        area = abs(px.x * py.y - px.y * py.x) * affine * size.x * size.y;
    } else
        area = abs(tx.x * ty.y - tx.y * ty.x) * size.x * size.y;
    rim = fwidth(densityBranch) != 0. || abs(tx.x) > .5 || abs(ty.x) > .5 // a wrapped longitude seam
        || !densityValid(texcoord + tx) || !densityValid(texcoord - tx)
        || !densityValid(texcoord + ty) || !densityValid(texcoord - ty)
        || !(area > 0.) || isinf(area);
    return log2(area);
}

// https://shader-tutorial.dev/advanced/color-banding-dithering/
const float NOISE_GRANULARITY = 1. / 255.;
const vec2 nvec = vec2(12.9898, 78.233);

float dither(const vec2 coord) {
    float random = fract(sin(dot(coord, nvec)) * 43758.5453);
    return mix(-NOISE_GRANULARITY, NOISE_GRANULARITY, random);
}

// The footprint filter (plan E): DeForest 2004, "On Re-sampling of Solar Images", Sol. Phys. 219,
// 3-23, as reproject's adaptive resampler implements it with its Gaussian kernel
// (reproject/adaptive/deforest.pyx, map_coordinates). Ji is the Jacobian of texel position per
// output pixel, from the screen derivatives of the texture coordinate. Its singular values are
// padded to at least 1, so the kernel is never narrower than a texel; each texel within
// FOOTPRINT_REGION / 2 times the largest padded singular value of the sample point (a square, in
// texels) is weighted exp(-2 |J d|^2 / w^2), J the inverse of the padded Ji, d the texel's offset
// and w the kernel width in output pixels; texels off the image are left out (reproject's
// boundary_mode "ignore"). Values are the stored display fractions, so the average is taken after
// the stretch: the block mean before it (plan D) has already done every whole factor of 2.
//
// Where a view squeezes one direction much more than the other, as the outer field of Helioradial
// does (worked out for a 4096 pixel image assumed to reach 223 solar radii, drawn 1200 pixels high at
// lambda 0 after 2 x 2 blocks: over the outer fifth of the disk's radius, 3.4 to 9.8 texels per output
// pixel along the radius against 0.7 to 1.7 across it),
// almost all of that square carries no weight. So only the ellipse |J d| <= FOOTPRINT_CUT inside it
// is visited: the texels left out weigh under exp(-2 2.5^2 / 1.3^2) = 6.1e-4 of the centre's. The number
// visited is then the ellipse's area, and past FOOTPRINT_MAX_SAMPLES of them only every n-th texel
// along each axis is, the steps shared out so that both stay a small fraction of the kernel's width
// that way. That bounds the cost at any squeeze.
//
// Departures from reproject: where the map magnifies (largest singular value at most 1) the nearest
// texel is drawn, as before, and the footprint takes over linearly as that value goes from 1 to
// FOOTPRINT_FULL, so an exact 1:1 export (the usual case after Auto's block mean) is not smoothed by
// a Gaussian of 0.65 texels. And where the derivatives do not describe the map, the nearest texel is
// drawn too, since averaging would mix unrelated parts of the image: a jump across a wrapped seam
// (FOOTPRINT_SEAM of the image in one output pixel), a footprint wider than maxRadius texels, or a
// singular map. maxRadius is FOOTPRINT_LIMB_RADIUS in a pixel quad that straddles the limb of either
// image, where the mapping changes formula, and FOOTPRINT_MAX_RADIUS everywhere else.
const float FOOTPRINT_REGION = 4.; // reproject's sample_region_width, in output pixels
const float FOOTPRINT_FULL = 1.25;
const float FOOTPRINT_CUT = 2.5; // output pixels
const float FOOTPRINT_MAX_SAMPLES = 512.;
const float FOOTPRINT_MAX_RADIUS = 512.;
const float FOOTPRINT_LIMB_RADIUS = 8.;
const float FOOTPRINT_SEAM = .25;

float footprintSample(const sampler2D tex, const vec2 coord, const vec2 dx, const vec2 dy, const float width, const float maxRadius) {
    float nearest = texture(tex, coord).r;
    if (width == 0.)
        return nearest;
    vec2 size = vec2(textureSize(tex, 0));
    vec2 jx = dx * size, jy = dy * size; // the columns of Ji, texels per output pixel along x and y
    // Ji Ji^T, whose eigenvectors are Ji's left singular vectors and eigenvalues its singular values squared
    float a = jx.x * jx.x + jy.x * jy.x, b = jx.x * jx.y + jy.x * jy.y, c = jx.y * jx.y + jy.y * jy.y;
    float half_trace = .5 * (a + c);
    float root = sqrt(max(half_trace * half_trace - (a * c - b * b), 0.));
    float l1 = half_trace + root, l2 = max(half_trace - root, 0.);
    float s1 = sqrt(l1);
    float onset = clamp((s1 - 1.) / (FOOTPRINT_FULL - 1.), 0., 1.);
    float radius = .5 * FOOTPRINT_REGION * max(s1, 1.);
    vec2 jump = max(abs(dx), abs(dy));
    if (!(onset > 0.) || !(radius <= maxRadius) || !(max(jump.x, jump.y) < FOOTPRINT_SEAM)) // also catches a NaN or infinite Jacobian
        return nearest;
    vec2 u1 = b != 0. ? normalize(vec2(b, l1 - a)) : (a >= c ? vec2(1., 0.) : vec2(0., 1.));
    // The long axis runs mostly along x or mostly along y: call that image axis the outer one, so
    // that the ellipse is crossed the short way. In (outer, inner) order from here on.
    bool steep = abs(u1.y) > abs(u1.x);
    if (steep)
        u1 = u1.yx;
    vec2 centre = coord * size - .5; // in texel indices, centres on integers, as reproject counts pixels
    vec2 last = size - 1.;
    if (steep) {
        centre = centre.yx;
        last = last.yx;
    }
    // |J d|^2 = q.x o^2 + 2 q.y o i + q.z i^2, that is d^T U diag(1 / max(l, 1)) U^T d with U's
    // second column (-u1.y, u1.x); its determinant is the product of the two inverse eigenvalues
    float e1 = 1. / max(l1, 1.), e2 = 1. / max(l2, 1.), det = e1 * e2;
    vec3 q = vec3(e1 * u1.x * u1.x + e2 * u1.y * u1.y, (e1 - e2) * u1.x * u1.y, e1 * u1.y * u1.y + e2 * u1.x * u1.x);
    float cut2 = FOOTPRINT_CUT * FOOTPRINT_CUT;
    float thin = max(PI * cut2 / (sqrt(det) * FOOTPRINT_MAX_SAMPLES), 1.); // texels in the ellipse over the most to visit
    float aspect = sqrt(e2 / e1); // the padded singular values' ratio, at least 1
    float innerStep = max(floor(sqrt(thin / aspect)), 1.);
    float outerStep = ceil(thin / innerStep);
    float k = 2. / (width * width);

    float reach = min(radius, sqrt(cut2 * q.z / det));
    float oLo = ceil(max(centre.x - reach, 0.) / outerStep) * outerStep, oHi = min(centre.x + reach, last.x);
    float sum = 0., weights = 0.;
    for (float o = oLo; o <= oHi; o += outerStep) {
        float dOut = o - centre.x;
        float chord = sqrt(max(cut2 * q.z - det * dOut * dOut, 0.)) / q.z, mid = -q.y * dOut / q.z;
        float iLo = ceil(max(centre.y + max(mid - chord, -radius), 0.) / innerStep) * innerStep;
        float iHi = min(centre.y + min(mid + chord, radius), last.y);
        for (float i = iLo; i <= iHi; i += innerStep) {
            float dIn = i - centre.y;
            float w = exp(-k * (q.x * dOut * dOut + 2. * q.y * dOut * dIn + q.z * dIn * dIn));
            sum += w * texelFetch(tex, steep ? ivec2(i, o) : ivec2(o, i), 0).r;
            weights += w;
        }
    }
    return weights > 0. ? mix(nearest, sum / weights, onset) : nearest;
}

float fetch(const sampler2D tex, const vec2 coord, const vec2 bright) {
    return texture(tex, coord).r * bright.y + bright.x;
}

// A stored fraction back to the linear share of its display range: above 1 the decoder stored the
// linear ratio itself (FITSData.OVER_RANGE_CEILING), below it undo the Gamma stretch.
float linearize(const float f, const float p) {
    return f > 1. ? f : pow(f, p);
}

vec4 getColor(const vec2 texcoord, const vec2 difftexcoord, const float factor) {
    // The footprint's Jacobians, here before any discard so every pixel of the 2x2 quad computes them.
    vec2 tdx = dFdx(texcoord), tdy = dFdy(texcoord), ddx = dFdx(difftexcoord), ddy = dFdy(difftexcoord);
    float maxRadius = fwidth(limbSides) != 0. ? FOOTPRINT_LIMB_RADIUS : FOOTPRINT_MAX_RADIUS;
    bool densityRim = false;
    float density = display.pixelDensity != 0. ? densityLog2(texcoord, densityRim) : 0.;
    if (texture(mask, texcoord).r == 0.)
        discard;
    if ((display.swipeSide == 1. && gl_FragCoord.x >= display.swipeX) || (display.swipeSide == 2. && gl_FragCoord.x < display.swipeX))
        discard; // the other layer's side of the Compare divider
    if (display.pixelDensity != 0.) {
        if (display.rawOutput != 0.) {
            float v = densityRim ? uintBitsToFloat(0x7fc00000u) : density; // a quiet NaN on the rim
            return vec4(v, v, v, 1.);
        }
        return vec4(densityRim ? DENSITY_RIM : densityColour(density), 1.) * display.color;
    }

    vec2 brightness = display.brightness;
    if (display.enhanced != 0. && factor != 1.)
        brightness.y *= pow(factor, display.enhanced);

    float value;
    bool diffMode = display.isDiff != NODIFFERENCE;
    // The value at this pixel is the footprint's average (images[i].footprint, plan E) or, with it
    // off, the nearest texel; Sharpen's blur below stays on whole texels.
    float w0 = images[0].footprint, w1 = images[1].footprint;
    if (!diffMode) {
        value = footprintSample(image, texcoord, tdx, tdy, w0, maxRadius) * brightness.y + brightness.x;
    } else if (display.isDiff == COMPAREDIFFERENCE) {
        if (texture(image, texcoord).r == 0. || texture(diffImage, difftexcoord).r == 0.)
            discard; // 0 is a missing pixel or one clipped at the display minimum (FITSData): neither has a true value to subtract
        float a = footprintSample(image, texcoord, tdx, tdy, w0, maxRadius), b = footprintSample(diffImage, difftexcoord, ddx, ddy, w1, maxRadius);
        value = linearize(a, display.compareExponent.x) * display.compareScale.x
              - linearize(b, display.compareExponent.y) * display.compareScale.y + display.compareScale.z;
    } else {
        value = (footprintSample(image, texcoord, tdx, tdy, w0, maxRadius) - footprintSample(diffImage, difftexcoord, ddx, ddy, w1, maxRadius)) * brightness.y;
        value = value * BOOST + 0.5;
    }

    vec2 sharpenStep = display.sharpen.xy;
    float sharpenMix = display.sharpen.z;
    if (sharpenMix != 0.) {
        float blurredValue = 0.;
        if (!diffMode) {
            for (int i = 0; i < BLUR_TAP_COUNT; i++) {
                vec2 offset = blurOffset(i) * sharpenStep;
                blurredValue += fetch(image, texcoord + offset, brightness) * blurWeight(i);
            }
        } else {
            for (int i = 0; i < BLUR_TAP_COUNT; i++) {
                vec2 offset = blurOffset(i) * sharpenStep;
                blurredValue += (fetch(image, texcoord + offset, brightness) - fetch(diffImage, difftexcoord + offset, brightness)) * blurWeight(i);
            }
            blurredValue = blurredValue * BOOST + 0.5;
        }
        value = mix(value, blurredValue, sharpenMix);
    }

    if (display.upsilon.x != 1. || display.upsilon.y != 1.) {
        // Two-sided gamma about the median (Gilly & Cranmer 2025, Eq. 2): upsilonLow and
        // upsilonHigh independently set the curvature below and above I = 0.5.
        //
        // The curve is only defined on [0, 1] (above 1 the second branch's base 2 - 2v goes
        // negative and pow returns NaN), so it is applied to the part of the value that lies
        // there and whatever lies outside keeps its distance from the end it passed. This used to
        // clamp instead, which pinned everything at and above 1 to exactly 1: with RHEF on, the
        // whole over-range section of the legend went flat and every over-range pixel in the
        // picture rendered as if it were at the top of the range. The curve reaches 1 at v = 1,
        // so adding the excess back is continuous there.
        float over = max(value - 1., 0.), under = min(value, 0.);
        float v = clamp(value, 0., 1.);
        v = v < .5 ? .5 * pow(2. * v, display.upsilon.x) : 1. - .5 * pow(2. - 2. * v, display.upsilon.y);
        value = v + over + under;
    }

    // A data export wants the number, not the colour table's 8-bit rendering of it (LINEAR
    // sampling of 256 entries at texel-edge coordinates is an affine map with a 0.4 percent
    // gain, which is fine for a picture and a defect in a data channel).
    if (display.rawOutput != 0.)
        return vec4(value, value, value, 1.);

    // Clipping flags, tested BEFORE the dither so a +/-1/255 nudge is never reported as
    // clipping. This is the only place the transfer function's range is knowable: fetch()
    // applies Levels and the response factor without clamping, and the LUT texture is
    // CLAMP_TO_EDGE, so everything at or past the ends silently renders as the end colour.
    // Magenta and green because no solar colour table contains either.
    // Skipped for categorical layers, where the value is an index and "range" means nothing.
    // Strictly outside, not merely at the end. A pixel AT the top of the range has lost nothing;
    // a pixel pushed PAST it has. The difference is the whole diagnostic, and >= / <= got it
    // wrong twice over:
    //
    //   RHEF's output is a rank, so every annulus legitimately contains a pixel at exactly 0 and
    //   one at exactly 1. With thousands of annuli that flagged thousands of scattered pixels,
    //   which is the green and magenta salt-and-pepper measured over 4% of an exported PUNCH
    //   frame on 2026-09-06 and read, reasonably, as the picture being corrupt.
    //
    //   Missing data is stored as exactly 0 (FITSImage.convertPixels), so every masked or bad
    //   pixel came out green. Missing is not clipped.
    //
    // Levels are applied without clamping before this, so anything the window genuinely pushes
    // out of range still lands strictly outside and is still flagged.
    if (display.showClipping != 0. && display.indexed == 0.) {
        if (value > 1.)
            return vec4(1., 0., 1., 1.) * display.color;
        if (value < 0.)
            return vec4(0., 1., 0., 1.) * display.color;
    }

    // Dither breaks up banding in continuous ramps, but on a categorical LUT a +/-1/255 nudge
    // lands on a neighbouring legend entry, turning flat regions into salt-and-pepper noise.
    if (display.indexed == 0. && display.skipDither == 0.)
        value += dither(texcoord);

    vec4 colour = texture(lut, vec2(value, 0.5)) * display.color;
    if (display.hdrGain == 1. || display.indexed != 0.)
        return colour;
    // The gain is a multiple of SDR white in LIGHT, so it is applied to linear values: the colour
    // table is sRGB-encoded, and multiplying the encoded value by 6 would be 6^2.2 in light, which
    // clips the whole top of the image at the panel's peak. Decode, scale, re-encode with the
    // curve extended past 1.0 (monotonic there), which the Metal presenter inverts exactly.
    vec3 lin = mix(colour.rgb / 12.92, pow((colour.rgb + 0.055) / 1.055, vec3(2.4)), step(0.04045, colour.rgb));
    float G = display.hdrGain, k = display.hdrKnee;
    float E = G; // expansion, a multiple of SDR white in light
    if (display.hdrMode == 3.)
        E = clamp(value, 1., G);
    else if (display.hdrMode == 4.) {
        // Uniform: CIE lightness, not light, is what runs in a straight line, and it does not stop
        // at the top of the display range.
        //
        // Inside the range the target is L* = 100 v: the picture keeps the brightness it has with
        // no headroom at all, and only the table's OWN unevenness is taken out (a table already
        // linear in L*, like PUNCH, is left exactly as it was). Above the range the same straight
        // line carries on into the headroom, L* 100 at v = 1 up to 116 G^(1/3) - 16 at v = G. That
        // is the half that stops the legend plateauing: every other mode maps everything at and
        // above v = 1 to one output, so the whole over-range section is a single flat white.
        //
        // Hue survives because this is a scale of the table's own colour in LINEAR light, which
        // moves luminance and leaves chromaticity alone. Pure black is the one colour it cannot
        // lift: there is no hue in it to scale.
        // hdrInRange decides where the top of the display range lands on that line: 0 leaves it at
        // SDR white and spends the whole headroom above the range, 1 takes it all the way to the
        // display's peak and leaves nothing for over-range data. The line is continuous across
        // v = 1 either way, so there is no step where the range ends.
        float Lmax = 116. * pow(G, 1. / 3.) - 16.;
        float Lin = 100. + display.hdrInRange * (Lmax - 100.);
        float Lt = value <= 1. ? Lin * max(value, 0.)
                               : Lin + (Lmax - Lin) * min((value - 1.) / max(G - 1., 1e-4), 1.);
        float Yt = Lt > 8. ? pow((Lt + 16.) / 116., 3.) : Lt / 903.3;
        float Y0 = dot(lin, vec3(0.2126, 0.7152, 0.0722));
        E = Y0 > 1e-6 ? Yt / Y0 : 1.; // the target luminance is <= G by construction, so E needs no cap
    }
    else if (display.hdrMode != 0.) {
        float t = clamp((clamp(value, 0., 1.) - k) / (1. - k), 0., 1.);
        E = display.hdrMode == 1. ? 1. + t * (G - 1.) : 1. + (G - 1.) * t * t;
    }
    lin *= E;
    if (display.hdrMode == 2. || display.hdrMode == 3.) {
        // Roll to white: the further over SDR white, the closer to a neutral of the same
        // luminance. Without this a saturated table colour at 4x is neon, not bright.
        //
        // Soft knee and beyond-range only. This used to read hdrMode >= 2, which also caught
        // Uniform (ordinal 4), whose whole point is that it moves luminance and leaves the colour
        // alone: its E is largest exactly where the mix factor is largest, so it desaturated
        // hardest at the low end and came out as a grey copy of Linear.
        float Y = dot(lin, vec3(0.2126, 0.7152, 0.0722));
        lin = mix(lin, vec3(Y), (E - 1.) / max(G - 1., 1e-4));
    }
    vec3 enc = mix(lin * 12.92, 1.055 * pow(lin, vec3(1. / 2.4)) - 0.055, step(0.0031308, lin));
    return vec4(enc, colour.a);
}

void clipNormalizedCoord(const vec2 coord) {
    if (coord.x < display.slit.x || coord.y < 0. || coord.x > display.slit.y || coord.y > 1.)
        discard;
}

// Convert normalized screen coordinates to the view-aligned plane in scene units.
// The projection is orthographic, so xy is independent of clip-space z and needs no perspective divide.
vec2 getViewPosition(void) {
    return (screen.inverseMVP * vec4(normalizedScreenpos, -1., 1.)).xy;
}

float getDepth(const float viewZ) {
    return 0.5 * (1. + viewZ / screen.inverseMVP[2][2]);
}

// Map the centered view plane to the [0, 1] map domain: remove the viewport's
// horizontal aspect scaling, move the origin to the lower-left, and discard outside it.
vec2 getNormalizedMapPos(void) {
    vec2 pos = getViewPosition();
    pos = vec2(screen.iaspect * pos.x, pos.y) + .5;
    clipNormalizedCoord(pos);
    return pos;
}

// The map coordinate as an angle, which is what the flat sky-facing modes are parameterised in.
// Shared rather than written out per mode: HPC and the observer sky both lay their page out in
// degrees and differ only in what they do with the resulting direction.
vec2 normalizedMapToHelioprojective(const vec2 mapPos) {
    return vec2(
        radians(screen.mapBounds.x + mapPos.x * (screen.mapBounds.y - screen.mapBounds.x)),
        radians(screen.mapBounds.z + mapPos.y * (screen.mapBounds.w - screen.mapBounds.z)));
}

// Convert a normalized warp radius back to radial distance in solar radii, against an explicitly
// supplied scale. The disk is linear; only distances beyond the limb use Box-Cox scaling.
//
// Parameterised rather than reading the screen block, because the composed observer sky needs the
// radial scale of the mode it is composing WITH while its own screen block carries the sky page's
// degrees. Every other mode wants its own scale and calls unwarpRadius() below.
float unwarpRadiusWith(float normalizedRadius, float outerRadius, float limbPosition, float lambda) {
    if (outerRadius <= 1. || normalizedRadius <= limbPosition)
        return normalizedRadius / limbPosition;

    float u = (normalizedRadius - limbPosition) / (1. - limbPosition);
    // An explicit branch rather than a ternary, so the lambda = 0 case never evaluates 1 / lambda
    // or 0 / 0. GLSL discards the untaken operand; the translation to D3D11 that ANGLE does on
    // Windows is not trusted to. Written after the helioradial imagery drew black on Windows
    // (2026-11-03) while HPC, which shares everything here except this radial law, drew fine.
    if (lambda == 0.)
        return pow(outerRadius, u);
    return pow(1. + u * (pow(outerRadius, lambda) - 1.), 1. / lambda);
}

// The forward direction, radius to normalized page position: MapScale.BoxCoxRadialScale.toUnitY.
float warpUnitWith(float radius, float outerRadius, float limbPosition, float lambda) {
    if (outerRadius <= 1. || radius <= 1.)
        return radius * limbPosition;

    // Explicit branch for the same reason as unwarpRadiusWith above: no 0 / 0 at lambda = 0.
    float u;
    if (lambda == 0.)
        u = log(radius) / log(outerRadius);
    else
        u = (pow(radius, lambda) - 1.) / (pow(outerRadius, lambda) - 1.);
    return limbPosition + u * (1. - limbPosition);
}

// The current mode's own scale, which is what every mode but the composed sky wants.
float unwarpRadius(float normalizedRadius) {
    float outerRadius = screen.mapBounds.w;
    float limbPosition = screen.limb > 0. ? screen.limb : 1. / outerRadius;
    return unwarpRadiusWith(normalizedRadius, outerRadius, limbPosition, screen.lambda);
}

// Twin of display/SurfaceModel.java. Where a line of sight is taken to have originated:
// the plane of sky (r = D tan e, z = 0), the Thomson sphere of 90-degree scattering
// (r = D sin e, z = r^2 / D), or the celestial sphere centred on the observer
// (r = 2D sin(e/2), z = r^2 / 2D). The model value is the family parameter k = D / L for the
// sphere of diameter L through the Sun. A placement model, not a measured depth. Keep the two in
// step -- the mesh is built in Java and sampled here, so a divergence shows up as imagery
// sliding off its own geometry.
#define SURFACE_PLANE_OF_SKY 0.
#define SURFACE_THOMSON_SPHERE 1.
#define SURFACE_CELESTIAL_SPHERE .5
// Both models degenerate at 90 degrees; clamp rather than divide. Matches
// SurfaceModel.MAX_ELONGATION.
#define MAX_ELONGATION 1.5533431

float surfaceHeliocentricRadius(const float elongation, const float observerDistance, const float model) {
    float e = clamp(elongation, 0., MAX_ELONGATION);
    if (model == SURFACE_THOMSON_SPHERE)
        return observerDistance * sin(e);
    if (model == SURFACE_CELESTIAL_SPHERE)
        return observerDistance * 2. * sin(.5 * e);
    return observerDistance * tan(e);
}

float surfaceDepth(const float heliocentricRadius, const float observerDistance, const float model) {
    if (model <= 0. || observerDistance <= 0.)
        return 0.;
    float reach = observerDistance / model; // the sphere's diameter L = D / k
    float r = min(heliocentricRadius, reach);
    return r * r / reach;
}

float surfaceElongation(const float heliocentricRadius, const float observerDistance, const float model) {
    if (observerDistance <= 0.)
        return 0.;
    float ratio = heliocentricRadius / observerDistance;
    if (model == SURFACE_THOMSON_SPHERE)
        return asin(clamp(ratio, -1., 1.));
    if (model == SURFACE_CELESTIAL_SPHERE)
        return 2. * asin(clamp(.5 * ratio, -1., 1.));
    return atan(ratio);
}

vec3 rotate_vector_inverse(const vec4 quat, const vec3 vec) {
    return vec + 2. * cross(cross(vec, quat.xyz) + quat.w * vec, quat.xyz);
}

vec3 rotate_vector(const vec4 quat, const vec3 vec) {
    return vec + 2. * cross(quat.xyz, cross(quat.xyz, vec) + quat.w * vec);
}

vec2 transform_plane_to_image(const vec4 transform, const vec2 vec) {
    return vec2(
        transform.x * vec.x + transform.y * vec.y,
        transform.z * vec.x + transform.w * vec.y);
}

// Differential solar rotation.
float differentialRotation(const float dt, const float sinLatitude) {
    float sinLat2 = sinLatitude * sinLatitude;
    // Snodgrass, Table 1 Magnetic - http://articles.adsabs.harvard.edu/pdf/1990ApJ...351..309S
    return dt * (0.01367 - 0.339 * sinLat2 - 0.485 * sinLat2 * sinLat2); // 2.879 urad/s - 14.1844 deg/86400s (not fully right: 1st SI, 2nd TDB)
}

vec3 differential(const float dt, const vec3 v) {
    float delta = differentialRotation(dt, v.y);
    float sinDelta = sin(delta);
    float cosDelta = cos(delta);
    return vec3(
        v.x * cosDelta - v.z * sinDelta,
        v.y,
        v.z * cosDelta + v.x * sinDelta);
}

// Observer-centred helioprojective geometry.
vec2 worldToHelioprojective(const vec3 world, const float observerDistance) {
    float zeta = observerDistance - world.z;
    return vec2(
        atan(world.x, zeta),
        atan(world.y, sqrt(world.x * world.x + zeta * zeta)));
}

vec3 helioprojectiveToObserverRay(const vec2 helioprojective) {
    float phi = helioprojective.x;
    float theta = helioprojective.y;
    float cosPhi = cos(phi);
    float cosTheta = cos(theta);
    float raySign = cosPhi * cosTheta < 0. ? -1. : 1.;
    return vec3(raySign * sin(phi) * cosTheta, raySign * sin(theta), -raySign * cosPhi * cosTheta);
}

// The sight line's intersection with the plane of sky, which is the coordinate the radial masks,
// the sector cuts and the off-limb enhancement factor are all defined on.
vec2 helioprojectiveToHpcXY(const vec2 helioprojective, const float observerDistance) {
    vec3 ray = helioprojectiveToObserverRay(helioprojective);
    if (ray.z >= 0.)
        discard;
    return -observerDistance * ray.xy / ray.z;
}

// Native zenithal coordinates for TAN/ARC/AZP/ZPN forward projection.
vec3 nativeZenithalCoordinates(const vec2 helioprojective, const Image img) {
    float phi = helioprojective.x;
    float theta = helioprojective.y;
    vec2 referenceAngles = img.crval / img.planeUnitsPerRadian;
    float phi0 = referenceAngles.x;
    float theta0 = referenceAngles.y;

    float sinLat = sin(theta);
    float cosLat = cos(theta);
    float sinLat0 = sin(theta0);
    float cosLat0 = cos(theta0);
    float deltaLon = phi - phi0;
    float sinDeltaLon = sin(deltaLon);
    float cosDeltaLon = cos(deltaLon);

    return vec3(
        cosLat * sinDeltaLon,
        cosLat0 * sinLat - sinLat0 * cosLat * cosDeltaLon,
        sinLat0 * sinLat + cosLat0 * cosLat * cosDeltaLon);
}

vec2 projectTanToWcsPlane(const vec2 helioprojective, const Image img) {
    vec3 nativeCoords = nativeZenithalCoordinates(helioprojective, img);
    if (nativeCoords.z <= 0.)
        discard;

    float scale = img.planeUnitsPerRadian / nativeCoords.z;
    return scale * nativeCoords.xy;
}

vec2 projectArcToWcsPlane(const vec2 helioprojective, const Image img) {
    vec3 nativeCoords = nativeZenithalCoordinates(helioprojective, img);
    float nativeRadius = length(nativeCoords.xy);
    if (nativeRadius == 0.)
        return vec2(0.);

    float nativeDistance = atan(nativeRadius, nativeCoords.z);
    float scale = img.planeUnitsPerRadian * nativeDistance / nativeRadius;
    return scale * nativeCoords.xy;
}

vec2 projectAzpToWcsPlane(const vec2 helioprojective, const Image img, const float[6] PV) {
    float mu = PV[1];
    float gamma = radians(PV[2]);

    vec3 nativeCoords = nativeZenithalCoordinates(helioprojective, img);
    if (nativeCoords.x == 0. && nativeCoords.y == 0.)
        return vec2(0.);

    // For the non-slanted AZP case, mu > 1 folds back once dR/dtheta changes sign.
    // Keep only the primary forward branch.
    if (gamma == 0. && mu > 1. && mu * nativeCoords.z + 1. <= 0.)
        discard;

    float denom = mu + nativeCoords.z - nativeCoords.y * tan(gamma);
    if (denom <= 0.)
        discard;

    float scale = img.planeUnitsPerRadian * (mu + 1.) / denom;
    return scale * vec2(nativeCoords.x, nativeCoords.y / cos(gamma));
}

float zpnRadial(const float eta, const float[6] PV) {
    float radial = PV[5];
    for (int i = 4; i >= 0; --i)
        radial = radial * eta + PV[i];
    return radial;
}

vec2 projectZpnToWcsPlane(const vec2 helioprojective, const Image img, const float[6] PV) {
    vec3 nativeCoords = nativeZenithalCoordinates(helioprojective, img);
    float nativeRadius = length(nativeCoords.xy);
    if (nativeRadius == 0.)
        return vec2(0.);

    float nativeDistance = atan(nativeRadius, nativeCoords.z);
    if (nativeDistance > img.zpnUpperEta)
        discard;

    float radial = zpnRadial(nativeDistance, PV);
    if (radial < 0.)
        discard;

    float scale = img.planeUnitsPerRadian * radial / nativeRadius;
    return scale * nativeCoords.xy;
}

float wrapDeltaLongitude(float lon, float lon0) {
    return mod(lon - lon0 + PI, TWOPI) - PI;
}

// Projection-space to texture-space mapping.
vec2 projectHelioprojectiveToWcsPlane(const vec2 helioprojective, const Image img, const float[6] PV) {
    if (img.projectionCode == WCS_PROJECTION_TAN)
        return projectTanToWcsPlane(helioprojective, img);
    if (img.projectionCode == WCS_PROJECTION_ARC)
        return projectArcToWcsPlane(helioprojective, img);
    if (img.projectionCode == WCS_PROJECTION_AZP)
        return projectAzpToWcsPlane(helioprojective, img, PV);
    if (img.projectionCode == WCS_PROJECTION_ZPN)
        return projectZpnToWcsPlane(helioprojective, img, PV);

    return projectTanToWcsPlane(helioprojective, img);
}

vec2 wcsPlaneToUnclampedTexcoord(const vec2 plane, const Image img) {
    if (!densityPlaneSet) {
        densityPlane = plane;
        densityPlaneSet = true;
    }
    vec2 centered = transform_plane_to_image(img.planeToImage, plane);
    vec4 rect = img.rect;
    return rect.zw * vec2(centered.x - rect.x, -centered.y - rect.y);
}

vec2 wcsPlaneToTexcoord(const vec2 plane, const Image img) {
    vec2 texcoord = wcsPlaneToUnclampedTexcoord(plane, img);
    clipNormalizedCoord(texcoord);
    return texcoord;
}

vec2 helioprojectiveToTexcoord(const vec2 helioprojective, const Image img, const float[6] PV) {
    vec2 plane = projectHelioprojectiveToWcsPlane(helioprojective, img, PV);
    return wcsPlaneToTexcoord(plane, img);
}

vec2 wcsPlaneToWrappedXTexcoord(const vec2 plane, const Image img) {
    vec2 texcoord = wcsPlaneToUnclampedTexcoord(plane, img);
    texcoord.x = fract(texcoord.x);
    clipNormalizedCoord(texcoord);
    return texcoord;
}

bool isSurfaceMap(const Image img) {
    return img.projectionCode == WCS_PROJECTION_CAR
        || img.projectionCode == WCS_PROJECTION_CEA;
}

vec2 sampleSurfaceMapTexcoord(const vec3 world, const Image img, const float[6] PV) {
    float longitude = atan(world.x, world.z);
    float sinLatitude = clamp(world.y / length(world), -1., 1.);
    float latitudeCoordinate;
    if (img.projectionCode == WCS_PROJECTION_CAR)
        latitudeCoordinate = asin(sinLatitude);
    else
        latitudeCoordinate = sinLatitude / max(abs(PV[1]), 1e-12);
    float planeUnitsPerRadian = img.planeUnitsPerRadian;
    vec2 referenceCoordinate = img.crval / planeUnitsPerRadian;
    vec2 plane = vec2(
        planeUnitsPerRadian * wrapDeltaLongitude(longitude, referenceCoordinate.x),
        planeUnitsPerRadian * (latitudeCoordinate - referenceCoordinate.y));
    return wcsPlaneToWrappedXTexcoord(plane, img);
}

bool helioprojectiveToWorld(const vec2 helioprojective, const float observerDistance, out vec3 world) {
    vec3 ray = helioprojectiveToObserverRay(helioprojective);
    float b = observerDistance * ray.z;
    float c = observerDistance * observerDistance - 1.;
    vec3 observer = vec3(0., 0., observerDistance);
    float discriminant = b * b - c;
    if (discriminant < 0.) {
        world = vec3(0.);
        return false;
    }

    float root = sqrt(discriminant);
    float tNear = -b - root;
    float tFar = -b + root;
    float t = tNear > 0. ? tNear : tFar;
    if (t <= 0.) {
        world = vec3(0.);
        return false;
    }

    world = observer + t * ray;
    return true;
}

/**
 * Sample a CAR/CEA surface map (the indexed Carrington synoptic map, among others) along a
 * helioprojective line of sight.
 *
 * A surface map is a map OF THE SPHERE: every texel is a longitude/latitude, so the only way to
 * sample it is to intersect the line of sight with the solar surface and ask where that point
 * lands on the map. That is why this discards off the limb rather than falling back to a plane:
 * a sight line that misses the Sun has no surface point, and inventing one is what produced a
 * smear across the page.
 *
 * The orthographic and latitudinal modes reach sampleSurfaceMapTexcoord directly, because they
 * already hold a world position. Every mode that reconstructs its picture from sight lines (HPC,
 * Helioradial in both implementations, Helioradial Unrolled, Observer Sky) needs this entry
 * instead, and reaching it from inside sampleHpcTexcoord is what stops the list going stale: the
 * previous arrangement left three of those five calling the generic path, which has no CAR/CEA
 * branch and silently treats them as TAN.
 *
 * The frame correction mirrors imageOrtho.frag: sight lines are built in the observer frame while
 * the map is glued to the Sun, so sourceViewQuat (which ImageLayer fills with the view rotation
 * for surface maps specifically) undoes the view.
 */
vec2 sampleSightLineSurfaceMapTexcoord(const vec2 helioprojective, const Image img, const float[6] PV) {
    vec3 world;
    if (!helioprojectiveToWorld(helioprojective, img.observerDistance, world))
        discard;
    limbSides += densityPlaneSet ? 2. : 1.; // image 0 is sampled first, and sets its plane coordinate
    return sampleSurfaceMapTexcoord(rotate_vector_inverse(img.sourceViewQuat, world), img, PV);
}

void clipSectorOpening(const float theta, const vec2 sector) {
    if (sector.y <= 0.)
        return;

    float delta = abs(theta - sector.x);
    float angularDistance = min(delta, TWOPI - delta);
    if (angularDistance < sector.y)
        discard;
}

void clipSectors(const vec2 point) {
    if (display.metadataSector.y <= 0. && display.userSector.y <= 0.)
        return;

    float theta = atan(point.y, point.x);
    clipSectorOpening(theta, display.metadataSector);
    clipSectorOpening(theta, display.userSector);
}

float pizzaHash(const float n) {
    return fract(sin(n * 12.9898 + display.pizzaD.z * 78.233) * 43758.5453);
}

// The slot that owns pizza cell c: Pizza.slotOfCell, which the labels use, says the same in Java.
// With the shuffle seed s set, repeat r of the N slots is turned by r times s, so each repeat still
// shows every slot once. Integer arithmetic on purpose: Java has to agree with it exactly.
float pizzaSlotOf(const float c) {
    float n = display.pizzaA.w;
    return mod(c + floor(c / n) * display.pizzaD.z, n);
}

// The sun pizza (HS-25): discard this fragment unless its cell belongs to this layer's slot.
// point is the position in the image's own solar frame in solar radii, north up, the frame the
// sector masks use, so a wedge edge is a solar position angle and stays on the Sun as the camera
// moves. In screen space the point is the fragment's offset from the viewport centre in pixels.
void clipPizza(const vec2 solarPoint) {
    float shape = display.pizzaA.x;
    if (shape == 0. || display.pizzaA.w < 1.)
        return;
    vec2 p = display.pizzaC.z == 0. ? solarPoint : gl_FragCoord.xy - display.pizzaD.xy;
    float r = length(p);
    if (r < display.pizzaB.z || (display.pizzaB.w > 0. && r > display.pizzaB.w))
        discard;

    float slot = display.pizzaA.y, k = max(display.pizzaA.z, 1.);
    float gap = display.pizzaB.y;
    if (shape == 2.) { // squares, turned with the pizza
        float c0 = cos(display.pizzaB.x), s0 = sin(display.pizzaB.x);
        vec2 q = vec2(c0 * p.x + s0 * p.y, -s0 * p.x + c0 * p.y) / max(display.pizzaC.x, 1e-6);
        vec2 tile = floor(q), f = fract(q);
        if (gap > 0. && (min(f.x, f.y) < gap || max(f.x, f.y) > 1. - gap))
            discard;
        float c = display.pizzaD.z == 0. ? tile.x + tile.y * display.pizzaC.y
                                        : floor(pizzaHash(tile.x * 57.31 + tile.y * 113.7) * 9973.); // scattered
        if (abs(pizzaSlotOf(c) - slot) > .5)
            discard;
        return;
    }

    // Position angle from solar north, counterclockwise (towards east), less the turn.
    float pa = mod(atan(-p.x, p.y) - display.pizzaB.x, TWOPI);
    float w = TWOPI / k;
    float column = floor(pa / w);
    float fw = pa / w - column;
    if (shape == 1.) { // wedges
        if (gap > 0. && min(fw, 1. - fw) * w < gap)
            discard;
        if (display.pizzaC.w > 0. && display.pizzaB.w > 0. && r > display.pizzaB.w * (1. - display.pizzaC.w * pizzaHash(column + 7.)))
            discard; // spokes of uneven length
        if (abs(pizzaSlotOf(column) - slot) > .5)
            discard;
        return;
    }

    // Polar tiles: the wedges cut again into rings, so Helioradial Unrolled shows square tiles.
    // Rows are counted on the page's own radial axis in Helioradial (pizzaC.x rows from the
    // centre to the outer radius), otherwise every pizzaC.x of radius.
    float radial = display.pizzaD.w != 0.
            ? warpUnitWith(r, screen.mapBounds.w, screen.limb > 0. ? screen.limb : 1. / screen.mapBounds.w, screen.lambda) * display.pizzaC.x
            : r / max(display.pizzaC.x, 1e-6);
    float row = floor(radial);
    float fr = radial - row;
    if (gap > 0. && (min(fw, 1. - fw) < gap || min(fr, 1. - fr) < gap))
        discard;
    if (abs(pizzaSlotOf(column + row * display.pizzaC.y) - slot) > .5)
        discard;
}

void clipPlanarMasks(const vec2 point) {
    clipPizza(point);
    clipSectors(point);

    float radial2 = dot(point, point);
    float minRadius2 = display.radii.x * display.radii.x;
    float maxRadius2 = display.radii.y * display.radii.y;
    if (radial2 > maxRadius2 || radial2 < minRadius2)
        discard;

    if (display.cutOff.z >= 0.) {
        float flatDist = abs(dot(point, display.cutOff.xy));
        vec2 cutOffAlt = vec2(-display.cutOff.y, display.cutOff.x);
        float flatDistAlt = abs(dot(point, cutOffAlt));
        if (flatDist > display.cutOff.z || flatDistAlt > display.cutOff.z)
            discard;
    }
}

vec2 sampleHpcTexcoord(const Image img, vec2 helioprojective, const vec2 hpcXY, const float[6] PV, out float enhancementFactor) {
    enhancementFactor = 1.;
    // A map of the sphere cannot answer through the observer-image path; see above.
    if (isSurfaceMap(img))
        return sampleSightLineSurfaceMapTexcoord(helioprojective, img, PV);

    float observerDistance = img.observerDistance;

    vec3 world;
    if (helioprojectiveToWorld(helioprojective, observerDistance, world)) {
        densityBranch = 1.;
        limbSides += densityPlaneSet ? 2. : 1.; // image 0 is sampled first, and sets its plane coordinate
        if (img.deltaT != 0.) {
            vec3 rotatedWorld = differential(img.deltaT, world);
            helioprojective = worldToHelioprojective(rotatedWorld, observerDistance);
        }
    } else {
        enhancementFactor = max(1., length(hpcXY));
    }

    return helioprojectiveToTexcoord(helioprojective, img, PV);
}

vec4 sampleWarpedHpcColor(const vec2 hpcXY) {
    vec2 helioprojective = worldToHelioprojective(vec3(hpcXY, 0.), images[0].observerDistance);
    clipPlanarMasks(hpcXY);
    float enhancementFactor;
    vec2 texCoord = sampleHpcTexcoord(images[0], helioprojective, hpcXY, pv0, enhancementFactor);
    if (display.isDiff == NODIFFERENCE)
        return getColor(texCoord, texCoord, enhancementFactor);

    vec2 diffHelioprojective = worldToHelioprojective(vec3(hpcXY, 0.), images[1].observerDistance);
    float diffEnhancementFactor;
    vec2 diffTexCoord = sampleHpcTexcoord(images[1], diffHelioprojective, hpcXY, pv1, diffEnhancementFactor);
    return getColor(texCoord, diffTexCoord, max(enhancementFactor, diffEnhancementFactor));
}
