// Synthetic RFC 9180 Appendix A.3.1 public test material only. No account or Keychain access.
import Foundation
import CryptoKit

let suite = HPKE.Ciphersuite(kem: .P256_HKDF_SHA256, kdf: .HKDF_SHA256, aead: .AES_GCM_128)
func hex(_ value: String) -> Data {
    Data(stride(from: 0, to: value.count, by: 2).map { offset in
        let start = value.index(value.startIndex, offsetBy: offset)
        return UInt8(value[start..<value.index(start, offsetBy: 2)], radix: 16)!
    })
}
let key = try P256.KeyAgreement.PrivateKey(rawRepresentation: hex("f3ce7fdae57e1a310d87f1ebbde6f328be0a99cdbcadf4d6589cf29de4b8ffd2"))
let info = Data("photo-mitra.interop.synthetic".utf8)
let metadata = Data("fixture-aad".utf8)
let fixture = Data("synthetic-reference-v1".utf8)
func open(_ wire: Data, _ recipient: P256.KeyAgreement.PrivateKey, _ aad: Data, _ context: Data) throws -> Data {
    var receiver = try HPKE.Recipient(privateKey: recipient, ciphersuite: suite, info: context, encapsulatedKey: wire.prefix(65))
    return try receiver.open(wire.dropFirst(65), authenticating: aad)
}

guard CommandLine.arguments.count == 3 else { fatalError("Use seal|check and a synthetic packet path") }
let file = URL(fileURLWithPath: CommandLine.arguments[2])
switch CommandLine.arguments[1] {
case "seal":
    var sender = try HPKE.Sender(recipientKey: key.publicKey, ciphersuite: suite, info: info)
    let wire = try sender.encapsulatedKey + sender.seal(fixture, authenticating: metadata)
    try wire.write(to: file)
case "check":
    let wire = try Data(contentsOf: file)
    let opened = try open(wire, key, metadata, info)
    precondition(opened == fixture)
    var altered = wire
    altered[altered.endIndex - 1] ^= 1
    precondition((try? open(altered, key, metadata, info)) == nil)
    precondition((try? open(wire, P256.KeyAgreement.PrivateKey(), metadata, info)) == nil)
    precondition((try? open(wire, key, metadata + Data([0]), info)) == nil)
    print("Received synthetic HPKE packet; all three rejection checks passed")
default: fatalError("Unknown operation")
}
