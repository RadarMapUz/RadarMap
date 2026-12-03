// Растеризатор генератора значков: CoreGraphics, без сторонних пакетов.
// Вход — JSON заданий от build.py: пути уже в точках (только M/L/C/Z, абсолютные).
import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

struct Op: Decodable {
    let k: String
    let d: String
    let rgba: [Double]
    var w: Double?
    var eo: Bool?
    var dash: [Double]?
    var shadow: [Double]?
}

struct Job: Decodable {
    let out: String
    let w: Int
    let h: Int
    let scale: Double
    let ops: [Op]
}

func path(_ d: String) -> CGPath {
    let p = CGMutablePath()
    var nums: [Double] = []
    var cmd: Character = " "
    func flush() {
        switch cmd {
        case "M": p.move(to: CGPoint(x: nums[0], y: nums[1]))
        case "L": p.addLine(to: CGPoint(x: nums[0], y: nums[1]))
        case "C": p.addCurve(to: CGPoint(x: nums[4], y: nums[5]), control1: CGPoint(x: nums[0], y: nums[1]),
                             control2: CGPoint(x: nums[2], y: nums[3]))
        case "Z": p.closeSubpath()
        default: break
        }
        nums = []
    }
    for token in d.split(separator: " ") {
        if let c = token.first, token.count == 1, "MLCZ".contains(c) {
            if cmd != " " { flush() }
            cmd = c
        } else if let v = Double(token) {
            nums.append(v)
        }
    }
    if cmd != " " { flush() }
    return p
}

func color(_ c: [Double]) -> CGColor {
    CGColor(srgbRed: c[0], green: c[1], blue: c[2], alpha: c[3])
}

let data = try Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))
let jobs = try JSONDecoder().decode([Job].self, from: data)
let space = CGColorSpace(name: CGColorSpace.sRGB)!
for job in jobs {
    guard let cg = CGContext(data: nil, width: job.w, height: job.h, bitsPerComponent: 8, bytesPerRow: 0,
                             space: space, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { continue }
    cg.translateBy(x: 0, y: CGFloat(job.h))
    cg.scaleBy(x: job.scale, y: -job.scale)
    cg.setLineCap(.round)
    cg.setLineJoin(.round)
    for op in job.ops {
        cg.saveGState()
        if let s = op.shadow {
            // Тень в системе «вниз = +y»: ось перевёрнута, поэтому знак dy меняется.
            cg.setShadow(offset: CGSize(width: s[0] * job.scale, height: -s[1] * job.scale), blur: s[2] * job.scale,
                         color: color(Array(s[3...6])))
        }
        cg.addPath(path(op.d))
        if op.k == "fill" {
            cg.setFillColor(color(op.rgba))
            cg.fillPath(using: op.eo == true ? .evenOdd : .winding)
        } else {
            cg.setStrokeColor(color(op.rgba))
            cg.setLineWidth(op.w ?? 1)
            if let dash = op.dash { cg.setLineDash(phase: 0, lengths: dash.map { CGFloat($0) }) }
            cg.strokePath()
        }
        cg.restoreGState()
    }
    guard let image = cg.makeImage() else { continue }
    let url = URL(fileURLWithPath: job.out)
    try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
    guard let dest = CGImageDestinationCreateWithURL(url as CFURL, UTType.png.identifier as CFString, 1, nil) else { continue }
    CGImageDestinationAddImage(dest, image, nil)
    CGImageDestinationFinalize(dest)
}
print(jobs.count)
