#!/usr/bin/env python3
"""The footprint filter in the warped views, through the shader itself, against the filter written out in numpy.

    xvfb-run -a python3 extra/test/test_footprint_warp.py [--compare OLD_imageCommon.frag] [--picture OUT.png]

footprint_e2e.py holds the filter to the reproject package through a whole export, on affine maps up
to 2.7 texels per output pixel. This covers what it does not: Helioradial's outer field, where the
view squeezes the image unevenly and by much more. It compiles imageCommon.frag with
imageRadialWarp.frag, draws white noise through them into a float target (desktop OpenGL through GLX,
Linux only; Mesa's software renderer is enough), and compares random output pixels with

  * the map worked out here in double precision (Box-Cox radius, TAN image centred on the Sun) and
    differenced over the same 2 x 2 pixel quads the GPU differences over, and
  * deforest.pyx's Gaussian sum over its whole square sample region, every texel, no cut and no steps.

Where the shader visits every texel of the ellipse the two agree to rounding (EXACT_TOL). Where it
steps, it is an estimate of that sum: its RMS difference on white noise, the worst case, must be under
STEP_TOL of the noise's own RMS (the nearest texel's, which this prints, is about 1). The nearest
texel, taken over the same pixels, must miss by at least 5 times the tolerance, so a filter that
never ran fails.

--compare draws the same views with another imageCommon.frag and reports how it does, with the time
each takes; --picture writes the two, side by side. Exit 0 on pass, 1 on a failure, and prints SKIP
where numpy or GLX is missing.
"""

from __future__ import annotations

import ctypes
import ctypes.util
import math
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
GLSL = ROOT / "resources" / "glsl"
FIELD = 223.0  # solar radii from the Sun to the image's edge: an assumed wide field, not an instrument's
OBSERVER = 215.0  # solar radii
MARGIN = 1.1  # MapMode.HELIORADIAL_MARGIN
DISK_SCALE = 0.5  # Display.DEFAULT_DISK_SCALE
WIDTH, REGION, FULL = 1.3, 4.0, 1.25  # ImageProcessingSettings.FOOTPRINT_WIDTH, and the shader's constants
CUT, MAX_SAMPLES = 2.5, 512.0
EXACT_TOL = 2e-3  # of the noise's RMS
STEP_TOL = 0.12
# lambda, texels across the drawn image, output height. 2048 is a 4096 pixel image after Auto's 2 x 2 blocks,
# what Auto picks for it at 1200 pixels (BlockMean.autoFactor of 4096 / 1200 * 1.1).
VIEWS = ((0.0, 2048, 1200), (0.5, 2048, 1200), (-0.5, 2048, 1200), (-1.0, 2048, 1200), (0.0, 4096, 600))


class GL:
    """The few OpenGL calls this needs, on a GLX context of its own."""

    def __init__(self) -> None:
        x11 = ctypes.CDLL(ctypes.util.find_library("X11") or "libX11.so.6")
        self.gl = ctypes.CDLL(ctypes.util.find_library("GL") or "libGL.so.1")
        p, i = ctypes.c_void_p, ctypes.c_int
        x11.XOpenDisplay.restype = p
        x11.XDefaultRootWindow.restype = ctypes.c_ulong
        x11.XDefaultRootWindow.argtypes = [p]
        display = x11.XOpenDisplay(None)
        if not display:
            raise OSError("no X display (run it under xvfb-run)")
        g = self.gl
        g.glXChooseFBConfig.restype = ctypes.POINTER(p)
        g.glXChooseFBConfig.argtypes = [p, i, ctypes.POINTER(i), ctypes.POINTER(i)]
        n = i()
        # GLX_DRAWABLE_TYPE pbuffer, GLX_RENDER_TYPE rgba
        configs = g.glXChooseFBConfig(display, 0, (i * 5)(0x8010, 4, 0x8011, 1, 0), ctypes.byref(n))
        if not n.value:
            raise OSError("no GLX framebuffer configuration")
        g.glXCreateNewContext.restype = p
        g.glXCreateNewContext.argtypes = [p, p, i, p, i]
        g.glXCreatePbuffer.restype = ctypes.c_ulong
        g.glXCreatePbuffer.argtypes = [p, p, ctypes.POINTER(i)]
        g.glXMakeContextCurrent.argtypes = [p, ctypes.c_ulong, ctypes.c_ulong, p]
        context = g.glXCreateNewContext(display, configs[0], 0x8014, None, 1)
        pbuffer = g.glXCreatePbuffer(display, configs[0], (i * 5)(0x8041, 16, 0x8040, 16, 0))
        if not context or not g.glXMakeContextCurrent(display, pbuffer, pbuffer, context):
            raise OSError("no OpenGL context")
        g.glXGetProcAddressARB.restype = p
        g.glXGetProcAddressARB.argtypes = [ctypes.c_char_p]
        g.glGetString.restype = ctypes.c_char_p

    def __call__(self, name: str, *args, restype=None):
        f = ctypes.CFUNCTYPE(restype, *[a if isinstance(a, type) else type(a) for a in args])(
            self.gl.glXGetProcAddressARB(name.encode()))
        return f(*args)


def u(v: int) -> ctypes.c_uint:
    return ctypes.c_uint(v)


def n(v: int) -> ctypes.c_int:
    return ctypes.c_int(v)


def program(gl: GL, common: Path) -> int:
    prog = gl("glCreateProgram", restype=ctypes.c_uint)
    fragment = common.read_text(encoding="utf-8") + (GLSL / "imageRadialWarp.frag").read_text(encoding="utf-8")
    for kind, text in ((0x8B31, (GLSL / "screen.vert").read_text(encoding="utf-8")), (0x8B30, fragment)):
        shader = gl("glCreateShader", u(kind), restype=ctypes.c_uint)
        source = ctypes.c_char_p(text.encode())
        gl("glShaderSource", u(shader), n(1), ctypes.pointer(source), ctypes.c_void_p(None))
        gl("glCompileShader", u(shader))
        ok, log = ctypes.c_int(), ctypes.create_string_buffer(4096)
        gl("glGetShaderiv", u(shader), u(0x8B81), ctypes.pointer(ok))
        if not ok.value:
            gl("glGetShaderInfoLog", u(shader), n(4096), ctypes.c_void_p(None), log)
            raise ValueError(f"{common} does not compile:\n{log.value.decode()}")
        gl("glAttachShader", u(prog), u(shader))
    gl("glLinkProgram", u(prog))
    ok = ctypes.c_int()
    gl("glGetProgramiv", u(prog), u(0x8B82), ctypes.pointer(ok))
    if not ok.value:
        raise ValueError(f"{common} does not link")
    return prog


def texture(gl: GL, unit: int, internal: int, w: int, h: int, fmt: int, kind: int, data) -> int:
    name = ctypes.c_uint()
    gl("glGenTextures", n(1), ctypes.pointer(name))
    gl("glActiveTexture", u(0x84C0 + unit))
    gl("glBindTexture", u(0x0DE1), name)
    for key, value in ((0x2801, 0x2600), (0x2800, 0x2600), (0x2802, 0x812F), (0x2803, 0x812F), (0x813D, 0)):
        gl("glTexParameteri", u(0x0DE1), u(key), n(value))  # NEAREST, CLAMP_TO_EDGE, one level
    gl("glPixelStorei", u(0x0CF5), n(1))
    gl("glTexImage2D", u(0x0DE1), n(0), n(internal), n(w), n(h), n(0), u(fmt), u(kind),
       ctypes.c_void_p(None if data is None else data.ctypes.data))
    return name.value


def limb(lam: float) -> float:
    """MapScale.BoxCoxRadialScale.autoLimb."""
    bc = math.log(FIELD) if lam == 0 else (FIELD ** lam - 1) / lam
    return min(max(max(1 / FIELD, 1 / (1 + bc)) * DISK_SCALE, 1 / FIELD), 0.9)


def draw(gl: GL, prog: int, image, lam: float, size: int, footprint: float):
    """The layer's stored value at each output pixel, bottom row first; NaN where nothing is drawn. And the seconds taken."""
    import numpy as np

    f32 = np.float32
    ones = np.full((1, 1), 255, np.uint8)
    made = [texture(gl, 0, 0x822D, image.shape[1], image.shape[0], 0x1903, 0x140B, image),  # R16F, as Studio uploads it
            texture(gl, 3, 0x8229, 1, 1, 0x1903, 0x1401, ones),
            texture(gl, 5, 0x8814, size, size, 0x1908, 0x1406, None)]
    fbo = ctypes.c_uint()
    gl("glGenFramebuffers", n(1), ctypes.pointer(fbo))
    gl("glBindFramebuffer", u(0x8D40), fbo)
    gl("glFramebufferTexture2D", u(0x8D40), u(0x8CE0), u(0x0DE1), u(made[2]), n(0))
    gl("glViewport", n(0), n(0), n(size), n(size))
    gl("glUseProgram", u(prog))
    one = [-FIELD, -FIELD, 1 / (2 * FIELD), 1 / (2 * FIELD), 1, 0, 0, 1, 0, 0, OBSERVER, 0, 1e9, OBSERVER, 0, footprint,
           0, 0, 0, 1, 0, 0, 0, 1]
    half = MARGIN / 2
    screen = [half, 0, 0, 0, 0, half, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 360, 0, FIELD, 0, 0, 1, lam, limb(lam), 0, 0, 0]
    shown = [1, 1, 1, 1, 0, 0, 0, 0, 0, 1, 1, 1, 0, 0, 0, 0, 0, 0, -1, 0, 0, 1e9, 0, 1, 0, 0, 1, 0, 1, 1, 0, 0,
             0, 0, 0, 0] + [0] * 24  # raw output, no Levels, no masks
    for binding, (block, values) in enumerate((("ImageBlock", one + one), ("ScreenBlock", screen), ("DisplayBlock", shown))):
        data = np.array(values, f32)
        ubo = ctypes.c_uint()
        gl("glGenBuffers", n(1), ctypes.pointer(ubo))
        gl("glBindBufferBase", u(0x8A11), u(binding), ubo)
        gl("glBufferData", u(0x8A11), ctypes.c_ssize_t(data.nbytes), ctypes.c_void_p(data.ctypes.data), u(0x88E4))
        index = gl("glGetUniformBlockIndex", u(prog), ctypes.c_char_p(block.encode()), restype=ctypes.c_uint)
        gl("glUniformBlockBinding", u(prog), u(index), u(binding))
    for unit, sampler in ((0, "image"), (0, "diffImage"), (1, "lut"), (3, "mask")):
        where = gl("glGetUniformLocation", u(prog), ctypes.c_char_p(sampler.encode()), restype=ctypes.c_int)
        gl("glUniform1i", n(where), n(unit))
    quad = np.array([-1, -1, 0, 1, 1, -1, 0, 1, -1, 1, 0, 1, 1, 1, 0, 1], f32)
    vbo, vao = ctypes.c_uint(), ctypes.c_uint()
    gl("glGenVertexArrays", n(1), ctypes.pointer(vao))
    gl("glBindVertexArray", vao)
    gl("glGenBuffers", n(1), ctypes.pointer(vbo))
    gl("glBindBuffer", u(0x8892), vbo)
    gl("glBufferData", u(0x8892), ctypes.c_ssize_t(quad.nbytes), ctypes.c_void_p(quad.ctypes.data), u(0x88E4))
    gl("glEnableVertexAttribArray", u(0))
    gl("glVertexAttribPointer", u(0), n(4), u(0x1406), ctypes.c_ubyte(0), n(0), ctypes.c_void_p(None))
    gl("glClearColor", *[ctypes.c_float(math.nan)] * 4)
    out = np.empty((size, size, 4), f32)
    best = math.inf
    for _ in range(3):
        gl("glClear", u(0x4000))
        gl("glFinish")
        start = time.perf_counter()
        gl("glDrawArrays", u(5), n(0), n(4))
        gl("glFinish")
        best = min(best, time.perf_counter() - start)
    gl("glReadPixels", n(0), n(0), n(size), n(size), u(0x1908), u(0x1406), ctypes.c_void_p(out.ctypes.data))
    if (error := gl("glGetError", restype=ctypes.c_uint)) != 0:
        raise ValueError(f"OpenGL error {error:#x}")
    for t in made:
        gl("glDeleteTextures", n(1), ctypes.pointer(ctypes.c_uint(t)))
    return out[..., 0].astype(np.float64), best


def texel_map(lam: float, texels: int, size: int):
    """Where each output pixel samples the image, in 0-based texel indices (x, y), and the pixels inside the drawn disk."""
    import numpy as np

    pos = ((np.arange(size) + 0.5) / size - 0.5) * MARGIN
    x, y = np.meshgrid(pos, pos)
    view = np.hypot(x, y)
    t = 2 * view
    lb = limb(lam)
    v = np.maximum((t - lb) / (1 - lb), 0)
    r = np.where(t <= lb, t / lb, FIELD ** v if lam == 0 else np.maximum(1 + v * (FIELD ** lam - 1), 1e-9) ** (1 / lam))
    return (0.5 + x * r / view / (2 * FIELD)) * texels - 0.5, (0.5 - y * r / view / (2 * FIELD)) * texels - 0.5, t


def check_view(got, near, image, lam: float, texels: int, size: int) -> tuple[int, str]:
    import numpy as np

    px, py, t = texel_map(lam, texels, size)
    q = np.arange(size) // 2 * 2  # the 2 x 2 quad each pixel's derivatives come from
    ji = np.stack([np.stack([p[:, q + 1] - p[:, q], p[q + 1, :] - p[q, :]], -1) for p in (px, py)], -2)
    uu, s, vt = np.linalg.svd(ji)
    p1, p2 = np.maximum(s[..., 0], 1), np.maximum(s[..., 1], 1)
    drawn = np.isfinite(got) & (t[q][:, q] < 0.99) & (t < 0.99) & (s[..., 0] >= FULL)
    steps = math.pi * CUT ** 2 * p1 * p2 > MAX_SAMPLES
    if size % 2:
        raise ValueError("an even output size, so that every pixel has its quad")
    rng = np.random.default_rng(20261225)
    noise = image.std()
    failures, lines = 0, []
    for name, where, tol in (("up to 4 to 1", drawn & ~steps & (s[..., 0] <= 4), EXACT_TOL),
                             ("past 4 to 1", drawn & ~steps & (s[..., 0] > 4), EXACT_TOL),
                             ("stepped", drawn & steps, STEP_TOL)):
        rows, cols = np.nonzero(where)
        if len(rows) < 500:
            continue
        pick = rng.choice(len(rows), 400, replace=False)
        want = []
        for row, col in zip(rows[pick], cols[pick]):
            radius = REGION / 2 * p1[row, col]
            cx, cy = px[row, col], py[row, col]
            xs = np.arange(max(math.ceil(cx - radius), 0), min(math.floor(cx + radius), texels - 1) + 1)
            ys = np.arange(max(math.ceil(cy - radius), 0), min(math.floor(cy + radius), texels - 1) + 1)
            j = uu[row, col].T / np.array([[p1[row, col]], [p2[row, col]]])  # |J d| does not need V
            d1 = j[0, 0] * (xs - cx) + j[0, 1] * (ys - cy)[:, None]
            d2 = j[1, 0] * (xs - cx) + j[1, 1] * (ys - cy)[:, None]
            w = np.exp(-2 * (d1 ** 2 + d2 ** 2) / WIDTH ** 2)
            want.append((w * image[ys[0]:ys[-1] + 1, xs[0]:xs[-1] + 1]).sum() / w.sum())
        want = np.array(want)
        rms = math.sqrt(((got[rows[pick], cols[pick]] - want) ** 2).mean()) / noise
        skipped = math.sqrt(((near[rows[pick], cols[pick]] - want) ** 2).mean()) / noise
        ok = rms <= tol and skipped >= 5 * tol
        failures += not ok
        lines.append(f"  {'ok  ' if ok else 'FAIL'} lambda {lam:g}, {texels} texels on {size} px, {name} ({where.sum() / (t < 1).sum():.0%} of the disk, "
                     f"to {s[..., 0][where].max():.1f} to 1): RMS {rms:.4f} of the noise (tolerance {tol:g}), nearest texel {skipped:.2f}")
    return failures, "\n".join(lines)


def main(argv: list[str]) -> int:
    args = dict(zip(argv[::2], argv[1::2]))
    if len(argv) % 2 or set(args) - {"--compare", "--picture"}:
        print(__doc__)
        return 2
    try:
        import numpy as np
        gl = GL()
    except (ImportError, OSError, AttributeError) as e:
        print(f"SKIP: test_footprint_warp needs numpy and GLX ({e})")
        return 0
    print(f"  {gl.gl.glGetString(0x1F01).decode()}")
    prog = program(gl, GLSL / "imageCommon.frag")
    old = program(gl, Path(args["--compare"])) if "--compare" in args else None
    failures = checked = 0
    for lam, texels, size in VIEWS:
        noise = np.random.default_rng(7).uniform(0.1, 0.9, (texels, texels)).astype(np.float16)
        image = noise.astype(np.float64)
        near, t_near = draw(gl, prog, noise, lam, size, 0)
        got, t_new = draw(gl, prog, noise, lam, size, WIDTH)
        bad, text = check_view(got, near, image, lam, texels, size)
        failures += bad
        checked += text.count("lambda")
        print(text)
        if old is not None:
            before, t_old = draw(gl, old, noise, lam, size, WIDTH)
            print(f"       with {args['--compare']}:\n" + check_view(before, near, image, lam, texels, size)[1])
            print(f"       seconds a frame here: nearest {t_near:.3f}, that shader {t_old:.3f}, this one {t_new:.3f}")
            if "--picture" in args and (lam, texels) == VIEWS[0][:2]:
                from PIL import Image
                pair = np.concatenate([before, got], 1)[::-1]
                Image.fromarray((np.clip(np.nan_to_num(pair), 0, 1) * 255).astype(np.uint8)).save(args["--picture"])
    if not checked:
        print("  FAIL nothing was compared")
    return 1 if failures or not checked else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
