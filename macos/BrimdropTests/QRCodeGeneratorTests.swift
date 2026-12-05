import AppKit
import XCTest
@testable import Brimdrop

final class QRCodeGeneratorTests: XCTestCase {
    func testGeneratesValidImageForPairingURI() {
        let uri = "brimdrop://pair?v=1&node=abcdef0123456789&token=testtoken256bit&exp=1900000000&lan=192.168.1.42:54321"
        let image = QRCodeGenerator.generate(from: uri, dimension: 220)

        XCTAssertNotNil(image)
        XCTAssertEqual(image?.size.width, 220)
        XCTAssertEqual(image?.size.height, 220)
        XCTAssertNotNil(image?.tiffRepresentation)
    }

    func testGeneratesValidImageForAndroidApkDownloadPageQR() {
        XCTAssertEqual(QRCodeGenerator.androidApkDownloadURL, "https://brimdrop.app/android")
        let image = QRCodeGenerator.generate(from: QRCodeGenerator.androidApkDownloadURL, dimension: 220)

        XCTAssertNotNil(image)
        XCTAssertEqual(image?.size.width, 220)
        XCTAssertEqual(image?.size.height, 220)
        XCTAssertNotNil(image?.tiffRepresentation)
    }

    func testBonjourLanEndpointValidationRejectsPublicAndLoopback() {
        XCTAssertEqual(LocalNetworkDiscovery.bonjourServiceType, "_brimdrop._udp")
        XCTAssertEqual(
            LocalNetworkDiscovery.formatValidatedBonjourLanEndpoint(host: "192.168.1.42", port: 54321),
            "192.168.1.42:54321"
        )
        XCTAssertEqual(
            LocalNetworkDiscovery.formatValidatedBonjourLanEndpoint(host: "fd12:3456::10%en0", port: 54321),
            "[fd12:3456::10]:54321"
        )
        XCTAssertNil(LocalNetworkDiscovery.formatValidatedBonjourLanEndpoint(host: "8.8.8.8", port: 54321))
        XCTAssertNil(LocalNetworkDiscovery.formatValidatedBonjourLanEndpoint(host: "127.0.0.1", port: 54321))
        XCTAssertNil(LocalNetworkDiscovery.formatValidatedBonjourLanEndpoint(host: "192.168.1.42", port: 0))
    }

    func testRejectsEmptyOrWhitespacePayload() {
        XCTAssertNil(QRCodeGenerator.generate(from: ""))
        XCTAssertNil(QRCodeGenerator.generate(from: "   \n\t  "))
        XCTAssertNil(QRCodeGenerator.generate(from: "brimdrop://pair?v=1", dimension: 0))
    }
}
