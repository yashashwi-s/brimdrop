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

    func testRejectsEmptyOrWhitespacePayload() {
        XCTAssertNil(QRCodeGenerator.generate(from: ""))
        XCTAssertNil(QRCodeGenerator.generate(from: "   \n\t  "))
        XCTAssertNil(QRCodeGenerator.generate(from: "brimdrop://pair?v=1", dimension: 0))
    }
}
