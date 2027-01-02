// Does a subtitle on an AVSampleBufferDisplayLayer move when the empty picture after it has another size?
// The player's way: each subtitle picture covers the whole layer; when a line ends, a transparent one follows.
import AVFoundation
import CoreMedia
import QuartzCore
#if os(macOS)
import AppKit
#else
import UIKit
#endif

let W = 1600, H = 900, fps = 24.0, lead = 0.05
func buffer(_ w: Int, _ h: Int, line: Int?) -> CVPixelBuffer {
    var b: CVPixelBuffer?
    CVPixelBufferCreate(nil, w, h, kCVPixelFormatType_32BGRA, [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary, &b)
    CVPixelBufferLockBaseAddress(b!, [])
    let p = CVPixelBufferGetBaseAddress(b!)!.assumingMemoryBound(to: UInt8.self), s = CVPixelBufferGetBytesPerRow(b!)
    memset(p, 0, s * h)
    if line != nil {   // a white "line of text" at the bottom: x 400...1200, y 780...840
        for y in 780..<840 { for x in 400..<1200 { let i = y * s + x * 4; p[i] = 255; p[i+1] = 255; p[i+2] = 255; p[i+3] = 255 } }
    }
    CVPixelBufferUnlockBaseAddress(b!, [])
    for (k, v) in [(kCVImageBufferAlphaChannelIsOpaque, kCFBooleanFalse as CFTypeRef), (kCVImageBufferAlphaChannelModeKey, kCVImageBufferAlphaChannelMode_PremultipliedAlpha),
                   (kCVImageBufferColorPrimariesKey, kCVImageBufferColorPrimaries_ITU_R_709_2), (kCVImageBufferTransferFunctionKey, kCVImageBufferTransferFunction_sRGB)] {
        CVBufferSetAttachment(b!, k, v, .shouldPropagate)
    }
    return b!
}
func sample(_ b: CVPixelBuffer, at t: Double) -> CMSampleBuffer {
    var f: CMFormatDescription?, s: CMSampleBuffer?
    CMVideoFormatDescriptionCreateForImageBuffer(allocator: nil, imageBuffer: b, formatDescriptionOut: &f)
    var i = CMSampleTimingInfo(duration: .invalid, presentationTimeStamp: CMTime(seconds: t, preferredTimescale: 1_000_000_000), decodeTimeStamp: .invalid)
    CMSampleBufferCreateReadyWithImageBuffer(allocator: nil, imageBuffer: b, formatDescription: f!, sampleTiming: &i, sampleBufferOut: &s)
    return s!
}

final class Check: NSObject {
    let layer = AVSampleBufferDisplayLayer(), back = CALayer(), small: Bool
    var timebase: CMTimebase!, log: [String] = [], last = ""
    init(small: Bool) { self.small = small; super.init()
        CMTimebaseCreateWithSourceClock(allocator: nil, sourceClock: CMClockGetHostTimeClock(), timebaseOut: &timebase)
        layer.controlTimebase = timebase; layer.videoGravity = .resize
        back.backgroundColor = CGColor(red: 0, green: 0, blue: small ? 0.4 : 0, alpha: 1)   // (the recording shows which part this is)
        back.addSublayer(layer)
    }
    func tree(_ l: CALayer, _ d: Int = 0) -> String {
        let p = l.presentation() ?? l, t = p.transform
        var s = "\(type(of: l)) b=\(Int(p.bounds.width))x\(Int(p.bounds.height)) pos=\(Int(p.position.x)),\(Int(p.position.y)) scale=\(String(format: "%.2f,%.2f", t.m11, t.m22)) anim=\(l.animationKeys() ?? [])"
        for c in l.sublayers ?? [] { s += " > " + tree(c, d + 1) }
        return s
    }
    func run(seconds: Double) {
        CMTimebaseSetTime(timebase, time: .zero); CMTimebaseSetRate(timebase, rate: 1)
        let text = (0..<3).map { buffer(W, H, line: $0) }, clear = small ? buffer(2, 2, line: nil) : buffer(W, H, line: nil)
        let start = CACurrentMediaTime()
        // The player draws from a thread of its own.
        Thread.detachNewThread { [self] in
            var n = 0
            // A line for 7 frames, nothing for 5.
            while Double(n) / fps < seconds {
                let due = 0.5 + Double(n) / fps
                while CMTimeGetSeconds(CMTimebaseGetTime(timebase)) < due - lead { usleep(500) }
                let k = n % 12
                if k == 0 || k == 7 {
                    autoreleasepool { layer.sampleBufferRenderer.enqueue(sample(k == 0 ? text[(n / 12) % 3] : clear, at: due)) }
                    DispatchQueue.main.async { self.log.append(String(format: "%.1f ms enqueued %@ for %.1f", (CACurrentMediaTime() - start) * 1000, k == 0 ? "TEXT" : "empty", due * 1000)) }
                }
                n += 1
            }
        }
        // What the layer looks like inside, each millisecond.
        Timer.scheduledTimer(withTimeInterval: 0.001, repeats: true) { [self] t in
            let now = (CACurrentMediaTime() - start) * 1000, s = tree(layer)
            if s != last { log.append(String(format: "%.1f ms %@", now, s)); last = s }
            if now > seconds * 1000 + 700 {
                t.invalidate()
                print("==== empty pictures: \(small ? "2x2" : "same size")"); log.prefix(60).forEach { print($0) }
                fflush(stdout)
                done()
            }
        }
    }
    var done: () -> Void = {}
}

var checks: [Check] = []
func begin(on host: CALayer, size: CGRect) {
    func part(_ small: Bool, then: @escaping () -> Void) {
        let c = Check(small: small); checks.append(c)
        CATransaction.begin(); CATransaction.setDisableActions(true)
        host.sublayers?.forEach { $0.removeFromSuperlayer() }
        c.back.frame = size; c.layer.frame = c.back.bounds; host.addSublayer(c.back)
        CATransaction.commit()
        c.done = then
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { c.run(seconds: 25) }
    }
    part(true) { part(false) { print("==== done"); fflush(stdout); DispatchQueue.main.asyncAfter(deadline: .now() + 1) { exit(0) } } }
}
#if os(macOS)
let app = NSApplication.shared; app.setActivationPolicy(.regular)
let frame = NSRect(x: 0, y: 0, width: 960, height: 540)
let window = NSWindow(contentRect: frame, styleMask: [.borderless], backing: .buffered, defer: false)
window.level = .screenSaver; window.contentView!.wantsLayer = true; window.center(); window.makeKeyAndOrderFront(nil)
app.activate(ignoringOtherApps: true)
DispatchQueue.main.asyncAfter(deadline: .now() + 3) { begin(on: window.contentView!.layer!, size: frame) }
app.run()
#else
class D: UIResponder, UIApplicationDelegate {
    var window: UIWindow?
    func application(_ a: UIApplication, didFinishLaunchingWithOptions o: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
        let w = UIWindow(frame: UIScreen.main.bounds); w.rootViewController = UIViewController(); w.makeKeyAndVisible(); window = w
        let b = w.bounds
        DispatchQueue.main.asyncAfter(deadline: .now() + 3) { begin(on: w.rootViewController!.view.layer, size: CGRect(x: 0, y: 150, width: b.width, height: b.width * 9 / 16)) }
        return true
    }
}
UIApplicationMain(CommandLine.argc, CommandLine.unsafeArgv, nil, NSStringFromClass(D.self))
#endif
