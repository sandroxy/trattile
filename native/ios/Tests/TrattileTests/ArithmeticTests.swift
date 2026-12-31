import XCTest
import TrattileMath

final class ArithmeticTests: XCTestCase {
    func testSharedContract() throws {
        let url = try XCTUnwrap(Bundle.module.url(forResource: "arithmetic", withExtension: "tsv"))
        let cases = try String(contentsOf: url, encoding: .utf8).split(separator: "\n")
        XCTAssertGreaterThanOrEqual(cases.count, 50)
        for (index, line) in cases.enumerated() {
            let parts = line.components(separatedBy: "\t")
            let actual: String
            do { actual = try InkArithmetic.evaluate(parts[0]) }
            catch let error as MathIssue { actual = "!" + String(describing: error) }
            XCTAssertEqual(actual, parts[1], "Example \(index + 1)")
        }
    }

    func testIdentitiesAndPrecedence() throws {
        for i in -30...30 {
            for j in 1...31 {
                XCTAssertEqual(try InkArithmetic.evaluate("\(i)/\(j)*\(j)"), String(i))
                XCTAssertEqual(try InkArithmetic.evaluate("\(i)+\(j)*2"), String(i + 2 * j))
            }
        }
    }
}
