// What Core's own checks need on top of Foundation.swift. This isn't part of the page.
public struct URL {
    public let path: String
    public init(fileURLWithPath: String) { path = fileURLWithPath }
    public func deletingLastPathComponent() -> URL { URL(fileURLWithPath: path.split(separator: "/").dropLast().map { "/" + $0 }.joined()) }
}
extension Data {
    public enum Reading { case mappedIfSafe }
    public init() { self.init([]) }
    public init(contentsOf url: URL, options: Reading = .mappedIfSafe) throws {
        guard let f = fopen(url.path, "rb") else { fatalError("Can't open \(url.path)") }; defer { fclose(f) }
        fseek(f, 0, SEEK_END); let n = Int(ftell(f)); rewind(f)
        self.init([UInt8](unsafeUninitializedCapacity: n) { b, count in count = fread(b.baseAddress, 1, n, f) })
    }
}
extension Array where Element == UInt8 { public init(_ d: Data) { self = d.bytes } }
extension Error { public var localizedDescription: String { (self as? LocalizedError)?.errorDescription ?? "\(self)" } }
extension String {
    public init(format: String, _ v: Double) { var b = [CChar](repeating: 0, count: 64); _ = withVaList([v]) { vsnprintf(&b, 64, format, $0) }; self.init(cString: b) }
    public func padding(toLength n: Int, withPad pad: String, startingAt: Int) -> String { String((self + String(repeating: pad, count: n)).prefix(n)) }
}
public struct DispatchTime {
    public let uptimeNanoseconds: UInt64
    public static func now() -> DispatchTime { var t = timespec(); clock_gettime(clockid_t(bitPattern: 0) , &t); return DispatchTime(uptimeNanoseconds: UInt64(t.tv_sec) * 1_000_000_000 + UInt64(t.tv_nsec)) }
}
