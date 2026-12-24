import Foundation
import ImageIO
import UniformTypeIdentifiers

public enum ImageFormat: UInt8 {
    case png = 1, jpeg = 2
    var type: UTType { self == .png ? .png : .jpeg }
}

/// Contenu d'une copie échangée avec le téléphone.
public enum Content: Equatable {
    case text(String)
    case image(Data, ImageFormat)

    var fits: Bool {
        switch self {
        case .text(let text): return !text.isEmpty && text.utf8.count <= Wire.maxText
        case .image(let data, _): return !data.isEmpty && data.count <= Wire.maxImage
        }
    }
}

enum Images {
    static let maxPixels = 100_000_000

    /// Vrai si les données sont bien une image du format annoncé, de dimensions raisonnables. Ne décode pas les pixels.
    static func isValid(_ data: Data, _ format: ImageFormat) -> Bool {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil), CGImageSourceGetType(source) as String? == format.type.identifier,
              let info = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = info[kCGImagePropertyPixelWidth] as? Int, let height = info[kCGImagePropertyPixelHeight] as? Int else { return false }
        return width > 0 && height > 0 && width <= 30_000 && height <= 30_000 && width * height <= maxPixels
    }

    static func convert(_ data: Data, to type: UTType) -> Data? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        let out = NSMutableData()
        guard let target = CGImageDestinationCreateWithData(out, type.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImageFromSource(target, source, 0, nil)
        return CGImageDestinationFinalize(target) ? out as Data : nil
    }
}
