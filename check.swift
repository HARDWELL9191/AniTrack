// Does a subtitle blink on its AVSampleBufferDisplayLayer when the next picture is handed over ahead of time?
// As the player does it: a video layer with a picture for each frame and a subtitle layer above it, one clock, 128 ms ahead.
import AppKit
import AVFoundation
import CoreMedia

let W = 1600, H = 900, fps = 24000.0 / 1001, lead = 0.128
func buffer(_ w: Int, _ h: Int, _ paint: (UnsafeMutablePointer<UInt8>, Int) -> Void) -> CVPixelBuffer {
    var b: CVPixelBuffer?
    CVPixelBufferCreate(nil, w, h, kCVPixelFormatType_32BGRA, [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary, &b)
    CVPixelBufferLockBaseAddress(b!, [])
    let p = CVPixelBufferGetBaseAddress(b!)!.assumingMemoryBound(to: UInt8.self), s = CVPixelBufferGetBytesPerRow(b!)
    memset(p, 0, s * h); paint(p, s)
    CVPixelBufferUnlockBaseAddress(b!, [])
    return b!
}
func sample(_ b: CVPixelBuffer, at t: Double) -> CMSampleBuffer {
    var f: CMFormatDescription?, s: CMSampleBuffer?
    CMVideoFormatDescriptionCreateForImageBuffer(allocator: nil, imageBuffer: b, formatDescriptionOut: &f)
    var i = CMSampleTimingInfo(duration: .invalid, presentationTimeStamp: CMTime(seconds: t, preferredTimescale: 1_000_000_000), decodeTimeStamp: .invalid)
    CMSampleBufferCreateReadyWithImageBuffer(allocator: nil, imageBuffer: b, formatDescription: f!, sampleTiming: &i, sampleBufferOut: &s)
    return s!
}
let text = buffer(W, H) { p, s in for y in 780..<840 { memset(p + y * s + 400 * 4, 255, 800 * 4) } }
let clear = buffer(W, H) { _, _ in }

// A line for 40 frames (1.7 s), nothing for 20.
func run(_ name: String, tint: Int, each: Bool, clock: Bool, seconds: Double, in host: CALayer, done: @escaping () -> Void) {
    // The picture: a dark colour that says which part this is, and a bar that moves with each frame.
    let pictures = (0..<8).map { n in buffer(W, H) { p, s in
        for y in 0..<H { for x in 0..<W { p[y * s + x * 4 + tint] = 90; p[y * s + x * 4 + 3] = 255 } }
        for y in 0..<200 { for x in 0..<200 { for c in 0..<3 { p[y * s + (x + n * 200) * 4 + c] = 120 } } }
    } }
    let video = AVSampleBufferDisplayLayer(), subs = AVSampleBufferDisplayLayer()
    var tb: CMTimebase!; CMTimebaseCreateWithSourceClock(allocator: nil, sourceClock: CMClockGetHostTimeClock(), timebaseOut: &tb)
    let base = tb!
    CATransaction.begin(); CATransaction.setDisableActions(true)
    host.sublayers?.forEach { $0.removeFromSuperlayer() }
    for l in [video, subs] { l.controlTimebase = base; l.videoGravity = .resize; l.frame = host.bounds; host.addSublayer(l) }
    CATransaction.commit()
    Thread.detachNewThread {
        Thread.sleep(forTimeInterval: 0.5)
        CMTimebaseSetTime(base, time: .zero); CMTimebaseSetRate(base, rate: 1)
        var n = 0, was: Bool?, lines = 0
        while Double(n) / fps < seconds {
            let due = 0.5 + Double(n) / fps
            while CMTimeGetSeconds(CMTimebaseGetTime(base)) < due - lead { usleep(500) }
            autoreleasepool {
                if clock, n % 6 == 0 { CMTimebaseSetRate(base, rate: 1 + Double.random(in: -0.0008...0.0008)) }
                let on = n % 60 < 40
                if each || on != was { subs.sampleBufferRenderer.enqueue(sample(on ? text : clear, at: due)); if on, was != true { lines += 1 } }
                was = on
                video.sampleBufferRenderer.enqueue(sample(pictures[n % 8], at: due))
            }
            n += 1
        }
        Thread.sleep(forTimeInterval: 0.6)
        print("\(name): \(lines) lines, video \(video.sampleBufferRenderer.status.rawValue), subtitles \(subs.sampleBufferRenderer.status.rawValue)"); fflush(stdout)
        DispatchQueue.main.async(execute: done)
    }
}

let app = NSApplication.shared; app.setActivationPolicy(.regular)
let frame = NSRect(x: 0, y: 0, width: 960, height: 540)
let window = NSWindow(contentRect: frame, styleMask: [.borderless], backing: .buffered, defer: false)
window.level = .screenSaver; window.contentView!.wantsLayer = true; window.backgroundColor = .black; window.center(); window.makeKeyAndOrderFront(nil)
app.activate(ignoringOtherApps: true)
let host = CALayer(); host.frame = frame; window.contentView!.layer!.addSublayer(host)
let T = Double(CommandLine.arguments.dropFirst().first ?? "100")!
DispatchQueue.main.asyncAfter(deadline: .now() + 2) {
    run("only changes (blue)", tint: 0, each: false, clock: true, seconds: T, in: host) {
        run("each frame (red)", tint: 2, each: true, clock: true, seconds: T, in: host) {
            run("only changes, steady clock (green)", tint: 1, each: false, clock: false, seconds: T, in: host) { exit(0) }
        }
    }
}
app.run()
