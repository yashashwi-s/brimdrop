import Darwin
import Foundation

/// Discovers local LAN addresses suitable for advertising inside QR pairing offers
/// while excluding loopback, link-local, virtual/container bridges, CGNAT, and public IPs.
public enum LocalNetworkDiscovery {
    public struct DiscoveredInterface: Equatable, Hashable, Sendable {
        public let interfaceName: String
        public let address: String
        public let isIPv6: Bool

        public init(interfaceName: String, address: String, isIPv6: Bool) {
            self.interfaceName = interfaceName
            self.address = address
            self.isIPv6 = isIPv6
        }
    }

    private static let virtualInterfacePrefixes: [String] = [
        "lo",
        "docker",
        "br-",
        "veth",
        "virbr",
        "vmnet",
        "vboxnet",
        "vethernet",
        "podman",
        "cni",
        "flannel",
        "cali",
        "lxcbr",
        "lxdbr",
        "utun",
        "awdl",
        "llw",
        "anpi",
        "ap",
        "gif",
        "stf",
        "ipsec",
        "ppp",
        "ve-",
        "vb-",
        "vz-",
    ]

    /// Returns `true` when an interface name corresponds to loopback, container, VM, or virtual tunnel bridges.
    public static func isVirtualInterfaceName(_ name: String) -> Bool {
        let lower = name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if lower.isEmpty {
            return true
        }
        if virtualInterfacePrefixes.contains(where: { lower.hasPrefix($0) }) {
            return true
        }
        // Exclude macOS Internet Sharing / VM bridges (bridge100, bridge101, ...)
        if lower.hasPrefix("bridge"),
           let num = Int(lower.dropFirst("bridge".count)),
           num >= 100
        {
            return true
        }
        return false
    }

    /// Returns `true` strictly for RFC1918 private LAN IPv4 addresses (excluding loopback, link-local, CGNAT, and public IPs).
    public static func isAdvertisableLanIPv4(_ address: String) -> Bool {
        var addr = in_addr()
        guard inet_pton(AF_INET, address, &addr) == 1 else {
            return false
        }
        let ip = UInt32(bigEndian: addr.s_addr)
        let o0 = UInt8((ip >> 24) & 0xFF)
        let o1 = UInt8((ip >> 16) & 0xFF)

        // Exclude unspecified (0.0.0.0/8), loopback (127.0.0.0/8), link-local (169.254.0.0/16), multicast/reserved (>=224)
        if o0 == 0 || o0 == 127 || o0 >= 224 {
            return false
        }
        if o0 == 169 && o1 == 254 {
            return false
        }
        // Exclude CGNAT / Tailscale IPv4 range (100.64.0.0/10)
        if o0 == 100 && (o1 & 0xC0) == 64 {
            return false
        }

        // Accept RFC1918 private LAN ranges only:
        // 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16
        if o0 == 10 {
            return true
        }
        if o0 == 172 && (16...31).contains(o1) {
            return true
        }
        if o0 == 192 && o1 == 168 {
            return true
        }
        return false
    }

    /// Returns `true` strictly for non-Tailscale RFC4193 ULA IPv6 LAN addresses (`fc00::/7`),
    /// excluding loopback (`::1`), link-local (`fe80::/10`), Tailscale ULA (`fd7a:115c:a1e0::/48`), and public IPv6.
    public static func isAdvertisableLanIPv6(_ address: String) -> Bool {
        let stripped = address.split(separator: "%", maxSplits: 1).first.map(String.init) ?? address
        var addr = in6_addr()
        guard inet_pton(AF_INET6, stripped, &addr) == 1 else {
            return false
        }
        let bytes = withUnsafeBytes(of: &addr) { Array($0) }
        guard bytes.count == 16 else { return false }

        // Exclude :: (unspecified) and ::1 (loopback)
        if bytes.prefix(15).allSatisfy({ $0 == 0 }) && (bytes[15] == 0 || bytes[15] == 1) {
            return false
        }
        // Exclude multicast ff00::/8
        if bytes[0] == 0xFF {
            return false
        }
        // Exclude link-local fe80::/10
        if bytes[0] == 0xFE && (bytes[1] & 0xC0) == 0x80 {
            return false
        }
        // Exclude Tailscale IPv6 ULA fd7a:115c:a1e0::/48
        if bytes[0] == 0xFD && bytes[1] == 0x7A
            && bytes[2] == 0x11 && bytes[3] == 0x5C
            && bytes[4] == 0xA1 && bytes[5] == 0xE0
        {
            return false
        }
        // Accept RFC4193 Unique Local Addresses fc00::/7
        return (bytes[0] & 0xFE) == 0xFC
    }

    /// Identifies Tailscale hosts by `.ts.net` MagicDNS suffix or Tailscale's IPv6 ULA prefix (`fd7a:115c:a1e0::/48`),
    /// deliberately avoiding treating bare `100.64.0.0/10` as Tailscale because Cloudflare WARP and CGNAT share that range.
    public static func isTailscaleHost(_ host: String) -> Bool {
        let lower = host.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if lower.hasSuffix(".ts.net") {
            return true
        }
        var addr = in6_addr()
        if inet_pton(AF_INET6, lower, &addr) == 1 {
            let bytes = withUnsafeBytes(of: &addr) { Array($0) }
            if bytes.count == 16,
               bytes[0] == 0xFD, bytes[1] == 0x7A,
               bytes[2] == 0x11, bytes[3] == 0x5C,
               bytes[4] == 0xA1, bytes[5] == 0xE0
            {
                return true
            }
        }
        return false
    }

    /// Enumerates active, non-virtual local LAN interfaces on this Mac.
    public static func discoverLanInterfaces() -> [DiscoveredInterface] {
        var ifaddrPtr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddrPtr) == 0, let firstAddr = ifaddrPtr else {
            return []
        }
        defer { freeifaddrs(ifaddrPtr) }

        var results: [DiscoveredInterface] = []
        var seen = Set<String>()

        var cursor: UnsafeMutablePointer<ifaddrs>? = firstAddr
        while let current = cursor {
            defer { cursor = current.pointee.ifa_next }

            let flags = Int32(current.pointee.ifa_flags)
            let isUp = (flags & IFF_UP) != 0
            let isRunning = (flags & IFF_RUNNING) != 0
            let isLoopback = (flags & IFF_LOOPBACK) != 0
            guard isUp, isRunning, !isLoopback,
                  let sa = current.pointee.ifa_addr,
                  let namePtr = current.pointee.ifa_name
            else {
                continue
            }

            let ifName = String(cString: namePtr)
            guard !isVirtualInterfaceName(ifName) else { continue }

            let family = Int32(sa.pointee.sa_family)
            guard family == AF_INET || family == AF_INET6 else { continue }

            var hostBuffer = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            let saLen = socklen_t(sa.pointee.sa_len)
            let err = getnameinfo(
                sa,
                saLen,
                &hostBuffer,
                socklen_t(hostBuffer.count),
                nil,
                0,
                NI_NUMERICHOST
            )
            guard err == 0 else { continue }

            let rawAddress = String(decoding: hostBuffer.prefix { $0 != 0 }.map { UInt8(bitPattern: $0) }, as: UTF8.self)
            let cleanAddress = rawAddress.split(separator: "%", maxSplits: 1).first.map(String.init) ?? rawAddress

            if family == AF_INET, isAdvertisableLanIPv4(cleanAddress) {
                if seen.insert(cleanAddress).inserted {
                    results.append(DiscoveredInterface(interfaceName: ifName, address: cleanAddress, isIPv6: false))
                }
            } else if family == AF_INET6, isAdvertisableLanIPv6(cleanAddress) {
                if seen.insert(cleanAddress).inserted {
                    results.append(DiscoveredInterface(interfaceName: ifName, address: cleanAddress, isIPv6: true))
                }
            }
        }

        // Prefer IPv4 en0/Wi-Fi first for broadest compatibility across Android phones.
        return results.sorted { lhs, rhs in
            if lhs.isIPv6 != rhs.isIPv6 {
                return !lhs.isIPv6
            }
            if lhs.interfaceName == "en0", rhs.interfaceName != "en0" {
                return true
            }
            if rhs.interfaceName == "en0", lhs.interfaceName != "en0" {
                return false
            }
            return lhs.address < rhs.address
        }
    }

    /// Formats discovered LAN addresses with the engine's active QUIC UDP port (e.g., `192.168.1.42:54321`).
    public static func discoverLanSocketAddrs(boundSockets: [String], fallbackPort: UInt16 = 54321) -> [String] {
        let port = extractPort(from: boundSockets) ?? fallbackPort
        return discoverLanInterfaces().map { iface in
            if iface.isIPv6 {
                return "[\(iface.address)]:\(port)"
            }
            return "\(iface.address):\(port)"
        }
    }

    /// Extracts the first non-zero UDP port from `ConnectionStatus.boundSockets`.
    public static func extractPort(from boundSockets: [String]) -> UInt16? {
        for socket in boundSockets {
            if let lastColon = socket.lastIndex(of: ":"),
               let port = UInt16(socket[socket.index(after: lastColon)...]),
               port > 0
            {
                return port
            }
        }
        return nil
    }

    /// Bonjour/mDNS service type used for zero-config LAN IP refresh when devices roam Wi-Fi subnets.
    public static let bonjourServiceType = "_brimdrop._udp"

    /// Validates a Bonjour-discovered LAN host & UDP port and formats it as a canonical socket string.
    /// Strictly rejects public IPs, loopback, link-local, CGNAT, and zero ports.
    public static func formatValidatedBonjourLanEndpoint(host: String, port: UInt16) -> String? {
        guard port > 0 else { return nil }
        let clean = host.trimmingCharacters(in: .whitespacesAndNewlines)
            .split(separator: "%", maxSplits: 1)
            .first
            .map(String.init) ?? ""
        if isAdvertisableLanIPv4(clean) {
            return "\(clean):\(port)"
        }
        if isAdvertisableLanIPv6(clean) {
            return "[\(clean)]:\(port)"
        }
        return nil
    }
}
