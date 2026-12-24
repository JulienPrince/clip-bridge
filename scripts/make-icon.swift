// Dessine l'icône Mac : swift scripts/make-icon.swift <dossier .iconset>
import AppKit
let out = CommandLine.arguments[1]
try FileManager.default.createDirectory(atPath: out, withIntermediateDirectories: true)
for (points, scale) in [16, 32, 128, 256, 512].flatMap({ p in [(p, 1), (p, 2)] }) {
    let px = points * scale
    let rep = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: px, pixelsHigh: px, bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
    NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)
    let c = NSGraphicsContext.current!.cgContext
    c.translateBy(x: 0, y: CGFloat(px)); c.scaleBy(x: CGFloat(px) / 1024, y: -CGFloat(px) / 1024)
    func rect(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat, _ r: CGFloat) -> CGPath { CGPath(roundedRect: .init(x: x, y: y, width: w, height: h), cornerWidth: r, cornerHeight: r, transform: nil) }
    c.saveGState(); c.addPath(rect(100, 100, 824, 824, 185)); c.clip()
    let colors = [CGColor(red: 0.25, green: 0.47, blue: 0.96, alpha: 1), CGColor(red: 0.10, green: 0.27, blue: 0.74, alpha: 1)] as CFArray
    c.drawLinearGradient(CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: colors, locations: [0, 1])!, start: .init(x: 0, y: 100), end: .init(x: 0, y: 924), options: [])
    c.restoreGState()
    c.translateBy(x: 512, y: 512); c.scaleBy(x: 9.2, y: 9.2); c.translateBy(x: -55.5, y: -56)
    c.setFillColor(CGColor(red: 0.56, green: 0.69, blue: 1, alpha: 1)); c.addPath(rect(30, 27, 32, 42, 6)); c.fillPath()
    c.setFillColor(.white); c.addPath(rect(42, 39, 39, 46, 7)); c.fillPath()
    c.setFillColor(CGColor(red: 0.14, green: 0.34, blue: 0.84, alpha: 1))
    for p in [[(52, 53), (66, 53), (66, 48), (75, 55.5), (66, 63), (66, 58), (52, 58)], [(71, 67), (57, 67), (57, 62), (48, 69.5), (57, 77), (57, 72), (71, 72)]] as [[(CGFloat, CGFloat)]] {
        c.addLines(between: p.map { CGPoint(x: $0.0, y: $0.1) }); c.closePath(); c.fillPath()
    }
    try rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: "\(out)/icon_\(points)x\(points)\(scale == 2 ? "@2x" : "").png"))
}
