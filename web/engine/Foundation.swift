// The few parts of Foundation that Core uses, so that a web page doesn't have to download the real one, which is about 40 MB.
@_exported import WASILibc

/// Pages use one thread per copy of the engine, so nothing ever needs to wait.
public final class NSLock {
    public init() {}
    @inlinable public func withLock<R>(_ body: () throws -> R) rethrows -> R { try body() }
}

public struct Data {
    public private(set) var bytes: [UInt8]
    /// Bytes that belong to the page. They can be big, so they aren't copied.
    private var theirs: UnsafeRawBufferPointer?
    public init(_ bytes: [UInt8]) { self.bytes = bytes }
    public init(repeating: UInt8, count: Int) { bytes = [UInt8](repeating: repeating, count: count) }
    public init(reading b: UnsafeRawBufferPointer) { bytes = []; theirs = b }
    public var count: Int { theirs?.count ?? bytes.count }
    public subscript(i: Int) -> UInt8 { get { theirs?[i] ?? bytes[i] } set { bytes[i] = newValue } }
    public subscript(r: Range<Int>) -> ArraySlice<UInt8> { bytes[r] }
    public func prefix(_ n: Int) -> Data { Data(Array(bytes.prefix(n))) }
    public func withUnsafeBytes<R>(_ body: (UnsafeRawBufferPointer) throws -> R) rethrows -> R { if let theirs { return try body(theirs) }; return try bytes.withUnsafeBytes(body) }
}

public protocol LocalizedError: Error { var errorDescription: String? { get } }

public struct CharacterSet: ExpressibleByArrayLiteral {
    let all: Set<Character>
    public init(arrayLiteral all: Character...) { self.all = Set(all) }
    public static let whitespacesAndNewlines: CharacterSet = [" ", "\t", "\n", "\r", "\r\n", "\u{0B}", "\u{0C}", "\u{85}", "\u{A0}"]
    public func union(_ more: CharacterSet) -> CharacterSet { var s = self.all; s.formUnion(more.all); return CharacterSet(s) }
    private init(_ all: Set<Character>) { self.all = all }
}
extension StringProtocol {
    public func trimmingCharacters(in set: CharacterSet) -> String {
        var s = Substring(self); while let c = s.first, set.all.contains(c) { s.removeFirst() }; while let c = s.last, set.all.contains(c) { s.removeLast() }; return String(s)
    }
    public func components(separatedBy mark: String) -> [String] { split(omittingEmptySubsequences: false) { String($0) == mark }.map { String($0) } }
}
