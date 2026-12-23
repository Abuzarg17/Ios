import Compression
import Foundation

/// Gives the next piece of something, and nothing at its end.
typealias UnpackPull = () throws -> Data

/// What went wrong while reading, not yet in words.
enum UnpackFault: Error { case damaged, foreign, part }

/// A stream that is read by the byte: it keeps what a piece had too much.
final class UnpackStream {
    private let pull: UnpackPull
    private var left = Data()
    private var isOver = false

    init(_ pull: @escaping UnpackPull) { self.pull = pull }

    /// Up to [most] bytes; empty only at the end.
    func some(_ most: Int) throws -> Data {
        if left.isEmpty { try more() }
        let part = left.prefix(most)
        left = left.dropFirst(part.count)
        return Data(part)
    }

    /// As much of [count] bytes as there is.
    func full(_ count: Int) throws -> Data {
        while left.count < count, !isOver { try more() }
        return try some(count)
    }

    /// Exactly [count] bytes.
    func exactly(_ count: Int) throws -> Data {
        let d = try full(count)
        guard d.count == count else { throw UnpackFault.damaged }
        return d
    }

    /// The first [count] bytes, or fewer if there aren't as many; they stay.
    func peek(_ count: Int) throws -> Data {
        while left.count < count, !isOver { try more() }
        return Data(left.prefix(count))
    }

    /// Back in front: read too far.
    func push(_ data: Data) { if !data.isEmpty { left = data + left } }

    private func more() throws {
        guard !isOver else { return }
        let next = try pull()
        if next.isEmpty { isOver = true } else { left = left.isEmpty ? next : left + next }
    }

    /// A part of it of [size] bytes, which has to be there whole.
    func part(_ size: Int64) -> UnpackPull {
        var rest = size
        return {
            guard rest > 0 else { return Data() }
            let d = try self.some(Int(min(rest, Int64(Self.piece))))
            guard !d.isEmpty else { throw UnpackFault.damaged }
            rest -= Int64(d.count)
            return d
        }
    }

    static let piece = 1 << 17
}

/// Undoes raw DEFLATE piece by piece, so that nothing large is ever in memory.
final class UnpackInflate {
    private let from: UnpackStream
    private let stream = UnsafeMutablePointer<compression_stream>.allocate(capacity: 1)
    private let room = UnsafeMutablePointer<UInt8>.allocate(capacity: UnpackStream.piece)
    private var isOpen = false
    private(set) var isDone = false

    init(_ from: UnpackStream) throws {
        self.from = from
        guard compression_stream_init(stream, COMPRESSION_STREAM_DECODE, COMPRESSION_ZLIB) == COMPRESSION_STATUS_OK else { throw UnpackFault.damaged }
        isOpen = true
    }

    deinit {
        if isOpen { compression_stream_destroy(stream) }
        stream.deallocate()
        room.deallocate()
    }

    /// The next piece, and nothing once the packed data say that they are over. What comes after them stays in the stream.
    func next() throws -> Data {
        while !isDone {
            let d = try from.some(UnpackStream.piece), isLast = d.isEmpty
            // An empty Data may have no address at all.
            let bytes = isLast ? Data([0]) : d
            var out = Data(), used = 0
            try bytes.withUnsafeBytes { (b: UnsafeRawBufferPointer) in
                guard let start = b.bindMemory(to: UInt8.self).baseAddress else { throw UnpackFault.damaged }
                stream.pointee.src_ptr = start
                stream.pointee.src_size = d.count
                // One roomful at a time: a few bytes may become very many.
                stream.pointee.dst_ptr = room
                stream.pointee.dst_size = UnpackStream.piece
                let status = compression_stream_process(stream, isLast ? Int32(COMPRESSION_STREAM_FINALIZE.rawValue) : 0)
                used = d.count - stream.pointee.src_size
                out.append(room, count: UnpackStream.piece - stream.pointee.dst_size)
                switch status {
                case COMPRESSION_STATUS_END: isDone = true
                case COMPRESSION_STATUS_OK: break
                default: throw UnpackFault.damaged
                }
            }
            from.push(d.dropFirst(used))
            if !out.isEmpty { return out }
            // Nothing more comes in, and it still isn't at its end.
            if isLast, !isDone { throw UnpackFault.damaged }
        }
        return Data()
    }
}

/// Undoes GZIP (RFC 1952), with one or several members, and checks what comes out.
final class UnpackGzip {
    private let from: UnpackStream
    private var member: UnpackInflate?
    private var crc: UInt32 = 0
    private var size: UInt32 = 0
    private var count = 0

    init(_ from: UnpackStream) { self.from = from }

    func next() throws -> Data {
        while true {
            if let member {
                let d = try member.next()
                if !d.isEmpty {
                    crc = ZipWriter.crc32(d, crc)
                    size &+= UInt32(truncatingIfNeeded: d.count)
                    return d
                }
                let end = try from.exactly(8)
                guard ZipArchive.u32(end, 0) == crc, ZipArchive.u32(end, 4) == size else { throw UnpackFault.damaged }
                self.member = nil
                count += 1
            }
            // After the first one, anything else at the end is only filling.
            guard try from.peek(2) == Data([0x1F, 0x8B]) else {
                if count > 0 { return Data() }
                throw UnpackFault.damaged
            }
            try head()
            (crc, size) = (0, 0)
            member = try UnpackInflate(from)
        }
    }

    private func head() throws {
        let h = try from.exactly(10)
        guard h[2] == 8 else { throw UnpackFault.foreign }
        let marks = h[3]
        if marks & 4 != 0 { _ = try from.exactly(Int(ZipArchive.u16(try from.exactly(2), 0) ?? 0)) }
        for mark: UInt8 in [8, 16] where marks & mark != 0 { while try from.exactly(1)[0] != 0 {} }
        if marks & 2 != 0 { _ = try from.exactly(2) }
    }
}
