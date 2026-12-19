#import <AppKit/AppKit.h>
#import <CoreGraphics/CoreGraphics.h>
#import <dispatch/dispatch.h>
#import <IOKit/hidsystem/IOLLEvent.h>
#import <jawt_md.h>
#import <IOSurface/IOSurfaceRef.h>
#import <Metal/Metal.h>
#import <objc/runtime.h>
#import <QuartzCore/CATransaction.h>
#import <QuartzCore/CAMetalLayer.h>

@interface JHVMetalHostBox : NSObject
@property(nonatomic, strong) id<JAWT_SurfaceLayers> surfaceLayers;
@property(nonatomic, strong) CALayer *rootLayer;
@property(nonatomic, strong) CAMetalLayer *metalLayer;
@end

@implementation JHVMetalHostBox
@end

// Layer property changes are implicitly animated; the deep and EDR paths reconfigure a live layer,
// where an animated pixel format or transform is a visible glitch rather than a transition.
static void jhv_run_without_actions(void (^block)(void)) {
    [CATransaction begin];
    [CATransaction setDisableActions:YES];
    block();
    [CATransaction commit];
}

static CAMetalLayer *jhv_create_metal_layer(CGFloat contentsScale, CGSize size) {
    CAMetalLayer *metalLayer = [CAMetalLayer layer];
    metalLayer.opaque = YES;
    metalLayer.contentsScale = contentsScale;
    // Without this the layer defaults to kCAGravityResize: when the layer is resized, Core Animation
    // stretches the *previous* frame to the new bounds until fresh content is drawn, so a programmatic
    // layout change (collapsing a panel) briefly shows a distorted frame even though the drawable and
    // the viewport both end up correct.
    //
    // Without this the layer defaults to kCAGravityResize, which stretches the previous frame to the
    // new bounds until fresh content is drawn -- a visibly distorted frame on any programmatic resize.
    //
    // No anchor makes a stale frame correct: the right placement depends on which edge moved. Centre
    // is the deliberate choice, because it keeps the sidebar collapse -- the frequent one -- clean,
    // the Sun being drawn about the canvas centre. It leaves a brief vertical shift when the timelines
    // panel is collapsed, which is a once-a-session action. The only fix without this trade is an
    // atomic native resize-and-render, and every route to that dispatches synchronously to the main
    // thread, which deadlocks against AppKit.
    metalLayer.contentsGravity = kCAGravityCenter;
    metalLayer.frame = CGRectMake(0.0, 0.0, size.width, size.height);
    metalLayer.autoresizingMask = kCALayerWidthSizable | kCALayerHeightSizable;
    return metalLayer;
}

static CALayer *jhv_create_root_layer(CAMetalLayer *metalLayer, CGRect frame) {
    CALayer *rootLayer = [CALayer layer];
    rootLayer.masksToBounds = YES;
    rootLayer.frame = frame;
    [rootLayer addSublayer:metalLayer];
    return rootLayer;
}

static void jhv_run_on_main_sync(void (^block)(void)) {
    if ([NSThread isMainThread]) {
        block();
        return;
    }

    // A plain dispatch_sync(main) from the EDT deadlocks against AWT: LWCToolkit.invokeAndWait
    // pumps the main thread in its private "AWTRunLoopMode", which does NOT drain the main dispatch
    // queue, so if the AppKit thread is inside invokeAndWait while we hold the sync, neither side
    // advances. (Reliably hit when a second GUI process attaches its Metal layer.) Schedule the
    // block on the main run loop in both the default and the AWT modes so it runs even during
    // invokeAndWait, and wait on a semaphore. CFRunLoopPerformBlock runs the block once, in the
    // first of the given modes to become active.
    dispatch_semaphore_t done = dispatch_semaphore_create(0);
    CFRunLoopRef mainLoop = CFRunLoopGetMain();
    CFStringRef modes[] = {kCFRunLoopDefaultMode, CFSTR("AWTRunLoopMode")};
    CFArrayRef modeArray = CFArrayCreate(NULL, (const void **) modes, 2, &kCFTypeArrayCallBacks);
    CFRunLoopPerformBlock(mainLoop, modeArray, ^{
        block();
        dispatch_semaphore_signal(done);
    });
    CFRelease(modeArray);
    CFRunLoopWakeUp(mainLoop);
    dispatch_semaphore_wait(done, DISPATCH_TIME_FOREVER);
}

static void jhv_run_on_main_async(void (^block)(void)) {
    if ([NSThread isMainThread]) {
        block();
        return;
    }

    dispatch_async(dispatch_get_main_queue(), block);
}

static id<JAWT_SurfaceLayers> jhv_surface_layers(void *surfaceLayersPtr) {
    if (surfaceLayersPtr == NULL)
        return nil;

    id surfaceLayers = (__bridge id)surfaceLayersPtr;
    if (![surfaceLayers conformsToProtocol:@protocol(JAWT_SurfaceLayers)])
        return nil;

    return (id<JAWT_SurfaceLayers>)surfaceLayers;
}

static CGFloat jhv_layer_y(CALayer *windowLayer, double y, double height) {
    return windowLayer.geometryFlipped ? y : (windowLayer.bounds.size.height - y - height);
}

static CGFloat jhv_window_scale(CALayer *windowLayer) {
    CGFloat windowScale = windowLayer.contentsScale;
    // NSScreen.mainScreen is the screen holding the KEY window, not the screen this layer is
    // on. With a Retina laptop driving a 1x external display (or the reverse) that is the wrong
    // backing scale, and the drawable comes out at half or double size. Ask the layer's own
    // window first and only fall back to a global guess when there is no window to ask.
    if (windowScale <= 0.0) {
        NSWindow *window = [(NSView *)windowLayer.delegate isKindOfClass:NSView.class]
                ? ((NSView *)windowLayer.delegate).window
                : nil;
        if (window != nil)
            windowScale = window.backingScaleFactor;
    }
    if (windowScale <= 0.0)
        windowScale = NSScreen.mainScreen.backingScaleFactor;
    if (windowScale <= 0.0)
        windowScale = 1.0;
    return windowScale;
}

void *jhv_metal_host_create(void *surfaceLayersPtr, double x, double y, double width, double height) {
    __block void *result = NULL;
    jhv_run_on_main_sync(^{
        @autoreleasepool {
            id<JAWT_SurfaceLayers> surfaceLayers = jhv_surface_layers(surfaceLayersPtr);
            if (surfaceLayers == nil)
                return;

            CALayer *windowLayer = surfaceLayers.windowLayer;
            if (windowLayer == nil)
                return;

            JHVMetalHostBox *box = [JHVMetalHostBox new];
            CGFloat windowScale = jhv_window_scale(windowLayer);
            CGRect frame = CGRectMake(x, jhv_layer_y(windowLayer, y, height), width, height);
            box.surfaceLayers = surfaceLayers;
            box.metalLayer = jhv_create_metal_layer(windowScale, frame.size);
            box.rootLayer = jhv_create_root_layer(box.metalLayer, frame);
            surfaceLayers.layer = box.rootLayer;
            result = (__bridge_retained void *)box;
        }
    });
    return result;
}

// The layer frame follows the Canvas through JAWT now, so only the backing scale is pushed from
// Java: a monitor switch changes it without changing the bounds.
void jhv_metal_host_set_scale(void *boxPtr, double scale) {
    if (boxPtr == NULL)
        return;

    JHVMetalHostBox *box = (__bridge JHVMetalHostBox *)boxPtr;
    jhv_run_on_main_sync(^{
        @autoreleasepool {
            if (box.metalLayer.contentsScale != scale)
                box.metalLayer.contentsScale = scale;
        }
    });
}

void jhv_metal_host_set_visible(void *boxPtr, int visible) {
    if (boxPtr == NULL)
        return;

    JHVMetalHostBox *box = (__bridge JHVMetalHostBox *)boxPtr;
    jhv_run_on_main_async(^{
        @autoreleasepool {
            box.metalLayer.hidden = visible == 0;
        }
    });
}

void *jhv_metal_host_get_layer(void *boxPtr) {
    if (boxPtr == NULL)
        return NULL;

    JHVMetalHostBox *box = (__bridge JHVMetalHostBox *)boxPtr;
    return (__bridge void *)box.metalLayer;
}

// --- Deep-colour and EDR presentation --------------------------------------------------------
//
// The EGL window surface caps the canvas at 8 bits per channel because ANGLE's Metal backend
// only enumerates 8-bit configs. The route around it: the scene is rendered into an IOSurface
// wrapped as an EGL pbuffer (EGL_ANGLE_iosurface_client_buffer, whose format comes from the
// pbuffer attributes rather than the config), and these functions carry that IOSurface to the
// screen.
//
// Two modes, chosen by the caller:
//   edr = 0: 10-bit. BGR10A2 IOSurface, BGR10A2Unorm layer, colorspace nil, plain blit. The
//            compositor passes UNORM values through unchanged, so the image looks exactly as
//            the 8-bit path did with four times the levels.
//   edr = 1: RGBA16F IOSurface, RGBA16Float layer tagged extended linear sRGB with EDR content
//            requested, presented by a render pass that applies the sRGB EOTF (extended past
//            1.0). Measured 2026-09-04 (extra/test/native/edr_present_probe.m): tagging the layer
//            extended *sRGB* never engages EDR, extended *linear* sRGB does, so the conversion
//            to linear has to happen here. The canvas keeps the sRGB-encoded values every
//            shader and colour table assumes; only the last step changes.
//
// The vertical flip: GL's framebuffer origin is bottom-left, Metal's top-left. The 10-bit blit
// copies raw rows and flips the layer with a transform; the EDR pass samples row 0 at the
// bottom of the screen instead, so the layer transform is identity in that mode.

@interface JHVDeepPresenter : NSObject
@property(nonatomic, strong) id<MTLCommandQueue> queue;
@property(nonatomic, strong) id<MTLTexture> wrapped;        // primary MTLTexture view (slot 0)
@property(nonatomic, assign) IOSurfaceRef wrappedSurface;   // cache key only, not retained here
@property(nonatomic, strong) id<MTLCommandBuffer> pending0; // in-flight present for slot 0
@property(nonatomic, strong) id<MTLTexture> wrapped1;       // secondary MTLTexture view (slot 1, ping-pong)
@property(nonatomic, assign) IOSurfaceRef wrappedSurface1;  // cache key only, not retained here
@property(nonatomic, strong) id<MTLCommandBuffer> pending1; // in-flight present for slot 1
@property(nonatomic, strong) id<MTLRenderPipelineState> edrPipeline;
@property(nonatomic, assign) CFAbsoluteTime lastHeadroomPoll;
@end

@implementation JHVDeepPresenter
@end

static char jhv_deep_presenter_key;

// Screen headroom, read on the main thread after each EDR present and served from here, so the
// render thread never touches AppKit. 1.0 until the first EDR frame has been on screen.
static double jhv_edr_headroom_cached = 1.0;
// What the screen could offer if EDR content were present (16 on the XDR panel, 1 on an SDR
// one). Read when the layer is prepared, so the first frame already knows whether to bootstrap.
// Measured 2026-09-04: the compositor engages EDR only once content exceeds roughly 1.1 to
// 1.25, so a canvas that never goes past white never sees a headroom above 1.
static double jhv_edr_potential_cached = 1.0;

static NSScreen *jhv_screen_of_layer(CALayer *layer) {
    CALayer *root = layer;
    while (root.superlayer != nil)
        root = root.superlayer;
    id delegate = root.delegate;
    NSScreen *screen = [delegate isKindOfClass:NSView.class] ? ((NSView *)delegate).window.screen : nil;
    return screen != nil ? screen : NSScreen.mainScreen;
}

static NSString *const jhv_edr_shader_source = @
    "#include <metal_stdlib>\n"
    "using namespace metal;\n"
    "struct V { float4 pos [[position]]; float2 uv; };\n"
    "vertex V jhv_edr_vertex(uint vid [[vertex_id]]) {\n"
    "    float2 p[3] = { float2(-1, -1), float2(3, -1), float2(-1, 3) };\n"
    "    V o; o.pos = float4(p[vid], 0, 1);\n"
    // GL wrote row 0 as the bottom of the image; Metal's v = 0 is row 0. Mapping NDC y = -1
    // (screen bottom) to v = 0 therefore shows the image upright with no explicit flip.
    "    o.uv = (p[vid] + 1.0) * 0.5;\n"
    "    return o;\n"
    "}\n"
    "struct Boot { float on; float height; };\n"
    "fragment float4 jhv_edr_fragment(V in [[stage_in]], texture2d<float> src [[texture(0)]], constant Boot &boot [[buffer(0)]]) {\n"
    "    constexpr sampler s(coord::normalized, filter::nearest, address::clamp_to_edge);\n"
    "    float4 c = src.sample(s, in.uv);\n"
    // The compositor engages EDR only once something on screen exceeds about 1.25, and a 2x2
    // patch is enough (measured 2026-09-04; 1x1 is not). Until the screen reports headroom, a
    // 3x3 patch at 1.5 sits in the bottom-left corner, under the timestamp; then it is gone.
    "    if (boot.on > 0.5 && in.pos.x < 3.0 && in.pos.y > boot.height - 3.0) c = float4(1.5, 1.5, 1.5, 1.0);\n"
    // A UNORM canvas turned a shader NaN into 0 and an overshoot into 1; a half-float canvas keeps
    // both, and the compositor treats either as EDR content (measured 2026-09-04: EDR engaged with
    // no RGB above 1.0). Sanitize here, once, rather than in every overlay shader.
    "    c = select(c, float4(0.0), isnan(c) || isinf(c));\n"
    "    c = clamp(c, float4(0.0), float4(16.0, 16.0, 16.0, 1.0));\n"
    // sRGB EOTF, extended past 1.0 by applying it to the magnitude (how Apple's extended
    // spaces are defined). The canvas is premultiplied over an opaque black layer, so its RGB
    // is already the final colour and linearizing it directly is exact.
    "    float3 a = abs(c.rgb);\n"
    "    float3 lin = select(pow((a + 0.055) / 1.055, 2.4), a / 12.92, a <= 0.04045);\n"
    "    return float4(sign(c.rgb) * lin, c.a);\n"
    "}\n"
    // The projector mirror: the canvas's render area (rect, in normalized GL coordinates) fitted
    // into the drawable by the viewport, filtered because the projector rarely matches it 1:1.
    "struct Mirror { float4 rect; float boot; float w; float h; float pad; };\n"
    "fragment float4 jhv_mirror_fragment(V in [[stage_in]], texture2d<float> src [[texture(0)]], constant Mirror &m [[buffer(0)]]) {\n"
    "    constexpr sampler s(coord::normalized, filter::linear, address::clamp_to_edge);\n"
    "    float4 c = src.sample(s, m.rect.xy + in.uv * m.rect.zw);\n"
    "    if (m.boot > 0.5 && in.uv.x * m.w < 3.0 && in.uv.y * m.h < 3.0) c = float4(1.5, 1.5, 1.5, 1.0);\n"
    "    c = select(c, float4(0.0), isnan(c) || isinf(c));\n"
    "    c = clamp(c, float4(0.0), float4(16.0, 16.0, 16.0, 1.0));\n"
    "    float3 a = abs(c.rgb);\n"
    "    float3 lin = select(pow((a + 0.055) / 1.055, 2.4), a / 12.92, a <= 0.04045);\n"
    "    return float4(sign(c.rgb) * lin, c.a);\n"
    "}\n";

static id<MTLRenderPipelineState> jhv_edr_pipeline_named(id<MTLDevice> device, NSString *fragment) {
    NSError *error = nil;
    id<MTLLibrary> library = [device newLibraryWithSource:jhv_edr_shader_source options:nil error:&error];
    if (library == nil) {
        NSLog(@"jhv_metal_host: EDR shader failed to compile: %@", error);
        return nil;
    }
    MTLRenderPipelineDescriptor *desc = [MTLRenderPipelineDescriptor new];
    desc.vertexFunction = [library newFunctionWithName:@"jhv_edr_vertex"];
    desc.fragmentFunction = [library newFunctionWithName:fragment];
    desc.colorAttachments[0].pixelFormat = MTLPixelFormatRGBA16Float;
    id<MTLRenderPipelineState> pipeline = [device newRenderPipelineStateWithDescriptor:desc error:&error];
    if (pipeline == nil)
        NSLog(@"jhv_metal_host: EDR pipeline failed: %@", error);
    return pipeline;
}

static id<MTLRenderPipelineState> jhv_edr_pipeline(id<MTLDevice> device) {
    return jhv_edr_pipeline_named(device, @"jhv_edr_fragment");
}

// Switch the layer to the deep format for the mode. Returns 1 on success. Main-thread: the
// layer is in a live tree.
int jhv_metal_host_prepare_deep(void *layerPtr, int edr) {
    if (layerPtr == NULL)
        return 0;

    __block int ok = 0;
    jhv_run_on_main_sync(^{
        @autoreleasepool {
            CAMetalLayer *layer = (__bridge CAMetalLayer *)layerPtr;
            jhv_run_without_actions(^{
                // Upstream's JAWT root layer arrives without a Metal device, and the fork used to
                // supply one when it created the layer itself. Without a device there is no command
                // queue, so every deep present fails. framebufferOnly must go too: the non-EDR path
                // blits into the drawable, which a framebuffer-only texture refuses.
                if (layer.device == nil)
                    layer.device = MTLCreateSystemDefaultDevice();
                layer.framebufferOnly = NO;

                if (edr) {
                    layer.pixelFormat = MTLPixelFormatRGBA16Float;
                    layer.wantsExtendedDynamicRangeContent = YES;
                    CGColorSpaceRef linear = CGColorSpaceCreateWithName(kCGColorSpaceExtendedLinearSRGB);
                    layer.colorspace = linear;
                    CGColorSpaceRelease(linear);
                    layer.transform = CATransform3DIdentity; // the pass samples upright
                    NSScreen *screen = jhv_screen_of_layer(layer);
                    jhv_edr_potential_cached = screen != nil ? screen.maximumPotentialExtendedDynamicRangeColorComponentValue : 1.0;
                } else {
                    layer.pixelFormat = MTLPixelFormatBGR10A2Unorm;
                    layer.wantsExtendedDynamicRangeContent = NO;
                    layer.colorspace = nil;
                    layer.transform = CATransform3DMakeScale(1, -1, 1);
                }
            });
            ok = 1;
        }
    });
    return ok;
}

// Undo prepare_deep before ANGLE takes the layer back as an 8-bit window surface (ANGLE resets
// the pixel format itself, but not the transform, the colorspace or the EDR request).
void jhv_metal_host_reset_deep(void *layerPtr) {
    if (layerPtr == NULL)
        return;

    jhv_run_on_main_sync(^{
        @autoreleasepool {
            CAMetalLayer *layer = (__bridge CAMetalLayer *)layerPtr;
            jhv_run_without_actions(^{
                layer.transform = CATransform3DIdentity;
                layer.wantsExtendedDynamicRangeContent = NO;
                layer.colorspace = nil;
            });
        }
    });
}

// The canvas IOSurface: 'l10r' (BGR10A2, 4 bytes) for 10-bit, 'RGhA' (RGBA16F, 8 bytes) for
// EDR. Returned retained; release with jhv_deep_canvas_release.
void *jhv_deep_canvas_create(int width, int height, int edr) {
    if (width <= 0 || height <= 0)
        return NULL;

    int bytesPerElement = edr ? 8 : 4;
    int64_t pixelFormat = edr ? 'RGhA' : 'l10r';
    size_t bpr = IOSurfaceAlignProperty(kIOSurfaceBytesPerRow, (size_t)width * bytesPerElement);
    size_t allocSize = IOSurfaceAlignProperty(kIOSurfaceAllocSize, bpr * height);
    int64_t values[] = {width, height, pixelFormat, bytesPerElement, (int64_t)bpr, (int64_t)allocSize};
    CFStringRef keys[] = {kIOSurfaceWidth, kIOSurfaceHeight, kIOSurfacePixelFormat,
                          kIOSurfaceBytesPerElement, kIOSurfaceBytesPerRow, kIOSurfaceAllocSize};
    CFMutableDictionaryRef props = CFDictionaryCreateMutable(NULL, 6,
            &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks);
    for (size_t i = 0; i < 6; i++) {
        CFNumberRef number = CFNumberCreate(NULL, kCFNumberSInt64Type, &values[i]);
        CFDictionarySetValue(props, keys[i], number);
        CFRelease(number);
    }
    IOSurfaceRef surf = IOSurfaceCreate(props);
    CFRelease(props);
    return surf;
}

void jhv_deep_canvas_release(void *surfPtr) {
    if (surfPtr != NULL)
        CFRelease((IOSurfaceRef)surfPtr);
}

// The screen's current EDR headroom in units of SDR white, as of the last EDR present; 1.0
// before any (and always 1.0 when EDR is not engaged). Safe from any thread.
double jhv_metal_host_edr_headroom(void *layerPtr) {
    (void)layerPtr;
    return jhv_edr_headroom_cached;
}

// The screen's potential EDR headroom (what it can offer once EDR content is on it); 1.0 on a
// display without EDR. Safe from any thread.
double jhv_metal_host_edr_potential(void *layerPtr) {
    (void)layerPtr;
    return jhv_edr_potential_cached;
}

// Carry the rendered IOSurface into the layer's next drawable and present it. Called on the
// render thread after the GL work has finished (glFinish). With ping-pong IOSurfaces, the
// command buffer commits asynchronously and only waits for an earlier present of the SAME
// IOSurface slot, keeping the EDT unblocked while Metal presents the previous frame.
int jhv_metal_host_present_deep(void *layerPtr, void *surfPtr, int width, int height, int edr) {
    if (layerPtr == NULL || surfPtr == NULL || width <= 0 || height <= 0)
        return 0;

    @autoreleasepool {
        CAMetalLayer *layer = (__bridge CAMetalLayer *)layerPtr;
        IOSurfaceRef surf = (IOSurfaceRef)surfPtr;
        JHVDeepPresenter *presenter = objc_getAssociatedObject(layer, &jhv_deep_presenter_key);
        if (presenter == nil) {
            presenter = [JHVDeepPresenter new];
            presenter.queue = [layer.device newCommandQueue];
            objc_setAssociatedObject(layer, &jhv_deep_presenter_key, presenter, OBJC_ASSOCIATION_RETAIN_NONATOMIC);
        }
        if (presenter.queue == nil)
            return 0;
        if (edr && presenter.edrPipeline == nil) {
            presenter.edrPipeline = jhv_edr_pipeline(layer.device);
            if (presenter.edrPipeline == nil)
                return 0;
        }

        MTLPixelFormat canvasFormat = edr ? MTLPixelFormatRGBA16Float : MTLPixelFormatBGR10A2Unorm;
        // Two-slot texture wrapper cache for ping-pong IOSurfaces.
        int slot;
        id<MTLTexture> srcTex = nil;
        if (presenter.wrapped != nil && presenter.wrappedSurface == surf
                && presenter.wrapped.pixelFormat == canvasFormat
                && presenter.wrapped.width == (NSUInteger)width && presenter.wrapped.height == (NSUInteger)height) {
            slot = 0;
            srcTex = presenter.wrapped;
        } else if (presenter.wrapped1 != nil && presenter.wrappedSurface1 == surf
                && presenter.wrapped1.pixelFormat == canvasFormat
                && presenter.wrapped1.width == (NSUInteger)width && presenter.wrapped1.height == (NSUInteger)height) {
            slot = 1;
            srcTex = presenter.wrapped1;
        } else {
            MTLTextureDescriptor *desc = [MTLTextureDescriptor
                    texture2DDescriptorWithPixelFormat:canvasFormat
                                                 width:width height:height mipmapped:NO];
            desc.usage = MTLTextureUsageShaderRead;
            // IOSurface-backed textures must be Shared on unified memory, Managed on discrete.
            desc.storageMode = layer.device.hasUnifiedMemory ? MTLStorageModeShared : MTLStorageModeManaged;
            srcTex = [layer.device newTextureWithDescriptor:desc iosurface:surf plane:0];
            if (srcTex == nil)
                return 0;
            if (presenter.wrapped == nil || presenter.wrapped.width != (NSUInteger)width
                    || presenter.wrapped.height != (NSUInteger)height
                    || presenter.wrapped.pixelFormat != canvasFormat) {
                slot = 0;
                presenter.wrapped = srcTex;
                presenter.wrappedSurface = surf;
                presenter.wrapped1 = nil;
                presenter.wrappedSurface1 = NULL;
                presenter.pending0 = nil;
                presenter.pending1 = nil;
            } else {
                slot = 1;
                presenter.wrapped1 = srcTex;
                presenter.wrappedSurface1 = surf;
                presenter.pending1 = nil;
            }
        }
        // Only wait if a previous present from this same IOSurface slot is still in flight.
        id<MTLCommandBuffer> prior = (slot == 0) ? presenter.pending0 : presenter.pending1;
        if (prior != nil && prior.status != MTLCommandBufferStatusCompleted && prior.status != MTLCommandBufferStatusError)
            [prior waitUntilCompleted];

        // AWT owns the layer's frame since upstream moved to a JAWT root layer, and nothing else
        // sets the drawable size any more: without this nextDrawable returns nil on every frame
        // and the deep canvas presents nothing. The canvas was rendered at exactly this size.
        CGSize wanted = CGSizeMake(width, height);
        if (!CGSizeEqualToSize(layer.drawableSize, wanted))
            jhv_run_without_actions(^{ layer.drawableSize = wanted; });

        id<CAMetalDrawable> drawable = [layer nextDrawable];
        if (drawable == nil)
            return 0;

        id<MTLTexture> dst = drawable.texture;
        NSUInteger w = MIN((NSUInteger)width, dst.width);
        NSUInteger h = MIN((NSUInteger)height, dst.height);
        id<MTLCommandBuffer> commands = [presenter.queue commandBuffer];
        if (edr) {
            MTLRenderPassDescriptor *pass = [MTLRenderPassDescriptor renderPassDescriptor];
            pass.colorAttachments[0].texture = dst;
            pass.colorAttachments[0].loadAction = MTLLoadActionClear; // mid-resize border is black, not stale memory
            pass.colorAttachments[0].storeAction = MTLStoreActionStore;
            pass.colorAttachments[0].clearColor = MTLClearColorMake(0, 0, 0, 1);
            id<MTLRenderCommandEncoder> encoder = [commands renderCommandEncoderWithDescriptor:pass];
            [encoder setRenderPipelineState:presenter.edrPipeline];
            // Viewport covers exactly the canvas-sized region; the source is sampled 1:1 over it.
            [encoder setViewport:(MTLViewport){0, 0, (double)w, (double)h, 0, 1}];
            [encoder setFragmentTexture:srcTex atIndex:0];
            float boot[2] = { (jhv_edr_headroom_cached <= 1.0 && jhv_edr_potential_cached > 1.0) ? 1.0f : 0.0f, (float)h };
            [encoder setFragmentBytes:boot length:sizeof boot atIndex:0];
            [encoder drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
            [encoder endEncoding];
        } else {
            if (w != dst.width || h != dst.height) {
                // Mid-resize the canvas and the drawable disagree for a frame; clear the drawable so
                // the uncovered border is black rather than stale memory.
                MTLRenderPassDescriptor *pass = [MTLRenderPassDescriptor renderPassDescriptor];
                pass.colorAttachments[0].texture = dst;
                pass.colorAttachments[0].loadAction = MTLLoadActionClear;
                pass.colorAttachments[0].storeAction = MTLStoreActionStore;
                pass.colorAttachments[0].clearColor = MTLClearColorMake(0, 0, 0, 1);
                [[commands renderCommandEncoderWithDescriptor:pass] endEncoding];
            }
            id<MTLBlitCommandEncoder> blit = [commands blitCommandEncoder];
            [blit copyFromTexture:srcTex
                      sourceSlice:0 sourceLevel:0
                     sourceOrigin:MTLOriginMake(0, 0, 0) sourceSize:MTLSizeMake(w, h, 1)
                        toTexture:dst
                 destinationSlice:0 destinationLevel:0
                destinationOrigin:MTLOriginMake(0, 0, 0)];
            [blit endEncoding];
        }
        [commands presentDrawable:drawable];
        [commands commit];
        if (slot == 0)
            presenter.pending0 = commands;
        else
            presenter.pending1 = commands;

        // JHV_EDR_DEBUG=1: every 30th frame, scan the canvas for its brightest component and say
        // where it is. This is how "what exceeds white when the gain is 1" gets answered.
        static int debugFrame = 0;
        if (edr && getenv("JHV_EDR_DEBUG") != NULL && (debugFrame < 600 || (debugFrame % 30) == 0)) {
            [commands waitUntilCompleted];
            debugFrame++;
            NSUInteger bpr = (NSUInteger)width * 8;
            uint16_t *buf = malloc(bpr * height);
            [srcTex getBytes:buf bytesPerRow:bpr fromRegion:MTLRegionMake2D(0, 0, width, height) mipmapLevel:0];
            float best = -1; NSUInteger bx = 0, by = 0; int bc = 0; NSUInteger over = 0, bad = 0, alphaOver = 0;
            for (NSUInteger y = 0; y < (NSUInteger)height; y++)
                for (NSUInteger x = 0; x < (NSUInteger)width; x++) {
                    uint16_t *px = buf + (y * width + x) * 4;
                    float m = 0;
                    for (int c = 0; c < 4; c++) {
                        __fp16 h; memcpy(&h, &px[c], 2);
                        float v = (float)h;
                        if (!isfinite(v)) { bad++; continue; }
                        if (c == 3) { if (v > 1.0f) alphaOver++; continue; }
                        if (v > m) m = v;
                        if (v > best) { best = v; bx = x; by = y; bc = c; }
                    }
                    if (m > 1.0f) over++;
                }
            free(buf);
            if (over > 0 || bad > 0 || alphaOver > 0 || debugFrame == 1 || (debugFrame % 30) == 0)
                NSLog(@"jhv_metal_host EDR debug: frame %d canvas max %.4f (channel %d) at (%lu, %lu) of %dx%d, %lu pixels above 1.0, %lu non-finite components, %lu alpha above 1",
                      debugFrame, best, bc, (unsigned long)bx, (unsigned long)by, width, height, (unsigned long)over, (unsigned long)bad, (unsigned long)alphaOver);
        }

        if (edr) {
            CFAbsoluteTime now = CFAbsoluteTimeGetCurrent();
            if (now - presenter.lastHeadroomPoll >= 0.25) {
                presenter.lastHeadroomPoll = now;
                jhv_run_on_main_async(^{
                    @autoreleasepool {
                        NSScreen *screen = jhv_screen_of_layer(layer);
                        jhv_edr_headroom_cached = screen != nil ? screen.maximumExtendedDynamicRangeColorComponentValue : 1.0;
                        jhv_edr_potential_cached = screen != nil ? screen.maximumPotentialExtendedDynamicRangeColorComponentValue : 1.0;
                    }
                });
            }
        }
        return 1;
    }
}

void jhv_metal_host_destroy(void *boxPtr) {
    if (boxPtr == NULL)
        return;

    jhv_run_on_main_sync(^{
        @autoreleasepool {
            JHVMetalHostBox *box = (__bridge_transfer JHVMetalHostBox *)boxPtr;
            if (box.surfaceLayers.layer == box.rootLayer)
                box.surfaceLayers.layer = nil;
        }
    });
}

// --- Projector mirror in HDR --------------------------------------------------------------------
//
// Presentation mode with two screens shows the main canvas on the projector. When the projector
// reports EDR headroom, the canvas IOSurface that the main layer has just presented is drawn again
// into a second EDR layer on the projector's window: no readback, nothing clipped at white. Same
// format, colorspace and EOTF as the main EDR present. One mirror at a time, so its screen
// readings live in two statics, refreshed on the main thread after each present.

static double jhv_mirror_headroom_cached = 1.0;
static double jhv_mirror_potential_cached = 1.0;
static uint32_t jhv_mirror_display = 0;

// The projector's NSScreen by its CGDirectDisplayID. Not jhv_screen_of_layer: a JAWT layer tree's
// root has no NSView delegate, so that falls back to the main screen, which on a laptop is the
// XDR panel, and an SDR projector was then given HDR (2026-10-06). Main thread.
static NSScreen *jhv_mirror_screen(void) {
    for (NSScreen *screen in NSScreen.screens)
        if ([screen.deviceDescription[@"NSScreenNumber"] unsignedIntValue] == jhv_mirror_display)
            return screen;
    return nil;
}

// Make the layer an EDR layer and read its screen's potential headroom: above 1 means the
// projector can show HDR right now (with HDR switched on for it in System Settings). Main-thread.
double jhv_mirror_prepare(void *layerPtr, int displayId) {
    if (layerPtr == NULL)
        return 1.0;

    __block double potential = 1.0;
    jhv_run_on_main_sync(^{
        @autoreleasepool {
            CAMetalLayer *layer = (__bridge CAMetalLayer *)layerPtr;
            jhv_run_without_actions(^{
                if (layer.device == nil)
                    layer.device = MTLCreateSystemDefaultDevice();
                layer.framebufferOnly = NO;
                layer.pixelFormat = MTLPixelFormatRGBA16Float;
                layer.wantsExtendedDynamicRangeContent = YES;
                CGColorSpaceRef linear = CGColorSpaceCreateWithName(kCGColorSpaceExtendedLinearSRGB);
                layer.colorspace = linear;
                CGColorSpaceRelease(linear);
                layer.transform = CATransform3DIdentity;
            });
            jhv_mirror_display = (uint32_t)displayId;
            NSScreen *screen = jhv_mirror_screen();
            potential = screen != nil ? screen.maximumPotentialExtendedDynamicRangeColorComponentValue : 1.0;
            jhv_mirror_potential_cached = potential;
            jhv_mirror_headroom_cached = 1.0;
        }
    });
    return potential;
}

double jhv_mirror_headroom(void) {
    return jhv_mirror_headroom_cached;
}

double jhv_mirror_potential(void) {
    return jhv_mirror_potential_cached;
}

// Draw the region (x, y, w, h) of the RGBA16F canvas IOSurface (sw x sh, GL row order) into the
// mirror layer, fitted and centred in a drawable of dw x dh. Render thread, after the main
// present has completed; returns after the GPU is done with the IOSurface.
int jhv_mirror_present(void *layerPtr, void *surfPtr, int sw, int sh, int x, int y, int w, int h, int dw, int dh) {
    if (layerPtr == NULL || surfPtr == NULL || sw <= 0 || sh <= 0 || w <= 0 || h <= 0 || dw <= 0 || dh <= 0)
        return 0;

    @autoreleasepool {
        CAMetalLayer *layer = (__bridge CAMetalLayer *)layerPtr;
        IOSurfaceRef surf = (IOSurfaceRef)surfPtr;
        JHVDeepPresenter *presenter = objc_getAssociatedObject(layer, &jhv_deep_presenter_key);
        if (presenter == nil) {
            presenter = [JHVDeepPresenter new];
            presenter.queue = [layer.device newCommandQueue];
            presenter.edrPipeline = jhv_edr_pipeline_named(layer.device, @"jhv_mirror_fragment");
            objc_setAssociatedObject(layer, &jhv_deep_presenter_key, presenter, OBJC_ASSOCIATION_RETAIN_NONATOMIC);
        }
        if (presenter.queue == nil || presenter.edrPipeline == nil)
            return 0;

        if (presenter.wrapped == nil || presenter.wrappedSurface != surf
                || presenter.wrapped.width != (NSUInteger)sw || presenter.wrapped.height != (NSUInteger)sh) {
            MTLTextureDescriptor *desc = [MTLTextureDescriptor
                    texture2DDescriptorWithPixelFormat:MTLPixelFormatRGBA16Float width:sw height:sh mipmapped:NO];
            desc.usage = MTLTextureUsageShaderRead;
            desc.storageMode = layer.device.hasUnifiedMemory ? MTLStorageModeShared : MTLStorageModeManaged;
            presenter.wrapped = [layer.device newTextureWithDescriptor:desc iosurface:surf plane:0];
            presenter.wrappedSurface = surf;
            if (presenter.wrapped == nil)
                return 0;
        }

        CGSize wanted = CGSizeMake(dw, dh);
        if (!CGSizeEqualToSize(layer.drawableSize, wanted))
            jhv_run_without_actions(^{ layer.drawableSize = wanted; });
        id<CAMetalDrawable> drawable = [layer nextDrawable];
        if (drawable == nil)
            return 0;

        double scale = MIN(dw / (double)w, dh / (double)h);
        double fw = w * scale, fh = h * scale;
        id<MTLCommandBuffer> commands = [presenter.queue commandBuffer];
        MTLRenderPassDescriptor *pass = [MTLRenderPassDescriptor renderPassDescriptor];
        pass.colorAttachments[0].texture = drawable.texture;
        pass.colorAttachments[0].loadAction = MTLLoadActionClear;
        pass.colorAttachments[0].storeAction = MTLStoreActionStore;
        pass.colorAttachments[0].clearColor = MTLClearColorMake(0, 0, 0, 1);
        id<MTLRenderCommandEncoder> encoder = [commands renderCommandEncoderWithDescriptor:pass];
        [encoder setRenderPipelineState:presenter.edrPipeline];
        [encoder setViewport:(MTLViewport){(dw - fw) / 2, (dh - fh) / 2, fw, fh, 0, 1}];
        [encoder setFragmentTexture:presenter.wrapped atIndex:0];
        float m[8] = { x / (float)sw, y / (float)sh, w / (float)sw, h / (float)sh,
                       (jhv_mirror_headroom_cached <= 1.0 && jhv_mirror_potential_cached > 1.0) ? 1.0f : 0.0f,
                       (float)fw, (float)fh, 0.0f };
        [encoder setFragmentBytes:m length:sizeof m atIndex:0];
        [encoder drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
        [encoder endEncoding];
        [commands presentDrawable:drawable];
        [commands commit];
        [commands waitUntilCompleted];

        jhv_run_on_main_async(^{
            @autoreleasepool {
                NSScreen *screen = jhv_mirror_screen();
                jhv_mirror_headroom_cached = screen != nil ? screen.maximumExtendedDynamicRangeColorComponentValue : 1.0;
                jhv_mirror_potential_cached = screen != nil ? screen.maximumPotentialExtendedDynamicRangeColorComponentValue : 1.0;
            }
        });
        return 1;
    }
}

// Live hardware left/right modifier bitmask (bits 0..7 match ModifierSides constants in Java).
// CGEventSourceFlagsState reads only modifier state and requires no Accessibility permissions.
int32_t jhv_macos_modifier_sides(void) {
    CGEventFlags flags = CGEventSourceFlagsState(kCGEventSourceStateHIDSystemState);
    int32_t out = 0;
    if (flags & NX_DEVICELCTLKEYMASK)   out |= (1 << 0);
    if (flags & NX_DEVICERCTLKEYMASK)   out |= (1 << 1);
    if (flags & NX_DEVICELALTKEYMASK)   out |= (1 << 2);
    if (flags & NX_DEVICERALTKEYMASK)   out |= (1 << 3);
    if (flags & NX_DEVICELSHIFTKEYMASK) out |= (1 << 4);
    if (flags & NX_DEVICERSHIFTKEYMASK) out |= (1 << 5);
    if (flags & NX_DEVICELCMDKEYMASK)   out |= (1 << 6);
    if (flags & NX_DEVICERCMDKEYMASK)   out |= (1 << 7);
    return out;
}
