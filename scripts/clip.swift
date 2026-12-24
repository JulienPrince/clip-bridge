// Presse-papiers du Mac pour les essais : save <dossier> | restore <dossier> | set <fichier> <type> | sha <type>
import AppKit
import CryptoKit
let a = CommandLine.arguments, pb = NSPasteboard.general
switch a[1] {
case "save":
    let items = (pb.pasteboardItems ?? []).map { i in Dictionary(uniqueKeysWithValues: i.types.compactMap { t in i.data(forType: t).map { (t.rawValue, $0) } }) }
    try PropertyListSerialization.data(fromPropertyList: items, format: .binary, options: 0).write(to: URL(fileURLWithPath: a[2] + "/clip.plist"))
case "restore":
    let raw = try PropertyListSerialization.propertyList(from: Data(contentsOf: URL(fileURLWithPath: a[2] + "/clip.plist")), format: nil) as! [[String: Data]]
    pb.clearContents()
    pb.writeObjects(raw.map { d in let i = NSPasteboardItem(); d.forEach { i.setData($1, forType: .init($0)) }; return i })
case "set":
    pb.clearContents(); pb.setData(try Data(contentsOf: URL(fileURLWithPath: a[2])), forType: .init(a[3]))
case "sha":
    if let d = pb.data(forType: .init(a[2])) { print(SHA256.hash(data: d).map { String(format: "%02x", $0) }.joined()) }
default: exit(2)
}
