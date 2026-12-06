import SwiftUI

struct DropOverlay: View {
    let deviceName: String

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(Brim.accent.opacity(0.09))
                .overlay {
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .strokeBorder(Brim.accent, lineWidth: 1.75)
                }
                .padding(8)

            VStack(spacing: 8) {
                BrimIconWell(systemName: "arrow.down.doc.fill", tint: Brim.accent, size: 42, iconSize: 19)

                VStack(spacing: 2) {
                    Text("Drop to send to \(deviceName)")
                        .font(.system(size: 13.5, weight: .semibold))
                        .foregroundStyle(.primary)
                    Text("Files & folders keep their structure")
                        .font(.system(size: 11.5))
                        .foregroundStyle(.secondary)
                }
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 14)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .strokeBorder(Brim.accent.opacity(0.4), lineWidth: 0.75)
            }
            .shadow(color: Color.black.opacity(0.18), radius: 12, y: 4)
        }
        .allowsHitTesting(false)
    }
}
